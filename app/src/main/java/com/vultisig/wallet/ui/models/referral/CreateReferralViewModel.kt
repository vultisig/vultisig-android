@file:OptIn(ExperimentalUuidApi::class)

package com.vultisig.wallet.ui.models.referral

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.vultisig.wallet.data.api.ThorChainApi
import com.vultisig.wallet.data.api.models.cosmos.NativeTxFeeRune
import com.vultisig.wallet.data.models.Address
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coins
import com.vultisig.wallet.data.models.DepositTransaction
import com.vultisig.wallet.data.models.GasFeeParams
import com.vultisig.wallet.data.models.TokenValue
import com.vultisig.wallet.data.repositories.AccountsRepository
import com.vultisig.wallet.data.repositories.BlockChainSpecificRepository
import com.vultisig.wallet.data.repositories.DepositTransactionRepository
import com.vultisig.wallet.data.usecases.GasFeeToEstimatedFeeUseCaseImpl
import com.vultisig.wallet.data.utils.decimals
import com.vultisig.wallet.data.utils.safeLaunch
import com.vultisig.wallet.data.utils.symbol
import com.vultisig.wallet.data.utils.toValue
import com.vultisig.wallet.ui.navigation.Destination
import com.vultisig.wallet.ui.navigation.Navigator
import com.vultisig.wallet.ui.navigation.Route
import com.vultisig.wallet.ui.utils.textAsFlow
import dagger.hilt.android.lifecycle.HiltViewModel
import java.math.BigInteger
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import vultisig.keysign.v1.TransactionType
import wallet.core.jni.CoinType

internal data class CreateReferralUiState(
    val searchStatus: SearchStatusType = SearchStatusType.DEFAULT,
    val yearExpiration: Int = 1,
    val formattedYearExpiration: String = "",
    val fees: FeesReferral = FeesReferral.Loading,
    val error: ReferralError? = null,
    val showInfoBox: Boolean = false,
)

internal interface FeesReferral {
    data object Loading : FeesReferral

    data object Error : FeesReferral

    data class Result(
        val registrationFeesToken: String = "",
        val registrationFeesPrice: String = "",
        val costFeesToken: String = "",
        val costFeesTokenAmount: String = "",
        val costFeesPrice: String = "",
    ) : FeesReferral
}

internal enum class SearchStatusType {
    DEFAULT,
    IS_SEARCHING,
    VALIDATION_ERROR,
    SUCCESS,
    ERROR,
}

internal enum class ReferralError {
    BALANCE_ERROR,
    UNKNOWN_ERROR,
}

internal fun SearchStatusType.isError(): Boolean {
    return this == SearchStatusType.VALIDATION_ERROR || this == SearchStatusType.ERROR
}

@HiltViewModel
internal class CreateReferralViewModel
@Inject
constructor(
    savedStateHandle: SavedStateHandle,
    private val navigator: Navigator<Destination>,
    private val thorChainApi: ThorChainApi,
    private val blockChainSpecificRepository: BlockChainSpecificRepository,
    private val gasFeeToEstimate: GasFeeToEstimatedFeeUseCaseImpl,
    private val accountsRepository: AccountsRepository,
    private val transactionRepository: DepositTransactionRepository,
) : ViewModel() {
    private val vaultId: String = savedStateHandle.toRoute<Route.ReferralCreation>().vaultId
    private var nativeRuneFees: NativeTxFeeRune? = null
    private var address: Address? = null

    val searchReferralTexFieldState = TextFieldState()
    val state = MutableStateFlow(CreateReferralUiState())

    init {
        loadYearExpiration()
        loadFees()
        loadAddress()
        observeReferralTextField()
    }

    private fun loadFees() {
        viewModelScope.safeLaunch(
            onError = { e ->
                Timber.e(e, "Failed to load referral fees")
                state.update { it.copy(fees = FeesReferral.Error) }
            }
        ) {
            state.update { it.copy(fees = FeesReferral.Loading) }

            nativeRuneFees = withContext(Dispatchers.IO) { thorChainApi.getTHORChainReferralFees() }

            val fees = withContext(Dispatchers.IO) { calculateFees() }

            state.update {
                it.copy(
                    fees =
                        FeesReferral.Result(
                            registrationFeesToken = fees.registrationFeesToken,
                            registrationFeesPrice = fees.registrationFeesPrice,
                            costFeesTokenAmount = fees.costFeesTokenAmount,
                            costFeesToken = fees.costFeesToken,
                            costFeesPrice = fees.costFeesPrice,
                        )
                )
            }
        }
    }

    private fun loadAddress() {
        viewModelScope.safeLaunch(onError = { e -> Timber.e(e, "Failed to load address") }) {
            accountsRepository.loadAddress(vaultId, Chain.ThorChain).collect { address ->
                this@CreateReferralViewModel.address = address
            }
        }
    }

    private suspend fun calculateFees(extraYears: Int = 1): FeesReferral.Result {
        val registrationTokenFees =
            (nativeRuneFees?.registerFeeRune ?: DEFAULT_REGISTRATION_FEES).toBigInteger()
        val extraFeesPerYear =
            (nativeRuneFees?.feePerBlock ?: DEFAULT_BLOCK_FEES).toBigInteger() *
                extraYears.toBigInteger() *
                BLOCKS_PER_YEAR

        val totalCost = registrationTokenFees + extraFeesPerYear

        val formattedRegistrationTokenFees =
            "${CoinType.THORCHAIN.toValue(registrationTokenFees)} ${CoinType.THORCHAIN.symbol}"
        val formattedCostTokenFees =
            "${CoinType.THORCHAIN.toValue(totalCost)} ${CoinType.THORCHAIN.symbol}"

        val formattedRegistrationFiatFees = registrationTokenFees.convertToFiat()
        val formattedCostFiatFees = totalCost.convertToFiat()

        return FeesReferral.Result(
            registrationFeesToken = formattedRegistrationTokenFees,
            registrationFeesPrice = formattedRegistrationFiatFees,
            costFeesToken = formattedCostTokenFees,
            costFeesTokenAmount = totalCost.toString(),
            costFeesPrice = formattedCostFiatFees,
        )
    }

    private fun loadYearExpiration() {
        val formattedDate = getFormattedDateByAdding(1)

        state.update { it.copy(formattedYearExpiration = formattedDate) }
    }

    fun onSearchReferralCode() {
        viewModelScope.launch {
            val referralCode = searchReferralTexFieldState.text.toString().trim()
            validateReferralCode(referralCode)?.let { _ ->
                state.update { it.copy(searchStatus = SearchStatusType.VALIDATION_ERROR) }
                return@launch
            }

            state.update { it.copy(searchStatus = SearchStatusType.IS_SEARCHING) }

            try {
                val available =
                    withContext(Dispatchers.IO) {
                        thorChainApi.isReferralCodeAvailable(referralCode)
                    }
                val status =
                    if (available) {
                        SearchStatusType.SUCCESS
                    } else {
                        SearchStatusType.ERROR
                    }
                state.update { it.copy(searchStatus = status) }
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                Timber.e(t)
                state.update { it.copy(searchStatus = SearchStatusType.DEFAULT) }
            }
        }
    }

    private fun observeReferralTextField() {
        viewModelScope.launch {
            searchReferralTexFieldState
                .textAsFlow()
                .onEach {
                    if (state.value.searchStatus != SearchStatusType.DEFAULT) {
                        state.update { it.copy(searchStatus = SearchStatusType.DEFAULT) }
                    }
                }
                .collect {}
        }
    }

    fun onDismissError() {
        viewModelScope.launch { state.update { it.copy(error = null) } }
    }

    fun onCleanReferralClick() {
        viewModelScope.launch {
            searchReferralTexFieldState.clearText()
            state.update { it.copy(searchStatus = SearchStatusType.DEFAULT) }
        }
    }

    fun onAddExpirationYear() {
        viewModelScope.launch {
            val totalToAdd = state.value.yearExpiration + 1
            updateFormattedDate(totalToAdd)
        }
    }

    fun onSubtractExpirationYear() {
        viewModelScope.launch {
            val totalToAdd = state.value.yearExpiration - 1
            updateFormattedDate(totalToAdd)
        }
    }

    private suspend fun updateFormattedDate(toAdd: Int) {
        if (nativeRuneFees == null) return
        val formattedDate = getFormattedDateByAdding(toAdd.toLong())
        val newFees = withContext(Dispatchers.IO) { calculateFees(toAdd) }

        state.update {
            it.copy(yearExpiration = toAdd, formattedYearExpiration = formattedDate, fees = newFees)
        }
    }

    fun onCreateReferralCode() {
        viewModelScope.launch {
            try {
                // perform validations
                val fees = state.value.fees
                require(fees is FeesReferral.Result) { "Can't proceed, error calculating toAmount" }
                val account =
                    address?.accounts?.find { it.token.isNativeToken }
                        ?: error("Can't load account")
                val balance = account.tokenValue?.value ?: BigInteger.ZERO
                val totalFees = fees.costFeesTokenAmount.toBigInteger()
                if (balance < totalFees) {
                    state.update { it.copy(error = ReferralError.BALANCE_ERROR) }
                    return@launch
                }

                // get specific and create transaction
                val address = account.token.address
                val referralCode = searchReferralTexFieldState.text.toString()
                val memo = "~:${referralCode.uppercase()}:THOR:$address:$address"
                val gasFees =
                    TokenValue(
                        value = nativeRuneFees?.value?.toBigInteger() ?: "2000000".toBigInteger(),
                        unit = CoinType.THORCHAIN.symbol,
                        decimals = CoinType.THORCHAIN.decimals,
                    )
                val toAmount = fees.costFeesTokenAmount.toBigInteger()
                val blockchainSpecific =
                    withContext(Dispatchers.IO) {
                        blockChainSpecificRepository
                            .getSpecific(
                                chain = Chain.ThorChain,
                                address = account.token.address,
                                token = account.token,
                                isDeposit = true,
                                memo = memo,
                                isSwap = false,
                                isMaxAmountEnabled = false,
                                transactionType = TransactionType.TRANSACTION_TYPE_UNSPECIFIED,
                                tokenAmountValue = fees.costFeesTokenAmount.toBigInteger(),
                                gasFee = gasFees,
                            )
                            .blockChainSpecific
                    }

                val tx =
                    DepositTransaction(
                        id = Uuid.random().toString(),
                        vaultId = vaultId,
                        srcToken = account.token,
                        srcAddress = address,
                        dstAddress = "",
                        memo = memo,
                        srcTokenValue = TokenValue(value = toAmount, token = account.token),
                        estimatedFees = gasFees,
                        estimateFeesFiat = gasFees.value.convertToFiat(),
                        blockChainSpecific = blockchainSpecific,
                    )

                transactionRepository.addTransaction(tx)

                navigator.route(Route.VerifyDeposit(vaultId, tx.id))
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                Timber.e(t)

                state.update { it.copy(error = ReferralError.UNKNOWN_ERROR) }
            }
        }
    }

    private fun getFormattedDateByAdding(add: Long): String {
        val currentDate = LocalDate.now()
        val nextYearDate = currentDate.plusYears(add)
        val formatter = DateTimeFormatter.ofPattern(DATE_FORMAT, Locale.getDefault())
        return nextYearDate.format(formatter)
    }

    private suspend fun BigInteger.convertToFiat(): String {
        val gasFeeParams =
            Coins.coins[Chain.ThorChain]?.first()?.let { selectedCoin ->
                GasFeeParams(
                    gasLimit = BigInteger.ONE,
                    gasFee = TokenValue(this, "RUNE", 8),
                    selectedToken = selectedCoin,
                )
            } ?: error("Can't calculate fees")

        return gasFeeToEstimate.invoke(gasFeeParams).formattedFiatValue
    }

    fun setInfoBoxVisibility(visible: Boolean) {
        state.update { it.copy(showInfoBox = visible) }
    }

    internal companion object {
        private const val DEFAULT_REGISTRATION_FEES = "1000000000"
        internal const val DEFAULT_BLOCK_FEES = "20"

        internal const val DATE_FORMAT = "d MMMM yyyy"

        val BLOCKS_PER_YEAR = "5256000".toBigInteger()
    }
}
