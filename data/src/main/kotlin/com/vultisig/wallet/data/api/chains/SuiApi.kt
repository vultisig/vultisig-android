package com.vultisig.wallet.data.api.chains

import com.vultisig.wallet.data.api.models.SuiExecutionStatus
import com.vultisig.wallet.data.api.models.SuiTransactionBlockEffects
import com.vultisig.wallet.data.api.models.SuiTransactionBlockResponse
import com.vultisig.wallet.data.crypto.SuiHelper
import io.ktor.client.HttpClient
import java.math.BigInteger
import javax.inject.Inject
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import timber.log.Timber
import vultisig.keysign.v1.SuiCoin

/**
 * Backstop on the coin-object walk in [SuiApi.getAllCoins]: at 50 objects per page this is 5000
 * coin objects, far beyond any real wallet, so reaching it means the connection is misbehaving
 * rather than that someone genuinely holds that many — which is why exhausting it raises instead of
 * returning the objects collected so far.
 */
internal const val SUI_MAX_COIN_PAGES = 100

interface SuiApi {

    suspend fun getBalance(address: String, contractAddress: String): BigInteger

    suspend fun getReferenceGasPrice(): BigInteger

    suspend fun getAllCoins(address: String): List<SuiCoin>

    /** Coin types held by [address]; unlike [getAllCoins], objects that can't be spent are skipped. */
    suspend fun getHeldCoinTypes(address: String): List<String>

    /** The on-chain [SuiCoinMetadata] for [coinType], or `null` when the coin publishes none. */
    suspend fun getCoinMetadata(coinType: String): SuiCoinMetadata?

    suspend fun executeTransactionBlock(unsignedTransaction: String, signature: String): String

    suspend fun dryRunTransaction(transactionBytes: String): SuiDryRunResponse

    suspend fun checkStatus(txHash: String): SuiTransactionBlockResponse?

    suspend fun getLatestCheckpointSequenceNumber(): Long?

    /** What a SIP-58 address-balance send of [coinType] from [address] needs from the chain. */
    suspend fun getAddressBalanceContext(
        address: String,
        coinType: String,
    ): SuiAddressBalanceContext
}

/**
 * SIP-58 address balances (funds credited by `send_funds`, held outside any `Coin<T>` object) plus
 * the epoch, reference gas price and chain identifier a `ValidDuring` transaction is bound to.
 */
data class SuiAddressBalanceContext(
    val suiAddressBalance: BigInteger,
    val tokenAddressBalance: BigInteger,
    val epoch: Long,
    val referenceGasPrice: BigInteger,
    val chainIdentifier: String,
)

/**
 * Sui reads, simulation and broadcast over GraphQL RPC.
 *
 * Sui is retiring JSON-RPC (full decommission mid-October 2026), so none of the `suix_*`/`sui_*`
 * methods this used to call will exist. See [SUI_GRAPHQL_ENDPOINTS] for why GraphQL was picked over
 * gRPC and how failover is configured.
 *
 * The public surface is unchanged: every method returns exactly what its JSON-RPC predecessor did,
 * so call sites, models and the coin-type conventions in
 * [SuiHelper][com.vultisig.wallet.data.crypto.SuiHelper] are untouched by the transport swap.
 */
internal class SuiApiImpl @Inject constructor(http: HttpClient, private val json: Json) : SuiApi {

    private val graphQl = SuiGraphQlTransport(http)

    override suspend fun getBalance(address: String, contractAddress: String): BigInteger {
        val response =
            graphQl
                .query(
                    BALANCE_QUERY,
                    buildJsonObject {
                        put("owner", address)
                        put("coinType", contractAddress.ifEmpty { NATIVE_SUI_COIN_TYPE })
                    },
                )
                .decode<BalanceResponse>()

        // An address that has never held the coin type resolves to a real zero `Balance`, not to
        // null — checked against mainnet. Null is the node's answer when it has no checkpoint in
        // scope to read the balance at, and there is nothing to show for that but zero either: it
        // is an absent reading, not a smaller one, and the alternative is an error banner on an
        // ordinary wallet screen. A malformed address is a different case entirely — the node
        // refuses it with a populated `errors` array, which the transport has already raised by
        // this point.
        val totalBalance = response.address?.balance?.totalBalance ?: return BigInteger.ZERO

        // A present-but-unparsable amount is a node contract violation, not an empty wallet, so it
        // is raised rather than collapsed into the same zero an absent balance returns.
        return totalBalance.toBigIntegerOrNull()
            ?: throw SuiRpcException("unparsable balance: $totalBalance")
    }

    override suspend fun getReferenceGasPrice(): BigInteger =
        graphQl
            .query(REFERENCE_GAS_PRICE_QUERY)
            .decode<EpochResponse>()
            .epoch
            ?.referenceGasPrice
            ?.toBigIntegerOrNull() ?: throw SuiRpcException("failed to fetch reference gas price")

    override suspend fun getAllCoins(address: String): List<SuiCoin> {
        val coins = mutableListOf<SuiCoin>()
        val coinBalance =
            walkCoins(address, requireBalance = true) { node ->
                // Only native SUI objects can be spent or pay gas, so an incomplete object of any
                // other type must not block the wallet. Native and untyped objects stay strict.
                val isOtherToken = node.coinTypeOrNull()?.let { !SuiHelper.isNativeSuiCoinType(it) } == true
                if (isOtherToken) runCatching { node.toSpendableCoin() }.onSuccess(coins::add)
                else coins.add(node.toSpendableCoin())
            }
        rejectBalanceWithoutCoins(coinBalance, coins)
        return coins
    }

    // ponytail: discovery only needs types, so an object missing its digest must not hide a token
    override suspend fun getHeldCoinTypes(address: String): List<String> {
        val types = mutableListOf<String>()
        walkCoins(address, requireBalance = false) { node -> node.coinTypeOrNull()?.let(types::add) }
        return types
    }

    private suspend fun walkCoins(
        address: String,
        requireBalance: Boolean,
        visit: (CoinObjectNode) -> Unit,
    ): BigInteger {
        val firstOwner = fetchCoinOwner(address, cursor = null)
        // The coin balance is not paginated, so the first page is the whole reading.
        val coinBalance = if (requireBalance) firstOwner.requireCoinBalance() else BigInteger.ZERO
        var pagesFetched = 1
        var cursor =
            firstOwner.recordCoinPage(
                pagesFetched = pagesFetched,
                previousCursor = null,
                visit = visit,
            )
        // The object connection is paginated. Follow hasNextPage/endCursor so a wallet whose
        // objects span multiple pages doesn't return a truncated set — otherwise a token whose
        // objects all land on a later page is invisible here and a token send gets silently
        // misclassified as a native SUI transfer.
        while (cursor != null) {
            val previousCursor = cursor
            pagesFetched += 1
            val owner = fetchCoinOwner(address, previousCursor)
            cursor =
                owner.recordCoinPage(
                    pagesFetched = pagesFetched,
                    previousCursor = previousCursor,
                    visit = visit,
                )
        }
        return coinBalance
    }

    private suspend fun fetchCoinOwner(address: String, cursor: String?): CoinObjectOwner =
        graphQl
            .query(
                ALL_COINS_QUERY,
                buildJsonObject {
                    put("owner", address)
                    put("cursor", cursor)
                },
            )
            .decode<AllCoinsResponse>()
            .address ?: throw SuiRpcException("failed to fetch all coins for sui")

    private fun CoinObjectOwner.requireCoinBalance(): BigInteger {
        // totalBalance also counts address-accumulator SUI, which Pay cannot spend.
        val raw =
            balance?.coinBalance
                ?: throw SuiRpcException("SUI coin balance did not load with the coin objects")
        return raw.toBigIntegerOrNull() ?: throw SuiRpcException("unparsable SUI balance: $raw")
    }

    private fun CoinObjectOwner.recordCoinPage(
        pagesFetched: Int,
        previousCursor: String?,
        visit: (CoinObjectNode) -> Unit,
    ): String? {
        val connection = objects ?: throw SuiRpcException("failed to fetch all coins for sui")
        // A listed coin missing its id, version, digest, or balance is an incomplete read.
        connection.nodes.forEach(visit)

        // A stalled or over-budget cursor throws. A partial coin list is not a smaller wallet.
        val nextCursor =
            if (connection.pageInfo.hasNextPage) {
                connection.pageInfo.endCursor
                    ?: throw SuiRpcException("coin pagination reported more pages without a cursor")
            } else {
                null
            }
        if (nextCursor != null && nextCursor == previousCursor) {
            throw SuiRpcException(
                "coin pagination stalled: the node reported more pages but returned the same " +
                    "cursor after $pagesFetched pages"
            )
        }
        if (nextCursor != null && pagesFetched >= SUI_MAX_COIN_PAGES) {
            throw SuiRpcException(
                "coin pagination exceeded the $SUI_MAX_COIN_PAGES page budget with more pages " +
                    "still reported"
            )
        }
        return nextCursor
    }

    private fun rejectBalanceWithoutCoins(coinBalance: BigInteger, coins: List<SuiCoin>) {
        if (coinBalance <= BigInteger.ZERO) return
        val nativeSum =
            coins
                .filter { SuiHelper.isNativeSuiCoinType(it.coinType) }
                .fold(BigInteger.ZERO) { acc, coin -> acc + coin.balance.toBigInteger() }
        if (nativeSum == BigInteger.ZERO) {
            throw SuiRpcException(
                "SUI coin balance is $coinBalance but no spendable coin objects loaded"
            )
        }
    }

    override suspend fun getCoinMetadata(coinType: String): SuiCoinMetadata? {
        // A null result is the node's answer for a coin that publishes no metadata object, and is
        // distinct from a node failure — only the latter may abort (already raised by the
        // transport), so a transient outage is never read as "this coin has no metadata".
        val metadata =
            graphQl
                .query(COIN_METADATA_QUERY, buildJsonObject { put("coinType", coinType) })
                .decode<CoinMetadataResponse>()
                .coinMetadata ?: return null

        // decimals and symbol are required: a coin the node cannot describe must be dropped rather
        // than shown at a guessed magnitude or under a placeholder ticker.
        val decimals = metadata.decimals ?: return null
        val symbol = metadata.symbol ?: return null
        return SuiCoinMetadata(
            decimals = decimals,
            symbol = symbol,
            iconUrl = metadata.iconUrl,
            name = metadata.name,
        )
    }

    override suspend fun executeTransactionBlock(
        unsignedTransaction: String,
        signature: String,
    ): String =
        graphQl
            .query(
                EXECUTE_TRANSACTION_MUTATION,
                buildJsonObject {
                    put("txBytes", unsignedTransaction)
                    put("signatures", buildJsonArray { add(signature) })
                },
            )
            .decode<ExecuteTransactionResponse>()
            .executeTransaction
            ?.effects
            ?.digest ?: throw SuiRpcException("failed to execute transaction block")

    override suspend fun dryRunTransaction(transactionBytes: String): SuiDryRunResponse {
        // `simulateTransaction` takes a JSON-encoded `sui.rpc.v2.Transaction`, whose `bcs` field
        // carries the same base64 BCS bytes the JSON-RPC dry run accepted directly. Gas selection
        // stays off because the caller already built a complete gas payment — letting the node
        // re-pick it would estimate a different transaction than the one that gets signed.
        val effects =
            graphQl
                .query(
                    SIMULATE_TRANSACTION_QUERY,
                    buildJsonObject {
                        putJsonObject("tx") {
                            putJsonObject("bcs") { put("value", transactionBytes) }
                        }
                    },
                )
                .decode<SimulateTransactionResponse>()
                .simulateTransaction
                ?.effects ?: throw SuiRpcException("failed to dry run transaction")

        val error = effects.errorMessage()
        if (error.isNotEmpty()) {
            error("Simulation Error: $error")
        }

        val gasSummary =
            effects.gasEffects?.gasSummary
                ?: throw SuiRpcException("dry run returned no gas summary")

        return SuiDryRunResponse(
            effects =
                SuiTransactionEffects(
                    status = SuiEffectStatus(status = effects.normalizedStatus(), error = error),
                    gasUsed =
                        SuiEffectGasUsed(
                            computationCost = gasSummary.computationCost.toString(),
                            storageCost = gasSummary.storageCost.toString(),
                            storageRebate = gasSummary.storageRebate.toString(),
                        ),
                )
        )
    }

    override suspend fun checkStatus(txHash: String): SuiTransactionBlockResponse? {
        // A node refusal arrives as a populated `errors` array and is raised by the transport as a
        // SuiRpcException, letting SuiStatusProvider report a persistent failure immediately. A
        // digest that simply hasn't landed yet resolves to a null transaction with no errors — a
        // genuine not-found, safe to keep polling.
        val transaction =
            graphQl
                .query(TRANSACTION_QUERY, buildJsonObject { put("digest", txHash) })
                .decode<TransactionResponse>()
                .transaction ?: return null

        val digest = transaction.digest ?: txHash

        return SuiTransactionBlockResponse(
            digest = digest,
            checkpoint = transaction.effects?.checkpoint?.sequenceNumber,
            effects =
                transaction.effects?.let { effects ->
                    SuiTransactionBlockEffects(
                        status =
                            SuiExecutionStatus(
                                status = effects.normalizedStatus(),
                                error = effects.errorMessage().ifEmpty { null },
                            ),
                        transactionDigest = digest,
                    )
                },
        )
    }

    override suspend fun getLatestCheckpointSequenceNumber(): Long? =
        try {
            graphQl
                .query(LATEST_CHECKPOINT_QUERY)
                .decode<CheckpointResponse>()
                .checkpoint
                ?.sequenceNumber
        } catch (e: SuiRpcException) {
            Timber.d("getLatestCheckpointSequenceNumber error: %s", e.errorMessage)
            null
        }

    override suspend fun getAddressBalanceContext(
        address: String,
        coinType: String,
    ): SuiAddressBalanceContext {
        val response =
            graphQl
                .query(
                    ADDRESS_BALANCE_CONTEXT_QUERY,
                    buildJsonObject {
                        put("owner", address)
                        put("coinType", coinType.ifEmpty { NATIVE_SUI_COIN_TYPE })
                    },
                )
                .decode<AddressBalanceContextResponse>()
        // An absent balance is an unknown, never zero: the node reports "0" for an address with
        // no address balance, so null here is a failed read and must not size a withdrawal.
        val owner = response.address ?: throw SuiRpcException("address balances did not load")
        val epoch = response.epoch ?: throw SuiRpcException("epoch did not load")
        return SuiAddressBalanceContext(
            suiAddressBalance = owner.sui?.addressBalance.requireAmount("SUI address balance"),
            tokenAddressBalance =
                owner.token?.addressBalance.requireAmount("token address balance"),
            epoch = epoch.epochId ?: throw SuiRpcException("epoch id did not load"),
            referenceGasPrice = epoch.referenceGasPrice.requireAmount("reference gas price"),
            chainIdentifier =
                response.chainIdentifier?.takeIf { it.isNotEmpty() }
                    ?: throw SuiRpcException("chain identifier did not load"),
        )
    }

    private fun String?.requireAmount(label: String): BigInteger {
        val raw = this ?: throw SuiRpcException("$label did not load")
        return raw.toBigIntegerOrNull()?.takeIf { it.signum() >= 0 }
            ?: throw SuiRpcException("unparsable $label: $raw")
    }

    /**
     * Decodes a GraphQL `data` object into [T].
     *
     * A shape the selection set cannot describe is a node contract violation, not an empty result,
     * so it is raised as a [SuiRpcException] rather than surfacing as a silent zero balance or an
     * empty coin list.
     */
    private inline fun <reified T> JsonObject.decode(): T =
        try {
            json.decodeFromJsonElement<T>(this)
        } catch (e: SerializationException) {
            // Carry the cause: the message alone does not say which field of which selection set
            // failed, and a decode failure against a live node is hard to place without the trace.
            throw SuiRpcException("unexpected response shape: ${e.message}", cause = e)
        }

    internal companion object {
        const val NATIVE_SUI_COIN_TYPE = "0x2::sui::SUI"

        /** Page size for the coin-object connection, matching the old JSON-RPC default. */
        const val COIN_PAGE_SIZE = 50

        val BALANCE_QUERY =
            """
            query getBalance(${'$'}owner: SuiAddress!, ${'$'}coinType: String!) {
              address(address: ${'$'}owner) {
                balance(coinType: ${'$'}coinType) { totalBalance }
              }
            }
            """
                .trimIndent()

        val REFERENCE_GAS_PRICE_QUERY = "query { epoch { referenceGasPrice } }"

        val ALL_COINS_QUERY =
            """
            query getAllCoins(${'$'}owner: SuiAddress!, ${'$'}cursor: String) {
              address(address: ${'$'}owner) {
                balance(coinType: "$NATIVE_SUI_COIN_TYPE") { coinBalance }
                objects(first: $COIN_PAGE_SIZE, after: ${'$'}cursor, filter: { type: "0x2::coin::Coin" }) {
                  pageInfo { hasNextPage endCursor }
                  nodes {
                    address
                    version
                    digest
                    previousTransaction { digest }
                    contents { type { repr } json }
                  }
                }
              }
            }
            """
                .trimIndent()

        val COIN_METADATA_QUERY =
            """
            query getCoinMetadata(${'$'}coinType: String!) {
              coinMetadata(coinType: ${'$'}coinType) { decimals symbol iconUrl name }
            }
            """
                .trimIndent()

        val EXECUTE_TRANSACTION_MUTATION =
            """
            mutation executeTransaction(${'$'}txBytes: Base64!, ${'$'}signatures: [Base64!]!) {
              executeTransaction(transactionDataBcs: ${'$'}txBytes, signatures: ${'$'}signatures) {
                effects { digest }
              }
            }
            """
                .trimIndent()

        val SIMULATE_TRANSACTION_QUERY =
            """
            query simulateTransaction(${'$'}tx: JSON!) {
              simulateTransaction(transaction: ${'$'}tx, checksEnabled: true, doGasSelection: false) {
                effects {
                  status
                  executionError { message abortCode identifier }
                  gasEffects { gasSummary { computationCost storageCost storageRebate } }
                }
              }
            }
            """
                .trimIndent()

        val TRANSACTION_QUERY =
            """
            query getTransaction(${'$'}digest: String!) {
              transaction(digest: ${'$'}digest) {
                digest
                effects {
                  status
                  executionError { message abortCode identifier }
                  checkpoint { sequenceNumber }
                }
              }
            }
            """
                .trimIndent()

        val LATEST_CHECKPOINT_QUERY = "query { checkpoint { sequenceNumber } }"

        val ADDRESS_BALANCE_CONTEXT_QUERY =
            """
            query getAddressBalanceContext(${'$'}owner: SuiAddress!, ${'$'}coinType: String!) {
              chainIdentifier
              epoch { epochId referenceGasPrice }
              address(address: ${'$'}owner) {
                sui: balance(coinType: "$NATIVE_SUI_COIN_TYPE") { addressBalance }
                token: balance(coinType: ${'$'}coinType) { addressBalance }
              }
            }
            """
                .trimIndent()
    }
}

/**
 * The GraphQL selection sets above, as types.
 *
 * Every field is nullable with a null default: GraphQL resolves an absent or unreachable branch to
 * `null` rather than omitting it, and each query selects only part of a shared type (a simulation
 * asks for `gasEffects`, a status poll for `checkpoint`), so no single field is guaranteed present.
 *
 * The exception is a connection's own `pageInfo`/`nodes`, which the schema declares non-null and
 * every page of the walk selects. Giving those a default would decode a response missing them as a
 * complete empty page and silently truncate the coin list; without one the decode fails and
 * [SuiApiImpl.decode] raises it as the node fault it is.
 *
 * Numeric fields follow the schema's scalar, not convenience: `BigInt` arrives as a JSON string
 * (and can exceed [Long]), `UInt53` as a JSON number. The injected [Json] is not lenient, so typing
 * one as the other fails to decode.
 */
@Serializable private data class BalanceResponse(val address: BalanceAddress? = null)

@Serializable private data class BalanceAddress(val balance: BalanceAmount? = null)

@Serializable
private data class BalanceAmount(
    val totalBalance: String? = null,
    val coinBalance: String? = null,
    val addressBalance: String? = null,
)

@Serializable
private data class AddressBalanceContextResponse(
    val chainIdentifier: String? = null,
    val epoch: EpochIdentity? = null,
    val address: AddressBalances? = null,
)

@Serializable
private data class EpochIdentity(val epochId: Long? = null, val referenceGasPrice: String? = null)

@Serializable
private data class AddressBalances(val sui: BalanceAmount? = null, val token: BalanceAmount? = null)

@Serializable private data class EpochResponse(val epoch: EpochData? = null)

@Serializable private data class EpochData(val referenceGasPrice: String? = null)

@Serializable private data class AllCoinsResponse(val address: CoinObjectOwner? = null)

@Serializable
private data class CoinObjectOwner(
    val balance: BalanceAmount? = null,
    val objects: CoinObjectConnection? = null,
)

@Serializable
private data class CoinObjectConnection(val pageInfo: PageInfo, val nodes: List<CoinObjectNode>)

@Serializable private data class PageInfo(val hasNextPage: Boolean, val endCursor: String? = null)

@Serializable
private data class CoinObjectNode(
    val address: String? = null,
    val version: Long? = null,
    val digest: String? = null,
    val previousTransaction: DigestRef? = null,
    val contents: MoveObjectContents? = null,
)

@Serializable private data class DigestRef(val digest: String? = null)

@Serializable
private data class MoveObjectContents(val type: MoveTypeRef? = null, val json: CoinFields? = null)

@Serializable private data class MoveTypeRef(val repr: String? = null)

@Serializable private data class CoinFields(val balance: String? = null)

@Serializable private data class CoinMetadataResponse(val coinMetadata: CoinMetadataFields? = null)

@Serializable
private data class CoinMetadataFields(
    val decimals: Int? = null,
    val symbol: String? = null,
    val iconUrl: String? = null,
    val name: String? = null,
)

@Serializable
private data class ExecuteTransactionResponse(val executeTransaction: ExecutionResult? = null)

@Serializable private data class ExecutionResult(val effects: TransactionEffectsFields? = null)

@Serializable
private data class SimulateTransactionResponse(val simulateTransaction: SimulationResult? = null)

@Serializable private data class SimulationResult(val effects: TransactionEffectsFields? = null)

@Serializable private data class TransactionResponse(val transaction: TransactionFields? = null)

@Serializable
private data class TransactionFields(
    val digest: String? = null,
    val effects: TransactionEffectsFields? = null,
)

/** Shared across the execute, simulate and status selections; each asks for a subset. */
@Serializable
private data class TransactionEffectsFields(
    val digest: String? = null,
    val status: String? = null,
    val executionError: ExecutionError? = null,
    val checkpoint: CheckpointRef? = null,
    val gasEffects: GasEffects? = null,
)

@Serializable
private data class ExecutionError(
    val message: String? = null,
    val abortCode: String? = null,
    val identifier: String? = null,
)

@Serializable private data class CheckpointRef(val sequenceNumber: Long? = null)

@Serializable private data class GasEffects(val gasSummary: GasSummary? = null)

@Serializable
private data class GasSummary(
    val computationCost: Long = 0,
    val storageCost: Long = 0,
    val storageRebate: Long = 0,
)

@Serializable private data class CheckpointResponse(val checkpoint: CheckpointRef? = null)

/**
 * The execution status in the lowercase spelling the app's models expect.
 *
 * GraphQL reports the enum as `SUCCESS`/`FAILURE`, while
 * [SuiStatusProvider][com.vultisig.wallet.data.api.txstatus.SuiStatusProvider] and the effect
 * models match on the lowercase JSON-RPC spelling — so it is lowercased here rather than at each
 * comparison, where a missed site would silently report a confirmed transaction as pending.
 */
private fun TransactionEffectsFields.normalizedStatus(): String = status.orEmpty().lowercase()

/** The execution failure reason, or an empty string when the transaction did not abort. */
private fun TransactionEffectsFields.errorMessage(): String =
    executionError?.let {
        it.message ?: it.identifier ?: it.abortCode?.let { code -> "aborted with code $code" }
    } ?: ""

private fun CoinObjectNode.coinTypeOrNull(): String? =
    contents?.type?.repr?.let(::unwrapCoinType)

private fun CoinObjectNode.toSpendableCoin(): SuiCoin {
    val loaded = contents
    val repr = loaded?.type?.repr
    if (loaded == null || repr == null) {
        throw SuiRpcException("coin object is missing its type")
    }
    val coinType =
        unwrapCoinType(repr) ?: throw SuiRpcException("coin object type is not a Coin: $repr")
    val coinObjectId =
        address?.takeIf { it.isNotEmpty() }
            ?: throw SuiRpcException("coin object is missing its id")
    val objectVersion =
        version ?: throw SuiRpcException("coin object $coinObjectId is missing its version")
    val objectDigest =
        digest?.takeIf { it.isNotEmpty() }
            ?: throw SuiRpcException("coin object $coinObjectId is missing its digest")
    val objectBalance =
        loaded.json?.balance?.takeIf { it.toBigIntegerOrNull() != null }
            ?: throw SuiRpcException("coin object $coinObjectId is missing its balance")
    return SuiCoin(
        coinObjectId = coinObjectId,
        version = objectVersion.toString(),
        digest = objectDigest,
        balance = objectBalance,
        previousTransaction = previousTransaction?.digest.orEmpty(),
        coinType = coinType,
    )
}

/**
 * The coin type a `0x2::coin::Coin<T>` object holds, in the same spelling JSON-RPC returned.
 *
 * Two adjustments, both required to keep the transport swap invisible to the rest of the app:
 * 1. The object connection reports the wrapper struct, whereas the app compares against the bare
 *    `T`. A wrapper string would match no known coin and turn every native send into a token send.
 * 2. GraphQL always spells addresses zero-padded (`0x000…002::sui::SUI`) where JSON-RPC returned
 *    them stripped (`0x2::sui::SUI`). Comparisons already go through
 *    [SuiHelper.isSameSuiCoinType][com.vultisig.wallet.data.crypto.SuiHelper] and tolerate either,
 *    but [SuiTokenFinder][com.vultisig.wallet.data.usecases.SuiTokenFinder] *persists* this exact
 *    string as a discovered token's `contractAddress` — so stripping here keeps a token discovered
 *    after the migration identical to the same token discovered before it, rather than a second
 *    entry that only differs by padding.
 *
 * The stripping is [SuiHelper.normalizeSuiCoinType][com.vultisig.wallet.data.crypto.SuiHelper]
 * itself rather than a local copy of it: the two must agree exactly — this function produces the
 * `contractAddress` that function later compares against — and an inline reimplementation is free
 * to drift from it, which is how nested generic addresses came to be normalized in one and not the
 * other. Both leave Move module and struct identifiers case-sensitive, because `::coin::USDC` and
 * `::coin::usdc` are genuinely distinct Move types.
 *
 * Verified against a live mainnet address: with this normalization the returned coin types match
 * `suix_getAllCoins` exactly.
 *
 * Returns null for anything that isn't a generic instantiation, which the type filter excludes.
 *
 * Internal rather than private so tests that build coins from a raw GraphQL payload normalize
 * through this exact function instead of a copy that can drift from it.
 */
internal fun unwrapCoinType(repr: String): String? {
    val open = repr.indexOf('<')
    val close = repr.lastIndexOf('>')
    if (open !in 0..<close) return null
    return SuiHelper.normalizeSuiCoinType(repr.substring(open + 1, close))
}

private fun String.toBigIntegerOrNull(): BigInteger? = runCatching { BigInteger(this) }.getOrNull()

/**
 * A Sui coin's on-chain `CoinMetadata` object. [decimals] and [symbol] are required: a coin the
 * node cannot describe must be dropped rather than shown at a guessed magnitude or under a
 * placeholder ticker.
 */
@Serializable
data class SuiCoinMetadata(
    @SerialName("decimals") val decimals: Int,
    @SerialName("symbol") val symbol: String,
    @SerialName("iconUrl") val iconUrl: String? = null,
    @SerialName("name") val name: String? = null,
)

@Serializable
data class SuiDryRunResponse(@SerialName("effects") val effects: SuiTransactionEffects)

@Serializable
data class SuiTransactionEffects(
    @SerialName("status") val status: SuiEffectStatus,
    @SerialName("gasUsed") val gasUsed: SuiEffectGasUsed,
)

@Serializable
data class SuiEffectStatus(
    @SerialName("status") val status: String,
    @SerialName("error") val error: String = "",
)

@Serializable
data class SuiEffectGasUsed(
    @SerialName("computationCost") val computationCost: String,
    @SerialName("storageCost") val storageCost: String,
    @SerialName("storageRebate") val storageRebate: String = "0",
)
