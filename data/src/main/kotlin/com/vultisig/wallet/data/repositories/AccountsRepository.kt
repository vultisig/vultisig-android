@file:OptIn(ExperimentalCoroutinesApi::class)

package com.vultisig.wallet.data.repositories

import com.vultisig.wallet.data.api.models.thorchain.MergeAccount
import com.vultisig.wallet.data.blockchain.solana.kamino.KaminoVaultRegistry
import com.vultisig.wallet.data.blockchain.solana.kamino.coin
import com.vultisig.wallet.data.crypto.QbtcHelper
import com.vultisig.wallet.data.mappers.ChainAndTokens
import com.vultisig.wallet.data.mappers.ChainAndTokensToAddressMapper
import com.vultisig.wallet.data.models.Account
import com.vultisig.wallet.data.models.Address
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coin
import com.vultisig.wallet.data.models.Coins
import com.vultisig.wallet.data.models.FiatValue
import com.vultisig.wallet.data.models.TokenBalance
import com.vultisig.wallet.data.models.TokenStandard
import com.vultisig.wallet.data.models.TokenValue
import com.vultisig.wallet.data.models.Vault
import com.vultisig.wallet.data.models.isDeFiSupported
import com.vultisig.wallet.data.models.isMldsa65PublicKey
import com.vultisig.wallet.data.models.settings.AppCurrency
import java.math.BigDecimal
import java.math.BigInteger
import javax.inject.Inject
import kotlin.collections.component1
import kotlin.collections.component2
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.supervisorScope
import timber.log.Timber

/**
 * Progressive result of a balance load: [addresses] is the latest snapshot and [isComplete] is true
 * only on the terminal emission, once every chain has resolved (or failed). Lets callers that care
 * about the load lifecycle — e.g. the pull-to-refresh spinner — know when the refresh is done,
 * which a plain `Flow<List<Address>>` cannot express because the stream stays open.
 */
data class AddressBalancesUpdate(val addresses: List<Address>, val isComplete: Boolean)

interface AccountsRepository {
    fun loadAddresses(vaultId: String): Flow<List<Address>>

    /**
     * Same per-chain streaming load as [loadAddresses] but each emission also carries whether the
     * whole load has finished. [loadAddresses] is implemented on top of this, dropping the terminal
     * completion emission since it only repeats the last snapshot.
     */
    fun loadAddressBalances(vaultId: String): Flow<AddressBalancesUpdate>

    fun loadCachedAddresses(vaultId: String): Flow<List<Address>>

    fun loadAddress(vaultId: String, chain: Chain): Flow<Address>

    fun loadCachedAddress(vaultId: String, chain: Chain): Flow<Address>

    suspend fun loadAccount(vaultId: String, token: Coin): Account

    suspend fun fetchMergeBalance(chain: Chain, vaultId: String): List<MergeAccount>

    suspend fun loadDeFiAddresses(vaultId: String, isRefresh: Boolean): Flow<List<Address>>
}

internal class AccountsRepositoryImpl
@Inject
constructor(
    private val vaultRepository: VaultRepository,
    private val balanceRepository: BalanceRepository,
    private val tokenPriceRepository: TokenPriceRepository,
    private val chainAndTokensToAddressMapper: ChainAndTokensToAddressMapper,
    private val splTokenRepository: SplTokenRepository,
) : AccountsRepository {

    private suspend fun getVault(vaultId: String): Vault =
        checkNotNull(vaultRepository.get(vaultId)) { "No vault with id $vaultId" }

    private fun getVaultAsFlow(vaultId: String): Flow<Vault> =
        vaultRepository.getAsFlow(vaultId).filterNotNull()

    // Drop the terminal completion emission for plain List consumers: it only repeats the last
    // per-chain snapshot, so re-rendering it would be redundant. Lifecycle-aware callers use
    // loadAddressBalances instead.
    override fun loadAddresses(vaultId: String): Flow<List<Address>> =
        loadAddressBalances(vaultId).filter { !it.isComplete }.map { it.addresses }

    override fun loadAddressBalances(vaultId: String): Flow<AddressBalancesUpdate> =
        buildCacheAddresses(vaultId).flatMapLatest { (vaultCoins, addresses) ->
            channelFlow {
                supervisorScope {
                    // Position receipts ride along: no vault necessarily carries one, so this
                    // refresh — the only ungated one — is all that keeps the row they are valued
                    // from warm. loadDeFiAddresses refreshes them too, but only on an explicit
                    // reload, and its cached emission reads that row, so a cold start would
                    // otherwise value a funded position at $0.00.
                    val loadPrices = async {
                        tokenPriceRepository.refresh(vaultCoins + injectedReceiptsFor(vaultCoins))
                    }

                    // Always emit the last-known DB snapshot first so the UI shows cached
                    // balances immediately instead of empty rows — including on refresh
                    // (e.g. right after adding a chain).
                    addresses.fetchAccountFromDb()
                    send(AddressBalancesUpdate(addresses.toList(), isComplete = false))

                    addresses
                        .mapIndexed { index, account ->
                            async {
                                try {
                                    val address = account.address

                                    // Don't gate balances on the price refresh: prices come from an
                                    // in-memory StateFlow that resolves instantly (cached/zero), so
                                    // awaiting the refresh here only delayed balances for chains
                                    // that need no pricing. Fiat is recomputed below once prices
                                    // land. (Desktop decouples these the same way.)
                                    val newAccounts =
                                        if (account.chain.standard == TokenStandard.EVM) {
                                            // One Multicall3 round-trip per (chain, address) for
                                            // all balances, instead of N+1 eth_calls fanned out
                                            // per token. Falls back per-token inside the repo on
                                            // chains without a canonical Multicall3.
                                            val balancesAndPrices =
                                                balanceRepository.getEvmTokenBalancesAndPrices(
                                                    address,
                                                    account.accounts.map { it.token },
                                                )
                                            account.accounts.map { acc ->
                                                balancesAndPrices[acc.token.id]?.let { balance ->
                                                    acc.applyBalance(
                                                        balance.tokenBalance,
                                                        balance.price,
                                                    )
                                                } ?: acc
                                            }
                                        } else {
                                            supervisorScope {
                                                account.accounts
                                                    .map {
                                                        async {
                                                            val balance =
                                                                balanceRepository
                                                                    .getTokenBalanceAndPrice(
                                                                        address,
                                                                        it.token,
                                                                    )
                                                                    .first()

                                                            it.applyBalance(
                                                                balance.tokenBalance,
                                                                balance.price,
                                                            )
                                                        }
                                                    }
                                                    .awaitAll()
                                            }
                                        }

                                    addresses[index] = account.copy(accounts = newAccounts)
                                    // Stream each chain's balance as soon as it resolves rather
                                    // than waiting for every chain to finish (Windows streams the
                                    // same way; iOS instead batches all balances and applies them
                                    // at once). Emit a snapshot copy because other chains may still
                                    // be mutating the backing list in parallel.
                                    send(
                                        AddressBalancesUpdate(
                                            addresses.toList(),
                                            isComplete = false,
                                        )
                                    )
                                } catch (e: Exception) {
                                    if (e is kotlinx.coroutines.CancellationException) throw e
                                    Timber.e(e)
                                    // ignore
                                }
                            }
                        }
                        .awaitAll()

                    // Balances are already streamed; now wait for the price refresh and recompute
                    // fiat from the freshly persisted prices. On a warm start the StateFlow already
                    // held prices, so the per-chain emissions were already correct and this is a
                    // no-op confirmation; only a cold start (empty StateFlow) updates fiat here.
                    // Guard both the price await and the cache recompute: a failure in either must
                    // not skip the terminal emission below, or the UI's refresh spinner would hang
                    // (it only stops on isComplete). On failure we keep the already-streamed
                    // balances with their last-known fiat.
                    try {
                        loadPrices.await()
                        addresses.recomputeFiatFromFreshPrices()
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        Timber.e(
                            e,
                            "Price refresh/fiat recompute failed; emitting last-known balances",
                        )
                    }

                    // Terminal emission: every chain has resolved (or failed). Carries the final
                    // snapshot and flags completion so the UI can stop the refresh spinner.
                    send(AddressBalancesUpdate(addresses.toList(), isComplete = true))
                }
                awaitClose()
            }
        }

    override fun loadCachedAddresses(vaultId: String): Flow<List<Address>> =
        buildCacheAddresses(vaultId).flatMapLatest { cachedAddress ->
            flow {
                val addresses = cachedAddress.addresses
                addresses.fetchAccountFromDb()
                emit(addresses)
            }
        }

    private fun buildCacheAddresses(vaultId: String): Flow<CachedAddresses> =
        getVaultAsFlow(vaultId)
            // Settle a drifted Solana row and a stale QBTC row before the vault is observed: no
            // snapshot then reads a counterfeit's balance under a curated ticker or a balance at
            // an address the chain no longer knows, and the writes cannot re-trigger the
            // observation they precede.
            .onStart {
                vaultRepository.get(vaultId)?.let {
                    repairCuratedSplCoins(it)
                    repairQbtcCoins(it)
                }
            }
            .map { vault ->
                val vaultCoins = vault.coins

                val coins = vaultCoins.groupBy { it.chain }
                val addresses =
                    coins.mapNotNullTo(mutableListOf()) { (chain, tokens) ->
                        chainAndTokensToAddressMapper.map(ChainAndTokens(chain, tokens))
                    }

                CachedAddresses(vaultCoins = vaultCoins, addresses = addresses)
            }

    private suspend fun MutableList<Address>.fetchAccountFromDb() {
        val balances =
            balanceRepository.getCachedTokenBalances(
                this.map { adr -> adr.address },
                this.flatMap { adr -> adr.accounts.map { it.token } },
            )

        mapIndexed { index, account ->
            val newAccounts =
                account.accounts.map { acc ->
                    val balance =
                        balances.firstOrNull {
                            it.address == account.address && it.coinId == acc.token.id
                        }
                    if (balance != null) {
                        acc.applyBalance(balance.tokenBalance)
                    } else {
                        acc
                    }
                }
            this@fetchAccountFromDb[index] = account.copy(accounts = newAccounts)
        }
    }

    /**
     * Recomputes each account's fiat value and unit price from the now-refreshed prices, reusing
     * the Room-backed [BalanceRepository.getCachedTokenBalanceAndPrice] read (the freshly fetched
     * balance was already persisted there, and so is the fresh price) so no extra network calls are
     * made. Accounts with no cached balance (e.g. a brand-new coin whose network fetch failed) are
     * left untouched so a streamed value is never overwritten with null.
     */
    private suspend fun MutableList<Address>.recomputeFiatFromFreshPrices() {
        forEachIndexed { index, account ->
            val newAccounts =
                account.accounts.map { acc ->
                    val balance =
                        balanceRepository.getCachedTokenBalanceAndPrice(account.address, acc.token)
                    if (balance.tokenBalance.tokenValue != null) {
                        acc.applyBalance(balance.tokenBalance, balance.price)
                    } else {
                        acc
                    }
                }
            this[index] = account.copy(accounts = newAccounts)
        }
    }

    /**
     * Discovers the SPL tokens a vault that only carries SOL holds, persisting and returning each.
     *
     * A Solana [Coin.id] is `ticker-chain`, and a mint's symbol is whatever its minter chose, so a
     * counterfeit airdropped next to the real token reports the same ticker and collapses to the
     * same id. Each id is claimed once: the coin table keys on it (a second insert would REPLACE
     * the first row) and so does every list that renders these accounts (a repeated key crashes the
     * list on scroll). A mint the catalogue does not know may not take an id the catalogue owns:
     * held alone, it would be persisted and shown as the curated token it names, so it is not
     * listed at all — the same line the extension draws by discovering only verified mints.
     */
    private suspend fun getSPLCoins(solanaCoins: List<Coin>, vault: Vault): List<Coin> {
        if (solanaCoins.any { !it.isNativeToken }) return emptyList()
        val solanaAddress = solanaCoins.firstOrNull()?.address ?: return emptyList()
        val splTokens = splTokenRepository.getTokens(solanaAddress, vault)
        val disabledCoinIds = vaultRepository.getDisabledCoinIds(vaultId = vault.id)
        val claimedIds = (solanaCoins.map { it.id } + disabledCoinIds).toMutableSet()
        val newSPLTokens = mutableListOf<Coin>()
        for (spl in splTokens) {
            if (!spl.isCurated() && spl.id in curatedSolanaById) continue
            if (!claimedIds.add(spl.id)) continue
            vaultRepository.addTokenToVault(vault.id, spl)
            newSPLTokens += spl
        }
        return newSPLTokens
    }

    private fun Coin.isCurated(): Boolean =
        Coins.findCuratedByContract(chain, contractAddress) != null

    private val curatedSolanaById: Map<String, Coin> = Coins.Solana.all.associateBy { it.id }

    /**
     * Swaps each Solana row of [vault] persisted under a curated id but with another mint's
     * contract for the curated coin, returning the vault's Solana coins as they now stand.
     *
     * Before [getSPLCoins] claimed each id once, a counterfeit discovered alongside the real token
     * could win its id: both were inserted in one pass and the coin table kept whichever the RPC
     * listed last. The row reads as the curated token everywhere — ticker, logo, id — while its
     * balance and any send target are the counterfeit's mint, and discovery never revisits a vault
     * that already holds an SPL token, so nothing else would ever correct it. The catalogue is
     * ground truth for the ids it owns, so the row is swapped atomically for the curated coin; a
     * row under an id the catalogue does not own has no ground truth and is left as it is.
     *
     * A vault without drift performs no writes, so this runs ahead of every load instead of being
     * tracked as a one-shot.
     */
    private suspend fun repairCuratedSplCoins(vault: Vault): List<Coin> =
        vault.coins
            .filter { it.chain == Chain.Solana }
            .map { coin ->
                val curated = curatedSolanaById[coin.id]
                if (
                    coin.isNativeToken ||
                        curated == null ||
                        curated.contractAddress == coin.contractAddress
                ) {
                    return@map coin
                }
                val corrected =
                    curated.copy(address = coin.address, hexPublicKey = coin.hexPublicKey)
                vaultRepository.replaceTokenInVault(vault.id, coin, corrected)
                corrected
            }

    /**
     * Rewrites each QBTC row of [vault] whose address or key is not what its ML-DSA-65 key derives
     * to, returning the vault's QBTC coins as they now stand.
     *
     * The address rule changed from RIPEMD160(SHA256(pubkey)) to SHA256(pubkey)[:20], and the row
     * is written only at keygen, re-key and import. A vault stored before the change keeps its
     * stale row otherwise: balances would be read at, and sends built from, an address the chain
     * does not know for the vault's key. The row's id carries no address, so re-adding it REPLACEs
     * the stored row, as the re-key path does. A vault without an ML-DSA-65 key has nothing to
     * derive from and keeps its row until it re-keys.
     *
     * A vault without a stale row performs no writes, so this runs ahead of every load.
     */
    private suspend fun repairQbtcCoins(vault: Vault): List<Coin> {
        val qbtcCoins = vault.coins.filter { it.chain == Chain.Qbtc }
        val pubKey = vault.pubKeyMLDSA
        if (qbtcCoins.isEmpty() || !isMldsa65PublicKey(pubKey)) return qbtcCoins
        val address = QbtcHelper.deriveAddress(pubKey)
        return qbtcCoins.map { coin ->
            if (coin.address == address && coin.hexPublicKey == pubKey) return@map coin
            val corrected = coin.copy(address = address, hexPublicKey = pubKey)
            vaultRepository.addTokenToVault(vault.id, corrected)
            corrected
        }
    }

    override fun loadAddress(vaultId: String, chain: Chain): Flow<Address> =
        flow {
                val vault = getVault(vaultId)
                val coins =
                    when (chain) {
                        Chain.Solana -> repairCuratedSplCoins(vault)
                        Chain.Qbtc -> repairQbtcCoins(vault)
                        else -> vault.coins.filter { it.chain == chain }
                    }

                var account =
                    chainAndTokensToAddressMapper.map(ChainAndTokens(chain, coins)) ?: return@flow

                emit(account)

                val updatedCoins =
                    if (chain == Chain.Solana) coins + getSPLCoins(coins, vault) else coins

                account =
                    chainAndTokensToAddressMapper.map(ChainAndTokens(chain, updatedCoins))
                        ?: return@flow

                emit(account)

                emitCachedAddress(account)

                coroutineScope {
                    // Fetch the network balance in parallel with the price refresh instead of
                    // gating it behind the refresh; emitRefreshAddress already shows the balance
                    // using whatever price the StateFlow currently holds. The refresh is caught
                    // inside the async: an uncaught failure here would cancel this coroutineScope
                    // and propagate out (catching await() alone is not enough), failing the flow.
                    val loadPrices = async {
                        try {
                            tokenPriceRepository.refresh(updatedCoins)
                        } catch (e: Exception) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            Timber.e(e, "Price refresh failed for %s", chain.id)
                        }
                    }

                    emitRefreshAddress(account)

                    loadPrices.await()

                    // Re-emit from the cache so fiat reflects the freshly persisted balance and
                    // price (no extra network call). On a warm start this just confirms the values
                    // emitRefreshAddress already produced.
                    emitCachedAddress(account)
                }
            }
            .map { it.distinctAccounts() }

    override fun loadCachedAddress(vaultId: String, chain: Chain): Flow<Address> =
        flow {
                val vault = getVault(vaultId)
                val coins = vault.coins.filter { it.chain == chain }

                val account =
                    chainAndTokensToAddressMapper.map(ChainAndTokens(chain, coins)) ?: return@flow
                emitCachedAddress(account)
            }
            .map { it.distinctAccounts() }

    private suspend fun FlowCollector<Address>.emitRefreshAddress(address: Address) {
        val tokenAddress = address.address
        emit(
            address.copy(
                accounts =
                    address.accounts.map {
                        // Isolate per-token failures: one token's failed balance read (e.g. an EVM
                        // getBalance that now throws instead of returning a fake 0, #5308) must not
                        // drop the whole emission and leave every sibling on this chain
                        // unrefreshed.
                        // On failure fall back to the cached value for just that token, matching
                        // the
                        // batch path's per-token isolation.
                        val balance =
                            try {
                                balanceRepository
                                    .getTokenBalanceAndPrice(tokenAddress, it.token)
                                    .first()
                            } catch (e: Exception) {
                                if (e is kotlinx.coroutines.CancellationException) throw e
                                Timber.e(e)
                                balanceRepository.getCachedTokenBalanceAndPrice(
                                    tokenAddress,
                                    it.token,
                                )
                            }

                        it.applyBalance(balance.tokenBalance, balance.price)
                    }
            )
        )
    }

    private suspend fun FlowCollector<Address>.emitCachedAddress(address: Address) {

        val tokenAddress = address.address

        emit(
            address.copy(
                accounts =
                    address.accounts.map {
                        val balance =
                            balanceRepository.getCachedTokenBalanceAndPrice(tokenAddress, it.token)

                        it.applyBalance(balance.tokenBalance, balance.price)
                    }
            )
        )
    }

    override suspend fun fetchMergeBalance(chain: Chain, vaultId: String): List<MergeAccount> {
        if (chain == Chain.ThorChain) {
            val address =
                vaultRepository.get(vaultId)?.coins?.firstOrNull { it.chain == chain }?.address
                    ?: return emptyList()

            return runCatching { balanceRepository.getMergeTokenValue(address, chain) }.getOrNull()
                ?: emptyList()
        }
        return emptyList()
    }

    override suspend fun loadDeFiAddresses(
        vaultId: String,
        isRefresh: Boolean,
    ): Flow<List<Address>> = channelFlow {
        val vault = getVault(vaultId)
        val defiCoins = vault.coins.filter { it.isValidForDeFi() }.distinctBy { it.id.lowercase() }

        val groupedDefiCoins = defiCoins.groupBy { it.chain }
        val positionOnlyTokensByChain =
            groupedDefiCoins.mapValues { (chain, tokens) -> positionOnlyTokens(chain, tokens) }
        val coins =
            groupedDefiCoins.mapValues { (chain, tokens) ->
                tokens + defiOnlyTokens(chain, tokens) + positionOnlyTokensByChain[chain].orEmpty()
            }
        val positionOnlyIds =
            positionOnlyTokensByChain.values.flatten().mapTo(mutableSetOf()) { it.id.lowercase() }

        // Price the injected tokens too: a price is cached under its own coin's token id, and that
        // is the row the cached path reads, so leaving them out would keep valuing a resolved
        // position at $0.00.
        val loadPrices =
            if (isRefresh) {
                async { tokenPriceRepository.refresh(coins.values.flatten()) }
            } else {
                null
            }

        val addresses =
            coins.mapNotNullTo(mutableListOf()) { (chain, tokens) ->
                chainAndTokensToAddressMapper
                    .map(ChainAndTokens(chain, tokens))
                    ?.markPositionOnly(positionOnlyIds)
            }

        // emit cached
        try {
            val defiChainNativeCoins =
                listOf(
                    Chain.ThorChain to Coins.ThorChain.RUNE,
                    Chain.Ethereum to Coins.Ethereum.ETH,
                    Chain.MayaChain to Coins.MayaChain.CACAO,
                    Chain.Tron to Coins.Tron.TRX,
                    Chain.Terra to Coins.Terra.LUNA,
                    Chain.TerraClassic to Coins.TerraClassic.LUNC,
                    Chain.Qbtc to Coins.Qbtc.QBTC,
                    Chain.Ton to Coins.Ton.TON,
                    Chain.Solana to Coins.Solana.SOL,
                )

            val addressesByChain = addresses.associateBy { it.chain }
            // Kept per chain: a cached balance carries only its ticker, and the same ticker is a
            // different asset on each of them. Pooled into one map, the funded Circle deposit
            // reported as Ethereum USDC also matched the Solana and Tron USDC accounts below, so
            // the one deposit was counted once per chain in the DeFi total.
            val cacheBalancesByChain =
                defiChainNativeCoins.associate { (chain, nativeCoin) ->
                    chain to
                        (addressesByChain[chain]?.let { address ->
                            balanceRepository.getDeFiCachedTokeBalanceAndPrice(
                                address = address.address,
                                coin = nativeCoin,
                                vaultId = vaultId,
                            )
                        } ?: emptyList())
                }

            if (cacheBalancesByChain.values.any { it.isNotEmpty() }) {
                // Zero-fill in the currency the resolved balances came back in, not a hardcoded
                // USD. calculateAccountsPartialFiatValue labels a total with the currency of the
                // last value it summed, so one unmatched account — and the per-chain lookup above
                // leaves plenty — was enough to render a EUR portfolio with a dollar sign. The
                // network emission below never had the problem: every value there is stamped with
                // the app currency.
                val cachedCurrency =
                    cacheBalancesByChain.values.asSequence().flatten().firstNotNullOfOrNull {
                        it.tokenBalance.fiatValue?.currency
                    } ?: AppCurrency.USD.ticker

                val cachedAddresses =
                    addresses.map { address ->
                        val balancesByTicker =
                            cacheBalancesByChain[address.chain]
                                ?.associateBy { balance ->
                                    balance.tokenBalance.tokenValue?.unit?.lowercase()
                                }
                                .orEmpty()

                        val updatedAccounts =
                            address.accounts.map { account ->
                                val cachedBalance =
                                    balancesByTicker[account.token.ticker.lowercase()]
                                if (cachedBalance != null) {
                                    account.applyBalance(
                                        cachedBalance.tokenBalance,
                                        cachedBalance.price,
                                    )
                                } else {
                                    account.copy(
                                        tokenValue =
                                            TokenValue(
                                                value = BigInteger.ZERO,
                                                unit = account.token.ticker,
                                                decimals = account.token.decimal,
                                            ),
                                        fiatValue =
                                            FiatValue(
                                                value = BigDecimal.ZERO,
                                                currency = cachedCurrency,
                                            ),
                                        price = null,
                                    )
                                }
                            }
                        val canBeDeFiProvider = address.chain.isDeFiSupported

                        address.copy(
                            accounts =
                                updatedAccounts.dropUnfundedDefiOnly().dropUnfundedPositionOnly(),
                            isDefiProvider = canBeDeFiProvider,
                        )
                    }

                send(cachedAddresses)
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Timber.e(e, "Failed to load cached DeFi balances")
        }

        if (!isRefresh) {
            return@channelFlow
        }

        loadPrices?.await()

        // emit network
        val updated =
            addresses
                .map { account ->
                    async {
                        try {
                            val address = account.address
                            val newAccounts =
                                account.accounts
                                    .map {
                                        async {
                                            val balance =
                                                balanceRepository
                                                    .getDefiTokenBalanceAndPrice(
                                                        address = address,
                                                        coin = it.token,
                                                        vaultId = vaultId,
                                                    )
                                                    .first()

                                            it.applyBalance(balance.tokenBalance, balance.price)
                                        }
                                    }
                                    .awaitAll()
                            val canBeDeFiProvider = account.chain.isDeFiSupported

                            account.copy(
                                accounts =
                                    newAccounts.dropUnfundedDefiOnly().dropUnfundedPositionOnly(),
                                isDefiProvider = canBeDeFiProvider,
                            )
                        } catch (e: Exception) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            Timber.e(e)
                            null
                        }
                    }
                }
                .awaitAll()
                .filterNotNull()

        send(updated)
    }

    override suspend fun loadAccount(vaultId: String, token: Coin): Account = coroutineScope {
        val vault = getVault(vaultId)
        val chain = token.chain
        val vaultCoins = vault.coins.filter { it.chain == chain }
        val nativeCoin =
            vaultCoins.find { it.isNativeToken } ?: error("Missing native token for chain: $chain")

        val (coins, updatedToken) =
            if (token.isNativeToken) {
                listOf(nativeCoin) to nativeCoin
            } else {
                val updatedCoin = vaultCoins.firstOrNull { it.id.equals(token.id, true) } ?: token
                listOf(nativeCoin, updatedCoin) to updatedCoin
            }

        val finalAccount =
            chainAndTokensToAddressMapper.map(ChainAndTokens(chain, coins))
                ?: error("Failed to map address for chain: $chain with coins: $coins")

        // Refresh prices and fetch the balance concurrently (wall-clock max of the two, not the
        // sum) instead of awaiting prices first. The balance fetch persists the value to the Room
        // cache, so once prices land we recompute fiat from the cache without a second network
        // call.
        val loadPrices = async {
            try {
                tokenPriceRepository.refresh(coins)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Timber.e(e, "Failed to refresh token prices for chain: %s", chain)
            }
        }

        val accountToUpdate =
            finalAccount.accounts.firstOrNull { it.token.id == updatedToken.id }
                ?: error("Account for token ${updatedToken.id} not found in mapped address")

        // A live read now propagates a failed RPC read instead of a fake 0 (#5308). Isolate it here
        // so loadAccount doesn't throw on a transient failure — fall back to the cached value, same
        // as the batch/emitRefreshAddress paths. Otherwise the single-token callers (e.g. the swap
        // token selector) would swallow the throw and silently drop the user's selection.
        val balance =
            try {
                balanceRepository
                    .getTokenBalanceAndPrice(finalAccount.address, updatedToken)
                    .first()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Timber.e(e, "Failed to fetch balance for token %s, using cached", updatedToken.id)
                balanceRepository.getCachedTokenBalanceAndPrice(finalAccount.address, updatedToken)
            }

        loadPrices.await()

        val refreshed =
            balanceRepository.getCachedTokenBalanceAndPrice(finalAccount.address, updatedToken)
        if (refreshed.tokenBalance.tokenValue != null) {
            accountToUpdate.applyBalance(refreshed.tokenBalance, refreshed.price)
        } else {
            accountToUpdate.applyBalance(balance.tokenBalance, balance.price)
        }
    }

    private fun Account.applyBalance(balance: TokenBalance): Account =
        copy(
            tokenValue = balance.tokenValue,
            fiatValue = balance.fiatValue,
            defiPositionsCount = balance.defiPositionsCount,
        )

    private fun Account.applyBalance(balance: TokenBalance, price: FiatValue?): Account =
        copy(
            tokenValue = balance.tokenValue,
            fiatValue = balance.fiatValue,
            price = price,
            defiPositionsCount = balance.defiPositionsCount,
        )

    // Two passes because the two identities disagree: the contract pass collapses one contract
    // reported under two ticker spellings, and the id pass collapses two contracts that share a
    // ticker on a chain whose Coin.id is not contract-qualified. The id is what the coin table and
    // every list rendering these accounts key on, so it is the one that must be unique.
    private fun Address.distinctAccounts() =
        copy(
            accounts =
                accounts
                    .distinctBy { account ->
                        account.token.chain.id to account.token.contractAddress.lowercase()
                    }
                    .distinctBy { account -> account.token.id }
        )

    /**
     * The position-only receipts that carry their own price. Kamino's kTokens are deliberately
     * absent: their vaults are priced from the position read, not from a token price.
     */
    private val POSITION_ONLY_RECEIPTS = listOf(Coins.ThorChain.sTCY, Coins.Ton.TSTON)

    /**
     * Tokens this chain's DeFi positions are denominated in that the vault does not carry as a
     * wallet coin, stamped with the address and public key the chain's own tokens share.
     *
     * A Kamino Earn position is held in its vault's underlying token, and a wallet can hold one
     * without ever holding that token itself — it may have deposited its whole balance, or
     * deposited from another device. THORChain sTCY is similar for the Portfolio DeFi tab: the
     * receipt can exist before the user manually enables that wallet token. Accounts here are built
     * from `vault.coins`, so without this the position resolves to an account that is not there and
     * is silently dropped.
     *
     * Every curated vault's token is offered rather than only the enabled ones: an unfunded
     * injection is dropped once its balance resolves, so opting out removes it either way.
     */
    private fun positionOnlyTokens(chain: Chain, tokens: List<Coin>): List<Coin> {
        val template = tokens.firstOrNull() ?: return emptyList()
        val held = tokens.mapTo(mutableSetOf()) { it.id.lowercase() }
        val injectedTokens =
            when (chain) {
                Chain.Solana -> KaminoVaultRegistry.ALLOW_LIST.mapNotNull { it.coin }
                Chain.ThorChain -> listOf(Coins.ThorChain.sTCY)
                // tsTON is the Tonstakers liquid-staking receipt: holding it IS the position, so
                // it counts on the DeFi row even for a vault that does not track it as a wallet
                // token. A vault that does track it already carries it and is not injected twice.
                Chain.Ton -> listOf(Coins.Ton.TSTON)
                else -> emptyList()
            }

        return injectedTokens
            .distinctBy { it.id.lowercase() }
            .filterNot { it.id.lowercase() in held }
            .map { it.copy(address = template.address, hexPublicKey = template.hexPublicKey) }
    }

    private fun Address.markPositionOnly(tokenIds: Set<String>): Address =
        if (tokenIds.isEmpty()) this
        else
            copy(
                accounts =
                    accounts.map { it.copy(isPositionOnly = it.token.id.lowercase() in tokenIds) }
            )

    /**
     * Drops injected accounts that resolved to nothing, so a token the vault holds neither in its
     * wallet nor in a position never reaches the list — it would otherwise add an empty row and
     * inflate the chain's asset count.
     */
    private fun List<Account>.dropUnfundedPositionOnly(): List<Account> = filterNot { account ->
        account.isPositionOnly && (account.tokenValue?.value ?: BigInteger.ZERO) <= BigInteger.ZERO
    }

    private fun Coin.isValidForDeFi(): Boolean {
        return when (this.chain) {
            Chain.ThorChain -> true
            Chain.Ethereum -> true
            Chain.MayaChain -> true
            Chain.Tron -> true
            // LUNA / LUNC / QBTC surface a staking DeFi position. Without these their coins are
            // dropped from the candidate set, so they pass isDeFiSupported (selectable in the
            // "Select DeFi chains" sheet) yet never appear in the Portfolio DeFi list.
            Chain.Terra -> true
            Chain.TerraClassic -> true
            Chain.Qbtc -> true
            // TON surfaces a nominator-pool staking position; without this its coin is dropped from
            // the DeFi candidate set and staked TON never appears in the aggregate Portfolio total.
            Chain.Ton -> true
            // Solana surfaces a native-staking position (one row per stake account). Without this
            // its coin is dropped from the candidate set, so it passes isDeFiSupported (selectable
            // in the "Select DeFi chains" sheet) yet never appears in the Portfolio DeFi list.
            Chain.Solana -> true
            else -> false
        }
    }

    /**
     * The chain's DeFi-only positions, stamped with the key its tokens share.
     *
     * These back a DeFi position but are never wallet tokens — the sRUJI and ybRUNE receipts are
     * kept out of token discovery on purpose — so no vault carries one and the accounts built from
     * [Vault.coins] alone leave the position with nowhere for its balance to land. It is then
     * dropped from the chain's row and from the portfolio total above it, which read $0.00 over a
     * funded position.
     *
     * Every token on a chain shares the chain's derived key, so the native token supplies the
     * address the balance is fetched against. A chain whose native token is absent is skipped: the
     * mapper builds no address for it either, so the accounts would have nothing to hang from.
     */
    private fun defiOnlyTokens(chain: Chain, tokens: List<Coin>): List<Coin> {
        val nativeToken = tokens.firstOrNull { it.isNativeToken } ?: return emptyList()
        return Coins.defiOnly
            .filter { position ->
                position.chain == chain && tokens.none { it.id.equals(position.id, true) }
            }
            .map { it.copy(address = nativeToken.address, hexPublicKey = nativeToken.hexPublicKey) }
    }

    /**
     * The injected receipts worth pricing for a vault holding [vaultCoins].
     *
     * Only the chains the vault actually holds: [defiOnlyTokens] hangs a receipt off the chain's
     * native token, so a vault without the chain can never carry the position and its row is one
     * nothing will read. Pricing it regardless is not free — the receipts read a THORChain row, and
     * a single THORChain token in the batch commits the refresh to a `/thorchain/pools` fetch the
     * vault's own coins would have skipped, with the terminal emission waiting behind it.
     */
    private fun defiOnlyReceiptsFor(vaultCoins: List<Coin>): List<Coin> =
        Coins.defiOnly.filter { receipt -> vaultCoins.any { it.chain == receipt.chain } }

    private fun injectedReceiptsFor(vaultCoins: List<Coin>): List<Coin> =
        defiOnlyReceiptsFor(vaultCoins) +
            POSITION_ONLY_RECEIPTS.filter { receipt ->
                vaultCoins.any { it.chain == receipt.chain } &&
                    vaultCoins.none { it.id.equals(receipt.id, ignoreCase = true) }
            }

    /**
     * Drops the DeFi-only accounts that resolved to nothing.
     *
     * One is injected for every chain that could carry the position, before any balance is known,
     * so a vault holding none would otherwise show an account it never opened — counted among the
     * chain's assets on the row that reports them. The vault's own coins are kept whatever they
     * resolve to: a zero there is a token the user chose to track.
     */
    private fun List<Account>.dropUnfundedDefiOnly(): List<Account> = filterNot { account ->
        Coins.isDefiOnly(account.token) && (account.tokenValue?.value?.signum() ?: 0) <= 0
    }
}

private data class CachedAddresses(val vaultCoins: List<Coin>, val addresses: MutableList<Address>)
