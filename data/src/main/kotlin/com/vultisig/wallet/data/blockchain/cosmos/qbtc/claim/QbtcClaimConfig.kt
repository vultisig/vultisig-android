package com.vultisig.wallet.data.blockchain.cosmos.qbtc.claim

/**
 * Single source of truth for QBTC claim constants. Mirrors the SDK, iOS, and Windows references —
 * these MUST stay aligned byte-for-byte with the chain (`x/qbtc/zk/message.go`) and the proof
 * service.
 */
object QbtcClaimConfig {
    const val MAX_CLAIM_UTXOS = 50

    /**
     * Fallback for the chain's `MinUtxoConfirmationBlocks` param, used only when the param query
     * fails. Governance can override the param, so the live value is always read from the chain
     * via [QbtcClaimChainService.getMinUtxoConfirmationBlocks].
     */
    const val DEFAULT_MIN_UTXO_CONFIRMATION_BLOCKS = 144L

    /**
     * How far the chain's `last_processed_block` typically trails the Bitcoin tip: validators
     * attest a block only at 6 confirmations (the block itself counting as one). Used only to
     * estimate the processed height when `last_processed_block` can't be read.
     */
    const val PROCESSED_HEIGHT_LAG_BLOCKS = 5L

    /** Proof generation is a slow PLONK prover — allow up to 5 minutes. */
    const val PROOF_SERVICE_TIMEOUT_MS = 300_000L
}
