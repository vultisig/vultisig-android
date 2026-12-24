package com.vultisig.wallet.data.blockchain.cosmos.qbtc.claim

import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/** Why the QBTC claim flow can't proceed. Mirrors iOS `QBTCClaimBlockedReason`. */
sealed interface QbtcClaimBlockedReason {
    data object KillSwitchClosed : QbtcClaimBlockedReason

    data object SnapshotLoading : QbtcClaimBlockedReason

    data object SnapshotCheckFailed : QbtcClaimBlockedReason

    data class UnsupportedBtcAddress(val detail: String) : QbtcClaimBlockedReason

    data class UtxoFetchFailed(val message: String) : QbtcClaimBlockedReason

    data object NoUtxos : QbtcClaimBlockedReason
}

sealed interface QbtcClaimLoadResult {
    data class Available(val utxos: List<ClaimableUtxo>) : QbtcClaimLoadResult

    /**
     * No UTXO is claimable yet, but one or more are still maturing (claimable on-chain, just short
     * of [QbtcClaimConfig.MIN_CLAIM_CONFIRMATIONS]). Surfaced so the UI can explain the wait
     * instead of implying nothing is claimable.
     */
    data class Maturing(val utxos: List<ClaimableUtxo>) : QbtcClaimLoadResult

    data class Blocked(val reason: QbtcClaimBlockedReason) : QbtcClaimLoadResult
}

/**
 * Runs the claim eligibility pipeline for a Bitcoin address: address-type guard, kill-switch and
 * snapshot checks, Blockchair UTXO fetch, then the chain's already-claimed cross-check. Any failure
 * that would block a real claim collapses to a [QbtcClaimLoadResult.Blocked] reason so the UI never
 * lies about what's claimable. Mirrors iOS `QBTCClaimViewModel.load`.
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
        // Address-type guard up front — P2TR / testnet fail before any network call.
        try {
            BtcAddressType.detect(btcAddress)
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

        val snapshotLoaded =
            try {
                chainService.isGenesisSnapshotLoaded()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "QBTC genesis snapshot readiness check failed; failing closed")
                return QbtcClaimLoadResult.Blocked(QbtcClaimBlockedReason.SnapshotCheckFailed)
            }
        if (!snapshotLoaded) {
            return QbtcClaimLoadResult.Blocked(QbtcClaimBlockedReason.SnapshotLoading)
        }

        val (claimableMature, maturing) =
            try {
                val candidates = utxosService.fetchClaimableCandidates(btcAddress)
                // Partition on BTC confirmations BEFORE the chain cross-check, mirroring iOS
                // which gates confirmations before querying the chain. The QBTC chain only
                // indexes a UTXO once it crosses the confirmation threshold, so a still-maturing
                // UTXO comes back as 404/NotIndexed; filterClaimable would drop it and it would
                // never reach the Maturing branch — the screen would fall back to the generic
                // "nothing to claim". Only the mature set is worth cross-checking for
                // already-claimed / not-indexed; maturing ones surface straight from Blockchair.
                val (matureCandidates, maturingCandidates) = candidates.partition { it.isMature }
                chainService.filterClaimable(matureCandidates) to maturingCandidates
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Failed to load claimable QBTC UTXOs")
                return QbtcClaimLoadResult.Blocked(
                    QbtcClaimBlockedReason.UtxoFetchFailed(e.message.orEmpty())
                )
            }

        return when {
            claimableMature.isNotEmpty() -> QbtcClaimLoadResult.Available(claimableMature)
            maturing.isNotEmpty() -> QbtcClaimLoadResult.Maturing(maturing)
            else -> QbtcClaimLoadResult.Blocked(QbtcClaimBlockedReason.NoUtxos)
        }
    }
}
