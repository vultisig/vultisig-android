package com.vultisig.wallet.ui.models.vault

import androidx.annotation.DrawableRes
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.vultisig.wallet.data.IoDispatcher
import com.vultisig.wallet.data.blockchain.TierRemoteNFTService
import com.vultisig.wallet.data.models.Account
import com.vultisig.wallet.data.models.Address
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coins
import com.vultisig.wallet.data.models.CryptoConnectionType
import com.vultisig.wallet.data.models.FiatValue
import com.vultisig.wallet.data.models.HomeBalanceDisplay
import com.vultisig.wallet.data.models.SigningLibType
import com.vultisig.wallet.data.models.Vault
import com.vultisig.wallet.data.models.VaultId
import com.vultisig.wallet.data.models.calculateAccountsPartialFiatValue
import com.vultisig.wallet.data.models.calculateAccountsTotalFiatValue
import com.vultisig.wallet.data.models.calculateAddressesPartialFiatValue
import com.vultisig.wallet.data.models.combinedWalletAndDeFiTotal
import com.vultisig.wallet.data.models.deFiNotInWalletTotal
import com.vultisig.wallet.data.models.isFastVault
import com.vultisig.wallet.data.models.isSecureVault
import com.vultisig.wallet.data.models.isSwapSupported
import com.vultisig.wallet.data.models.selectedDeFiAddresses
import com.vultisig.wallet.data.models.toDefi
import com.vultisig.wallet.data.repositories.AccountsRepository
import com.vultisig.wallet.data.repositories.BalanceRepository
import com.vultisig.wallet.data.repositories.BalanceVisibilityRepository
import com.vultisig.wallet.data.repositories.CryptoConnectionTypeRepository
import com.vultisig.wallet.data.repositories.DefaultDeFiChainsRepository
import com.vultisig.wallet.data.repositories.HomeDisplayRepository
import com.vultisig.wallet.data.repositories.LastOpenedVaultRepository
import com.vultisig.wallet.data.repositories.PromoBannerDismissalRepository
import com.vultisig.wallet.data.repositories.ReferralCodeSettingsRepositoryContract
import com.vultisig.wallet.data.repositories.RequestResultRepository
import com.vultisig.wallet.data.repositories.TiersNFTRepository
import com.vultisig.wallet.data.repositories.TransactionHistoryRepository
import com.vultisig.wallet.data.repositories.VaultDataStoreRepository
import com.vultisig.wallet.data.repositories.VaultRepository
import com.vultisig.wallet.data.repositories.vault.VaultMetadataRepo
import com.vultisig.wallet.data.services.PushNotificationManager
import com.vultisig.wallet.data.usecases.EnableTokenUseCase
import com.vultisig.wallet.data.usecases.HasCircleAccountUseCase
import com.vultisig.wallet.data.usecases.IsGlobalBackupReminderRequiredUseCase
import com.vultisig.wallet.data.usecases.NeverShowGlobalBackupReminderUseCase
import com.vultisig.wallet.data.usecases.RefreshPendingTransactionsUseCase
import com.vultisig.wallet.data.utils.runCatchingCancellable
import com.vultisig.wallet.data.utils.safeLaunch
import com.vultisig.wallet.ui.components.v2.snackbar.SnackbarType
import com.vultisig.wallet.ui.models.mappers.AddressToUiModelMapper
import com.vultisig.wallet.ui.models.mappers.FiatValueToStringMapper
import com.vultisig.wallet.ui.models.scan.ScanQrUiModel
import com.vultisig.wallet.ui.navigation.ChainDashboardRoute
import com.vultisig.wallet.ui.navigation.Destination
import com.vultisig.wallet.ui.navigation.Navigator
import com.vultisig.wallet.ui.navigation.Route
import com.vultisig.wallet.ui.screens.settings.bottomsheets.notifications.VaultIntroItem
import com.vultisig.wallet.ui.screens.v2.defi.DeFiTab
import com.vultisig.wallet.ui.screens.v2.home.pager.banner.HomeBannerType
import com.vultisig.wallet.ui.utils.SnackbarFlow
import com.vultisig.wallet.ui.utils.pushNotificationErrorUiText
import com.vultisig.wallet.ui.utils.textAsFlow
import com.vultisig.wallet.ui.utils.throttleLatest
import dagger.hilt.android.lifecycle.HiltViewModel
import java.math.BigDecimal
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

@Immutable
internal data class VaultAccountsUiModel(
    val vaultName: String = "",
    val isFastVault: Boolean = false,
    val showBackupWarning: Boolean = false,
    val showMonthlyBackupReminder: Boolean = false,
    val showNotificationIntroSheet: Boolean = false,
    val showNotificationVaultSheet: Boolean = false,
    val notificationIntroVaults: List<VaultIntroItem> = emptyList(),
    val isRefreshing: Boolean = false,
    val totalFiatValue: String? = null,
    val totalDeFiValue: String? = null,
    // Wallet total plus the DeFi value the wallet total does not already hold.
    val combinedFiatValue: String? = null,
    val balanceDisplay: HomeBalanceDisplay = HomeBalanceDisplay.Separate,
    val showSwipeHint: Boolean = false,
    val isBalanceValueVisible: Boolean = true,
    val accounts: List<AccountUiModel> = emptyList(),
    val defiAccounts: List<AccountUiModel> = emptyList(),
    // Set once the corresponding flow has emitted, so an empty list can be read as "no chains
    // enabled" rather than "not loaded yet".
    val hasLoadedAccounts: Boolean = false,
    val hasLoadedDeFiAccounts: Boolean = false,
    val searchTextFieldState: TextFieldState = TextFieldState(),
    // Promo banners this vault is eligible for, in carousel order. Each is gated on a global
    // dismissal whose lifetime is the banner's own policy (#5064) plus, for some, a fact about the
    // vault — see collectBannerVisibility.
    val banners: List<HomeBannerType> = emptyList(),
    val cryptoConnectionType: CryptoConnectionType = CryptoConnectionType.Wallet,
    val scanQrUiModel: ScanQrUiModel = ScanQrUiModel(),
    val isChainSelectionEnabled: Boolean = true,
) {
    val isSwapEnabled = accounts.any { it.model.chain.isSwapSupported }

    val headerFiatValue: String?
        get() =
            when (balanceDisplay) {
                HomeBalanceDisplay.Combined -> combinedFiatValue
                HomeBalanceDisplay.Separate ->
                    when (cryptoConnectionType) {
                        CryptoConnectionType.Wallet -> totalFiatValue
                        CryptoConnectionType.Defi -> totalDeFiValue
                    }
            }

    fun accountsOf(type: CryptoConnectionType): List<AccountUiModel> =
        when (type) {
            CryptoConnectionType.Wallet -> accounts
            CryptoConnectionType.Defi -> defiAccounts
        }

    fun areAccountsLoaded(type: CryptoConnectionType): Boolean =
        when (type) {
            CryptoConnectionType.Wallet -> hasLoadedAccounts
            CryptoConnectionType.Defi -> hasLoadedDeFiAccounts
        }

    fun noChainFound(type: CryptoConnectionType): Boolean =
        searchTextFieldState.text.isNotEmpty() && accountsOf(type).isEmpty()
}

@Immutable
internal data class AccountUiModel(
    val model: Address,
    val chainName: String,
    @param:DrawableRes val logo: Int,
    val address: String,
    val nativeTokenAmount: String?,
    val fiatAmount: String?,
    val assetsSize: Int = 0,
    val nativeTokenTicker: String = "",
    val isDeFiProvider: Boolean = false,
    /**
     * Active DeFi positions on the chain, or null while none of them has resolved yet. Only ever
     * set on a DeFi row; a wallet row keeps reporting its token count instead.
     */
    val defiPositionsCount: Int? = null,
    val displayName: String = chainName,
)

@HiltViewModel
internal class VaultAccountsViewModel
@Inject
constructor(
    savedStateHandle: SavedStateHandle,
    private val navigator: Navigator<Destination>,
    private val requestResultRepository: RequestResultRepository,
    private val addressToUiModelMapper: AddressToUiModelMapper,
    private val fiatValueToStringMapper: FiatValueToStringMapper,
    private val vaultRepository: VaultRepository,
    private val vaultDataStoreRepository: VaultDataStoreRepository,
    private val accountsRepository: AccountsRepository,
    private val balanceVisibilityRepository: BalanceVisibilityRepository,
    private val vaultMetadataRepo: VaultMetadataRepo,
    private val isGlobalBackupReminderRequired: IsGlobalBackupReminderRequiredUseCase,
    private val setNeverShowGlobalBackupReminder: NeverShowGlobalBackupReminderUseCase,
    private val lastOpenedVaultRepository: LastOpenedVaultRepository,
    private val enableTokenUseCase: EnableTokenUseCase,
    private val promoBannerDismissalRepository: PromoBannerDismissalRepository,
    private val referralCodeSettingsRepository: ReferralCodeSettingsRepositoryContract,
    private val cryptoConnectionTypeRepository: CryptoConnectionTypeRepository,
    private val defaultDeFiChainsRepository: DefaultDeFiChainsRepository,
    private val homeDisplayRepository: HomeDisplayRepository,
    private val hasCircleAccount: HasCircleAccountUseCase,
    private val tiersNFTRepository: TiersNFTRepository,
    private val remoteNFTService: TierRemoteNFTService,
    private val pushNotificationManager: PushNotificationManager,
    private val snackbarFlow: SnackbarFlow,
    private val transactionHistoryRepository: TransactionHistoryRepository,
    private val balanceRepository: BalanceRepository,
    private val refreshPendingTransactions: RefreshPendingTransactionsUseCase,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : ViewModel() {

    private var requestedVaultId: String? = savedStateHandle.toRoute<Route.Home>().openVaultId
    private var vaultId: String? = null

    val uiState = MutableStateFlow(VaultAccountsUiModel())

    private var loadVaultNameJob: Job? = null
    private var loadAccountsJob: Job? = null
    private var loadDeFiBalancesJob: Job? = null
    private var bannerJob: Job? = null
    private var deFiRefreshThrottleJob: Job? = null
    private var walletRefreshThrottleJob: Job? = null

    // The tab a pull-to-refresh was started on, and the only load allowed to take the spinner back
    // down. On the DeFi tab the rows under the user's finger come from loadDeFiBalances, so the
    // wallet stream reaching isComplete says nothing about whether they are still stale.
    private var refreshOwner: CryptoConnectionType? = null

    // True while a network DeFi read is recent enough to stand in for a resume-triggered one.
    private var isDeFiRefreshThrottled = false

    // True while a wallet balance load is recent enough to stand in for a resume-triggered one.
    private var isWalletRefreshThrottled = false

    // Last merged snapshot per stream (wallet / DeFi), keyed in-memory so a chain that comes back
    // with a null balance mid-refetch can carry its previously-shown value forward (#4768). Reset
    // on vault switch so one vault's balances never leak into the next.
    private var lastWalletAddresses: List<Address> = emptyList()
    private var lastDeFiAddresses: List<Address> = emptyList()

    // The raw figures behind combinedFiatValue, kept so it is summed before formatting.
    private var walletTotal: FiatValue? = null
    private var deFiNotInWalletTotal: FiatValue? = null
    private var isSwipeHintDismissed = false

    private val _requestNotificationPermission = Channel<Unit>(Channel.BUFFERED)
    val requestNotificationPermission = _requestNotificationPermission.receiveAsFlow()

    init {
        collectCryptoConnectionType()
        collectLastOpenedVault()
        collectBalanceDisplay()
        collectConfirmedTransactions()
        showSwipeHintIfUnseen()
    }

    /**
     * Re-reads the wallet balances when one of this vault's transactions confirms.
     *
     * On account-based chains the node answers with the pre-transaction balance until the block is
     * mined, so the load Home ran when Done was tapped usually still shows it. Ignores the resume
     * throttle on purpose: a load from a few seconds earlier is exactly the one that may have read
     * the stale balance. For the same reason the sending account's cached bank balance is dropped
     * first — on Cosmos-family chains that load's response is still cached when a fast block
     * confirms.
     */
    private fun collectConfirmedTransactions() {
        viewModelScope.safeLaunch {
            transactionHistoryRepository.confirmedTransactions.collect { confirmed ->
                val vaultId = vaultId
                if (vaultId == null || vaultId != confirmed.vaultId) return@collect
                val chain = confirmed.chain
                if (chain != null) {
                    runCatchingCancellable {
                            // Legacy swap rows don't record the sender, which is this vault's own
                            // account on the chain.
                            val address =
                                confirmed.address ?: vaultAddressOn(vaultId, chain)
                            if (address != null) {
                                balanceRepository.invalidateBankBalance(chain, address)
                            }
                        }
                        .onFailure { Timber.w(it, "Failed to drop cached balance on confirm") }
                }
                // The drop waits on any fetch in flight for that address; a vault switched to in
                // the meantime must not have its rows replaced by this vault's.
                if (this@VaultAccountsViewModel.vaultId != vaultId) return@collect
                loadAccounts(vaultId)
            }
        }
    }

    private suspend fun vaultAddressOn(vaultId: VaultId, chain: Chain): String? =
        withContext(ioDispatcher) { vaultRepository.get(vaultId) }
            ?.coins
            ?.firstOrNull { it.chain == chain }
            ?.address
            ?.ifEmpty { null }

    private fun collectBalanceDisplay() {
        viewModelScope.safeLaunch {
            homeDisplayRepository.balanceDisplay.collect { display ->
                uiState.update { it.copy(balanceDisplay = display) }
                // The combined total needs DeFi on the Wallet tab too, where the cache-only load
                // finds nothing for a vault whose DeFi was never opened.
                val vaultId = vaultId
                if (display == HomeBalanceDisplay.Combined && vaultId != null) {
                    loadDeFiBalances(vaultId, isRefresh = true)
                }
            }
        }
    }

    private fun showSwipeHintIfUnseen() {
        viewModelScope.safeLaunch {
            // A tab switch made while the flag was being read already did what the hint teaches.
            if (!homeDisplayRepository.hasSeenSwipeHint() && !isSwipeHintDismissed) {
                uiState.update { it.copy(showSwipeHint = true) }
            }
        }
    }

    fun dismissSwipeHint() {
        if (isSwipeHintDismissed) return
        isSwipeHintDismissed = true
        uiState.update { it.copy(showSwipeHint = false) }
        viewModelScope.safeLaunch { homeDisplayRepository.markSwipeHintSeen() }
    }

    private fun collectBannerVisibility(vaultId: VaultId) {
        bannerJob?.cancel()
        bannerJob = viewModelScope.safeLaunch {
            // Re-evaluated per vault so an expired TTL, a newly enabled chain or a referral
            // code entered elsewhere are all picked up on vault switch / home re-entry.
            val vault = withContext(ioDispatcher) { vaultRepository.get(vaultId) }
            val chains = vault?.coins?.mapTo(mutableSetOf()) { it.chain }.orEmpty()
            val hasReferralCode =
                withContext(ioDispatcher) {
                    !referralCodeSettingsRepository.getExternalReferralBy(vaultId).isNullOrEmpty()
                }

            val eligible =
                HomeBannerType.entries.filter { banner ->
                    when (banner) {
                        HomeBannerType.UpgradeVault -> vault?.libType == SigningLibType.GG20
                        // Chain-gated because these two open that chain's DeFi screen, and on a
                        // vault without it there would be nowhere for them to go.
                        HomeBannerType.KaminoEarn -> Chain.Solana in chains
                        HomeBannerType.RujiraStaking -> Chain.ThorChain in chains
                        HomeBannerType.ReferralRewards -> !hasReferralCode
                        // Backup is gated on the backup flow below rather than here, because it
                        // is the one fact that can change while home is on screen.
                        HomeBannerType.BackupVault -> true
                        HomeBannerType.FollowX,
                        HomeBannerType.BuyVult -> true
                    }
                }

            // combine() over an empty list never emits, so the carousel would keep whatever it
            // last showed instead of emptying.
            val dismissals =
                if (eligible.isEmpty()) flowOf(emptyList())
                else
                    combine(
                        eligible.map { promoBannerDismissalRepository.isDismissed(it.promoBanner) }
                    ) {
                        it.toList()
                    }

            combine(dismissals, vaultDataStoreRepository.readBackupStatus(vaultId)) {
                    dismissed,
                    isBackedUp ->
                    eligible.filterIndexed { index, banner ->
                        !dismissed[index] && (banner != HomeBannerType.BackupVault || !isBackedUp)
                    }
                }
                .distinctUntilChanged()
                .collect { banners -> uiState.update { it.copy(banners = banners) } }
        }
    }

    private fun collectCryptoConnectionType() {
        cryptoConnectionTypeRepository.activeCryptoConnectionFlow
            .onEach { connectionType ->
                uiState.update { state -> state.copy(cryptoConnectionType = connectionType) }
            }
            .launchIn(viewModelScope)
    }

    private suspend fun updateLastOpenedVault() {
        val requestedVaultId = requestedVaultId
        if (requestedVaultId != null) {
            lastOpenedVaultRepository.setLastOpenedVaultId(requestedVaultId)
            this@VaultAccountsViewModel.requestedVaultId = null
        }
    }

    private fun collectLastOpenedVault() {
        viewModelScope.safeLaunch {
            updateLastOpenedVault()
            lastOpenedVaultRepository.lastOpenedVaultId
                // AppDataStore reads the whole preferences file, so every unrelated write
                // re-emits the same id. Without this, each one re-ran loadData: cancelling the
                // balance loads in flight and starting them over, a cached DeFi read landing on
                // top of a pull's network read among them.
                .distinctUntilChanged()
                .map { lastOpenedVaultId ->
                    lastOpenedVaultId?.let { vaultRepository.get(it) }
                        ?: vaultRepository.getAll().firstOrNull()
                }
                .collect { vault ->
                    if (vault != null) {
                        loadData(vault.id)
                    }
                }
        }
    }

    private fun loadData(vaultId: VaultId) {
        val vaultChanged = this.vaultId != null && this.vaultId != vaultId

        this.vaultId = vaultId
        if (vaultChanged) {
            // Drop the previous vault's balances so the retain/partial-total logic can't surface
            // one vault's totals or rows under the next (#4768).
            lastWalletAddresses = emptyList()
            lastDeFiAddresses = emptyList()
            walletTotal = null
            deFiNotInWalletTotal = null
            uiState.update {
                it.copy(
                    accounts = emptyList(),
                    defiAccounts = emptyList(),
                    hasLoadedAccounts = false,
                    hasLoadedDeFiAccounts = false,
                    totalFiatValue = null,
                    totalDeFiValue = null,
                    combinedFiatValue = null,
                    // Several banners are vault-scoped (GG20, chain presence, referral code);
                    // clear them eagerly so the previous vault's CTAs can't flash before
                    // collectBannerVisibility re-evaluates against the new one.
                    banners = emptyList(),
                )
            }
        }
        collectBannerVisibility(vaultId)
        loadVaultNameAndShowBackup(vaultId)
        loadAccounts(vaultId)
        loadBalanceVisibility(vaultId)
        showGlobalBackupReminder()
        showVerifyFastVaultPasswordReminderIfRequired(vaultId)
        enableVultTokenIfNeeded(vaultId)
        loadDeFiBalances(
            vaultId,
            isRefresh = vaultChanged || uiState.value.balanceDisplay == HomeBalanceDisplay.Combined,
        )
        checkNotificationPrompt(vaultId)
    }

    private fun enableVultTokenIfNeeded(vaultId: VaultId) {
        viewModelScope.launch {
            try {
                val vault = vaultRepository.get(vaultId) ?: return@launch
                ensureVultEnabled(vault)

                // fetch NFT
                val ethAddress = vault.coins.find { it.id == Coins.Ethereum.ETH.id }?.address
                if (ethAddress != null) {
                    withContext(ioDispatcher) {
                        val balance = remoteNFTService.checkNFTBalance(ethAddress)
                        tiersNFTRepository.saveTierNFT(vaultId, balance)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Failed to auto-enable VULT token")
            }
        }
    }

    private suspend fun ensureVultEnabled(vault: Vault): Boolean {
        if (vault.coins.any { it.id == Coins.Ethereum.VULT.id }) return true
        // A token the user turned off is recorded in the disabled list. Without this check the
        // auto-enable below would put VULT back on every app open — and, worse, enabling also
        // clears the disabled record, so the choice could never stick.
        if (vaultRepository.getDisabledCoinIds(vault.id).any { it == Coins.Ethereum.VULT.id }) {
            return false
        }
        if (vault.coins.none { it.chain == Chain.Ethereum }) {
            Timber.d("Ethereum chain not enabled, cannot enable VULT token")
            return false
        }
        return try {
            withContext(ioDispatcher) { enableTokenUseCase(vault.id, Coins.Ethereum.VULT) != null }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to enable VULT token")
            false
        }
    }

    private fun showGlobalBackupReminder() {
        viewModelScope.safeLaunch {
            val showReminder = isGlobalBackupReminderRequired()
            uiState.update { it.copy(showMonthlyBackupReminder = showReminder) }
        }
    }

    private fun showVerifyFastVaultPasswordReminderIfRequired(vaultId: VaultId) {
        viewModelScope.safeLaunch {
            val vault = vaultRepository.get(vaultId) ?: return@safeLaunch
            if (
                vault.isFastVault() &&
                    vaultMetadataRepo.isFastVaultPasswordReminderRequired(vaultId)
            ) {
                navigator.route(Route.FastVaultPasswordReminder(vaultId))
            }
        }
    }

    private fun loadBalanceVisibility(vaultId: String) {
        viewModelScope.safeLaunch {
            val isBalanceVisible = balanceVisibilityRepository.getVisibility(vaultId)
            uiState.update { it.copy(isBalanceValueVisible = isBalanceVisible) }
        }
    }

    fun refreshData() {
        val vaultId = vaultId ?: return
        val pulledTab = uiState.value.cryptoConnectionType
        refreshOwner = pulledTab
        updateRefreshing(true)
        loadAccounts(vaultId)
        // A pull on the DeFi tab has to reload the DeFi rows: they come from their own load, so
        // refreshing only the wallet accounts left the list the user was pulling on untouched.
        if (pulledTab == CryptoConnectionType.Defi) {
            loadDeFiBalances(vaultId, isRefresh = true)
        }
    }

    /**
     * Re-reads the promo banners and the list of the tab on screen when home comes back to the
     * front.
     *
     * Positions are changed a screen deeper — a Kamino vault switched on under Manage Positions, a
     * deposit signed — and nothing on the way back asks the DeFi list to look again, so it kept
     * rendering the figures it had loaded before the change. The wallet tab is in the same spot
     * after a send or swap: the load Home ran when Done was tapped usually read the balance before
     * the transaction was mined, and a swap's destination is credited minutes later. So the wallet
     * tab re-reads its balances and re-checks the vault's pending transactions once, and any of
     * them that has since confirmed reloads the balances again through
     * [collectConfirmedTransactions].
     *
     * Every return to home resumes, including ones that changed nothing (Receive, the vault list)
     * and ones that already asked for the list themselves ([openAddChainAccount] reloads once the
     * chain picker's result lands), so a read that recent stands in for this one — the same
     * throttled-on-appear iOS puts on its DeFi screen.
     */
    fun onScreenResumed() {
        val vaultId = vaultId ?: return
        // Banner eligibility is a snapshot taken per load, and the facts behind it are changed a
        // screen deeper: a referral code entered through the referral banner itself, a chain
        // enabled. Re-read them here or the promo keeps asking for what the user just gave it.
        collectBannerVisibility(vaultId)
        when (uiState.value.cryptoConnectionType) {
            CryptoConnectionType.Defi -> {
                if (isDeFiRefreshThrottled) return
                loadDeFiBalances(vaultId, isRefresh = true)
            }
            CryptoConnectionType.Wallet -> {
                if (isWalletRefreshThrottled) return
                loadAccounts(vaultId)
                viewModelScope.safeLaunch { refreshPendingTransactions(vaultId) }
            }
        }
    }

    fun send() {
        val vaultId = vaultId ?: return
        viewModelScope.launch { navigator.route(Route.Send(vaultId = vaultId)) }
    }

    fun swap() {
        val vaultId = vaultId ?: return
        viewModelScope.launch { navigator.route(Route.Swap(vaultId = vaultId)) }
    }

    fun buy() {
        val vaultId = vaultId ?: return
        viewModelScope.launch {
            navigator.route(Route.OnRamp(vaultId = vaultId, chainId = Chain.ThorChain.raw))
        }
    }

    fun buyVult() {
        val vaultId = vaultId ?: return
        viewModelScope.launch {
            val vault = withContext(ioDispatcher) { vaultRepository.get(vaultId) } ?: return@launch
            if (!ensureVultEnabled(vault)) {
                Timber.w("VULT setup unavailable, skipping swap navigation")
                return@launch
            }
            navigator.route(
                Route.Swap(
                    vaultId = vaultId,
                    chainId = Chain.Ethereum.id,
                    dstTokenId = Coins.Ethereum.VULT.id,
                )
            )
        }
    }

    /**
     * Where each promo banner goes when the card is tapped — the whole card is the target now that
     * Figma has dropped the separate CTA button.
     *
     * [HomeBannerType.FollowX] is absent on purpose: it leaves the app for a URL and is answered in
     * the composable, which is where a `Context` exists.
     */
    fun onBannerClick(banner: HomeBannerType) {
        val vaultId = vaultId ?: return
        when (banner) {
            HomeBannerType.UpgradeVault -> migrate()
            HomeBannerType.BuyVult -> buyVult()
            HomeBannerType.BackupVault -> backupVault()
            // Straight to the chain's DeFi screen: Solana opens on Earn, and THORChain is asked
            // for Staked because it otherwise opens on Bonded, a tab away from the Rujira staking
            // this banner advertises.
            //
            // The chain dashboard renders whichever side of the wallet / DeFi toggle is active
            // rather than the route it was opened with, so the toggle has to move first: from the
            // wallet tab, where these banners are usually tapped, both would otherwise land on the
            // chain's token list.
            HomeBannerType.KaminoEarn ->
                viewModelScope.launch {
                    cryptoConnectionTypeRepository.setActiveCryptoConnection(
                        CryptoConnectionType.Defi
                    )
                    navigator.route(
                        Route.ChainDashboard(ChainDashboardRoute.PositionSolana(vaultId = vaultId))
                    )
                }
            HomeBannerType.RujiraStaking ->
                viewModelScope.launch {
                    cryptoConnectionTypeRepository.setActiveCryptoConnection(
                        CryptoConnectionType.Defi
                    )
                    navigator.route(
                        Route.ChainDashboard(
                            ChainDashboardRoute.PositionTokens(
                                vaultId = vaultId,
                                tab = DeFiTab.STAKED,
                            )
                        )
                    )
                }
            HomeBannerType.ReferralRewards ->
                viewModelScope.launch {
                    navigator.route(Route.ReferralExternalEdition(vaultId = vaultId))
                }
            HomeBannerType.FollowX -> Unit
        }
    }

    // Global dismissal: the banner stays hidden across vaults for as long as its policy says —
    // until a TTL elapses, until the process ends, or for good (#5064). Writing the dismissal
    // re-emits its flow, so the banner hides reactively without a session flag here.
    fun onBannerDismiss(banner: HomeBannerType) {
        viewModelScope.safeLaunch { promoBannerDismissalRepository.dismiss(banner.promoBanner) }
    }

    fun receive() {
        val vaultId = vaultId ?: return
        viewModelScope.launch { navigator.route(Route.Receive(vaultId = vaultId)) }
    }

    fun openCamera() {
        viewModelScope.launch { navigator.route(Route.ScanQr(vaultId = vaultId)) }
    }

    fun openAccount(account: AccountUiModel) {
        val vaultId = vaultId ?: return
        val chainId = account.model.chain.id

        viewModelScope.launch {
            when (uiState.value.cryptoConnectionType) {
                CryptoConnectionType.Wallet -> {
                    navigator.route(
                        Route.ChainDashboard(
                            route = ChainDashboardRoute.Wallet(vaultId = vaultId, chainId = chainId)
                        )
                    )
                }
                CryptoConnectionType.Defi -> {
                    when {
                        account.chainName.equals(Chain.Ethereum.toDefi.raw, true) ->
                            navigator.route(
                                Route.ChainDashboard(
                                    route = ChainDashboardRoute.PositionCircle(vaultId = vaultId)
                                )
                            )
                        account.chainName.equals(Chain.MayaChain.raw, true) ->
                            navigator.route(
                                Route.ChainDashboard(
                                    route = ChainDashboardRoute.PositionMaya(vaultId = vaultId)
                                )
                            )
                        account.chainName.equals(Chain.Tron.raw, true) ->
                            navigator.route(
                                Route.ChainDashboard(
                                    route = ChainDashboardRoute.PositionTron(vaultId = vaultId)
                                )
                            )
                        account.chainName.equals(Chain.Ton.raw, true) ->
                            navigator.route(
                                Route.ChainDashboard(
                                    route = ChainDashboardRoute.PositionTon(vaultId = vaultId)
                                )
                            )
                        account.chainName.equals(Chain.Solana.raw, true) ->
                            navigator.route(
                                Route.ChainDashboard(
                                    route = ChainDashboardRoute.PositionSolana(vaultId = vaultId)
                                )
                            )
                        account.chainName.equals(Chain.Terra.raw, true) ||
                            account.chainName.equals(Chain.TerraClassic.raw, true) ||
                            account.chainName.equals(Chain.Qbtc.raw, true) ->
                            navigator.route(
                                Route.ChainDashboard(
                                    route =
                                        ChainDashboardRoute.PositionCosmosStaking(
                                            vaultId = vaultId,
                                            chainId = chainId,
                                        )
                                )
                            )
                        else ->
                            navigator.route(
                                Route.ChainDashboard(
                                    route = ChainDashboardRoute.PositionTokens(vaultId = vaultId)
                                )
                            )
                    }
                }
            }
        }
    }

    private fun loadVaultNameAndShowBackup(vaultId: String) {
        loadVaultNameJob?.cancel()
        loadVaultNameJob = viewModelScope.safeLaunch {
            val vault = vaultRepository.get(vaultId) ?: return@safeLaunch
            uiState.update {
                it.copy(
                    vaultName = vault.name,
                    isFastVault = vault.isFastVault(),
                    // KeyImport vaults have a fixed set of chains chosen during import,
                    // so chain selection is disabled on the home screen
                    isChainSelectionEnabled = vault.libType != SigningLibType.KeyImport,
                )
            }
            // Collected, not read once: backing the vault up is what takes this warning
            // down, and it happens on another screen while this one is still alive.
            vaultDataStoreRepository.readBackupStatus(vaultId).distinctUntilChanged().collect {
                isBackedUp ->
                uiState.update { it.copy(showBackupWarning = !isBackedUp) }
            }
        }
    }

    private fun loadAccounts(vaultId: String) {
        // Every wallet load reads the network, so each one covers a resume that follows closely —
        // including the one right after Home's first load.
        throttleWalletRefresh()
        loadAccountsJob?.cancel()
        loadAccountsJob = viewModelScope.safeLaunch {
            combine(
                    accountsRepository
                        .loadAddressBalances(vaultId)
                        // Leading debounce: coalesce the burst of per-chain updates so the rows
                        // settle once per window instead of reordering on every chain arrival
                        // (matches the leading debounce iOS added in #4337).
                        .throttleLatest(BALANCE_RENDER_WINDOW) { it.isComplete }
                        // Keep the pull-to-refresh spinner up until every chain has resolved,
                        // matching iOS/Windows, instead of clearing it on the cached snapshot.
                        .onEach { if (it.isComplete) finishRefreshing(CryptoConnectionType.Wallet) }
                        .map { it.addresses.sortByAccountsTotalFiatValue() }
                        .catch {
                            finishRefreshing(CryptoConnectionType.Wallet)
                            Timber.e(it)
                        },
                    uiState.value.searchTextFieldState.textAsFlow(),
                ) { accounts, searchQuery ->
                    accounts.updateUiStateFromList(searchQuery = searchQuery.toString())
                }
                .launchIn(this)
        }
    }

    private fun loadDeFiBalances(vaultId: String, isRefresh: Boolean = false) {
        // A load that replaces the one an outstanding DeFi pull is waiting on has to carry that
        // pull's network read forward: the job it cancels never clears the spinner, and answering
        // the pull off the cache would take the spinner down over the very rows it was pulled to
        // replace.
        val readsNetwork = isRefresh || refreshOwner == CryptoConnectionType.Defi
        loadDeFiBalancesJob?.cancel()
        // Only a network read covers a later resume; the cached-only load fetches nothing, so it
        // must not stand in for one.
        if (readsNetwork) throttleDeFiRefresh()
        loadDeFiBalancesJob = viewModelScope.safeLaunch {
            combine(
                    accountsRepository
                        .loadDeFiAddresses(vaultId, readsNetwork)
                        .catch { error ->
                            Timber.e(error, "Error loading DeFi balances for vault: %s", vaultId)
                        }
                        // This load, not the wallet stream, is what a pull on the DeFi tab is
                        // waiting on. A cancelled one is superseded by the load that replaced
                        // it, which clears the spinner in its turn. Gated on the network
                        // read so a cache-only load can't clear the spinner off the cache
                        // instead of the fetch the pull is waiting on.
                        .onCompletion { cause ->
                            if (cause == null && readsNetwork) {
                                finishRefreshing(CryptoConnectionType.Defi)
                            }
                        },
                    uiState.value.searchTextFieldState.textAsFlow(),
                    defaultDeFiChainsRepository.getDefaultChains(vaultId),
                    flow { emit(hasCircleAccount(vaultId)) }.flowOn(ioDispatcher),
                ) { accounts, searchQuery, selectedDeFiChains, hasCircleAccount ->
                    Timber.d(
                        "DeFi Accounts Loaded for vault $vaultId: ${accounts.size} accounts, selected chains: ${selectedDeFiChains.map { it.raw }}"
                    )

                    val filteredAccounts =
                        accounts.selectedDeFiAddresses(
                            selectedChains = selectedDeFiChains,
                            hasCircleAccount = hasCircleAccount,
                        )

                    Timber.d("Filtered DeFi accounts: ${filteredAccounts.size} accounts")

                    filteredAccounts.updateUiStateFromList(
                        searchQuery = searchQuery.toString(),
                        isDefi = true,
                    )
                }
                .launchIn(this)
        }
    }

    private fun List<Address>.sortByAccountsTotalFiatValue() =
        sortedWith(
            compareBy(
                { it.accounts.calculateAccountsTotalFiatValue()?.value?.unaryMinus() },
                { it.chain.raw },
            )
        )

    /**
     * Orders DeFi rows by the very figure the row paints — the lenient per-address sum
     * [AddressToUiModelMapper] renders — largest first, chain name as the tie-break, and rows with
     * nothing resolved yet at the bottom rather than the top.
     *
     * Provider rows (Circle) sort on that same key, so a $0.00 position never sits above a funded
     * chain.
     */
    private fun List<Address>.sortByDisplayedFiatValue() =
        sortedWith(
            compareBy(nullsLast(reverseOrder<BigDecimal>())) { address: Address ->
                    address.accounts.calculateAccountsPartialFiatValue()?.value
                }
                .thenBy { it.chain.raw }
        )

    private suspend fun List<Address>.updateUiStateFromList(
        searchQuery: String,
        isDefi: Boolean = false,
    ) {
        // Retain at the Address level, then derive both the total and the rows from the same merged
        // list. The headline figure then always equals the sum its rows render (#4768), rather than
        // the total counting only freshly-resolved chains while a row still shows a cached one.
        val previous = if (isDefi) lastDeFiAddresses else lastWalletAddresses
        // DeFi orders after the merge, on the same sum the row shows. Sorting the incoming list
        // ranked each chain on whatever that emission happened to carry — a chain still resolving
        // scored null, which the strict fold puts at the *top* — and the cached values restored
        // below then landed in that stale order instead of by amount.
        val merged =
            this.retainLastKnownBalances(previous).let {
                if (isDefi) it.sortByDisplayedFiatValue() else it
            }
        if (isDefi) lastDeFiAddresses = merged else lastWalletAddresses = merged

        val total = merged.calculateAddressesPartialFiatValue()
        val totalFiatValue = total?.let { fiatValueToStringMapper(it) }
        val accountsUiModel =
            merged.map { addressToUiModelMapper(it) }.filteredAccounts(searchQuery)

        if (isDefi) deFiNotInWalletTotal = merged.deFiNotInWalletTotal() else walletTotal = total
        val combinedFiatValue =
            combinedWalletAndDeFiTotal(walletTotal, deFiNotInWalletTotal)?.let {
                fiatValueToStringMapper(it)
            }

        uiState.update { state ->
            if (!isDefi) {
                state.copy(
                    totalFiatValue = totalFiatValue,
                    combinedFiatValue = combinedFiatValue,
                    accounts = accountsUiModel,
                    hasLoadedAccounts = true,
                )
            } else {
                // An empty merged list (e.g. every DeFi chain deselected) yields a null total here,
                // clearing the header instead of stranding a stale figure over zero rows (#4768).
                state.copy(
                    totalDeFiValue = totalFiatValue,
                    combinedFiatValue = combinedFiatValue,
                    defiAccounts = accountsUiModel,
                    hasLoadedDeFiAccounts = true,
                )
            }
        }

        Timber.d("Update updateUiStateFromList: %s", "$this")
    }

    /**
     * While a chain's balance is refetching, its mapped fiat/native values come back null. Carry
     * the last-known [Account] values for that row forward so both the row and the portfolio total
     * keep showing the cached balance instead of blanking until the fresh value resolves (#4768). A
     * non-null fresh value always wins.
     *
     * Keyed by chain + address + provider flag, not chain alone, so two DeFi rows that share a
     * chain (e.g. a Circle position and another Ethereum position) never carry each other's value
     * forward.
     */
    private fun List<Address>.retainLastKnownBalances(previous: List<Address>): List<Address> {
        if (previous.isEmpty()) return this
        val previousByKey = previous.associateBy { it.retainKey() }
        return map { address ->
            val last = previousByKey[address.retainKey()] ?: return@map address
            address.copy(accounts = address.accounts.retainMissing(last.accounts))
        }
    }

    private fun List<Account>.retainMissing(previous: List<Account>): List<Account> {
        // A progressive snapshot can re-emit an address with no accounts; fall back to the cached
        // ones rather than blanking the row for that cycle (#4768).
        if (isEmpty()) return previous
        val previousByToken = previous.associateBy { it.token.id }
        return map { account ->
            val last = previousByToken[account.token.id] ?: return@map account
            account.copy(
                tokenValue = account.tokenValue ?: last.tokenValue,
                fiatValue = account.fiatValue ?: last.fiatValue,
                price = account.price ?: last.price,
            )
        }
    }

    private fun Address.retainKey(): String = "${chain.id}|$address|$isDefiProvider"

    private fun List<AccountUiModel>.filteredAccounts(searchQuery: String): List<AccountUiModel> {
        if (searchQuery.isBlank()) return this
        val query = searchQuery.trim()
        return filter { account ->
            listOf(account.chainName, account.displayName, account.nativeTokenTicker).any { field ->
                field.contains(other = query, ignoreCase = true)
            }
        }
    }

    private fun updateRefreshing(isRefreshing: Boolean) {
        Timber.d("UpdateRefresh $isRefreshing")
        uiState.update { it.copy(isRefreshing = isRefreshing) }
    }

    /**
     * Takes the pull-to-refresh spinner down once [source] — the tab the pull was started on — has
     * finished loading. The other tab's load runs on its own schedule and is ignored: it would
     * otherwise report the refresh done while the rows the user is looking at are still stale.
     */
    private fun finishRefreshing(source: CryptoConnectionType) {
        if (refreshOwner != source) return
        refreshOwner = null
        updateRefreshing(false)
    }

    private fun throttleDeFiRefresh() {
        deFiRefreshThrottleJob?.cancel()
        isDeFiRefreshThrottled = true
        deFiRefreshThrottleJob = viewModelScope.launch {
            delay(RESUME_REFRESH_THROTTLE)
            isDeFiRefreshThrottled = false
        }
    }

    private fun throttleWalletRefresh() {
        walletRefreshThrottleJob?.cancel()
        isWalletRefreshThrottled = true
        walletRefreshThrottleJob = viewModelScope.launch {
            delay(RESUME_REFRESH_THROTTLE)
            isWalletRefreshThrottled = false
        }
    }

    fun toggleBalanceVisibility() {
        val vaultId =
            vaultId
                ?: run {
                    Timber.w("toggleBalanceVisibility: vaultId is null, skipping")
                    return
                }
        val isBalanceValueVisible = !uiState.value.isBalanceValueVisible
        viewModelScope.safeLaunch {
            uiState.update { it.copy(isBalanceValueVisible = isBalanceValueVisible) }
            balanceVisibilityRepository.setVisibility(vaultId, isBalanceValueVisible)
        }
    }

    fun backupVault() {
        val vaultId =
            vaultId
                ?: run {
                    Timber.w("backupVault: vaultId is null, skipping")
                    return
                }
        viewModelScope.launch {
            dismissBackupReminder()
            navigator.route(Route.BackupPasswordRequest(vaultId))
        }
    }

    fun migrate() {
        val vaultId = vaultId ?: return
        viewModelScope.launch { navigator.route(Route.Migration.Onboarding(vaultId)) }
    }

    fun dismissBackupReminder() {
        uiState.update { it.copy(showMonthlyBackupReminder = false) }
    }

    fun doNotRemindBackup() = viewModelScope.safeLaunch {
        setNeverShowGlobalBackupReminder()
        dismissBackupReminder()
    }

    fun openHistory() {
        vaultId?.let { vaultId ->
            viewModelScope.launch { navigator.route(Route.TransactionHistory(vaultId = vaultId)) }
        }
    }

    fun openSettings() {
        vaultId?.let { vaultId ->
            viewModelScope.launch {
                Timber.d("openSettings($vaultId)")
                navigator.route(Route.Settings(vaultId = vaultId))
            }
        }
    }

    fun openAddChainAccount() {
        vaultId?.let { vaultId ->
            viewModelScope.launch {
                val isDefi = uiState.value.cryptoConnectionType == CryptoConnectionType.Defi
                if (isDefi) {
                    navigator.route(Route.AddDeFiChainAccount(vaultId = vaultId))
                } else {
                    navigator.route(Route.AddChainAccount(vaultId = vaultId))
                }
                requestResultRepository.request<Unit>(REFRESH_CHAIN_DATA)

                if (isDefi) {
                    // Force a *network* DeFi reload after the chain picker closes. loadData()'s
                    // non-refresh path only emits cached balances, and a just-enabled chain whose
                    // balance isn't cached yet emits nothing — leaving the list stuck on "No chains
                    // enabled" until the DeFi tab is re-entered. Refreshing fetches and emits the
                    // newly-enabled chain immediately (same path the tab switch already uses).
                    loadDeFiBalances(vaultId, isRefresh = true)
                } else {
                    loadData(vaultId)
                }
            }
        }
    }

    fun openVaultList() {
        vaultId?.let {
            viewModelScope.launch {
                navigator.route(Route.VaultList(openType = Route.VaultList.OpenType.Home(it)))
            }
        }
    }

    fun setCryptoConnectionType(type: CryptoConnectionType) {
        if (type == uiState.value.cryptoConnectionType) return
        dismissSwipeHint()
        cryptoConnectionTypeRepository.setActiveCryptoConnection(type)
        uiState.update { it.copy(cryptoConnectionType = type) }

        val vaultId = vaultId ?: return

        if (type == CryptoConnectionType.Defi) {
            loadDeFiBalances(vaultId, true)
        }
    }

    private fun checkNotificationPrompt(vaultId: String) {
        viewModelScope.safeLaunch {
            val currentVault = vaultRepository.get(vaultId) ?: return@safeLaunch
            if (!currentVault.isSecureVault()) return@safeLaunch
            if (
                pushNotificationManager.isVaultOptedIn(vaultId) ||
                    pushNotificationManager.hasPromptedVault(vaultId)
            )
                return@safeLaunch

            val eligibleVaults = vaultRepository.getAll().filter { it.isSecureVault() }
            val introVaults = eligibleVaults.map { vault ->
                VaultIntroItem(
                    vaultId = vault.id,
                    vaultName = vault.name,
                    isEnabled = pushNotificationManager.isVaultOptedIn(vault.id),
                    isFastVault = vault.isFastVault(),
                )
            }
            uiState.update {
                it.copy(showNotificationIntroSheet = true, notificationIntroVaults = introVaults)
            }
        }
    }

    fun onNotificationEnable() {
        viewModelScope.safeLaunch {
            // Mark as prompted now so we don't re-prompt even if permission is denied
            uiState.value.notificationIntroVaults.forEach { vault ->
                pushNotificationManager.markVaultPrompted(vault.vaultId)
            }
            uiState.update { it.copy(showNotificationIntroSheet = false) }
            _requestNotificationPermission.send(Unit)
        }
    }

    fun onNotificationPermissionResult(granted: Boolean) {
        if (granted) {
            uiState.update { it.copy(showNotificationVaultSheet = true) }
        }
    }

    fun onNotificationNotNow() {
        viewModelScope.safeLaunch {
            uiState.value.notificationIntroVaults.forEach { vault ->
                pushNotificationManager.markVaultPrompted(vault.vaultId)
            }
            uiState.update { it.copy(showNotificationIntroSheet = false) }
        }
    }

    fun onNotificationVaultToggle(vaultId: String, enabled: Boolean) {
        uiState.update { state ->
            state.copy(
                notificationIntroVaults =
                    state.notificationIntroVaults.map { vault ->
                        if (vault.vaultId == vaultId) vault.copy(isEnabled = enabled) else vault
                    }
            )
        }
    }

    fun onNotificationVaultSheetDismiss() {
        uiState.update { it.copy(showNotificationVaultSheet = false) }
    }

    fun onNotificationVaultSheetDone() {
        val vaultsToOptIn = uiState.value.notificationIntroVaults
        uiState.update { it.copy(showNotificationVaultSheet = false) }
        viewModelScope.safeLaunch(
            onError = { e ->
                Timber.w(e, "Failed to opt in vaults for notifications")
                snackbarFlow.showMessage(pushNotificationErrorUiText(e), SnackbarType.Error)
            }
        ) {
            pushNotificationManager.setVaultsOptIn(vaultsToOptIn.map { it.vaultId to it.isEnabled })
        }
    }

    fun onEnableAll(enabled: Boolean) {
        uiState.update { state ->
            state.copy(
                notificationIntroVaults =
                    state.notificationIntroVaults.map { it.copy(isEnabled = enabled) }
            )
        }
    }

    companion object {
        internal const val REFRESH_CHAIN_DATA = "refresh_chain_data"

        // Window for coalescing per-chain balance updates so rows settle once per window instead
        // of reordering on every chain arrival; matches the leading debounce iOS uses (#4337).
        private val BALANCE_RENDER_WINDOW = 250.milliseconds

        // How recent a network read of a tab's list has to be for a resume to reuse it rather
        // than fetch again; the interval iOS throttles its DeFi screen's on-appear refresh by.
        private val RESUME_REFRESH_THROTTLE = 15.seconds
    }
}
