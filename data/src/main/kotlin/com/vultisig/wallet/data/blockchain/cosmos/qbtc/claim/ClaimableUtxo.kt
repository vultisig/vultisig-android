package com.vultisig.wallet.data.blockchain.cosmos.qbtc.claim

/**
 * A Bitcoin UTXO that can be claimed on the QBTC chain. [amount] is in satoshis; once the chain has
 * cross-checked the UTXO it reflects the chain's remaining `entitled_amount`, not the raw
 * Blockchair value. [confirmations] is the number of blocks mined since the UTXO was confirmed
 * (current tip − the UTXO's block height + 1); it is `null` for an unconfirmed (mempool) UTXO or
 * when the chain tip is unknown. [blockHeight] is the Bitcoin height of the block that created the
 * UTXO, `null` while it is unconfirmed.
 */
data class ClaimableUtxo(
    val txid: String,
    val vout: Int,
    val amount: Long,
    val confirmations: Long? = null,
    val blockHeight: Long? = null,
)

/**
 * A UTXO the chain will let you claim later. [blocksRemaining] counts the Bitcoin blocks the chain
 * still has to process before the claim is accepted; it is always at least 1.
 */
data class MaturingQbtcUtxo(val utxo: ClaimableUtxo, val blocksRemaining: Long)
