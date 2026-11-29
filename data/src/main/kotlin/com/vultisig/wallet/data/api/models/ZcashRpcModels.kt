package com.vultisig.wallet.data.api.models

import kotlinx.serialization.Required
import kotlinx.serialization.Serializable

@Serializable
internal data class ZcashRpcRequest(
    val jsonrpc: String = "1.0",
    val id: String = "vultisig",
    val method: String,
    val params: List<String>,
)

@Serializable
internal data class ZcashBlockchainInfoResponse(val result: ZcashBlockchainInfoResult? = null)

@Serializable internal data class ZcashBlockchainInfoResult(val consensus: ZcashConsensus? = null)

@Serializable
internal data class ZcashConsensus(val chaintip: String? = null, val nextblock: String? = null)

/**
 * One reply in a `gettxout` batch. An explicit `null` result with no error means the output is
 * spent; `result` is required so a reply that omits it fails to decode instead of reading as spent.
 */
@Serializable
internal data class ZcashTxOutReply(
    val id: Int? = null,
    @Required val result: ZcashTxOut? = null,
    val error: ZcashRpcError? = null,
)

/** An unspent output. `value` is required only so a non-object result fails to decode. */
@Serializable internal data class ZcashTxOut(val value: Double)

@Serializable internal data class ZcashRpcError(val code: Int, val message: String)
