package com.vultisig.wallet.data.api.chains.ton

import com.vultisig.wallet.data.crypto.ton.TonBocParser
import com.vultisig.wallet.data.utils.bodyOrThrow
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import java.math.BigInteger
import java.util.Base64
import javax.inject.Inject
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.contentOrNull
import wallet.core.jni.TONAddressConverter

/** Display metadata for a jetton, resolved from its master contract. */
data class TonJettonMetadata(
    val ticker: String,
    val decimals: Int,
    val logo: String?,
    val name: String? = null,
)

/**
 * An incoming jetton transfer, with addresses canonicalized to their user-friendly (`EQ…`) form so
 * they compare equal to registry addresses. Used to detect a TON (Omniston) swap's on-chain
 * settlement — a refund (source jetton back from the escrow) or a fill (destination jetton in).
 *
 * @property senderOwner owner of the sending jetton wallet (the transfer's source), or `null` when
 *   the indexer omitted it.
 * @property jettonMaster the transferred jetton's master address, or `null` when omitted.
 * @property amount raw transferred amount in the jetton's smallest unit, or `null` when the indexer
 *   omitted it. Used to threshold a fill against the expected output so an unrelated small transfer
 *   (airdrop, dust) of the destination jetton can't be mistaken for settlement.
 */
data class TonJettonTransfer(
    val senderOwner: String?,
    val jettonMaster: String?,
    val amount: BigInteger? = null,
)

/**
 * Canonicalize a TON address to its user-friendly bounceable form for equality comparison. Raw
 * `0:hex`, URL-safe base64, and non-bounceable `UQ…` variants all normalize to the same `EQ…`
 * string. Returns `null` when [address] is not a valid TON address, so callers can fall back to the
 * raw value.
 */
internal fun tonUserFriendlyAddress(address: String): String? =
    runCatching { TONAddressConverter.toUserFriendly(address, true, false) }.getOrNull()

interface TonApi {

    suspend fun getBalance(address: String): BigInteger

    suspend fun getJettonBalance(address: String, contract: String): BigInteger

    suspend fun broadcastTransaction(transaction: String): String?

    suspend fun getSeqno(address: String): BigInteger

    suspend fun getWalletState(address: String): String

    suspend fun getJettonWallet(address: String, contract: String): JettonWalletsJson

    /**
     * Every jetton wallet [ownerAddress] holds a non-zero balance in, with the `metadata` of their
     * masters. Pages through toncenter `v3/jetton/wallets` 100 rows at a time until a page comes
     * back short, reading at most 20 pages (the same cap as iOS and the SDK), and merges the pages
     * into one response.
     */
    suspend fun getJettonWalletsByOwner(ownerAddress: String): JettonWalletsJson

    /** Tonkeeper's verified jetton registry (`ton-assets` `jettons.json`). */
    suspend fun getJettonRegistry(): List<TonRegistryJettonJson>

    /**
     * Resolve the jetton master address for a given jetton wallet contract. Returns `null` when the
     * wallet is unknown to the indexer. Used to map a dApp transfer's destination wallet back to a
     * vault token.
     */
    suspend fun getJettonMasterAddress(jettonWalletAddress: String): String?

    /**
     * Resolve a jetton master's display metadata (ticker, decimals, logo) for rendering a swap's
     * output token, which the user does not hold and is not in `vault.coins`. Returns `null` when
     * the master is unknown to the indexer or carries no usable symbol.
     */
    suspend fun getJettonMetadata(masterAddress: String): TonJettonMetadata?

    /**
     * Resolve a DeDust pool's output token. A DeDust swap addresses the **pool**, not the output
     * jetton wallet, so the output asset is read from the pool's `get_assets` (the non-native
     * side). Returns the jetton master in raw `workchain:hex` form, or `null` for a TON-out pool /
     * on failure.
     */
    suspend fun getDedustPoolOutputMaster(poolAddress: String): String?

    suspend fun estimateFee(address: String, serializedBoc: String): BigInteger

    suspend fun getTsStatus(txHash: String): TonStatusResult

    /**
     * Incoming jetton transfers received by [ownerAddress] at or after [startUtime] (unix seconds).
     * Wraps toncenter `v3/jetton/transfers` (`direction=in`); addresses are canonicalized to their
     * user-friendly form. Used to resolve a same-chain TON (Omniston) swap's settlement on-chain.
     */
    suspend fun getIncomingJettonTransfers(
        ownerAddress: String,
        startUtime: Long,
    ): List<TonJettonTransfer>

    /**
     * Largest single incoming native-TON message value (nanoton) sent by [expectedSender] to
     * [account] at or after [startUtime] (unix seconds), or [BigInteger.ZERO] when none. Wraps
     * toncenter `v3/transactions` — used to detect a native-destination fill above a dust
     * threshold. Filtering on the sender rejects unrelated incoming TON so only a transfer from the
     * swap's escrow counts toward the fill.
     */
    suspend fun getMaxIncomingTonValue(
        account: String,
        startUtime: Long,
        expectedSender: String,
    ): BigInteger
}

internal class TonApiImpl @Inject constructor(private val http: HttpClient) : TonApi {

    override suspend fun getBalance(address: String): BigInteger =
        getAddressInformation(address).balance

    override suspend fun getJettonBalance(address: String, contract: String): BigInteger {
        val wallet =
            getJettonWallet(address, contract).matchingWallet(contract, ::tonUserFriendlyAddress)
        return wallet?.balance?.toBigIntegerOrNull() ?: BigInteger.ZERO
    }

    private suspend fun getAddressInformation(address: String): TonAddressInfoResponseJson =
        http
            .get("$BASE_URL/v3/addressInformation") {
                parameter("address", address)
                parameter("use_v2", false)
            }
            .bodyOrThrow<TonAddressInfoResponseJson>()

    override suspend fun broadcastTransaction(transaction: String): String? {
        val response =
            http
                .post("$BASE_URL/v2/sendBocReturnHash") {
                    setBody(TonBroadcastTransactionRequestJson(transaction))
                }
                .bodyOrThrow<TonBroadcastTransactionResponseJson>()
        if (response.error != null) {
            // Returning null for duplicate-message lets the caller fall back to the
            // already-known hash via orKnownHash; treating it as an error would surface
            // a spurious failure on retried broadcasts.
            if (response.error.lowercase().contains(DUPLICATE_MESSAGE_MARKER)) {
                return null
            }
            error("Error broadcasting transaction: ${response.error}")
        }
        val hash = response.result?.hash ?: return null
        // The API returns a Base64-encoded hash that needs to be converted to hex format
        return Base64.getDecoder().decode(hash).toHexString()
    }

    override suspend fun getSeqno(address: String): BigInteger =
        http
            .get("$BASE_URL/v2/getExtendedAddressInformation") { parameter("address", address) }
            .bodyOrThrow<TonSpecificTransactionInfoResponseJson>()
            .result
            .accountState
            .seqno
            ?.content
            ?.toBigIntegerOrNull() ?: BigInteger.ZERO

    override suspend fun getWalletState(address: String): String =
        getAddressInformation(address).status

    override suspend fun getJettonWallet(address: String, contract: String): JettonWalletsJson =
        http
            .get("$BASE_URL/v3/jetton/wallets") {
                parameter("owner_address", address)
                parameter("jetton_address", contract)
            }
            .bodyOrThrow<JettonWalletsJson>()

    override suspend fun getJettonWalletsByOwner(ownerAddress: String): JettonWalletsJson {
        val wallets = mutableListOf<JettonWalletJson>()
        val addressBook = mutableMapOf<String, AddressEntryJson>()
        val metadata = mutableMapOf<String, JettonMetadataJson>()
        for (page in 0 until JETTON_WALLETS_MAX_PAGES) {
            val response =
                http
                    .get("$BASE_URL/v3/jetton/wallets") {
                        parameter("owner_address", ownerAddress)
                        parameter("exclude_zero_balance", true)
                        parameter("limit", JETTON_WALLETS_PAGE_LIMIT)
                        parameter("offset", page * JETTON_WALLETS_PAGE_LIMIT)
                    }
                    .bodyOrThrow<JettonWalletsJson>()
            wallets += response.jettonWallets
            addressBook += response.addressBook
            metadata += response.metadata
            if (response.jettonWallets.size < JETTON_WALLETS_PAGE_LIMIT) break
        }
        return JettonWalletsJson(
            jettonWallets = wallets,
            addressBook = addressBook,
            metadata = metadata,
        )
    }

    override suspend fun getJettonRegistry(): List<TonRegistryJettonJson> =
        // GitHub serves this file as text/plain. The shared client decodes JSON for any content
        // type (HttpClientConfigurator), so the usual typed read works.
        http.get(JETTON_REGISTRY_URL).bodyOrThrow<List<TonRegistryJettonJson>>()

    override suspend fun getJettonMasterAddress(jettonWalletAddress: String): String? =
        http
            .get("$BASE_URL/v3/jetton/wallets") {
                parameter("address", jettonWalletAddress)
                parameter("limit", 1)
            }
            .bodyOrThrow<JettonWalletsJson>()
            .getMasterAddress(jettonWalletAddress, ::tonUserFriendlyAddress)

    override suspend fun getJettonMetadata(masterAddress: String): TonJettonMetadata? {
        val response =
            http
                .get("$BASE_URL/v3/jetton/masters") {
                    parameter("address", masterAddress)
                    parameter("limit", 1)
                }
                .bodyOrThrow<JettonMastersJson>()
        val master = response.jettonMasters.firstOrNull() ?: return null
        val content = master.jettonContent
        // Off-chain metadata (the common case) leaves `jetton_content` holding only a `uri`; the
        // resolved values are in toncenter's `metadata` block instead.
        val info =
            master.address
                ?.let { address ->
                    response.metadata.entries.firstOrNull { it.key.equals(address, true) }
                }
                ?.value
                ?.tokenInfo
                ?.firstOrNull { it.valid }
        val ticker =
            content?.symbol?.takeIf { it.isNotBlank() }
                ?: info?.symbol?.takeIf { it.isNotBlank() }
                ?: return null
        // toncenter returns decimals as a string. TEP-64 makes 9 the default only when the field
        // is omitted; a value that is present but unreadable leaves the decimals unknown, and a
        // guess would let a token be shown at the wrong scale.
        val rawDecimals =
            content?.decimals?.takeIf { it.isNotBlank() }
                ?: info?.extra?.decimals?.contentOrNull?.takeIf { it.isNotBlank() }
        val decimals =
            if (rawDecimals == null) DEFAULT_JETTON_DECIMALS
            else rawDecimals.trim().toIntOrNull()?.takeIf { it >= 0 } ?: return null
        return TonJettonMetadata(
            ticker = ticker,
            decimals = decimals,
            logo =
                content?.image?.takeIf { it.isNotBlank() }
                    ?: info?.image?.takeIf { it.isNotBlank() },
            name =
                content?.name?.trim()?.takeIf { it.isNotBlank() }
                    ?: info?.name?.trim()?.takeIf { it.isNotBlank() },
        )
    }

    override suspend fun getDedustPoolOutputMaster(poolAddress: String): String? {
        val response =
            http
                .post("$BASE_URL/v3/runGetMethod") {
                    setBody(RunGetMethodRequest(address = poolAddress, method = "get_assets"))
                }
                .bodyOrThrow<RunGetMethodResponse>()
        if (response.exitCode != 0) return null
        // get_assets returns the pool's two Asset cells; the non-native one is the output jetton.
        return response.stack
            .asSequence()
            .filter { it.type == "cell" }
            .mapNotNull { it.value?.let(::parseDedustAssetMaster) }
            .firstOrNull()
    }

    /**
     * Parse a DeDust `Asset` cell: `native$0000` or `jetton$0001 workchain:int8 address:uint256`.
     * Returns the jetton master as raw `workchain:hex`, or `null` for the native asset / a
     * malformed cell.
     */
    private fun parseDedustAssetMaster(cellBase64: String): String? =
        runCatching {
                val slice = TonBocParser.parse(cellBase64).beginParse()
                if (slice.loadUInt(4) != 1L) {
                    null
                } else {
                    val workchain = slice.loadUInt(8).toByte().toInt()
                    val hash = slice.loadUIntBig(256)
                    "$workchain:${hash.toString(16).padStart(64, '0')}"
                }
            }
            .getOrNull()

    override suspend fun estimateFee(address: String, serializedBoc: String): BigInteger {
        val feeResponse =
            http
                .get("$BASE_URL/v3/estimateFee") {
                    parameter("address", address)
                    parameter("body", serializedBoc)
                    parameter("ignore_chksig", true)
                }
                .bodyOrThrow<TonEstimateFeeJson>()

        if (!feeResponse.ok || feeResponse.error != null) {
            error("Can't calculate Fees: ${feeResponse.error ?: "code=${feeResponse.code}"}")
        }
        return feeResponse.result?.sourceFees?.totalFee()?.toBigInteger()
            ?: error("Can't calculate Fees: empty result")
    }

    override suspend fun getTsStatus(txHash: String): TonStatusResult =
        http
            .get("$BASE_URL/v3/transactionsByMessage") { parameter("msg_hash", txHash) }
            .bodyOrThrow<TonStatusResult>()

    override suspend fun getIncomingJettonTransfers(
        ownerAddress: String,
        startUtime: Long,
    ): List<TonJettonTransfer> =
        http
            .get("$BASE_URL/v3/jetton/transfers") {
                parameter("owner_address", ownerAddress)
                parameter("direction", "in")
                parameter("start_utime", startUtime)
                parameter("limit", SETTLEMENT_PAGE_LIMIT)
                parameter("sort", "desc")
            }
            .bodyOrThrow<JettonTransfersJson>()
            .jettonTransfers
            .map { transfer ->
                TonJettonTransfer(
                    senderOwner = transfer.source?.let { tonUserFriendlyAddress(it) ?: it },
                    jettonMaster = transfer.jettonMaster?.let { tonUserFriendlyAddress(it) ?: it },
                    amount = transfer.amount?.toBigIntegerOrNull(),
                )
            }

    override suspend fun getMaxIncomingTonValue(
        account: String,
        startUtime: Long,
        expectedSender: String,
    ): BigInteger =
        http
            .get("$BASE_URL/v3/transactions") {
                parameter("account", account)
                parameter("start_utime", startUtime)
                parameter("limit", SETTLEMENT_PAGE_LIMIT)
                parameter("sort", "desc")
            }
            .bodyOrThrow<TonTransactionsJson>()
            .transactions
            .mapNotNull { it.inMsg }
            .filter { (it.source?.let(::tonUserFriendlyAddress) ?: it.source) == expectedSender }
            .mapNotNull { it.value?.toBigIntegerOrNull() }
            .maxOrNull() ?: BigInteger.ZERO

    private companion object {
        /** TEP-64's decimals when a jetton's metadata omits the field. */
        const val DEFAULT_JETTON_DECIMALS = 9
        const val BASE_URL = "https://api.vultisig.com/ton"
        const val DUPLICATE_MESSAGE_MARKER = "duplicate message"
        // Bounds the settlement-scan pages (newest-first) so the genuine refund/fill transfer is
        // resolved deterministically rather than depending on toncenter's default page size.
        const val SETTLEMENT_PAGE_LIMIT = 100
        const val JETTON_WALLETS_PAGE_LIMIT = 100
        const val JETTON_WALLETS_MAX_PAGES = 20
        const val JETTON_REGISTRY_URL =
            "https://raw.githubusercontent.com/tonkeeper/ton-assets/main/jettons.json"
    }
}

@Serializable
internal data class JettonTransfersJson(
    @SerialName("jetton_transfers") val jettonTransfers: List<JettonTransferJson> = emptyList()
)

@Serializable
internal data class JettonTransferJson(
    @SerialName("source") val source: String? = null,
    @SerialName("jetton_master") val jettonMaster: String? = null,
    @SerialName("amount") val amount: String? = null,
)

@Serializable
internal data class TonTransactionsJson(
    @SerialName("transactions") val transactions: List<TonTransactionEntryJson> = emptyList()
)

@Serializable
internal data class TonTransactionEntryJson(@SerialName("in_msg") val inMsg: TonInMsgJson? = null)

@Serializable
internal data class TonInMsgJson(
    @SerialName("value") val value: String? = null,
    @SerialName("source") val source: String? = null,
)
