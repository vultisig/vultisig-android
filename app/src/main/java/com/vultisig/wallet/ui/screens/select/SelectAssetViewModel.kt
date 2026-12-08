@file:OptIn(ExperimentalCoroutinesApi::class, ExperimentalUuidApi::class)

package com.vultisig.wallet.ui.screens.select

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.vultisig.wallet.data.models.Account
import com.vultisig.wallet.data.models.Address
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coin
import com.vultisig.wallet.data.models.ImageModel
import com.vultisig.wallet.data.models.canAddCustomToken
import com.vultisig.wallet.data.models.getCoinLogo
import com.vultisig.wallet.data.models.isLpToken
import com.vultisig.wallet.data.models.isRippleIssuedToken
import com.vultisig.wallet.data.models.isSecuredAsset
import com.vultisig.wallet.data.models.isSwapSupported
import com.vultisig.wallet.data.models.logo
import com.vultisig.wallet.data.models.matchesSearch
import com.vultisig.wallet.data.repositories.AccountsRepository
import com.vultisig.wallet.data.repositories.RequestResultRepository
import com.vultisig.wallet.data.repositories.VaultRepository
import com.vultisig.wallet.data.usecases.EnableTokenUseCase
import com.vultisig.wallet.data.usecases.chaintokens.GetChainTokensUseCase
import com.vultisig.wallet.ui.models.mappers.FiatValueToStringMapper
import com.vultisig.wallet.ui.models.mappers.TokenValueToDecimalUiStringMapper
import com.vultisig.wallet.ui.models.token.TokenSelectionViewModel.Companion.REQUEST_SEARCHED_TOKEN_ID
import com.vultisig.wallet.ui.models.vault.NetworkUiModel
import com.vultisig.wallet.ui.navigation.Destination
import com.vultisig.wallet.ui.navigation.Navigator
import com.vultisig.wallet.ui.navigation.Route
import com.vultisig.wallet.ui.utils.textAsFlow
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.uuid.ExperimentalUuidApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber

internal data class SelectAssetUiModel(
    val selectedChain: Chain = Chain.ThorChain,
    val chains: List<NetworkUiModel> = emptyList(),
    val assets: List<AssetUiModel> = emptyList(),
    val canAddCustomToken: Boolean = false,
    val isLoadingTokens: Boolean = false,
)

internal data class AssetUiModel(
    val token: Coin,
    val logo: ImageModel,
    val title: String,
    val subtitle: String,
    val amount: String,
    val value: String,
    val isDisabled: Boolean = false,
    val isSecuredAsset: Boolean = false,
)

@HiltViewModel
internal class SelectAssetViewModel
@Inject
constructor(
    savedStateHandle: SavedStateHandle,
    private val navigator: Navigator<Destination>,
    private val mapTokenValueToDecimalUiString: TokenValueToDecimalUiStringMapper,
    private val fiatValueToString: FiatValueToStringMapper,
    private val accountRepository: AccountsRepository,
    private val requestResultRepository: RequestResultRepository,
    private val getChainTokens: GetChainTokensUseCase,
    private val vaultRepository: VaultRepository,
    private val enableTokenUseCase: EnableTokenUseCase,
) : ViewModel() {

    private val args = savedStateHandle.toRoute<Route.SelectAsset>()
    private val vaultId = args.vaultId
    private val filter = args.networkFilters

    val searchFieldState = TextFieldState()

    val state =
        MutableStateFlow(
            Chain.fromRaw(args.preselectedNetworkId).let { chain ->
                SelectAssetUiModel(selectedChain = chain, canAddCustomToken = chain.canAddCustomToken)
            }
        )

    // A custom token is written straight to the vault, and loadAddress reads the vault once per
    // subscription, so the picker only picks the new token up when this restarts the chain flow.
    private val assetsRefreshTrigger = MutableStateFlow(0)

    init {
        collectAssets()
        loadAllAvailableNetworks()
    }

    private fun collectAssets() {
        viewModelScope.launch {
            val vault = vaultRepository.get(vaultId) ?: return@launch
            state
                .map { it.selectedChain }
                .combine(assetsRefreshTrigger) { chain, refresh -> chain to refresh }
                .distinctUntilChanged()
                .flatMapLatest { (chain, _) ->
                    combine(
                        accountRepository.loadAddress(vaultId, chain).catch {
                            Timber.e(it)
                            emit(Address(chain = chain, address = "", accounts = emptyList()))
                        },
                        getChainTokens(chain, vault)
                            .catch {
                                Timber.e(it)
                                emit(emptyList())
                            }
                            .map { coinList ->
                                coinList
                                    .filterNot {
                                        it.isNativeToken || it.isLpToken || it.isRippleIssuedToken
                                    }
                                    .map { coin ->
                                        AssetUiModel(
                                            token = coin,
                                            logo = getCoinLogo(coin.logo),
                                            title = coin.ticker,
                                            subtitle = coin.chain.displayName,
                                            amount = "0",
                                            value = "0",
                                            isDisabled = true,
                                            isSecuredAsset = coin.isSecuredAsset(),
                                        )
                                    }
                            }
                            .withLoadingFlag(),
                        searchFieldState.textAsFlow().map { it.toString() },
                    ) { account, (allTokens, isLoadingTokens), query ->
                        val filteredAssets =
                            account.accounts
                                .asSequence()
                                .filter { it.token.matchesSearch(query) }
                                .filterNot {
                                    filter == Route.SelectNetwork.Filters.SwapAvailable &&
                                        (it.token.isLpToken || it.token.isRippleIssuedToken)
                                }
                                .sortedWith(
                                    compareByDescending<Account> { it.token.isNativeToken }
                                        .thenBy { it.token.ticker }
                                )
                                .toList()
                                .map {
                                    AssetUiModel(
                                        token = it.token,
                                        logo = getCoinLogo(it.token.logo),
                                        title = it.token.ticker,
                                        subtitle = it.token.chain.displayName,
                                        amount =
                                            it.tokenValue?.let(mapTokenValueToDecimalUiString)
                                                ?: "0",
                                        value =
                                            it.fiatValue?.let { fiatValueToString.invoke(it) }
                                                ?: "0",
                                        isSecuredAsset = it.token.isSecuredAsset(),
                                    )
                                }

                        val filteredTokenIds = filteredAssets.map { it.token.id }.toSet()
                        val additionalAssets =
                            allTokens.filter {
                                it.token.matchesSearch(query) && it.token.id !in filteredTokenIds
                            }

                        (filteredAssets + additionalAssets) to isLoadingTokens
                    }
                }
                .onEach { (assets, isLoadingTokens) ->
                    state.update { it.copy(assets = assets, isLoadingTokens = isLoadingTokens) }
                }
                .launchIn(this)
        }
    }

    private var isSelecting = false
    private var addCustomTokenJob: Job? = null

    fun selectAsset(asset: AssetUiModel) {
        // Guards against a double-tap on two rows (realistically possible now that same-ticker
        // secured assets can be co-visible) firing two concurrent enable+respond calls before the
        // first completes.
        if (isSelecting) return
        isSelecting = true
        viewModelScope.launch {
            val isDisabled = asset.isDisabled
            if (isDisabled) {
                enableTokenUseCase.invoke(vaultId, asset.token)
            }
            val callbackAsset = AssetSelected(asset.token, isDisabled)
            requestResultRepository.respond(args.requestId, callbackAsset)
            navigator.navigate(Destination.Back)
        }
    }

    fun selectChain(chain: Chain) {
        state.update { it.copy(selectedChain = chain, canAddCustomToken = chain.canAddCustomToken) }
    }

    fun addCustomToken() {
        val chain = state.value.selectedChain
        // One waiter at a time: dismissing the custom-token sheet leaves the previous request
        // suspended, and a second tap would otherwise enable the next token twice.
        addCustomTokenJob?.cancel()
        addCustomTokenJob =
            viewModelScope.launch {
                navigator.route(Route.CustomToken(chain.raw))
                val addedToken =
                    requestResultRepository.request<Coin>(REQUEST_SEARCHED_TOKEN_ID)
                        ?: return@launch
                enableTokenUseCase(vaultId, addedToken)
                assetsRefreshTrigger.update { it + 1 }
                // The query that found nothing still filters the list, so point it at what was
                // just added instead of leaving the user on the same empty state.
                searchFieldState.setTextAndPlaceCursorAtEnd(addedToken.ticker)
            }
    }

    fun back() {
        viewModelScope.launch {
            requestResultRepository.respond(args.requestId, null)
            navigator.navigate(Destination.Back)
        }
    }

    private fun loadAllAvailableNetworks() {
        viewModelScope.launch {
            val availableChains =
                vaultRepository
                    .getEnabledChains(vaultId)
                    .first()
                    .map { chain ->
                        NetworkUiModel(chain = chain, logo = chain.logo, title = chain.displayName)
                    }
                    .filter {
                        when (filter) {
                            Route.SelectNetwork.Filters.SwapAvailable -> it.chain.isSwapSupported
                            else -> true
                        }
                    }
                    .sortedByDescending { it.chain.id == state.value.selectedChain.id }

            state.update { it.copy(chains = availableChains) }
        }
    }
}

/**
 * Pairs every emission with whether the source is still running, so the catalog's later, slower
 * longtail emission (Jupiter, 1inch) isn't mistaken for "nothing matches" while it is in flight.
 */
private fun <T> Flow<List<T>>.withLoadingFlag(): Flow<Pair<List<T>, Boolean>> = flow {
    var latest = emptyList<T>()
    emit(latest to true)
    collect {
        latest = it
        emit(it to true)
    }
    emit(latest to false)
}

data class AssetSelected(val token: Coin, val isDisabled: Boolean)
