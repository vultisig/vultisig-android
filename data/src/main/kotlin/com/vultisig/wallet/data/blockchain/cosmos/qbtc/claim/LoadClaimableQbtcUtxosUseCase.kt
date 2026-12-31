package com.vultisig.wallet.data.blockchain.cosmos.qbtc.claim

import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/** Why the QBTC claim flow can't proceed. Mirrors iOS `QBTCClaimBlockedReason`. */
sealed interface QbtcClaimBlockedReason {
    data object KillSwitchClosed : QbtcClaimBlockedReason

    data class UnsupportedBtcAddress(val detail: String) : QbtcClaimBlockedReason

    data class UtxoFetchFailed(val message: String) : QbtcClaimBlockedReason

    data object NoUtxos : QbtcClaimBlockedReason
}

sealed interface QbtcClaimLoadResult {
    data class Available(val utxos: List<ClaimableUtxo>) : QbtcClaimLoadResult

    /**
     * No UTXO is claimable yet, but one or more will be once the chain has processed enough Bitcoin
     * blocks past them. [minConfirmations] is the chain's `MinUtxoConfirmationBlocks`. Surfaced so
     * the UI can explain the wait instead of implying nothing is claimable.
     */
    data class Maturing(val utxos: List<MaturingQbtcUtxo>, val minConfirmations: Long) :
        QbtcClaimLoadResult

    data class Blocked(val reason: QbtcClaimBlockedReason) : QbtcClaimLoadResult
}

/**
 * Runs the claim eligibility pipeline for a Bitcoin address: address-type guard, kill-switch check,
 * Blockchair UTXO fetch, then the chain's per-UTXO status and confirmation gate. Any failure that
 * would block a real claim collapses to a [QbtcClaimLoadResult.Blocked] reason so the UI never lies
 * about what's claimable. Mirrors iOS `QBTCClaimViewModel.load`.
 */
interface LoadClaimableQbtcUtxosUseCase {
    suspend operator fun invoke(btcAddress: String): QbtcClaimLoadResult
}

internal class LoadClaimableQbtcUtxosUseCaseImpl
@Inject
constructor(
    private val chainService: QbtcClaimChainService,
    private val utxosService: QbtcClaimableUtxosService,
) : LoadClaimableQbtcUtxosUseCase {

    override suspend fun invoke(btcAddress: String): QbtcClaimLoadResult {
        // Address-type guard up front: anything but P2PKH / P2WPKH (and testnet or malformed
        // addresses) fails before any network call, since the claim digest refuses it later.
        try {
            val type = BtcAddressType.detect(btcAddress)
            if (!type.isClaimable) {
                throw UnsupportedBtcAddressException("QBTC claims don't support $type addresses")
            }
        } catch (e: UnsupportedBtcAddressException) {
            return QbtcClaimLoadResult.Blocked(
                QbtcClaimBlockedReason.UnsupportedBtcAddress(e.message.orEmpty())
            )
        }

        // Kill-switch fails CLOSED: if we can't confirm it's open, don't offer the claim.
        val disabled =
            try {
                chainService.isClaimWithProofDisabled()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Fail closed on anything (incl. a protocol/parse error from the param endpoint),
                // but log so an unexpected failure isn't indistinguishable from a network timeout.
                Timber.e(e, "QBTC kill-switch check failed; failing closed")
                return QbtcClaimLoadResult.Blocked(QbtcClaimBlockedReason.KillSwitchClosed)
            }
        if (disabled) {
            return QbtcClaimLoadResult.Blocked(QbtcClaimBlockedReason.KillSwitchClosed)
        }

        val minConfirmations = fetchMinConfirmations()
        val lastProcessedBlock = fetchLastProcessedBlock()

        val available = mutableListOf<ClaimableUtxo>()
        val maturing = mutableListOf<MaturingQbtcUtxo>()
        try {
            val candidates = utxosService.fetchClaimableCandidates(btcAddress)
            val gate =
                ConfirmationGate(
                    minConfirmations = minConfirmations,
                    referenceHeight =
                        lastProcessedBlock ?: estimateProcessedHeightFromTip(candidates),
                )
            // An unconfirmed UTXO can't be on chain yet, so only confirmed ones are queried.
            val confirmed = candidates.filter { it.blockHeight != null }
            val statuses = confirmed.zip(chainService.getUtxoStatuses(confirmed)).toMap()

            for (utxo in candidates) {
                val height = utxo.blockHeight
                if (height == null) {
                    // Waiting for its first Bitcoin confirmation: no estimate is possible yet.
                    maturing += MaturingQbtcUtxo(utxo, minConfirmations.coerceAtLeast(1L))
                    continue
                }
                when (val status = statuses[utxo]) {
                    // Already claimed, or created from inputs with no entitlement: it never
                    // becomes claimable, so don't show it at all.
                    QbtcUtxoStatus.Claimed -> Unit
                    is QbtcUtxoStatus.Claimable -> {
                        val entitled = utxo.copy(amount = status.entitledAmount)
                        // The chain's own block_height is authoritative; 0 marks a
                        // genesis-snapshot UTXO, which the chain never gates on confirmations.
                        val remaining = gate.blocksRemaining(status.blockHeight)
                        if (remaining == 0L) available += entitled
                        else maturing += MaturingQbtcUtxo(entitled, remaining)
                    }
                    // Not on chain: the chain hasn't applied its block yet (still maturing), or,
                    // once the chain is past the point it should be claimable, it was spent. A
                    // non-positive threshold removes the maturity wait, not the indexing one.
                    QbtcUtxoStatus.NotIndexed -> {
                        val remaining =
                            maxOf(gate.blocksUntilIndexed(height), gate.blocksRemaining(height))
                        if (remaining > 0L) maturing += MaturingQbtcUtxo(utxo, remaining)
                    }
                    // Transient query failure: fail open on the Blockchair data; the chain
                    // enforces every gate again on the claim itself.
                    null -> {
                        val remaining = gate.blocksRemaining(height)
                        if (remaining == 0L) available += utxo
                        else maturing += MaturingQbtcUtxo(utxo, remaining)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to load claimable QBTC UTXOs")
            return QbtcClaimLoadResult.Blocked(
                QbtcClaimBlockedReason.UtxoFetchFailed(e.message.orEmpty())
            )
        }

        return when {
            available.isNotEmpty() -> QbtcClaimLoadResult.Available(available)
            maturing.isNotEmpty() -> QbtcClaimLoadResult.Maturing(maturing, minConfirmations)
            else -> QbtcClaimLoadResult.Blocked(QbtcClaimBlockedReason.NoUtxos)
        }
    }

    /**
     * Reads the chain's `MinUtxoConfirmationBlocks`. On failure falls back to the chain default:
     * the threshold only decides which UTXOs are offered vs. shown as maturing, and the chain
     * enforces the real value on every claim, so a stale fallback can't make a claim succeed.
     */
    private suspend fun fetchMinConfirmations(): Long =
        try {
            chainService.getMinUtxoConfirmationBlocks()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(
                e,
                "QBTC MinUtxoConfirmationBlocks query failed; using default %d",
                QbtcClaimConfig.DEFAULT_MIN_UTXO_CONFIRMATION_BLOCKS,
            )
            QbtcClaimConfig.DEFAULT_MIN_UTXO_CONFIRMATION_BLOCKS
        }

    /** Reads `last_processed_block`, or `null` when the query fails. */
    private suspend fun fetchLastProcessedBlock(): Long? =
        try {
            chainService.getLastProcessedBlock()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "QBTC last_processed_block query failed; estimating from the Bitcoin tip")
            null
        }

    /**
     * Without `last_processed_block`, approximate it from the Bitcoin tip Blockchair reported: the
     * chain applies a block once it has a few confirmations, so it trails the tip by
     * [QbtcClaimConfig.PROCESSED_HEIGHT_LAG_BLOCKS].
     */
    private fun estimateProcessedHeightFromTip(candidates: List<ClaimableUtxo>): Long? =
        candidates
            .firstNotNullOfOrNull { utxo ->
                val height = utxo.blockHeight ?: return@firstNotNullOfOrNull null
                val confirmations = utxo.confirmations ?: return@firstNotNullOfOrNull null
                height + confirmations - 1
            }
            ?.minus(QbtcClaimConfig.PROCESSED_HEIGHT_LAG_BLOCKS)
}

/**
 * The chain accepts a claim once `last_processed_block >= utxo.block_height + MinUtxoConfirmationBlocks`
 * (`claimableAt` in the chain's `x/qbtc/keeper/claim_verification.go`). The check is skipped when
 * the threshold is `<= 0` or the UTXO came from the genesis snapshot (`block_height == 0`).
 */
private class ConfirmationGate(private val minConfirmations: Long, private val referenceHeight: Long?) {

    /** Bitcoin blocks the chain still has to process before a UTXO at [height] is claimable. */
    fun blocksRemaining(height: Long): Long {
        if (minConfirmations <= 0L || height == 0L) return 0L
        // Unknown processed height: fail closed and show the full wait.
        val reference = referenceHeight ?: return minConfirmations
        return (height + minConfirmations - reference).coerceAtLeast(0L)
    }

    /**
     * Bitcoin blocks the chain still has to process before it has indexed a UTXO at [height] at
     * all, whatever the threshold: a UTXO the chain reports as not indexed can't have been spent
     * while its block is still ahead of the processed height.
     */
    fun blocksUntilIndexed(height: Long): Long {
        // Unknown processed height: fail closed and keep the UTXO visible.
        val reference = referenceHeight ?: return 1L
        return (height - reference).coerceAtLeast(0L)
    }
}
