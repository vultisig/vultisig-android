package com.vultisig.wallet.data.usecases

import com.vultisig.wallet.data.api.chains.ton.JettonTokenInfoJson
import com.vultisig.wallet.data.api.chains.ton.TonApi
import com.vultisig.wallet.data.api.chains.ton.TonRegistryJettonJson
import com.vultisig.wallet.data.api.chains.ton.decimalsText
import com.vultisig.wallet.data.api.chains.ton.tonUserFriendlyAddress
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coin
import com.vultisig.wallet.data.models.Coins
import com.vultisig.wallet.data.utils.SimpleCache
import java.math.BigInteger
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.hours
import kotlin.time.TimeSource
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

/**
 * Auto-discovers the jettons a TON vault holds.
 *
 * Companion to [RippleTokenFinder] and [CardanoTokenFinder]: the chain-detail screen and the
 * background token-refresh worker both route through `TokenRepository.getTokensWithBalance`, which
 * delegates here for [Chain.Ton]. Every jetton wallet the vault owns with a positive balance is
 * listed through the `api.vultisig.com/ton` proxy, and a jetton is kept only when its master is in
 * the registry: the curated [Coins] TON jettons plus Tonkeeper's `ton-assets` list.
 *
 * Discovery is gated on the registry, like [RippleTokenFinder] and unlike [CardanoTokenFinder].
 * Anyone can deploy a jetton named `USDT` and airdrop it, so holding one is not evidence of a
 * genuine asset. Registry membership is the only check; a jetton outside it stays a manual add.
 * Mirrors iOS (vultisig/vultisig-ios#5374) and the SDK (vultisig/vultisig-sdk#2305).
 *
 * A curated jetton comes back as its catalog entry unchanged, so it keeps its ticker, decimals,
 * logo and `priceProviderID`; the indexer calls USDT `USD₮`. Any other registry jetton takes its
 * ticker, decimals and logo from the indexer's metadata, then from the registry entry. Most
 * registry entries publish no decimals, so 9, TEP-64's default, applies only when valid indexer
 * metadata omits them. With no valid metadata and no registry decimals (a jetton the indexer never
 * indexed can have 8 on chain), or with a value that is published but unreadable, the jetton is
 * dropped rather than shown at a guessed scale.
 *
 * The registry is fetched only when the vault holds a jetton outside the curated list, kept in
 * memory for an hour, and cached only after a successful fetch. When the fetch fails, the
 * curated jettons are still found.
 *
 * Network failures of the listing are logged and yield an empty list, matching the sibling
 * finders: a transient blip must not wipe tokens the vault already holds, and the next refresh
 * retries.
 */
interface TonJettonFinder {

    /**
     * @param address the vault's TON address.
     * @param savedCoins the TON coins the vault already holds, as they were saved. A TON address
     *   has several spellings (`EQ…`, `UQ…`, raw `0:hex`), and a jetton added by hand keeps the one
     *   that was pasted and the ticker it was given. A discovered jetton the vault already holds is
     *   returned with the saved ticker and spelling, so its `Coin.id` matches the saved coin: the
     *   refresh worker neither adds the jetton a second time nor swaps the saved coin for a
     *   renamed one.
     * @param disabledCoinIds the ids of the vault's turned-off coins. A held jetton that matches a
     *   turned-off TON coin by master is returned under exactly that coin's id (its saved ticker and
     *   spelling), so the refresh worker, which skips turned-off ids by exact match, keeps it off
     *   while the token picker can still list it to turn it back on.
     */
    suspend fun find(
        address: String,
        savedCoins: Collection<Coin> = emptyList(),
        disabledCoinIds: Set<String> = emptySet(),
    ): List<Coin>
}

internal class TonJettonFinderImpl
internal constructor(
    private val tonApi: TonApi,
    /**
     * The user-friendly bounceable (`EQ…`) spelling of a TON address, or null for one that will not
     * convert. A parameter because WalletCore's converter is a native call with no host-JVM binary.
     */
    private val toBounceable: (String) -> String?,
    timeSource: TimeSource,
) : TonJettonFinder {

    @Inject
    constructor(
        tonApi: TonApi,
        timeSource: TimeSource,
    ) : this(tonApi, ::tonUserFriendlyAddress, timeSource)

    /** The verified registry, keyed by the bounceable spelling of each master. */
    private val registryCache =
        SimpleCache<Unit, Map<String, TonRegistryJettonJson>>(REGISTRY_TTL, timeSource)

    /**
     * Guards [registryCache], which is not thread-safe, and coalesces concurrent fetches: the
     * worker and the chain screen can ask at the same time, and the list is about 1 MB.
     */
    private val registryLock = Mutex()

    /** The curated TON jettons, keyed by the bounceable spelling of their master. */
    private val curatedJettons: Map<String, Coin> by lazy {
        Coins.coins[Chain.Ton]
            .orEmpty()
            .filterNot { it.isNativeToken }
            .mapNotNull { coin -> toBounceable(coin.contractAddress)?.let { it to coin } }
            .toMap()
    }

    override suspend fun find(
        address: String,
        savedCoins: Collection<Coin>,
        disabledCoinIds: Set<String>,
    ): List<Coin> {
        val owner =
            toBounceable(address)
                ?: run {
                    Timber.w("TON jetton discovery skipped: the vault address does not convert")
                    return emptyList()
                }

        val listing =
            try {
                tonApi.getJettonWalletsByOwner(address)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "TON jetton wallet listing failed")
                return emptyList()
            }

        val held =
            listing.jettonWallets
                .mapNotNull { wallet ->
                    val balance = wallet.balance.toBigIntegerOrNull() ?: return@mapNotNull null
                    if (balance <= BigInteger.ZERO) return@mapNotNull null
                    // The proxy answers in upper-case raw `0:HEX` and the vault address is
                    // user-friendly, so both sides are compared in the bounceable spelling.
                    if (wallet.owner?.let(toBounceable) != owner) return@mapNotNull null
                    val master = toBounceable(wallet.jetton) ?: return@mapNotNull null
                    HeldJetton(master = master, rawMaster = wallet.jetton)
                }
                .distinctBy { it.master }
        if (held.isEmpty()) return emptyList()

        val registry =
            if (held.all { it.master in curatedJettons }) emptyMap() else verifiedRegistry()
        // The metadata keys are raw addresses; their case is not guaranteed to match the
        // `jetton` field's, so both are looked up lower-cased.
        val metadata = listing.metadata.mapKeys { it.key.lowercase() }
        val saved =
            savedCoins
                .filter { it.chain == Chain.Ton && it.contractAddress.isNotBlank() }
                .map { SavedTonToken(ticker = it.ticker, contractAddress = it.contractAddress) }
                .associateBy { toBounceable(it.contractAddress) ?: it.contractAddress }
        val disabled =
            disabledCoinIds
                .mapNotNull(::parseTonCoinId)
                .associateBy { toBounceable(it.contractAddress) ?: it.contractAddress }

        return held.mapNotNull { jetton ->
            val coin =
                curatedJettons[jetton.master]
                    ?: registry[jetton.master]?.let { entry ->
                        val info =
                            metadata[jetton.rawMaster.lowercase()]?.tokenInfo?.firstOrNull {
                                it.valid
                            }
                        newCoin(master = jetton.master, entry = entry, info = info)
                    }
                    ?: return@mapNotNull null
            // A held or turned-off jetton keeps the identity it was stored under, so the refresh
            // worker matches it by id rather than deleting the stored coin to add a renamed one.
            val stored = saved[jetton.master] ?: disabled[jetton.master]
            if (stored == null) {
                coin
            } else {
                coin.copy(ticker = stored.ticker, contractAddress = stored.contractAddress)
            }
        }
    }

    /**
     * The ticker and contract spelling of a TON jetton's `Coin.id` (`<ticker>-Ton-<contract>`), or
     * null for any other id. An id this can't split cleanly yields a contract that will not convert
     * and so matches no held jetton: nothing is kept off by mistake.
     */
    private fun parseTonCoinId(id: String): SavedTonToken? {
        val ticker = id.substringBefore(TON_COIN_ID_SEPARATOR, missingDelimiterValue = "")
        val contract = id.substringAfter(TON_COIN_ID_SEPARATOR, missingDelimiterValue = "")
        if (ticker.isEmpty() || contract.isEmpty()) return null
        return SavedTonToken(ticker = ticker, contractAddress = contract)
    }

    private suspend fun verifiedRegistry(): Map<String, TonRegistryJettonJson> =
        registryLock.withLock {
            registryCache.get(Unit)
                ?: fetchRegistry()?.also { registryCache.put(Unit, it) }
                ?: emptyMap()
        }

    /** The registry keyed by bounceable master, or null when it could not be read. */
    private suspend fun fetchRegistry(): Map<String, TonRegistryJettonJson>? {
        val entries =
            try {
                tonApi.getJettonRegistry()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "TON jetton registry fetch failed")
                return null
            }
        val registry =
            entries
                .mapNotNull { entry ->
                    entry.address?.let(toBounceable)?.let { master -> master to entry }
                }
                .toMap()
        if (registry.isEmpty()) {
            // An empty list is not a registry; caching it would turn discovery off for an hour.
            Timber.w("TON jetton registry came back empty")
            return null
        }
        return registry
    }

    private fun newCoin(
        master: String,
        entry: TonRegistryJettonJson,
        info: JettonTokenInfoJson?,
    ): Coin? {
        val ticker = info?.symbol.nonBlank() ?: entry.symbol.nonBlank() ?: return null
        val rawDecimals = info?.extra?.decimals.decimalsText() ?: entry.decimals.decimalsText()
        val decimals =
            when {
                rawDecimals != null ->
                    rawDecimals.toIntOrNull()?.takeIf { it in 0..MAX_JETTON_DECIMALS }
                // Only metadata that was read can be said to omit the field.
                info != null -> DEFAULT_JETTON_DECIMALS
                else -> null
            } ?: return null
        return Coin(
            chain = Chain.Ton,
            ticker = ticker,
            name = info?.name.nonBlank() ?: entry.name.nonBlank().orEmpty(),
            logo = info?.image.nonBlank() ?: entry.image.nonBlank().orEmpty(),
            address = "",
            decimal = decimals,
            hexPublicKey = "",
            // TON has no CoinGecko asset platform, so a jetton outside the curated list stays
            // unpriced, like a hand-added one. The registry's `coingecko` field is a web URL, not
            // an id, and must not be used here.
            priceProviderID = "",
            // TON coin ids include the contract address, so a discovered jetton is stored in the
            // bounceable `EQ…` spelling the curated list uses (unless the vault already holds it
            // in another spelling; see `savedCoins`).
            contractAddress = master,
            isNativeToken = false,
        )
    }

    private fun String?.nonBlank(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * A held jetton: [master] in the bounceable spelling everything is compared in, and
     * [rawMaster] as the listing spelled it, which is the key of its `metadata` entry.
     */
    private data class HeldJetton(val master: String, val rawMaster: String)

    private data class SavedTonToken(val ticker: String, val contractAddress: String)

    private companion object {
        val REGISTRY_TTL = 1.hours

        /** Joins ticker and contract in a TON jetton's contract-qualified `Coin.id`. */
        val TON_COIN_ID_SEPARATOR = "-${Chain.Ton.id}-"

        /** TEP-64's decimals when a jetton's metadata omits the field. */
        const val DEFAULT_JETTON_DECIMALS = 9

        /** TEP-64 declares decimals a uint8. */
        const val MAX_JETTON_DECIMALS = 255
    }
}
