package com.vultisig.wallet.data.blockchain.cosmos.qbtc.claim

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable data class ClaimProofUtxoRef(val txid: String, val vout: Int)

/**
 * Request body for `POST /prove`. `broadcast = true` asks the proof service to sign
 * `MsgClaimWithProof` with its own key and broadcast it (the post-qbtc#158 flow), returning
 * `tx_hash`. Field order matches the wire contract (vultisig-sdk#2604 `generateClaimProof`).
 */
@Serializable
data class ClaimProofRequest(
    /** Base64 65-byte BIP-137 compact signature over the claim digest. */
    val signature: String,
    /** The P2PKH or P2WPKH address being claimed; it is part of the signed claim text. */
    @SerialName("bitcoin_address") val bitcoinAddress: String,
    val utxos: List<ClaimProofUtxoRef>,
    @SerialName("claimer_address") val claimerAddress: String,
    @SerialName("chain_id") val chainId: String,
    // No serialization default: the wire must always carry `broadcast` so the
    // proof service knows to self-sign and broadcast the claim (post-qbtc#158).
    val broadcast: Boolean,
) {
    companion object {
        /** Builds a request, encoding the round's `(r, s, recid)` as a BIP-137 signature. */
        fun create(
            signature: QbtcClaimBtcRoundResult,
            bitcoinAddress: String,
            utxos: List<ClaimableUtxo>,
            claimerAddress: String,
            chainId: String,
            broadcast: Boolean = true,
        ): ClaimProofRequest =
            ClaimProofRequest(
                signature =
                    QbtcClaimSignature.encode(
                        rHex = signature.rHex,
                        sHex = signature.sHex,
                        recoveryIdHex = signature.recoveryIdHex,
                        bitcoinAddress = bitcoinAddress,
                    ),
                bitcoinAddress = bitcoinAddress,
                utxos = utxos.map { ClaimProofUtxoRef(it.txid, it.vout) },
                claimerAddress = claimerAddress,
                chainId = chainId,
                broadcast = broadcast,
            )
    }
}

/**
 * Response from `POST /prove`. With `broadcast = true` the service may answer with [txHash] alone;
 * when it also echoes the claim it proved, those fields are checked against what was signed before
 * the result is trusted.
 */
@Serializable
data class ClaimProofResponse(
    @SerialName("tx_hash") val txHash: String? = null,
    @SerialName("message_text") val messageText: String? = null,
    @SerialName("bitcoin_address") val bitcoinAddress: String? = null,
    @SerialName("claimer_address") val claimerAddress: String? = null,
    @SerialName("receiver_address") val receiverAddress: String? = null,
    @SerialName("referrer_address") val referrerAddress: String? = null,
)

@Serializable
data class ProofServiceHealth(
    val status: String,
    @SerialName("setup_loaded") val setupLoaded: Boolean = false,
) {
    val isHealthy: Boolean
        get() = status.equals("healthy", ignoreCase = true) && setupLoaded
}
