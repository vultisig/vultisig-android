package com.vultisig.wallet.data.api

import com.vultisig.wallet.data.api.errors.CosmosBroadcastException
import com.vultisig.wallet.data.api.errors.parseCosmosBroadcastResponse
import com.vultisig.wallet.data.api.models.DenomMetadata
import com.vultisig.wallet.data.api.models.GraphQLResponse
import com.vultisig.wallet.data.api.models.MetadataResponse
import com.vultisig.wallet.data.api.models.MetadatasResponse
import com.vultisig.wallet.data.api.models.TcyStakerResponse
import com.vultisig.wallet.data.api.models.ThorTcyBalancesResponseJson
import com.vultisig.wallet.data.api.models.cosmos.CosmosBalance
import com.vultisig.wallet.data.api.models.cosmos.CosmosBalanceResponse
import com.vultisig.wallet.data.api.models.cosmos.CosmosEnvelopedTxResponse
import com.vultisig.wallet.data.api.models.cosmos.NativeTxFeeRune
import com.vultisig.wallet.data.api.models.cosmos.THORChainAccountResultJson
import com.vultisig.wallet.data.api.models.cosmos.THORChainAccountValue
import com.vultisig.wallet.data.api.models.quotes.THORChainSwapQuoteDeserialized
import com.vultisig.wallet.data.api.models.quotes.THORChainSwapQuoteError
import com.vultisig.wallet.data.api.models.quotes.ThorChainSwapQuoteRequest
import com.vultisig.wallet.data.api.models.thorchain.AffiliateHistoryJson
import com.vultisig.wallet.data.api.models.thorchain.BlockNumber
import com.vultisig.wallet.data.api.models.thorchain.BondedNodesResponse
import com.vultisig.wallet.data.api.models.thorchain.ChurnEntry
import com.vultisig.wallet.data.api.models.thorchain.MIDGARD_ACTIONS_PAGE_LIMIT
import com.vultisig.wallet.data.api.models.thorchain.MidgardUnbondAction
import com.vultisig.wallet.data.api.models.thorchain.MidgardUnbondActionsResponse
import com.vultisig.wallet.data.api.models.thorchain.MergeAccount
import com.vultisig.wallet.data.api.models.thorchain.MidgardHealth
import com.vultisig.wallet.data.api.models.thorchain.MidgardNetworkData
import com.vultisig.wallet.data.api.models.thorchain.NodeDetailsResponse
import com.vultisig.wallet.data.api.models.thorchain.RootData
import com.vultisig.wallet.data.api.models.thorchain.RujiStakeBalances
import com.vultisig.wallet.data.api.models.thorchain.StakingV2
import com.vultisig.wallet.data.api.models.thorchain.THORChainInboundAddress
import com.vultisig.wallet.data.api.models.thorchain.TcyDistribution
import com.vultisig.wallet.data.api.models.thorchain.TcyModuleBalanceResponse
import com.vultisig.wallet.data.api.models.thorchain.TcyStakeResponse
import com.vultisig.wallet.data.api.models.thorchain.TcyStakersResponse
import com.vultisig.wallet.data.api.models.thorchain.TcyUserDistributionsResponse
import com.vultisig.wallet.data.api.models.thorchain.ThorChainLiquidityProviderJson
import com.vultisig.wallet.data.api.models.thorchain.ThorChainPoolJson
import com.vultisig.wallet.data.api.models.thorchain.ThorChainPoolStatsJson
import com.vultisig.wallet.data.api.models.thorchain.ThorChainSecuredAssetJson
import com.vultisig.wallet.data.api.models.thorchain.ThorChainStatusResponse
import com.vultisig.wallet.data.api.models.thorchain.ThorChainTransactionJson
import com.vultisig.wallet.data.api.models.thorchain.ThorNameResponseJson
import com.vultisig.wallet.data.api.models.thorchain.ThorOwnerData
import com.vultisig.wallet.data.api.models.thorchain.ThorchainConstantsResponse
import com.vultisig.wallet.data.api.models.thorchain.ThorchainLimitSwapQueueResponse
import com.vultisig.wallet.data.api.models.thorchain.VaultRedemptionResponseJson
import com.vultisig.wallet.data.blockchain.thorchain.ThorChainInboundVaultSnapshot
import com.vultisig.wallet.data.chains.helpers.ThorChainAffiliateHelper
import com.vultisig.wallet.data.common.Endpoints
import com.vultisig.wallet.data.utils.NetworkException
import com.vultisig.wallet.data.utils.ThorChainSwapQuoteResponseJsonSerializer
import com.vultisig.wallet.data.utils.bodyOrThrow
import io.ktor.client.HttpClient
import io.ktor.client.plugins.retry
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.appendPathSegments
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import java.math.BigInteger
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlin.io.encoding.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import timber.log.Timber

interface ThorChainApi {

    suspend fun getBalance(address: String): List<CosmosBalance>

    suspend fun getAccountNumber(address: String): THORChainAccountValue

    suspend fun getSwapQuotes(request: ThorChainSwapQuoteRequest): THORChainSwapQuoteDeserialized

    suspend fun broadcastTransaction(tx: String): String?

    suspend fun getTHORChainNativeTransactionFee(): BigInteger

    suspend fun getTHORChainReferralFees(): NativeTxFeeRune

    suspend fun getNetworkChainId(): String

    suspend fun resolveName(name: String, chain: String): String?

    suspend fun getTransactionDetail(tx: String): ThorChainTransactionJson

    suspend fun getTHORChainInboundAddresses(): List<THORChainInboundAddress>

    /**
     * Every limit (`=<`) order currently resting in THORChain's advanced swap queue for [sender].
     *
     * Scoped by sender rather than by tx hash because that is what the route offers: one request
     * serves every order a given source-chain address has open. An order that has closed is simply
     * absent — the queue never reports why — so the caller must treat a missing `limit_swaps` key
     * as "no information" rather than as an empty queue.
     */
    suspend fun getLimitSwapQueue(sender: String): ThorchainLimitSwapQueueResponse

    suspend fun getDenomMetaFromLCD(denom: String): DenomMetadata?

    suspend fun getPools(): List<ThorChainPoolJson>

    /** Every secured asset THORChain currently tracks, whatever the status of its pool. */
    suspend fun getSecuredAssets(): List<ThorChainSecuredAssetJson>

    /**
     * Fetch a single pool's state from thornode. Returns null when the pool does not exist (404).
     * Includes the `status` field used by the LP preflight to detect Suspended/Staged pools.
     */
    suspend fun getPool(asset: String): ThorChainPoolJson?

    /**
     * Returns the full mimir key/value map from thornode. Used by the LP preflight to detect
     * pause/halt flags like `PAUSELP`, `PAUSELP-<ASSET>`, `HALT<CHAIN>LP`, etc.
     */
    suspend fun getMimir(): Map<String, Long>

    /**
     * Midgard pool statistics including LUVI-based APR, for pools of every status — callers filter by
     * [ThorChainPoolStatsJson.status]. Pass [period] (e.g. "7d", "30d", "100d") to control the APR
     * window; defaults to 30d to match thorchain.org.
     */
    suspend fun getPoolStats(period: String? = null): List<ThorChainPoolStatsJson>

    /**
     * Liquidity-provider position for a single pool/address pair on thornode. Returns null if the
     * address has no position in the pool (thornode replies 404).
     */
    suspend fun getLiquidityProvider(
        asset: String,
        address: String,
    ): ThorChainLiquidityProviderJson?

    suspend fun getConstants(): ThorchainConstantsResponse

    // Referral feature
    suspend fun existsReferralCode(code: String): Boolean

    /**
     * Whether [code] can be registered: Midgard answers 404 for a free or expired name and 2xx for
     * one with an unexpired owner. Create-only; friend-code screens use [existsReferralCode].
     */
    suspend fun isReferralCodeAvailable(code: String): Boolean

    suspend fun getReferralCodeInfo(code: String): ThorOwnerData

    /** Lifetime affiliate fees earned by [thorname], in RUNE base units (1e8). */
    suspend fun getAffiliateEarnedRune(thorname: String): BigInteger

    suspend fun getReferralCodesByAddress(address: String): List<String>

    suspend fun getLastBlock(): Long

    suspend fun getThorchainTokenPriceByContract(contract: String): VaultRedemptionResponseJson

    // Ruji Merge & Stake
    suspend fun getRujiMergeBalances(address: String): List<MergeAccount>

    suspend fun getRujiStakeBalance(address: String): RujiStakeBalances

    // Bonded nodes API
    suspend fun getBondedNodes(address: String): BondedNodesResponse

    suspend fun getNodeDetails(nodeAddress: String): NodeDetailsResponse

    /** The node as THORNode saw it at block [height], for reading an award before a churn. */
    suspend fun getNodeDetailsAtHeight(nodeAddress: String, height: Long): NodeDetailsResponse

    suspend fun getChurns(): List<ChurnEntry>

    /**
     * The newest [MIDGARD_ACTIONS_PAGE_LIMIT] unbonds involving [address] at heights from
     * [fromHeight] up to, not including, [beforeHeight] (no upper bound when null), newest first.
     * Asked by node address, this includes unbonds the operator sent for its providers.
     */
    suspend fun getUnbondActions(
        address: String,
        fromHeight: Long,
        beforeHeight: Long?,
    ): List<MidgardUnbondAction>

    suspend fun getChurnInterval(): Long

    suspend fun getMidgardNetworkData(): MidgardNetworkData

    suspend fun getMidgardHealth(): MidgardHealth

    // TCY Staking API
    suspend fun getUnstakableTcyAmount(address: String): String?

    suspend fun getTcyAutoCompoundAmount(address: String): String?

    suspend fun fetchTcyStakedAmount(address: String): TcyStakeResponse

    suspend fun fetchTcyDistributions(limit: Int): List<TcyDistribution>

    suspend fun fetchTcyUserDistributions(address: String): TcyUserDistributionsResponse

    suspend fun fetchTcyModuleBalance(): TcyModuleBalanceResponse

    suspend fun fetchTcyStakers(): TcyStakersResponse
}

internal class ThorChainApiImpl
@Inject
constructor(
    private val httpClient: HttpClient,
    private val thorChainSwapQuoteResponseJsonSerializer: ThorChainSwapQuoteResponseJsonSerializer,
    private val json: Json,
    private val inboundVaultSnapshot: ThorChainInboundVaultSnapshot,
) : ThorChainApi {

    override suspend fun getUnstakableTcyAmount(address: String): String? {
        return try {
            val response =
                httpClient.get("$THORNODE_BASE/thorchain/tcy_staker/$address") {
                    header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
                }
            if (!response.status.isSuccess()) {
                null
            } else {
                response.bodyOrThrow<TcyStakerResponse>().unstakable
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Timber.e(e, "Error fetching TCY staker data for %s", address)
            null
        }
    }

    override suspend fun getTcyAutoCompoundAmount(address: String): String? {
        val url = "$THORNODE_BASE/cosmos/bank/v1beta1/balances/$address"
        val response = httpClient.get(url)
        return if (!response.status.isSuccess()) {
            null
        } else {
            val stakingTcyAmount =
                response
                    .bodyOrThrow<ThorTcyBalancesResponseJson>()
                    .balances
                    .find { it.denom == STAKING_TCY_DENOM }
                    ?.amount
            stakingTcyAmount
        }
    }

    override suspend fun getBalance(address: String): List<CosmosBalance> {
        val response =
            httpClient.get("$THORNODE_BASE/cosmos/bank/v1beta1/balances/$address") {
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
            }
        val resp = response.bodyOrThrow<CosmosBalanceResponse>()
        return resp.balances ?: emptyList()
    }

    override suspend fun getSwapQuotes(
        request: ThorChainSwapQuoteRequest
    ): THORChainSwapQuoteDeserialized {
        val affiliateParams =
            ThorChainAffiliateHelper.buildAffiliateParams(
                referralCode = request.referralCode,
                discountBps = request.bpsDiscount,
            )

        val response =
            httpClient.get("$THORNODE_BASE/thorchain/quote/swap") {
                // Thornode reports a deterministic rejection — no pool for the pair, a paused
                // pool, an unparseable asset — as a 500 carrying the reason in the body, which
                // this method reads whatever the status. Under the shared policy those bodies
                // were retried as if the node had faltered, and three exponential backoffs cost
                // more than the caller's whole quote window, so the pair surfaced as a timeout
                // the user could only retry. Only thornode's own verdict skips the retry; the
                // gateway's 5xx, transport failures and back-pressure all still retry.
                retry {
                    maxRetries = 3
                    retryOnExceptionIf { _, cause -> cause !is CancellationException }
                    retryIf { _, retryResponse ->
                        retryResponse.status == HttpStatusCode.TooManyRequests ||
                            retryResponse.status == HttpStatusCode.RequestTimeout ||
                            (retryResponse.status.value >= HTTP_SERVER_ERROR &&
                                !retryResponse.isThornodeVerdict())
                    }
                    // A retry is only worth attempting inside the caller's 15s quote window, and
                    // the client-wide 2 + 4 + 8s backoff does not fit in it — nor does an
                    // upstream `Retry-After` measured in seconds. A short fixed delay lets a
                    // blip self-heal while the window still belongs to the user.
                    constantDelay(
                        millis = RETRY_DELAY_MS,
                        randomizationMs = RETRY_JITTER_MS,
                        respectRetryAfterHeader = false,
                    )
                }
                parameter("from_asset", request.fromAsset)
                parameter("to_asset", request.toAsset)
                parameter("amount", request.amount)
                parameter("destination", request.address)
                parameter("streaming_interval", request.interval)
                request.streamingQuantity?.let { parameter("streaming_quantity", it) }
                request.toleranceBps?.takeIf { it > 0 }?.let { parameter("tolerance_bps", it) }
                if (affiliateParams.isNotEmpty()) {
                    affiliateParams.forEach { (key, value) ->
                        when (key) {
                            "affiliate" -> parameter("affiliate", value)
                            "affiliate_bps" -> parameter("affiliate_bps", value)
                        }
                    }
                }
            }
        return try {
            json.decodeFromString(thorChainSwapQuoteResponseJsonSerializer, response.bodyAsText())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Error deserializing THORChain swap quote")
            THORChainSwapQuoteDeserialized.Error(
                THORChainSwapQuoteError(HttpStatusCode.fromValue(response.status.value).description)
            )
        }
    }

    override suspend fun getAccountNumber(address: String): THORChainAccountValue {
        val response =
            httpClient.get("$THORNODE_BASE/auth/accounts/$address") {
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
            }
        return response.bodyOrThrow<THORChainAccountResultJson>().result?.value
            ?: error("Field value is not found in the response")
    }

    override suspend fun getTHORChainNativeTransactionFee(): BigInteger {
        val response =
            httpClient.get("$THORNODE_BASE/thorchain/network") {
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
            }
        val content = response.bodyOrThrow<NativeTxFeeRune>()
        return content.value?.let { BigInteger(it) } ?: 0.toBigInteger()
    }

    override suspend fun getTHORChainReferralFees(): NativeTxFeeRune {
        return httpClient
            .get("$THORNODE_BASE/thorchain/network") {
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
            }
            .bodyOrThrow<NativeTxFeeRune>()
    }

    override suspend fun broadcastTransaction(tx: String): String? {
        try {
            val response =
                httpClient.post(Endpoints.THORCHAIN_BROADCAST_TX) {
                    contentType(ContentType.Application.Json)
                    header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
                    setBody(tx)
                }
            return parseCosmosBroadcastResponse(
                rawBody = response.bodyAsText(),
                logTag = "THORChainService",
                json = json,
            )
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            if (e !is CosmosBroadcastException) {
                Timber.tag("THORChainService").e(e, "Error broadcasting transaction")
            }
            throw e
        }
    }

    override suspend fun getNetworkChainId(): String =
        httpClient
            .get("$THORCHAIN_RPC_URL/status")
            .bodyOrThrow<ThorChainStatusResponse>()
            .result
            .nodeInfo
            .network

    override suspend fun resolveName(name: String, chain: String): String? =
        httpClient
            .get("$MIDGARD_URL/thorname/lookup/$name")
            .bodyOrThrow<ThorNameResponseJson>()
            .entries
            .find { it.chain == chain }
            ?.address

    override suspend fun getTransactionDetail(tx: String): ThorChainTransactionJson {
        val response = httpClient.get("$THORNODE_BASE/cosmos/tx/v1beta1/txs/$tx")
        if (!response.status.isSuccess()) {
            // The URL initially returns a 'not found' response but eventually
            // provides a successful response after some time
            if (response.status == HttpStatusCode.NotFound)
                return ThorChainTransactionJson(
                    code = null,
                    codeSpace = null,
                    rawLog = response.bodyAsText(),
                )
            error(
                "getTransactionDetail failed: status=${response.status}, body=${response.bodyAsText()}"
            )
        }
        val envelope = response.bodyOrThrow<CosmosEnvelopedTxResponse>()
        return ThorChainTransactionJson(
            code = envelope.txResponse.code,
            codeSpace = envelope.txResponse.codeSpace,
            rawLog = envelope.txResponse.rawLog ?: "",
        )
    }

    override suspend fun getTHORChainInboundAddresses(): List<THORChainInboundAddress> {
        val addresses: List<THORChainInboundAddress> =
            httpClient
                .get("$THORNODE_BASE/thorchain/inbound_addresses") {
                    header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
                    // Inbound status drives a fail-closed halt gate, so it must never be served
                    // from the shared HttpCache if upstream ever starts sending cache headers.
                    header(HttpHeaders.CacheControl, "no-cache, no-store")
                }
                .bodyOrThrow()
        // Every caller here warms the snapshot a signing screen reads synchronously. The halt gate
        // above is unaffected: it keeps reading this live response, and the snapshot is only ever
        // asked which addresses were vaults — see [ThorChainInboundVaultSnapshot].
        inboundVaultSnapshot.record(addresses)
        return addresses
    }

    override suspend fun getLimitSwapQueue(sender: String): ThorchainLimitSwapQueueResponse =
        httpClient
            .get("$THORNODE_BASE/thorchain/queue/limit_swaps") {
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
                // An order's absence from this list is the only signal that it closed, so a stale
                // cached page would close live orders. Never served from the shared HttpCache.
                header(HttpHeaders.CacheControl, "no-cache, no-store")
                parameter("sender", sender)
            }
            .bodyOrThrow()

    override suspend fun getPools(): List<ThorChainPoolJson> =
        httpClient
            .get("$THORNODE_BASE/thorchain/pools") { header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE) }
            .bodyOrThrow()

    override suspend fun getSecuredAssets(): List<ThorChainSecuredAssetJson> =
        httpClient
            .get("$THORNODE_BASE/thorchain/securedassets") {
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
            }
            .bodyOrThrow()

    override suspend fun getPool(asset: String): ThorChainPoolJson? {
        val response =
            httpClient.get("$THORNODE_BASE/thorchain/pool/$asset") {
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
            }
        return if (response.status == HttpStatusCode.NotFound) null
        else response.bodyOrThrow<ThorChainPoolJson>()
    }

    override suspend fun getMimir(): Map<String, Long> =
        httpClient
            .get("$THORNODE_BASE/thorchain/mimir") { header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE) }
            .bodyOrThrow()

    override suspend fun getPoolStats(period: String?): List<ThorChainPoolStatsJson> =
        httpClient
            .get("$MIDGARD_URL/pools") {
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
                parameter("period", period?.takeIf { it.isNotBlank() } ?: DEFAULT_LP_PERIOD)
            }
            .bodyOrThrow()

    override suspend fun getLiquidityProvider(
        asset: String,
        address: String,
    ): ThorChainLiquidityProviderJson? {
        val response =
            httpClient.get("$THORNODE_BASE/thorchain/pool/$asset/liquidity_provider/$address") {
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
            }
        return if (response.status == HttpStatusCode.NotFound) null
        else response.bodyOrThrow<ThorChainLiquidityProviderJson>()
    }

    override suspend fun getConstants(): ThorchainConstantsResponse {
        val response =
            httpClient.get("$THORNODE_BASE/thorchain/constants") {
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
            }
        return response.bodyOrThrow<ThorchainConstantsResponse>()
    }

    override suspend fun getRujiMergeBalances(address: String): List<MergeAccount> {
        val accountBase64 = Base64.encode("$RUJI_ACCOUNT_PREFIX$address".toByteArray())
        val query = RUJI_MERGE_QUERY.format(accountBase64)

        val response =
            httpClient
                .post(RUJI_GRAPHQL_URL) {
                    contentType(ContentType.Application.Json)
                    setBody(buildJsonObject { put(GRAPHQL_QUERY_KEY, query) })
                }
                .bodyOrThrow<GraphQLResponse<RootData>>()

        if (!response.errors.isNullOrEmpty()) {
            throw Exception("Could not fetch balances: ${response.errors}")
        }

        return response.data?.node?.merge?.accounts ?: emptyList()
    }

    override suspend fun getRujiStakeBalance(address: String): RujiStakeBalances {
        val accountBase64 = Base64.encode("$RUJI_ACCOUNT_PREFIX$address".toByteArray())
        val query = RUJI_STAKE_QUERY.format(accountBase64)

        val httpResponse =
            httpClient.post(RUJI_GRAPHQL_URL) {
                contentType(ContentType.Application.Json)
                setBody(buildJsonObject { put(GRAPHQL_QUERY_KEY, query) })
            }
        if (!httpResponse.status.isSuccess()) {
            throw Exception("Could not fetch balances: status ${httpResponse.status.value}")
        }

        val response = httpResponse.bodyOrThrow<GraphQLResponse<RootData>>()
        if (!response.errors.isNullOrEmpty()) {
            throw Exception("Could not fetch balances: ${response.errors}")
        }

        // stakingV2 can hold several positions (e.g. TCY and RUJI); pick the RUJI one rather than
        // the first, or the amount/rewards get read from an unrelated position.
        val stake =
            response.data?.node?.stakingV2?.firstOrNull {
                it.bonded.asset?.metadata?.symbol.equals(RUJI_STAKE_SYMBOL, ignoreCase = true)
            }

        // The bonded and auto-compounding positions are independent and are reported side by side:
        // neither may substitute for the other. Preferring one (as this used to, reading the
        // on-chain receipt over `bonded`) reports a funded account as empty whenever it holds only
        // the other kind. `liquidSize` — not the raw receipt balance — is the auto-compounding
        // amount, because the receipt is denominated in shares whose price rises as revenue
        // compounds.
        //
        // No RUJI node at all is the one genuine zero: the account holds neither position. Once a
        // node *is* present both amounts are required by the schema, so a missing one is read the
        // same way as a malformed one — see [toStakeAmountOrThrow].
        val bondedAmount = stake?.bonded?.amount.toStakeAmountOrThrow(stake, BONDED_FIELD)
        val autoCompoundAmount =
            stake?.liquidSize?.amount.toStakeAmountOrThrow(stake, LIQUID_SIZE_FIELD)
        // Shares come from the same response as the size they back, so their ratio is consistent;
        // the on-chain receipt only covers a response missing the field. Nothing to size when the
        // position is empty, so the read is skipped entirely — every account without an
        // auto-compounding position would otherwise pay for it. Unlike the amounts above, an
        // unreadable share count is reported as unknown rather than thrown: it comes from a
        // separate bank query, is needed only to size a redemption, and failing the whole read
        // would drop two perfectly good displayable positions over it. The unbond fails closed on
        // the null instead, so a live position is never redeemed against a guessed share count.
        val autoCompoundShares =
            if (autoCompoundAmount <= BigInteger.ZERO) {
                BigInteger.ZERO
            } else {
                stake?.liquidShares?.amount?.toBigIntegerOrNull() ?: readRujiReceiptBalance(address)
            }

        val stakeTicker = stake?.bonded?.asset?.metadata?.symbol ?: RUJI_STAKE_SYMBOL
        val rewardsAmount = stake?.pendingRevenue?.amount?.toBigIntegerOrNull() ?: BigInteger.ZERO
        val rewardsTicker = stake?.pendingRevenue?.asset?.metadata?.symbol ?: DEFAULT_REWARDS_TICKER
        // Lenient like the revenue above and for the same reason: the rate decorates an otherwise
        // complete card, so an unpublished or unreadable one must not take the balances down with
        // it. Absent rather than zero, so the row hides instead of claiming the position earns
        // nothing — see [Apr.fractionalRate] for the 12-decimal scaling.
        val apr = stake?.pool?.summary?.apr?.fractionalRate

        return RujiStakeBalances(
            stakeAmount = bondedAmount,
            stakeTicker = stakeTicker,
            autoCompoundAmount = autoCompoundAmount,
            autoCompoundShares = autoCompoundShares,
            rewardsAmount = rewardsAmount,
            rewardsTicker = rewardsTicker,
            apr = apr,
        )
    }

    /**
     * Parses an amount belonging to [position], failing closed on anything unreadable.
     *
     * A null [position] means the account holds no RUJI staking node at all, which is a genuine
     * zero for both amounts. Within a node that *does* exist the Rujira schema marks every amount
     * non-null, so a missing value is as much a degraded response as a malformed one: coercing
     * either to zero would erase a live position from the UI and persist that false zero to the
     * cache. Throwing instead lets the caller keep its cached position.
     */
    private fun String?.toStakeAmountOrThrow(position: StakingV2?, field: String): BigInteger {
        if (position == null) return BigInteger.ZERO
        return this?.toBigIntegerOrNull()
            ?: error("RUJI staking `$field` amount '$this' is missing or not a valid number")
    }

    /**
     * Reads the on-chain sRUJI staking-receipt balance (denom [STAKING_RUJI_DENOM]) for the given
     * THORChain address. The receipt is denominated in shares, so this is not a display value — it
     * is a stand-in for the GraphQL `liquidShares` field when a response omits it, used to size the
     * `liquid.unbond` redemption. Returns [BigInteger.ZERO] when the read succeeds but no receipt
     * is held (a genuine zero), and `null` only when the read fails.
     */
    private suspend fun readRujiReceiptBalance(address: String): BigInteger? =
        try {
            val receipt = getBalance(address).firstOrNull { it.denom == STAKING_RUJI_DENOM }
            when {
                // No receipt held: a genuine zero balance.
                receipt == null -> BigInteger.ZERO
                // Receipt held but its amount is unparseable: report it as unknown rather than as a
                // false zero, which would silently disable the unbond.
                else ->
                    receipt.amount.toBigIntegerOrNull()
                        ?: run {
                            Timber.w("RUJI receipt amount '%s' is unparseable", receipt.amount)
                            null
                        }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Failed to read on-chain RUJI receipt balance")
            null
        }

    override suspend fun existsReferralCode(code: String): Boolean {
        val response =
            httpClient.get("$THORNODE_BASE/thorchain/thorname/$code") {
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
            }

        if (response.status == HttpStatusCode.NotFound) {
            return false
        }

        // The gateway answers a free name with 400 and the node itself with 500.
        if (
            (response.status == HttpStatusCode.BadRequest ||
                response.status == HttpStatusCode.InternalServerError) &&
                response.bodyAsText().contains(THORNAME_FETCH_FAILED_ERROR)
        ) {
            return false
        }

        val thorName = response.bodyOrThrow<ThorOwnerData>()

        return thorName.aliases?.any { alias ->
            alias.chain.equals(THOR_CHAIN_NAME, ignoreCase = true) && alias.address.isNotBlank()
        } ?: false
    }

    override suspend fun getReferralCodeInfo(code: String): ThorOwnerData {
        val response =
            httpClient.get("$THORNODE_BASE/thorchain/thorname/$code") {
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
            }
        return response.bodyOrThrow<ThorOwnerData>()
    }

    override suspend fun getAffiliateEarnedRune(thorname: String): BigInteger =
        httpClient
            .get("$MIDGARD_URL/history/affiliate") {
                parameter("thorname", thorname)
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
            }
            .bodyOrThrow<AffiliateHistoryJson>()
            .meta
            .volume
            .toBigInteger()

    override suspend fun isReferralCodeAvailable(code: String): Boolean {
        val response =
            httpClient.get("$MIDGARD_URL/thorname/lookup/$code") {
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
            }
        return when {
            response.status == HttpStatusCode.NotFound -> true
            response.status.isSuccess() -> false
            else -> throw NetworkException(response.status.value, response.bodyAsText())
        }
    }

    override suspend fun getReferralCodesByAddress(address: String): List<String> {
        val response =
            httpClient.get("$MIDGARD_URL/thorname/rlookup/$address") {
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
            }
        if (response.status.isSuccess()) {
            return response.bodyOrThrow<List<String>>()
        }
        return emptyList()
    }

    override suspend fun getLastBlock(): Long {
        val response =
            httpClient.get("$THORNODE_BASE/thorchain/lastblock") {
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
            }
        return response.bodyOrThrow<List<BlockNumber>>().firstOrNull()?.thorchain ?: 0L
    }

    /**
     * The `{"status": {}}` smart query behind every index-receipt price (sTCY, ybRUNE, the NAMI
     * indexes). It is the only source for those, so a host that stops answering prices them all at
     * $0.00.
     *
     * The shared gateway is asked first and ibs.team is kept as the fallback. ibs.team used to be
     * the only host, and when its node fell behind the chain head it answered every query with
     * `invalid height: context did not contain latest block height` — leaving yRUNE and yTCY at
     * zero and sTCY stuck at bare TCY parity with no NAV premium, on a node the app never consulted
     * for anything else.
     */
    override suspend fun getThorchainTokenPriceByContract(
        contract: String
    ): VaultRedemptionResponseJson =
        try {
            fetchContractStatus(THORNODE_BASE, contract)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Gateway status query failed for %s, falling back to ibs.team", contract)
            fetchContractStatus("$IBS_TEAM_URL/api", contract)
        }

    private suspend fun fetchContractStatus(
        base: String,
        contract: String,
    ): VaultRedemptionResponseJson =
        httpClient
            .get(base) {
                // STATUS_QUERY_BASE64 is the base64-encoded CosmWasm smart query `{"status": {}}`.
                // encodeSlash = true so a contract carrying '/' stays one path segment — THORChain
                // denoms routinely contain slashes (`x/staking-x/brune`), and interpolating one
                // straight into the URL would let it retarget the request path. Same guard as
                // CoinGeckoApiImpl's contract lookups.
                url {
                    appendPathSegments(
                        listOf("cosmwasm", "wasm", "v1", "contract", contract, "smart"),
                        encodeSlash = true,
                    )
                    appendPathSegments(listOf(STATUS_QUERY_BASE64), encodeSlash = true)
                }
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
            }
            .bodyOrThrow<VaultRedemptionResponseJson>()

    private suspend fun getThorchainDenomMetadata(denom: String): DenomMetadata? {
        return try {
            val encodedDenom = java.net.URLEncoder.encode(denom, Charsets.UTF_8.name())
            val response =
                httpClient
                    .get("$THORNODE_BASE/cosmos/bank/v1beta1/denoms_metadata/$encodedDenom")
                    .bodyOrThrow<MetadataResponse>()
            response.metadata
        } catch (e: CancellationException) {
            throw e
        } catch (e: NetworkException) {
            if (e.httpStatusCode == HttpStatusCode.NotFound.value) {
                Timber.d("No denom metadata for %s (expected for non-standard denoms)", denom)
            } else {
                Timber.e(e, "Failed to fetch denom metadata for %s", denom)
            }
            null
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Timber.e(e, "Failed to fetch denom metadata for %s", denom)
            null
        }
    }

    private suspend fun getFetchThorchainAllDenomMetadata(): List<DenomMetadata>? {
        return try {
            val response =
                httpClient
                    .get("$THORNODE_BASE/cosmos/bank/v1beta1/denoms_metadata?pagination.limit=1000")
                    .bodyOrThrow<MetadatasResponse>()
            response.metadatas
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Timber.e(e, "Failed to fetch denom metadata list")
            emptyList()
        }
    }

    override suspend fun getDenomMetaFromLCD(denom: String): DenomMetadata? =
        getThorchainDenomMetadata(denom)
            ?: getFetchThorchainAllDenomMetadata()?.find { it.base == denom }

    override suspend fun getBondedNodes(address: String): BondedNodesResponse {
        val url = "$MIDGARD_URL/bonds/$address"

        return httpClient
            .get(url) { header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE) }
            .bodyOrThrow<BondedNodesResponse>()
    }

    override suspend fun getNodeDetails(nodeAddress: String): NodeDetailsResponse {
        val url = "$THORNODE_BASE/thorchain/node/$nodeAddress"

        return httpClient
            .get(url) { header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE) }
            .bodyOrThrow<NodeDetailsResponse>()
    }

    override suspend fun getNodeDetailsAtHeight(
        nodeAddress: String,
        height: Long,
    ): NodeDetailsResponse {
        val url = "$THORNODE_BASE/thorchain/node/$nodeAddress"

        return httpClient
            .get(url) {
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
                parameter("height", height)
            }
            .bodyOrThrow<NodeDetailsResponse>()
    }

    override suspend fun getChurns(): List<ChurnEntry> {
        val url = "$MIDGARD_URL/churns"
        return httpClient
            .get(url) { header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE) }
            .bodyOrThrow<List<ChurnEntry>>()
    }

    override suspend fun getUnbondActions(
        address: String,
        fromHeight: Long,
        beforeHeight: Long?,
    ): List<MidgardUnbondAction> =
        httpClient
            .get("$MIDGARD_URL/actions") {
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
                parameter("address", address)
                parameter("type", "unbond")
                parameter("limit", MIDGARD_ACTIONS_PAGE_LIMIT)
                parameter("fromHeight", fromHeight)
                beforeHeight?.let { parameter("height", it) }
            }
            .bodyOrThrow<MidgardUnbondActionsResponse>()
            .actions

    override suspend fun getChurnInterval(): Long {
        val url = "$THORNODE_BASE/thorchain/mimir/key/CHURNINTERVAL"
        return httpClient
            .get(url) { header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE) }
            .bodyOrThrow<Long>()
    }

    override suspend fun getMidgardNetworkData(): MidgardNetworkData {
        val url = "$MIDGARD_URL/network"

        return httpClient
            .get(url) { header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE) }
            .bodyOrThrow<MidgardNetworkData>()
    }

    override suspend fun getMidgardHealth(): MidgardHealth {
        val url = "$MIDGARD_URL/health"

        return httpClient
            .get(url) { header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE) }
            .bodyOrThrow<MidgardHealth>()
    }

    override suspend fun fetchTcyStakedAmount(address: String): TcyStakeResponse {
        val httpResponse =
            httpClient.get("$THORNODE_BASE/thorchain/tcy_staker/$address") {
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
            }
        return if (
            httpResponse.status == HttpStatusCode.BadRequest &&
                httpResponse.bodyAsText().contains(TCY_STAKER_NOT_FOUND_ERROR, ignoreCase = true)
        ) {
            TcyStakeResponse(address = address, amount = "0")
        } else if (!httpResponse.status.isSuccess()) {
            Timber.e("FetchTcyStakedAmount %s", httpResponse.status)
            error("Error Fetching Tcy Staked: status=${httpResponse.status}")
        } else {
            httpResponse.bodyOrThrow<TcyStakeResponse>()
        }
    }

    override suspend fun fetchTcyDistributions(limit: Int): List<TcyDistribution> {
        return httpClient
            .get("$THORNODE_BASE/thorchain/tcy_distributions") {
                parameter("limit", limit)
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
            }
            .bodyOrThrow<List<TcyDistribution>>()
    }

    override suspend fun fetchTcyUserDistributions(address: String): TcyUserDistributionsResponse {
        return httpClient
            .get("$MIDGARD_URL/tcy/distribution/$address") {
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
            }
            .bodyOrThrow<TcyUserDistributionsResponse>()
    }

    override suspend fun fetchTcyModuleBalance(): TcyModuleBalanceResponse {
        return httpClient
            .get("$THORNODE_BASE/thorchain/balance/module/tcy_stake") {
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
            }
            .bodyOrThrow<TcyModuleBalanceResponse>()
    }

    override suspend fun fetchTcyStakers(): TcyStakersResponse {
        return httpClient
            .get("$THORNODE_BASE/thorchain/tcy_stakers") {
                header(X_CLIENT_ID_HEADER, X_CLIENT_ID_VALUE)
            }
            .bodyOrThrow<TcyStakersResponse>()
    }

    /**
     * True when a 5xx is thornode's own answer rather than the gateway's.
     *
     * The node sits behind `gateway.liquify.com`, so a 500 can come from either end, and only one
     * of them is deterministic. Cosmos' gRPC gateway stamps every response it produces — including
     * the rejections it reports as 500 — with the block height it answered at, and the proxy passes
     * that header through (it even names it in `Access-Control-Expose-Headers`). Liquify's own
     * failures are its edge speaking: `Server: fasthttp`, a `text/plain` body, no cosmos metadata.
     * Verified live against the quote endpoint on 2026-08-22.
     */
    private fun HttpResponse.isThornodeVerdict(): Boolean =
        headers[COSMOS_BLOCK_HEIGHT_HEADER] != null

    companion object {
        private const val THORNODE_BASE = "https://gateway.liquify.com/chain/thorchain_api"
        private const val COSMOS_BLOCK_HEIGHT_HEADER = "Grpc-Metadata-X-Cosmos-Block-Height"
        private const val HTTP_SERVER_ERROR = 500
        private const val RETRY_DELAY_MS = 300L
        private const val RETRY_JITTER_MS = 100L
        private const val MIDGARD_URL = "https://gateway.liquify.com/chain/thorchain_midgard/v2"
        private const val DEFAULT_LP_PERIOD = "30d"
        private const val THORCHAIN_RPC_URL = "https://gateway.liquify.com/chain/thorchain_rpc"
        private const val IBS_TEAM_URL = "https://thorchain.ibs.team"
        private const val X_CLIENT_ID_HEADER = "X-Client-ID"
        private const val X_CLIENT_ID_VALUE = "vultisig"
        private const val RUJI_GRAPHQL_URL = "https://api.vultisig.com/ruji/api/graphql"

        private const val RUJI_MERGE_QUERY =
            """
        {
          node(id:"%s") {
            ... on Account {
              merge {
                accounts {
                  pool {
                    mergeAsset {
                      metadata {
                        symbol
                      }
                    }
                  }
                  size {
                    amount
                  }
                  shares
                }
              }
            }
          }
        }
        """

        private const val RUJI_STAKE_QUERY =
            """
        {
          node(id:"%s") {
            ... on Account {
              stakingV2 {
                account
                bonded {
                  amount
                  asset {
                    metadata {
                      symbol
                    }
                  }
                }
                liquidSize {
                  amount
                }
                liquidShares {
                  amount
                }
                pendingRevenue {
                  amount
                  asset {
                    metadata {
                      symbol
                    }
                  }
                }
                pool {
                  summary {
                    apr {
                      value
                      status
                    }
                  }
                }
              }
            }
          }
        }
        """
        private const val STAKING_TCY_DENOM = "x/staking-tcy"
        private const val STAKING_RUJI_DENOM = "x/staking-x/ruji"
        private const val RUJI_STAKE_SYMBOL = "RUJI"
        private const val BONDED_FIELD = "bonded"
        private const val LIQUID_SIZE_FIELD = "liquidSize"
        private const val DEFAULT_REWARDS_TICKER = "USDC"
        private const val THOR_CHAIN_NAME = "THOR"
        private const val TCY_STAKER_NOT_FOUND_ERROR = "TCYStaker doesn't exist"
        private const val THORNAME_FETCH_FAILED_ERROR = "fail to fetch THORName"
        private const val STATUS_QUERY_BASE64 = "eyJzdGF0dXMiOiB7fX0="
        private const val RUJI_ACCOUNT_PREFIX = "Account:"
        private const val GRAPHQL_QUERY_KEY = "query"
    }
}
