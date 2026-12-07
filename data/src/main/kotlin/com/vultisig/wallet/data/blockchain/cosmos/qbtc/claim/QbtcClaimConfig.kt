package com.vultisig.wallet.data.blockchain.cosmos.qbtc.claim

/**
 * Single source of truth for QBTC claim constants. Mirrors the SDK, iOS, and Windows references —
 * these MUST stay aligned byte-for-byte with the chain (`x/qbtc/zk/message.go`) and the proof
 * service.
 */
object QbtcClaimConfig {
    const val MAX_CLAIM_UTXOS = 50

    /**
     * The chain rejects a claim unless the funding UTXO has strictly more than this many
     * confirmations ("no valid claimable UTXOs found"), so the client filters immature UTXOs out.
     */
    const val MIN_CLAIM_CONFIRMATIONS = 144L

    /** Proof generation is a slow PLONK prover — allow up to 5 minutes. */
    const val PROOF_SERVICE_TIMEOUT_MS = 300_000L
}
