package com.vultisig.wallet.data.blockchain.cosmos.qbtc.claim

import com.vultisig.wallet.data.blockchain.cosmos.qbtc.QbtcNetworkConfig
import com.vultisig.wallet.data.common.toHex
import com.vultisig.wallet.data.models.Coin
import com.vultisig.wallet.data.models.Vault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import timber.log.Timber

/** Phase of the claim run, surfaced to the UI. Mirrors iOS `QBTCClaimPhase`. */
sealed interface QbtcClaimPhase {
    data object Idle : QbtcClaimPhase

    data object SigningBtc : QbtcClaimPhase

    data object GeneratingProofAndBroadcasting : QbtcClaimPhase

    data class Done(val result: QbtcClaimRunResult) : QbtcClaimPhase

    data class Failed(val errorKind: QbtcClaimError) : QbtcClaimPhase
}

data class QbtcClaimRunResult(val txHashHex: String, val totalSatsClaimed: Long)

/** Distinguishable failure reasons so the UI can show specific copy. */
enum class QbtcClaimError {
    /** The proof service answered for a claim other than the one the vault signed. */
    PROOF_MISMATCH,
    BROADCAST_UNAVAILABLE,
    PAIRING_TIMEOUT,
    GENERIC,
}

/** What the orchestrator hands to the BTC ECDSA round runner. */
data class QbtcClaimBtcRoundInput(
    val vault: Vault,
    val btcCoin: Coin,
    val messageHashHex: String,
    /** Blank for a Secure Vault; the password for a Fast Vault server co-sign. */
    val fastVaultPassword: String,
)

/**
 * `(r, s)` and the recovery id of the BTC ECDSA signature, hex-encoded, which the proof request
 * packs into a BIP-137 compact signature.
 */
data class QbtcClaimBtcRoundResult(val rHex: String, val sHex: String, val recoveryIdHex: String)

/** Runs the single BTC ECDSA TSS round over the claim message hash. */
interface QbtcClaimBtcRoundRunner {
    suspend fun run(input: QbtcClaimBtcRoundInput): QbtcClaimBtcRoundResult
}

/** Best-effort push of the broadcast result to a co-signing peer (Secure Vault). */
fun interface QbtcClaimPeerResultPusher {
    suspend fun push(txHashHex: String, totalSats: Long)
}

data class QbtcClaimRunInput(
    val vault: Vault,
    val btcCoin: Coin,
    val qbtcCoin: Coin,
    val utxos: List<ClaimableUtxo>,
    val fastVaultPassword: String = "",
)

/**
 * Drives the post-qbtc#158 claim flow: compute the BIP-137 claim digest → one BTC ECDSA round →
 * `POST /prove {broadcast:true}` (the proof service signs `MsgClaimWithProof` with its own key and
 * broadcasts it) → done. The client never builds or broadcasts a cosmos tx. Collaborators are
 * injected so the orchestration is unit-testable with fakes. Mirrors iOS `QBTCClaimOrchestrator`.
 */
class QbtcClaimOrchestrator(
    private val proofService: QbtcProofService,
    private val btcRoundRunner: QbtcClaimBtcRoundRunner,
    private val peerResultPusher: QbtcClaimPeerResultPusher? = null,
    private val chainId: String = QbtcNetworkConfig.CHAIN_ID,
) {
    val phase: StateFlow<QbtcClaimPhase>
        field = MutableStateFlow<QbtcClaimPhase>(QbtcClaimPhase.Idle)

    fun reset() {
        phase.value = QbtcClaimPhase.Idle
    }

    suspend fun run(input: QbtcClaimRunInput) {
        try {
            runInternal(input)
        } catch (e: CancellationException) {
            throw e
        } catch (e: QbtcClaimException) {
            Timber.e(e, "QBTC claim failed: %s", e.kind)
            phase.value = QbtcClaimPhase.Failed(e.kind)
        } catch (e: Exception) {
            Timber.e(e, "QBTC claim failed")
            phase.value = QbtcClaimPhase.Failed(QbtcClaimError.GENERIC)
        }
    }

    private suspend fun runInternal(input: QbtcClaimRunInput) {
        val bitcoinAddress = input.btcCoin.address
        val claimerAddress = input.qbtcCoin.address

        // Cheap, fail-fast: rejects an address type the claim can't prove before any network.
        val messageHashHex =
            QbtcClaimMessage.digest(
                    chainId = chainId,
                    bitcoinAddress = bitcoinAddress,
                    qbtcAddress = claimerAddress,
                )
                .toHex()

        phase.value = QbtcClaimPhase.SigningBtc
        val btcSig =
            btcRoundRunner.run(
                QbtcClaimBtcRoundInput(
                    vault = input.vault,
                    btcCoin = input.btcCoin,
                    messageHashHex = messageHashHex,
                    fastVaultPassword = input.fastVaultPassword,
                )
            )

        phase.value = QbtcClaimPhase.GeneratingProofAndBroadcasting
        val proof =
            proofService.generateProof(
                ClaimProofRequest.create(
                    signature = btcSig,
                    bitcoinAddress = bitcoinAddress,
                    utxos = input.utxos,
                    claimerAddress = claimerAddress,
                    chainId = chainId,
                    broadcast = true,
                )
            )

        verifyEchoedClaim(proof, bitcoinAddress, claimerAddress)

        val txHash = proof.txHash
        if (txHash == null || !TX_HASH_PATTERN.matches(txHash)) {
            throw QbtcClaimException(QbtcClaimError.BROADCAST_UNAVAILABLE)
        }

        val totalSats = input.utxos.sumOf { it.amount }
        val uppercasedTxHash = txHash.uppercase()

        notifyPeer(uppercasedTxHash, totalSats)

        phase.value = QbtcClaimPhase.Done(QbtcClaimRunResult(uppercasedTxHash, totalSats))
    }

    /**
     * The service proves and broadcasts on our behalf. A broadcast answer may carry the tx hash
     * alone, but any part of the claim it does echo must be the one the vault signed, with no
     * receiver or referrer added; anything else means it acted on data we didn't authorize, so
     * fail loudly.
     */
    private fun verifyEchoedClaim(
        proof: ClaimProofResponse,
        bitcoinAddress: String,
        claimerAddress: String,
    ) {
        val signedText = QbtcClaimMessage.text(chainId, bitcoinAddress, claimerAddress)
        fun matches(echoed: String?, expected: String) = echoed == null || echoed == expected
        if (
            !matches(proof.messageText, signedText) ||
                !matches(proof.bitcoinAddress, bitcoinAddress) ||
                !matches(proof.claimerAddress, claimerAddress) ||
                !proof.receiverAddress.isNullOrEmpty() ||
                !proof.referrerAddress.isNullOrEmpty()
        ) {
            throw QbtcClaimException(QbtcClaimError.PROOF_MISMATCH)
        }
    }

    /** Best-effort: a failure to notify the peer must not fail the claim. */
    private suspend fun notifyPeer(txHashHex: String, totalSats: Long) {
        val pusher = peerResultPusher ?: return
        try {
            pusher.push(txHashHex, totalSats)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Failed to push claim result to peer")
        }
    }
}

private class QbtcClaimException(val kind: QbtcClaimError) : Exception()

private val TX_HASH_PATTERN = Regex("^[0-9a-fA-F]{64}$")
