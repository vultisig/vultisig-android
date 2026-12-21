package com.vultisig.wallet.data.blockchain.cosmos.qbtc.claim

import com.vultisig.wallet.data.blockchain.cosmos.qbtc.QbtcNetworkConfig
import com.vultisig.wallet.data.utils.bodyOrThrow
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import timber.log.Timber

/** On-chain status of a Bitcoin UTXO from the QBTC chain's point of view. */
internal sealed interface QbtcUtxoStatus {
    /**
     * Still claimable; [entitledAmount] is the chain's remaining payout in satoshis. [blockHeight]
     * is the Bitcoin height that created the UTXO, `0` for a genesis-snapshot UTXO.
     */
    data class Claimable(val entitledAmount: Long, val blockHeight: Long) : QbtcUtxoStatus

    /**
     * Never claimable (`entitled_amount == 0`): already paid out, or created after genesis from
     * inputs that carried no entitlement.
     */
    data object Claimed : QbtcUtxoStatus

    /** The chain has never registered this UTXO (404, or the REST gateway's key-not-found 500). */
    data object NotIndexed : QbtcUtxoStatus
}

/**
 * Queries the QBTC chain for claim eligibility: the `ClaimWithProofDisabled` kill-switch, the
 * confirmation threshold and processed Bitcoin height, and per-UTXO status. Mirrors iOS `QBTCChainService` and the SDK's `getClaimWithProofDisabled` /
 * `getClaimableUtxos` cross-check.
 */
internal interface QbtcClaimChainService {
    /** True when the chain has disabled the claim-with-proof feature. */
    suspend fun isClaimWithProofDisabled(): Boolean

    /**
     * The chain's `MinUtxoConfirmationBlocks` param: how many Bitcoin blocks past a UTXO's own block
     * the chain must process before the UTXO can be claimed. Returns the governance override when
     * one is set.
     */
    suspend fun getMinUtxoConfirmationBlocks(): Long

    /** Highest Bitcoin block the chain has applied (`last_processed_block`). */
    suspend fun getLastProcessedBlock(): Long

    /**
     * The chain's status for each UTXO, in input order. An entry is `null` when that UTXO's query
     * failed transiently, so the caller can decide how to fail.
     */
    suspend fun getUtxoStatuses(utxos: List<ClaimableUtxo>): List<QbtcUtxoStatus?>
}

internal class QbtcClaimChainServiceImpl @Inject constructor(private val httpClient: HttpClient) :
    QbtcClaimChainService {

    override suspend fun isClaimWithProofDisabled(): Boolean {
        val response =
            httpClient
                .get("${QbtcNetworkConfig.REST_URL}/qbtc/v1/params/ClaimWithProofDisabled")
                .bodyOrThrow<QbtcParamResponseJson>()
        val value =
            response.param.value.toIntOrNull()
                ?: error("Invalid ClaimWithProofDisabled value: ${response.param.value}")
        return value > 0
    }

    override suspend fun getMinUtxoConfirmationBlocks(): Long {
        val response =
            httpClient
                .get("${QbtcNetworkConfig.REST_URL}/qbtc/v1/params/MinUtxoConfirmationBlocks")
                .bodyOrThrow<QbtcParamResponseJson>()
        return response.param.value.toLongOrNull()
            ?: error("Invalid MinUtxoConfirmationBlocks value: ${response.param.value}")
    }

    override suspend fun getLastProcessedBlock(): Long {
        val response =
            httpClient
                .get("${QbtcNetworkConfig.REST_URL}/qbtc/v1/last_processed_block")
                .bodyOrThrow<QbtcLastProcessedBlockJson>()
        return response.height.toLongOrNull()
            ?: error("Invalid last_processed_block height: ${response.height}")
    }

    override suspend fun getUtxoStatuses(utxos: List<ClaimableUtxo>): List<QbtcUtxoStatus?> =
        coroutineScope {
            // Cap in-flight requests so a heavy wallet doesn't burst the chain endpoint
            // (which would throttle and then cascade into transient failures).
            val gate = Semaphore(MAX_CONCURRENT_STATUS_REQUESTS)
            utxos
                .map { utxo -> async { gate.withPermit { fetchStatus(utxo.txid, utxo.vout) } } }
                .awaitAll()
        }

    /** Returns the UTXO status, or `null` on a transient (non-not-found) failure. */
    private suspend fun fetchStatus(txid: String, vout: Int): QbtcUtxoStatus? =
        try {
            val response = httpClient.get("${QbtcNetworkConfig.REST_URL}/qbtc/v1/utxo/$txid/$vout")
            if (response.status == HttpStatusCode.NotFound || response.isUtxoNotFound(txid, vout)) {
                QbtcUtxoStatus.NotIndexed
            } else {
                val entry = response.bodyOrThrow<QbtcUtxoResponseJson>().utxo
                val amount = entry?.entitledAmount?.toLongOrNull()
                // Only a strictly-positive remaining amount is claimable; 0 means fully paid
                // out (or never entitled) and a negative value is invalid — treat both as
                // non-claimable. A zero block_height may be omitted from the JSON.
                if (amount == null || amount <= 0L) QbtcUtxoStatus.Claimed
                else
                    QbtcUtxoStatus.Claimable(
                        entitledAmount = amount,
                        blockHeight = entry.blockHeight?.toLongOrNull() ?: 0L,
                    )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "QBTC UTXO status check failed for %s:%d", txid, vout)
            null
        }

    /**
     * The QBTC REST gateway wraps an unregistered UTXO in a 500 carrying the store's key-not-found
     * error rather than a 404. Without this, that answer reads as a transient failure and the UTXO
     * is offered for a claim the chain will reject. Mirrors the SDK's `getOnChainUtxo`.
     */
    private suspend fun HttpResponse.isUtxoNotFound(txid: String, vout: Int): Boolean {
        if (status != HttpStatusCode.InternalServerError) return false
        val error =
            try {
                lenientJson.decodeFromString<QbtcRestErrorJson>(bodyAsText())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return false
            }
        return error.code == GRPC_NOT_FOUND_CODE &&
            error.message.contains("UTXO not found: txid=$txid vout=$vout")
    }

    private companion object {
        const val MAX_CONCURRENT_STATUS_REQUESTS = 8
        const val GRPC_NOT_FOUND_CODE = 2
        val lenientJson = Json { ignoreUnknownKeys = true }
    }
}

@Serializable private class QbtcParamResponseJson(val param: QbtcParam)

/** 64-bit values arrive as JSON strings. */
@Serializable private class QbtcLastProcessedBlockJson(val height: String)

@Serializable private class QbtcParam(val key: String = "", val value: String)

@Serializable
private class QbtcRestErrorJson(val code: Int? = null, val message: String = "")

@Serializable private class QbtcUtxoResponseJson(val utxo: QbtcUtxoEntry? = null)

@Serializable
private class QbtcUtxoEntry(
    val txid: String = "",
    @SerialName("entitled_amount") val entitledAmount: String? = null,
    @SerialName("block_height") val blockHeight: String? = null,
)
