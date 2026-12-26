package com.vultisig.wallet.data.usecases

import com.vultisig.wallet.data.api.chains.ton.TonApi
import com.vultisig.wallet.data.api.chains.ton.TonApiJettonPreviewJson
import com.vultisig.wallet.data.api.chains.ton.tonUserFriendlyAddress
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coin
import com.vultisig.wallet.data.models.Coins
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import timber.log.Timber

/**
 * Finds positively held TON jettons from TonAPI's account listing. The catalog supplies curated
 * metadata; other masters must be on TonAPI's whitelist and publish usable raw-unit decimals.
 * Scaled UI jettons are excluded because the app displays and sends raw units.
 */
interface TonJettonFinder {

    /**
     * @param address the vault's TON address.
     * @param savedCoins the TON coins the vault already holds, as they were saved. A TON address
     *   has several spellings (`EQ…`, `UQ…`, raw `0:hex`), and a jetton added by hand keeps the one
     *   that was pasted and the ticker it was given. A discovered jetton the vault already holds is
     *   returned with the saved ticker and spelling, so its `Coin.id` matches the saved coin: the
     *   refresh worker neither adds the jetton a second time nor swaps the saved coin for a renamed
     *   one.
     * @param disabledCoinIds the ids of the vault's turned-off coins. A held jetton that matches a
     *   turned-off TON coin by master is returned under exactly that coin's id (its saved ticker
     *   and spelling), so the refresh worker, which skips turned-off ids by exact match, keeps it
     *   off while the token picker can still list it to turn it back on.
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
) : TonJettonFinder {

    @Inject constructor(tonApi: TonApi) : this(tonApi, ::tonUserFriendlyAddress)

    /** The curated TON jettons, keyed by the bounceable spelling of their master. */
    private val curatedJettons: Map<String, Coin> by lazy {
        Coins.coins[Chain.Ton].orEmpty()
            .filterNot { it.isNativeToken }
            .mapNotNull { coin -> toBounceable(coin.contractAddress)?.let { it to coin } }
            .toMap()
    }

    override suspend fun find(
        address: String,
        savedCoins: Collection<Coin>,
        disabledCoinIds: Set<String>,
    ): List<Coin> {
        val owner = toBounceable(address) ?: return emptyList()
        val listing =
            try {
                tonApi.getAccountJettons(owner)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "TON jetton balance listing failed")
                return emptyList()
            }

        val saved =
            savedCoins
                .filter { it.chain == Chain.Ton && it.contractAddress.isNotBlank() }
                .map { SavedTonToken(ticker = it.ticker, contractAddress = it.contractAddress) }
                .associateBy { toBounceable(it.contractAddress) ?: it.contractAddress }
        val disabled =
            disabledCoinIds.mapNotNull(::parseTonCoinId).associateBy {
                toBounceable(it.contractAddress) ?: it.contractAddress
            }

        return listing
            .mapNotNull { holding ->
                val jetton = holding.jetton
                if (holding.balance.toBigIntegerOrNull()?.signum() != 1 || jetton.usesScaledUi) {
                    return@mapNotNull null
                }
                val master = toBounceable(jetton.address) ?: return@mapNotNull null
                val coin = curatedJettons[master] ?: jetton.toCoin(master) ?: return@mapNotNull null
                val stored = saved[master] ?: disabled[master]
                val resolved =
                    stored?.let {
                        coin.copy(ticker = it.ticker, contractAddress = it.contractAddress)
                    } ?: coin
                master to resolved
            }
            .distinctBy { it.first }
            .map { it.second }
    }

    /**
     * The ticker and contract spelling of a TON jetton's `Coin.id` (`<ticker>-Ton-<contract>`), or
     * null for any other id. An id this can't split cleanly yields a contract that will not convert
     * and so matches no held jetton: nothing is kept off by mistake.
     */
    private fun parseTonCoinId(id: String): SavedTonToken? {
        val ticker = id.substringBeforeLast(TON_COIN_ID_SEPARATOR, missingDelimiterValue = "")
        val contract = id.substringAfterLast(TON_COIN_ID_SEPARATOR, missingDelimiterValue = "")
        if (ticker.isEmpty() || contract.isEmpty()) return null
        return SavedTonToken(ticker = ticker, contractAddress = contract)
    }

    private fun TonApiJettonPreviewJson.toCoin(master: String): Coin? {
        if (!isWhitelisted) return null
        val ticker = ticker ?: return null
        val decimals = rawUnitDecimals ?: return null
        return Coin(
            chain = Chain.Ton,
            ticker = ticker,
            name = name?.trim().orEmpty(),
            logo = image?.trim().orEmpty(),
            address = "",
            decimal = decimals,
            hexPublicKey = "",
            priceProviderID = "",
            contractAddress = master,
            isNativeToken = false,
        )
    }

    private data class SavedTonToken(val ticker: String, val contractAddress: String)

    private companion object {
        val TON_COIN_ID_SEPARATOR = "-${Chain.Ton.id}-"
    }
}
