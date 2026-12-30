package com.vultisig.wallet.ui.models.vault

import androidx.lifecycle.SavedStateHandle
import com.vultisig.wallet.data.models.Address
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coins
import com.vultisig.wallet.data.models.CryptoConnectionType
import com.vultisig.wallet.data.models.HomeBalanceDisplay
import com.vultisig.wallet.data.models.SigningLibType
import com.vultisig.wallet.data.models.Vault
import com.vultisig.wallet.data.repositories.AccountsRepository
import com.vultisig.wallet.data.repositories.AddressBalancesUpdate
import com.vultisig.wallet.data.repositories.BalanceRepository
import com.vultisig.wallet.data.repositories.BalanceVisibilityRepository
import com.vultisig.wallet.data.repositories.ConfirmedTransaction
import com.vultisig.wallet.data.repositories.CryptoConnectionTypeRepository
import com.vultisig.wallet.data.repositories.DefaultDeFiChainsRepository
import com.vultisig.wallet.data.repositories.LastOpenedVaultRepository
import com.vultisig.wallet.data.repositories.RequestResultRepository
import com.vultisig.wallet.data.repositories.TransactionHistoryRepository
import com.vultisig.wallet.data.repositories.VaultDataStoreRepository
import com.vultisig.wallet.data.repositories.VaultRepository
import com.vultisig.wallet.data.usecases.HasCircleAccountUseCase
import com.vultisig.wallet.data.usecases.RefreshPendingTransactionsUseCase
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Covers home's lists being re-read when it comes back to the front — DeFi positions are managed a
 * screen deeper, and a send or swap settles after the wallet balances were last read — and the
 * wallet balances being re-read when one of the vault's transactions confirms.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class VaultAccountsViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    private lateinit var accountsRepository: AccountsRepository
    private lateinit var vaultRepository: VaultRepository
    private lateinit var lastOpenedVaultRepository: LastOpenedVaultRepository
    private lateinit var cryptoConnectionTypeRepository: CryptoConnectionTypeRepository
    private lateinit var defaultDeFiChainsRepository: DefaultDeFiChainsRepository
    private lateinit var balanceVisibilityRepository: BalanceVisibilityRepository
    private lateinit var vaultDataStoreRepository: VaultDataStoreRepository
    private lateinit var requestResultRepository: RequestResultRepository
    private lateinit var hasCircleAccount: HasCircleAccountUseCase
    private lateinit var transactionHistoryRepository: TransactionHistoryRepository
    private lateinit var refreshPendingTransactions: RefreshPendingTransactionsUseCase
    private lateinit var balanceRepository: BalanceRepository

    private val confirmedTransactions = MutableSharedFlow<ConfirmedTransaction>()

    private val connectionType = MutableStateFlow(CryptoConnectionType.Wallet)

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        accountsRepository = mockk(relaxed = true)
        vaultRepository = mockk(relaxed = true)
        lastOpenedVaultRepository = mockk(relaxed = true)
        cryptoConnectionTypeRepository = mockk(relaxed = true)
        defaultDeFiChainsRepository = mockk(relaxed = true)
        balanceVisibilityRepository = mockk(relaxed = true)
        vaultDataStoreRepository = mockk(relaxed = true)
        requestResultRepository = mockk(relaxed = true)
        hasCircleAccount = mockk(relaxed = true)
        transactionHistoryRepository = mockk(relaxed = true)
        refreshPendingTransactions = mockk(relaxed = true)
        balanceRepository = mockk(relaxed = true)

        every { transactionHistoryRepository.confirmedTransactions } returns confirmedTransactions
        every { lastOpenedVaultRepository.lastOpenedVaultId } returns flowOf(VAULT_ID)
        coEvery { vaultRepository.get(VAULT_ID) } returns VAULT
        every { cryptoConnectionTypeRepository.activeCryptoConnectionFlow } returns connectionType
        every { accountsRepository.loadAddressBalances(VAULT_ID) } returns flowOf()
        coEvery { accountsRepository.loadDeFiAddresses(VAULT_ID, any()) } returns
            flowOf(emptyList())
        every { defaultDeFiChainsRepository.getDefaultChains(VAULT_ID) } returns flowOf(emptySet())
        coEvery { balanceVisibilityRepository.getVisibility(VAULT_ID) } returns true
        coEvery { hasCircleAccount(any()) } returns false
        coEvery { vaultDataStoreRepository.readBackupStatus(VAULT_ID) } returns flowOf(true)
        coEvery { requestResultRepository.request<Unit>(any()) } returns Unit
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `returning to the DeFi tab re-reads the positions`() = runTest {
        connectionType.value = CryptoConnectionType.Defi
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.onScreenResumed()
        advanceUntilIdle()

        // A network read, not the cached one the first load settles for: the position that changed
        // one screen deeper is only visible once its balance is fetched again.
        coVerify(atLeast = 1) { accountsRepository.loadDeFiAddresses(VAULT_ID, true) }
    }

    @Test
    fun `returning to the wallet tab leaves the DeFi list alone`() = runTest {
        connectionType.value = CryptoConnectionType.Wallet
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.onScreenResumed()
        advanceUntilIdle()

        coVerify(exactly = 0) { accountsRepository.loadDeFiAddresses(VAULT_ID, true) }
    }

    @Test
    fun `a confirmed transaction of the open vault re-reads the wallet balances`() = runTest {
        viewModel()
        runCurrent()

        // Straight after the first load, inside the resume throttle: that load is the one that may
        // have read the balance before the transaction was mined.
        confirmedTransactions.emit(ConfirmedTransaction(VAULT_ID, Chain.ThorChain, ADDRESS))
        runCurrent()

        verify(exactly = 2) { accountsRepository.loadAddressBalances(VAULT_ID) }
    }

    @Test
    fun `a confirmed transaction drops the sender's cached balance before re-reading`() = runTest {
        viewModel()
        runCurrent()

        // THORChain's bank balance is cached for longer than a block takes: the load Home ran on
        // Done would otherwise be answered again with the pre-transaction amount.
        confirmedTransactions.emit(ConfirmedTransaction(VAULT_ID, Chain.ThorChain, ADDRESS))
        runCurrent()

        coVerifyOrder {
            balanceRepository.invalidateBankBalance(Chain.ThorChain, ADDRESS)
            accountsRepository.loadAddressBalances(VAULT_ID)
        }
    }

    @Test
    fun `a failed cache drop still re-reads the balances`() = runTest {
        coEvery { balanceRepository.invalidateBankBalance(any(), any()) } throws
            IllegalStateException("boom")
        viewModel()
        runCurrent()

        confirmedTransactions.emit(ConfirmedTransaction(VAULT_ID, Chain.ThorChain, ADDRESS))
        runCurrent()
        confirmedTransactions.emit(ConfirmedTransaction(VAULT_ID, Chain.ThorChain, ADDRESS))
        runCurrent()

        // Both confirmations reload: the failure neither skips the read nor ends the collector.
        verify(exactly = 3) { accountsRepository.loadAddressBalances(VAULT_ID) }
    }

    @Test
    fun `a confirmed transaction without a sending address drops the vault's own entry`() =
        runTest {
            coEvery { vaultRepository.get(VAULT_ID) } returns
                VAULT.copy(coins = listOf(Coins.ThorChain.RUNE.copy(address = ADDRESS)))
            viewModel()
            runCurrent()

            // Legacy swap rows don't record the sender; on that chain it is this vault's account.
            confirmedTransactions.emit(ConfirmedTransaction(VAULT_ID, Chain.ThorChain, null))
            runCurrent()

            coVerifyOrder {
                balanceRepository.invalidateBankBalance(Chain.ThorChain, ADDRESS)
                accountsRepository.loadAddressBalances(VAULT_ID)
            }
            verify(exactly = 2) { accountsRepository.loadAddressBalances(VAULT_ID) }
        }

    @Test
    fun `a confirmed transaction on a chain the vault lacks re-reads without a cache drop`() =
        runTest {
            viewModel()
            runCurrent()

            confirmedTransactions.emit(ConfirmedTransaction(VAULT_ID, Chain.ThorChain, null))
            runCurrent()

            coVerify(exactly = 0) { balanceRepository.invalidateBankBalance(any(), any()) }
            verify(exactly = 2) { accountsRepository.loadAddressBalances(VAULT_ID) }
        }

    @Test
    fun `switching vaults while the cache drop waits skips the stale reload`() = runTest {
        val vaultIds = MutableSharedFlow<String?>(replay = 1)
        vaultIds.emit(VAULT_ID)
        every { lastOpenedVaultRepository.lastOpenedVaultId } returns vaultIds
        coEvery { vaultRepository.get(OTHER_VAULT_ID) } returns VAULT.copy(id = OTHER_VAULT_ID)
        every { accountsRepository.loadAddressBalances(OTHER_VAULT_ID) } returns flowOf()
        coEvery { accountsRepository.loadDeFiAddresses(OTHER_VAULT_ID, any()) } returns
            flowOf(emptyList())
        every { defaultDeFiChainsRepository.getDefaultChains(OTHER_VAULT_ID) } returns
            flowOf(emptySet())
        coEvery { balanceVisibilityRepository.getVisibility(OTHER_VAULT_ID) } returns true
        coEvery { vaultDataStoreRepository.readBackupStatus(OTHER_VAULT_ID) } returns flowOf(true)
        // The drop waits on the address's cache lock while a balance fetch holds it.
        val fetchInFlight = CompletableDeferred<Unit>()
        coEvery { balanceRepository.invalidateBankBalance(any(), any()) } coAnswers
            {
                fetchInFlight.await()
            }
        viewModel()
        runCurrent()

        confirmedTransactions.emit(ConfirmedTransaction(VAULT_ID, Chain.ThorChain, ADDRESS))
        runCurrent()
        vaultIds.emit(OTHER_VAULT_ID)
        runCurrent()
        fetchInFlight.complete(Unit)
        runCurrent()

        // Only the first load: a reload of the old vault now would cancel the new vault's load and
        // show the old vault's rows under the new one's name.
        verify(exactly = 1) { accountsRepository.loadAddressBalances(VAULT_ID) }
        verify(exactly = 1) { accountsRepository.loadAddressBalances(OTHER_VAULT_ID) }
    }

    @Test
    fun `a confirmed transaction of another vault leaves the balances alone`() = runTest {
        viewModel()
        runCurrent()

        confirmedTransactions.emit(ConfirmedTransaction(OTHER_VAULT_ID, Chain.ThorChain, ADDRESS))
        runCurrent()

        verify(exactly = 1) { accountsRepository.loadAddressBalances(VAULT_ID) }
        coVerify(exactly = 0) { balanceRepository.invalidateBankBalance(any(), any()) }
    }

    @Test
    fun `returning to the wallet tab re-reads balances and re-checks pending transactions`() =
        runTest {
            connectionType.value = CryptoConnectionType.Wallet
            val viewModel = viewModel()
            runCurrent()

            advanceTimeBy(THROTTLE_WINDOW + 1.seconds)
            viewModel.onScreenResumed()
            runCurrent()

            verify(exactly = 2) { accountsRepository.loadAddressBalances(VAULT_ID) }
            coVerify(exactly = 1) { refreshPendingTransactions(VAULT_ID, any()) }
        }

    @Test
    fun `returning to the wallet tab right after a load reuses it`() = runTest {
        connectionType.value = CryptoConnectionType.Wallet
        val viewModel = viewModel()
        runCurrent()

        viewModel.onScreenResumed()
        runCurrent()

        verify(exactly = 1) { accountsRepository.loadAddressBalances(VAULT_ID) }
        coVerify(exactly = 0) { refreshPendingTransactions(any(), any()) }
    }

    @Test
    fun `a second wallet-tab resume within the window fetches nothing more`() = runTest {
        connectionType.value = CryptoConnectionType.Wallet
        val viewModel = viewModel()
        runCurrent()

        advanceTimeBy(THROTTLE_WINDOW + 1.seconds)
        viewModel.onScreenResumed()
        runCurrent()
        viewModel.onScreenResumed()
        runCurrent()

        verify(exactly = 2) { accountsRepository.loadAddressBalances(VAULT_ID) }
        coVerify(exactly = 1) { refreshPendingTransactions(VAULT_ID, any()) }
    }

    @Test
    fun `returning to the DeFi tab leaves the wallet balances alone`() = runTest {
        connectionType.value = CryptoConnectionType.Defi
        val viewModel = viewModel()
        runCurrent()

        advanceTimeBy(THROTTLE_WINDOW + 1.seconds)
        viewModel.onScreenResumed()
        runCurrent()

        verify(exactly = 1) { accountsRepository.loadAddressBalances(VAULT_ID) }
        coVerify(exactly = 0) { refreshPendingTransactions(any(), any()) }
    }

    @Test
    fun `pulling to refresh on the DeFi tab refreshes the list being pulled`() = runTest {
        connectionType.value = CryptoConnectionType.Defi
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.refreshData()
        advanceUntilIdle()

        coVerify(atLeast = 1) { accountsRepository.loadDeFiAddresses(VAULT_ID, true) }
    }

    @Test
    fun `resuming right after a read reuses it instead of fetching again`() = runTest {
        connectionType.value = CryptoConnectionType.Defi
        val viewModel = viewModel()
        runCurrent()

        // Stands in for anything that reloads the list on its own on the way back — the chain
        // picker does exactly this once its result lands, a step before home resumes behind it.
        viewModel.refreshData()
        runCurrent()
        viewModel.onScreenResumed()
        runCurrent()

        coVerify(exactly = 1) { accountsRepository.loadDeFiAddresses(VAULT_ID, true) }
    }

    @Test
    fun `resuming once the read has gone stale fetches again`() = runTest {
        connectionType.value = CryptoConnectionType.Defi
        val viewModel = viewModel()
        runCurrent()

        viewModel.refreshData()
        runCurrent()
        advanceTimeBy(THROTTLE_WINDOW + 1.seconds)
        viewModel.onScreenResumed()
        runCurrent()

        coVerify(exactly = 2) { accountsRepository.loadDeFiAddresses(VAULT_ID, true) }
    }

    @Test
    fun `pulling on the DeFi tab keeps the spinner up until the DeFi list lands`() = runTest {
        connectionType.value = CryptoConnectionType.Defi
        val deFiAddresses = Channel<List<Address>>(Channel.UNLIMITED)
        coEvery { accountsRepository.loadDeFiAddresses(VAULT_ID, true) } returns
            deFiAddresses.consumeAsFlow()
        // The wallet stream is done as soon as the pull starts; it says nothing about the DeFi
        // rows the user is actually pulling on.
        every { accountsRepository.loadAddressBalances(VAULT_ID) } returns
            flowOf(AddressBalancesUpdate(addresses = emptyList(), isComplete = true))
        val viewModel = viewModel()
        runCurrent()

        viewModel.refreshData()
        runCurrent()

        viewModel.uiState.value.isRefreshing shouldBe true

        deFiAddresses.close()
        runCurrent()

        viewModel.uiState.value.isRefreshing shouldBe false
    }

    @Test
    fun `pulling on the wallet tab still ends with the wallet stream`() = runTest {
        connectionType.value = CryptoConnectionType.Wallet
        every { accountsRepository.loadAddressBalances(VAULT_ID) } returns
            flowOf(AddressBalancesUpdate(addresses = emptyList(), isComplete = true))
        val viewModel = viewModel()
        runCurrent()

        viewModel.refreshData()
        runCurrent()

        viewModel.uiState.value.isRefreshing shouldBe false
    }

    @Test
    fun `an unrelated preference write does not reload the vault`() = runTest {
        connectionType.value = CryptoConnectionType.Defi
        val vaultIds = MutableSharedFlow<String?>(replay = 1)
        vaultIds.emit(VAULT_ID)
        every { lastOpenedVaultRepository.lastOpenedVaultId } returns vaultIds

        viewModel()
        advanceUntilIdle()

        // AppDataStore reads the whole preferences file, so a write to any other key re-emits the
        // id already on screen. Emitted from a SharedFlow, like the DataStore one it stands in
        // for: a StateFlow would conflate the repeat away before the screen ever saw it.
        vaultIds.emit(VAULT_ID)
        advanceUntilIdle()

        verify(exactly = 1) { accountsRepository.loadAddressBalances(VAULT_ID) }
        coVerify(exactly = 1) { accountsRepository.loadDeFiAddresses(VAULT_ID, any()) }
    }

    @Test
    fun `a reload landing mid-pull still takes the spinner down`() = runTest {
        connectionType.value = CryptoConnectionType.Defi
        val deFiAddresses = Channel<List<Address>>(Channel.UNLIMITED)
        coEvery { accountsRepository.loadDeFiAddresses(VAULT_ID, true) } returns
            deFiAddresses.receiveAsFlow()
        val viewModel = viewModel()
        runCurrent()

        viewModel.refreshData()
        runCurrent()

        viewModel.uiState.value.isRefreshing shouldBe true

        // Reachable from the wallet tab: its chain picker reloads everything on the way back, the
        // DeFi list included, cancelling the fetch the pull started on the other tab is waiting on.
        viewModel.setCryptoConnectionType(CryptoConnectionType.Wallet)
        viewModel.openAddChainAccount()
        runCurrent()

        // The replacement carries the pull's read forward instead of answering it from the cache,
        // so the pull still ends on a fetch rather than leaving the spinner up for good.
        coVerify(exactly = 2) { accountsRepository.loadDeFiAddresses(VAULT_ID, true) }

        deFiAddresses.close()
        runCurrent()

        viewModel.uiState.value.isRefreshing shouldBe false
    }

    @Test
    fun `backing the vault up takes the warning down`() = runTest {
        val isBackedUp = MutableStateFlow(false)
        coEvery { vaultDataStoreRepository.readBackupStatus(VAULT_ID) } returns isBackedUp
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.uiState.value.showBackupWarning shouldBe true

        // Backing up happens a screen away while this one is still alive.
        isBackedUp.value = true
        advanceUntilIdle()

        viewModel.uiState.value.showBackupWarning shouldBe false
    }

    @Test
    fun `an empty list is not the no-chains-enabled state until the accounts flow emits`() =
        runTest {
            val balances = Channel<AddressBalancesUpdate>(Channel.UNLIMITED)
            every { accountsRepository.loadAddressBalances(VAULT_ID) } returns
                balances.consumeAsFlow()
            val viewModel = viewModel()
            advanceUntilIdle()

            // Deriving the addresses and reading their cached balances takes seconds on a cold
            // start
            // with many chains; until that first emission lands, an empty list says nothing about
            // which chains the user enabled.
            viewModel.uiState.value.accountsOf(CryptoConnectionType.Wallet).shouldBeEmpty()
            viewModel.uiState.value.areAccountsLoaded(CryptoConnectionType.Wallet) shouldBe false

            balances.send(AddressBalancesUpdate(addresses = emptyList(), isComplete = false))
            advanceUntilIdle()

            // The cached snapshot is the first emission, so the guard lifts without waiting on the
            // network — a vault that really has every chain disabled still reads as such.
            viewModel.uiState.value.accountsOf(CryptoConnectionType.Wallet).shouldBeEmpty()
            viewModel.uiState.value.areAccountsLoaded(CryptoConnectionType.Wallet) shouldBe true
        }

    @Test
    fun `switching vaults re-arms the guard until the next vault's accounts land`() = runTest {
        val vaultIds = MutableSharedFlow<String?>(replay = 1)
        vaultIds.emit(VAULT_ID)
        every { lastOpenedVaultRepository.lastOpenedVaultId } returns vaultIds
        every { accountsRepository.loadAddressBalances(VAULT_ID) } returns
            flowOf(AddressBalancesUpdate(addresses = emptyList(), isComplete = true))
        every { accountsRepository.loadAddressBalances(OTHER_VAULT_ID) } returns
            Channel<AddressBalancesUpdate>(Channel.UNLIMITED).consumeAsFlow()
        coEvery { vaultRepository.get(OTHER_VAULT_ID) } returns VAULT.copy(id = OTHER_VAULT_ID)
        coEvery { accountsRepository.loadDeFiAddresses(OTHER_VAULT_ID, any()) } returns
            flowOf(emptyList())
        every { defaultDeFiChainsRepository.getDefaultChains(OTHER_VAULT_ID) } returns
            flowOf(emptySet())
        coEvery { balanceVisibilityRepository.getVisibility(OTHER_VAULT_ID) } returns true
        coEvery { vaultDataStoreRepository.readBackupStatus(OTHER_VAULT_ID) } returns flowOf(true)
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.uiState.value.areAccountsLoaded(CryptoConnectionType.Wallet) shouldBe true

        vaultIds.emit(OTHER_VAULT_ID)
        advanceUntilIdle()

        // The previous vault's rows are dropped on the switch, so the empty list left behind is
        // once again "not loaded yet" rather than "this vault has no chains".
        viewModel.uiState.value.areAccountsLoaded(CryptoConnectionType.Wallet) shouldBe false
    }

    @Test
    fun `the DeFi tab waits on its own flow rather than the wallet one`() = runTest {
        connectionType.value = CryptoConnectionType.Defi
        val deFiAddresses = Channel<List<Address>>(Channel.UNLIMITED)
        coEvery { accountsRepository.loadDeFiAddresses(VAULT_ID, any()) } returns
            deFiAddresses.consumeAsFlow()
        // The wallet list is loaded either way, and on this tab it says nothing about whether the
        // positions the user is looking at have arrived.
        every { accountsRepository.loadAddressBalances(VAULT_ID) } returns
            flowOf(AddressBalancesUpdate(addresses = emptyList(), isComplete = true))
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.uiState.value.areAccountsLoaded(CryptoConnectionType.Defi) shouldBe false

        deFiAddresses.send(emptyList())
        advanceUntilIdle()

        viewModel.uiState.value.areAccountsLoaded(CryptoConnectionType.Defi) shouldBe true
    }

    private fun viewModel() =
        VaultAccountsViewModel(
            savedStateHandle = SavedStateHandle(),
            navigator = mockk(relaxed = true),
            requestResultRepository = requestResultRepository,
            addressToUiModelMapper = mockk(relaxed = true),
            fiatValueToStringMapper = mockk(relaxed = true),
            vaultRepository = vaultRepository,
            vaultDataStoreRepository = vaultDataStoreRepository,
            accountsRepository = accountsRepository,
            balanceVisibilityRepository = balanceVisibilityRepository,
            vaultMetadataRepo = mockk(relaxed = true),
            isGlobalBackupReminderRequired = mockk(relaxed = true),
            setNeverShowGlobalBackupReminder = mockk(relaxed = true),
            lastOpenedVaultRepository = lastOpenedVaultRepository,
            enableTokenUseCase = mockk(relaxed = true),
            promoBannerDismissalRepository = mockk(relaxed = true),
            referralCodeSettingsRepository = mockk(relaxed = true),
            cryptoConnectionTypeRepository = cryptoConnectionTypeRepository,
            defaultDeFiChainsRepository = defaultDeFiChainsRepository,
            homeDisplayRepository =
                mockk {
                    every { balanceDisplay } returns flowOf(HomeBalanceDisplay.Separate)
                    coEvery { hasSeenSwipeHint() } returns true
                },
            hasCircleAccount = hasCircleAccount,
            tiersNFTRepository = mockk(relaxed = true),
            remoteNFTService = mockk(relaxed = true),
            pushNotificationManager = mockk(relaxed = true),
            snackbarFlow = mockk(relaxed = true),
            transactionHistoryRepository = transactionHistoryRepository,
            balanceRepository = balanceRepository,
            refreshPendingTransactions = refreshPendingTransactions,
            ioDispatcher = testDispatcher,
        )

    private companion object {
        const val VAULT_ID = "vault-id"
        const val OTHER_VAULT_ID = "other-vault-id"
        const val ADDRESS = "thor1sender"

        // Mirrors RESUME_REFRESH_THROTTLE, which is private to the ViewModel.
        val THROTTLE_WINDOW = 15.seconds

        val VAULT =
            Vault(
                id = VAULT_ID,
                name = "vault",
                pubKeyECDSA = "",
                pubKeyEDDSA = "",
                hexChainCode = "",
                localPartyID = "",
                signers = emptyList(),
                resharePrefix = "",
                libType = SigningLibType.DKLS,
            )
    }
}
