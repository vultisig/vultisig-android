package com.vultisig.wallet.data.api

import com.vultisig.wallet.data.api.models.ZcashBlockchainInfoResponse
import com.vultisig.wallet.data.api.models.ZcashRpcRequest
import com.vultisig.wallet.data.api.models.ZcashTxOutReply
import com.vultisig.wallet.data.utils.bodyOrThrow
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import javax.inject.Inject
import kotlin.time.Duration.Companion.hours
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import timber.log.Timber

interface ZcashApi {
    /**
     * Resolves the active consensus branch id for the next block, as the little-endian hex
     * string WalletCore expects on the transaction plan (e.g. `30f33754`). The Zcash node reports
     * it big-endian (`consensus.nextblock`, e.g. `5437f330`); this reverses the four bytes.
     *
     * The value is cached in memory for [CACHE_TTL] (one hour): the branch id only changes at a
     * network upgrade, so a single keysign's preimage-hash and final-compile passes (and repeated
     * sends) all read the same cached value, keeping the digest stable across them.
     *
     * Returns `null` when the RPC is unreachable or the response is malformed; signing then refuses
     * to proceed (there is no compiled-in fallback, since a stale branch id yields a network-
     * rejected tx). The branch id is a network-global fact, so every device that resolves it at
     * signing time agrees, keeping MPC co-signers in sync.
     */
    suspend fun getConsensusBranchIdHex(): String?

    /**
     * Returns the subset of [outpoints] (txid to output index) the node reports as unspent, outputs
     * spent by a mempool transaction counting as spent. Throws on any transport or RPC error, or a
     * batch reply that does not answer every call exactly once.
     */
    suspend fun getUnspentOutpoints(outpoints: List<Pair<String, Int>>): Set<Pair<String, Int>>
}

internal class ZcashApiImpl
@Inject
constructor(private val httpClient: HttpClient, private val timeSource: TimeSource) : ZcashApi {

    private val cacheMutex = Mutex()
    @Volatile private var cachedBranchId: String? = null
    @Volatile private var cachedAt: TimeMark? = null

    override suspend fun getConsensusBranchIdHex(): String? {
        freshCachedBranchId()?.let {
            return it
        }
        // Double-checked under the lock so concurrent co-sign rounds issue a single network call.
        return cacheMutex.withLock {
            freshCachedBranchId()?.let {
                return it
            }
            val fetched = fetchBranchId()
            // Only cache successful fetches so a transient RPC failure (which returns null and
            // makes
            // the caller refuse to sign) doesn't pin the wallet to that failure for a whole hour.
            if (fetched != null) {
                cachedBranchId = fetched
                cachedAt = timeSource.markNow()
            }
            fetched
        }
    }

    private fun freshCachedBranchId(): String? =
        cachedBranchId?.takeIf { cachedAt?.let { it.elapsedNow() < CACHE_TTL } == true }

    private suspend fun fetchBranchId(): String? {
        return try {
            val response =
                httpClient
                    .post(BASE_URL) {
                        header("Content-Type", "application/json")
                        setBody(ZcashRpcRequest(method = "getblockchaininfo", params = emptyList()))
                    }
                    .bodyOrThrow<ZcashBlockchainInfoResponse>()
            val branchIdBigEndian = response.result?.consensus?.nextblock
            if (branchIdBigEndian.isNullOrEmpty()) {
                Timber.w("Zcash getblockchaininfo returned no consensus.nextblock branch id")
                return null
            }
            reverseHexBytes(branchIdBigEndian)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Timber.e(e, "Failed to fetch Zcash consensus branch id")
            null
        }
    }

    override suspend fun getUnspentOutpoints(
        outpoints: List<Pair<String, Int>>
    ): Set<Pair<String, Int>> =
        outpoints.chunked(TX_OUT_BATCH_SIZE).flatMapTo(mutableSetOf()) { unspentIn(it) }

    private suspend fun unspentIn(batch: List<Pair<String, Int>>): List<Pair<String, Int>> {
        val replies =
            httpClient
                .post(BASE_URL) {
                    header("Content-Type", "application/json")
                    setBody(txOutBatchBody(batch))
                }
                .bodyOrThrow<List<ZcashTxOutReply>>()
        val isUnspentById = mutableMapOf<Int, Boolean>()
        for (reply in replies) {
            reply.error?.let { error("Zcash gettxout failed: ${it.code} ${it.message}") }
            val id = reply.id
            check(id != null && id in batch.indices && id !in isUnspentById) {
                "Zcash gettxout reply has an unmatched id: $id"
            }
            isUnspentById[id] = reply.result != null
        }
        return batch.filterIndexed { id, _ ->
            checkNotNull(isUnspentById[id]) { "Zcash gettxout reply missing id $id" }
        }
    }

    /** Mempool flag left at the node default, so a pending spend reads as spent. */
    private fun txOutBatchBody(batch: List<Pair<String, Int>>): JsonArray = buildJsonArray {
        batch.forEachIndexed { id, (txid, index) ->
            addJsonObject {
                put("jsonrpc", "1.0")
                put("id", id)
                put("method", "gettxout")
                putJsonArray("params") {
                    add(txid)
                    add(index)
                }
            }
        }
    }

    /**
     * Reverses the byte order of a 4-byte (8 hex char) big-endian branch id into the little-endian
     * form WalletCore reads from the plan. Returns `null` for any input that is not exactly four
     * hex bytes so a malformed RPC response makes signing refuse rather than use a bad sighash.
     */
    private fun reverseHexBytes(hex: String): String? {
        if (hex.length != 8 || !hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            Timber.w("Zcash branch id '%s' is not a 4-byte hex value", hex)
            return null
        }
        return hex.chunked(2).reversed().joinToString("").lowercase()
    }

    companion object {
        private const val BASE_URL = "https://api.vultisig.com/zcash/"
        private val CACHE_TTL = 1.hours

        // The proxy serves a 500-call batch and fails at 1000; 100 keeps well under that.
        private const val TX_OUT_BATCH_SIZE = 100
    }
}
