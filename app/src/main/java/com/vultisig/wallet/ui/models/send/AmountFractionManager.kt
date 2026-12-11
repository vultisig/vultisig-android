package com.vultisig.wallet.ui.models.send

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import com.vultisig.wallet.R
import com.vultisig.wallet.data.blockchain.FeeServiceComposite
import com.vultisig.wallet.data.blockchain.cosmos.TerraClassicTax
import com.vultisig.wallet.data.blockchain.model.Transfer
import com.vultisig.wallet.data.blockchain.model.VaultData
import com.vultisig.wallet.data.chains.helpers.CardanoHelper
import com.vultisig.wallet.data.models.Account
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.TokenStandard
import com.vultisig.wallet.data.models.TokenValue
import com.vultisig.wallet.data.models.Vault
import com.vultisig.wallet.data.models.getDustThreshold
import com.vultisig.wallet.data.models.getPubKeyByChain
import com.vultisig.wallet.data.models.payload.BlockChainSpecific
import com.vultisig.wallet.data.repositories.BlockChainSpecificAndUtxo
import com.vultisig.wallet.data.repositories.TokenRepository
import com.vultisig.wallet.data.usecases.GetAvailableTokenBalanceUseCase
import com.vultisig.wallet.ui.models.send.submit.BitcoinPlanService
import com.vultisig.wallet.ui.screens.v2.defi.model.DeFiNavActions
import com.vultisig.wallet.ui.utils.UiText
import com.vultisig.wallet.ui.utils.asAddressInput
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import wallet.core.jni.proto.Common.SigningError

internal class AmountFractionManager(
    private val scope: CoroutineScope,
    private val tokenAmountFieldState: TextFieldState,
    private val addressFieldState: TextFieldState,
    private val memoFieldState: TextFieldState,
    private val uiState: MutableStateFlow<SendFormUiModel>,
    private val gasFee: MutableStateFlow<TokenValue?>,
    private val gasSettings: StateFlow<GasSettings?>,
    private val specific: StateFlow<BlockChainSpecificAndUtxo?>,
    private val defiTypeProvider: () -> DeFiNavActions?,
    private val vaultProvider: () -> Vault?,
    private val accountProvider: () -> Account?,
    private val selectedAccount: Flow<Account?>,
    private val currentTronFrozenBalanceProvider: () -> BigDecimal?,
    private val getAvailableTokenBalance: GetAvailableTokenBalanceUseCase,
    private val feeServiceComposite: FeeServiceComposite,
    private val tokenRepository: TokenRepository,
    private val bitcoinPlanService: BitcoinPlanService,
    private val adjustGasFee:
        (TokenValue, GasSettings?, BlockChainSpecificAndUtxo?, Chain) -> TokenValue,
    private val amountManager: AmountManager,
) {
    private var chooseAmountFractionJob: Job? = null

    /**
     * Set when the last percentage/MAX tap came out as zero because the fee is larger than the
     * balance. While set, [start] keeps `feeShortfallError` in step with the live balance and fee,
     * and drops it once they leave room for a non-zero amount.
     */
    private val feeShortfallArmed = MutableStateFlow(false)

    fun start() {
        scope.launch {
            combine(feeShortfallArmed, selectedAccount, gasFee) { armed, account, fee ->
                    Triple(armed, account, fee)
                }
                .collectLatest { (armed, account, fee) ->
                    if (!armed || account == null || fee == null) {
                        uiState.update { it.copy(feeShortfallError = null) }
                        return@collectLatest
                    }
                    val error =
                        try {
                            feeShortfallErrorOrNull(account, fee)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // NEAR reads its storage reserve live; keep the current verdict.
                            Timber.w(e, "Failed to read the available balance for the fee check")
                            return@collectLatest
                        }
                    if (error == null) feeShortfallArmed.value = false
                    uiState.update { it.copy(feeShortfallError = error) }
                }
        }
    }

    /**
     * Cancels any in-flight percentage/max calculation so callers (e.g. the Tron resource toggle)
     * can clear amount fields without an older calc resuming and clobbering them after the
     * suspension point in `calculatePercentageWithAccurateFee`.
     *
     * Also clears `isAmountSelectionLoading` directly — the cancelled job's `finally` skips the
     * reset (the `isActive` guard is false for cancelled jobs), so external cancellers would
     * otherwise leave the spinner stuck on.
     */
    fun cancel() {
        chooseAmountFractionJob?.cancel()
        chooseAmountFractionJob = null
        feeShortfallArmed.value = false
        uiState.update { it.copy(isAmountSelectionLoading = false) }
    }

    fun chooseMaxTokenAmount() {
        if (
            defiTypeProvider() == DeFiNavActions.UNFREEZE_TRX &&
                uiState.value.isTronFrozenBalancesLoading
        ) {
            return
        }
        chooseAmountFractionJob?.cancel()
        chooseAmountFractionJob =
            scope.launch {
                feeShortfallArmed.value = false
                uiState.update {
                    it.copy(
                        selectedAmountFraction = AmountFraction.F100,
                        isAmountSelectionLoading = true,
                    )
                }
                val amount =
                    try {
                        calculateOrReportFailure(1f)
                    } finally {
                        // Cancelled job's finally still runs, but if a newer selection is
                        // in flight, that one owns the loading flag now — isActive is false
                        // for cancelled jobs and true for normal completion.
                        if (currentCoroutineContext().isActive) {
                            uiState.update { it.copy(isAmountSelectionLoading = false) }
                        }
                    } ?: return@launch
                // If a newer choose*Amount call cancelled this job after the last suspension
                // point, abort before applying — otherwise the older selection would clobber
                // the newer one.
                currentCoroutineContext().ensureActive()
                amountManager.markMax(amount)
                tokenAmountFieldState.setTextAndPlaceCursorAtEnd(amount.toPlainString())
                armFeeShortfallIfZero(amount)
            }
    }

    fun choosePercentageAmount(amountFraction: AmountFraction) {
        if (
            defiTypeProvider() == DeFiNavActions.UNFREEZE_TRX &&
                uiState.value.isTronFrozenBalancesLoading
        ) {
            return
        }
        chooseAmountFractionJob?.cancel()
        chooseAmountFractionJob =
            scope.launch {
                feeShortfallArmed.value = false
                uiState.update {
                    it.copy(
                        selectedAmountFraction = amountFraction,
                        isAmountSelectionLoading = true,
                    )
                }
                val amount =
                    try {
                        calculateOrReportFailure(amountFraction.value)
                    } finally {
                        if (currentCoroutineContext().isActive) {
                            uiState.update { it.copy(isAmountSelectionLoading = false) }
                        }
                    } ?: return@launch
                currentCoroutineContext().ensureActive()
                tokenAmountFieldState.setTextAndPlaceCursorAtEnd(amount.toPlainString())
                armFeeShortfallIfZero(amount)
            }
    }

    private fun armFeeShortfallIfZero(amount: BigDecimal) {
        if (amount.signum() == 0 && reservesFeeFromBalance(defiTypeProvider())) {
            feeShortfallArmed.value = true
        }
    }

    /**
     * Non-null when the account holds a balance that the fee alone takes down to zero. Tokens whose
     * fee is paid in another coin come back unchanged from [getAvailableTokenBalance], so they
     * never produce this error.
     */
    private suspend fun feeShortfallErrorOrNull(account: Account, fee: TokenValue): UiText? {
        val beforeFee = getAvailableTokenBalance(account, BigInteger.ZERO)?.value ?: return null
        if (beforeFee.signum() <= 0) return null
        val afterFee = getAvailableTokenBalance(account, fee.value)?.value ?: return null
        if (afterFee.signum() > 0) return null
        return UiText.FormattedText(R.string.insufficient_native_token, listOf(fee.unit))
    }

    /**
     * Null once a failed NEAR read (its live storage reserve) has been shown as an error, so the
     * tap neither crashes the form nor fills an amount sized without the reserve. Other chains fail
     * as they always have.
     */
    private suspend fun calculateOrReportFailure(percentage: Float): BigDecimal? {
        val isNear = accountProvider()?.token?.chain == Chain.Near
        return try {
            calculatePercentageWithAccurateFee(percentage)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isNear) throw e
            Timber.e(e, "Failed to read the NEAR storage reserve for the amount fraction")
            uiState.update {
                it.copy(errorText = UiText.StringResource(R.string.network_connection_lost))
            }
            null
        }
    }

    private suspend fun calculatePercentageWithAccurateFee(percentage: Float): BigDecimal {
        val vault = vaultProvider() ?: return BigDecimal.ZERO
        val isMax = percentage == 1f
        val selectedAccount = accountProvider() ?: return BigDecimal.ZERO
        val token = selectedAccount.token
        val defiType = defiTypeProvider()

        if (defiType == DeFiNavActions.UNFREEZE_TRX) {
            return frozenTrxFraction(percentage, token.decimal)
        }

        val chain = token.chain
        // UTXO max can't be derived from balance − byteFee (the byte fee is a sat/vB rate, not
        // the transaction's total fee) — that consistently under-reserves and produces an amount
        // WalletCore's own coin selector then rejects as "not enough UTXOs". Ask WalletCore to
        // plan the real sweep instead and trust its amount/fee. Percentages < 100% keep the
        // approximate byteFee math below: there's slack, so an imprecise fee never breaks them.
        if (
            isMax &&
                defiType == null &&
                chain.standard == TokenStandard.UTXO &&
                chain != Chain.Cardano
        ) {
            calculateUtxoMaxAmount(vault, selectedAccount)?.let {
                return it
            }
        }

        if (isMax && defiType == null && chain == Chain.Cardano && token.isNativeToken) {
            calculateCardanoMaxKeepingAssets(selectedAccount)?.let {
                return it
            }
        }

        var amount =
            if (gasFee.value != null) {
                fetchPercentageOfAvailableBalance(percentage)
            } else {
                // Mirror fetchPercentageOfAvailableBalance's normalization so the
                // short-circuit below returns the same shape as the fresh-fee path,
                // e.g. "6" instead of "6.00" when 0.75f × 8 leaves trailing zeros.
                getAvailableTokenBalance(selectedAccount, BigInteger.ZERO)
                    ?.decimal
                    ?.multiply(percentage.toBigDecimal())
                    ?.setScale(token.decimal, RoundingMode.DOWN)
                    ?.stripTrailingZeros() ?: BigDecimal.ZERO
            }

        if (
            defiType != null &&
                defiType != DeFiNavActions.STAKE_RUJI &&
                defiType != DeFiNavActions.UNSTAKE_RUJI &&
                defiType != DeFiNavActions.STAKE_SRUJI &&
                defiType != DeFiNavActions.UNSTAKE_SRUJI &&
                defiType != DeFiNavActions.STAKE_TCY &&
                defiType != DeFiNavActions.UNSTAKE_TCY &&
                defiType != DeFiNavActions.STAKE_STCY &&
                defiType != DeFiNavActions.UNSTAKE_STCY &&
                defiType != DeFiNavActions.MINT_YRUNE &&
                defiType != DeFiNavActions.REDEEM_YRUNE &&
                defiType != DeFiNavActions.MINT_YTCY &&
                defiType != DeFiNavActions.REDEEM_YTCY &&
                defiType != DeFiNavActions.FREEZE_TRX &&
                defiType != DeFiNavActions.UNFREEZE_TRX
        ) {
            return amount
        }

        // Skip the fresh-fee round-trip when it cannot change the percentage amount:
        //   - Most non-native tokens pay chain gas in the native coin (see
        //     GetAvailableTokenBalanceUseCase), so the fee never reduces the
        //     selected balance and the cached estimate is already accurate.
        //   - EVM gas is amount-independent once collectGasFees has run, so the
        //     cached fee is reusable.
        // GasFeeOrchestrator still refreshes gasFee in the background when the
        // amount field updates, so the fee display reflects the new amount.
        //
        // Terra Classic bank denoms (USTC/uusd) are the exception: their fee is paid in their OWN
        // denom AND includes an amount-proportional burn tax, so the fee genuinely reduces the
        // selectable balance and must be recomputed against the candidate amount below.
        val feeReservedInToken =
            token.isNativeToken ||
                (chain == Chain.TerraClassic &&
                    TerraClassicTax.isBankDenom(token.contractAddress, token.isNativeToken))
        if (!feeReservedInToken || (gasFee.value != null && chain.standard == TokenStandard.EVM)) {
            return amount
        }

        try {
            val tokenAmountInt = amount.movePointRight(token.decimal).toBigInteger()
            val blockchainTransaction =
                Transfer(
                    coin = token,
                    vault =
                        VaultData(
                            vaultHexChainCode = vault.hexChainCode,
                            vaultHexPublicKey = vault.getPubKeyByChain(chain),
                        ),
                    amount = tokenAmountInt,
                    to = addressFieldState.text.asAddressInput(),
                    memo = memoFieldState.text.toString(),
                    isMax = isMax,
                )

            val calculatedFee =
                withContext(Dispatchers.IO) {
                    feeServiceComposite.calculateFees(blockchainTransaction)
                }

            val nativeCoin =
                withContext(Dispatchers.IO) { tokenRepository.getNativeToken(chain.id) }

            val newGasFee = TokenValue(value = calculatedFee.amount, token = nativeCoin)

            gasFee.value = adjustGasFee(newGasFee, gasSettings.value, specific.value, chain)
            amount = fetchPercentageOfAvailableBalance(percentage)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to calculate gas fee for percentage amount")
        }

        return amount
    }

    /**
     * Plans a real max-sweep for UTXO chains via WalletCore instead of approximating with balance −
     * byteFee (the byteFee is a sat/vB rate, not the transaction's total fee — see
     * [calculatePercentageWithAccurateFee]). Returns null to fall back to the approximate math when
     * the spend can't yet be planned (e.g. `specific` hasn't loaded, or a blank destination makes
     * WalletCore reject the plan) — callers retry once the missing input arrives.
     */
    private suspend fun calculateUtxoMaxAmount(vault: Vault, account: Account): BigDecimal? {
        val token = account.token
        val balance = account.tokenValue?.value ?: return null
        val spec = specific.value ?: return null
        val utxoSpecific = spec.blockChainSpecific as? BlockChainSpecific.UTXO ?: return null
        val maxSpecific = spec.copy(blockChainSpecific = utxoSpecific.copy(sendMaxAmount = true))

        return try {
            val plan =
                withContext(Dispatchers.IO) {
                    bitcoinPlanService.getPlan(
                        vaultId = vault.id,
                        selectedToken = token,
                        dstAddress = addressFieldState.text.asAddressInput(),
                        tokenAmountInt = balance,
                        specific = maxSpecific,
                        memo = memoFieldState.text.toString().takeIf { it.isNotBlank() },
                    )
                }
            if (plan.error != SigningError.OK) return null
            TokenValue.createDecimal(BigInteger.valueOf(plan.amount), token.decimal)
                .stripTrailingZeros()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to plan UTXO max amount")
            null
        }
    }

    /**
     * Max for an ADA send from a vault whose UTXOs carry native assets: `sum(utxos) - fee - floor`.
     *
     * Such a send can't sweep (that would move every asset to the recipient), so the assets stay
     * in a change output, which needs its own min-ADA. The floor is the larger of that min-ADA and
     * the 1.4 ADA change minimum the send check enforces. The fee is planned at an amount below
     * the input sum, because at or above it WalletCore prices a sweep; the form's fee can't be
     * used either, since it may still be the flat estimate.
     *
     * Returns null when no input carries native assets (the regular Max path applies) or when the
     * UTXOs haven't loaded yet.
     */
    private suspend fun calculateCardanoMaxKeepingAssets(account: Account): BigDecimal? {
        val token = account.token
        val spec = specific.value ?: return null
        val cardano = spec.blockChainSpecific as? BlockChainSpecific.Cardano ?: return null
        val utxos = spec.utxos
        if (!CardanoHelper.carriesNativeAssets(utxos)) return null

        val enteredDst = addressFieldState.text.asAddressInput().takeIf { it.isNotBlank() }
        val memo = memoFieldState.text.toString().takeIf { it.isNotBlank() }

        return try {
            withContext(Dispatchers.IO) {
                val inputTotal =
                    utxos.fold(BigInteger.ZERO) { sum, utxo -> sum + utxo.amount.toBigInteger() }
                val changeMinAda =
                    CardanoHelper.changeMinAda(token.address, utxos) ?: return@withContext null
                val floor = changeMinAda.max(Chain.Cardano.getDustThreshold)

                // Before an address is entered, or while it's still invalid, price the output at
                // the vault's own address. Continue re-fits the amount to the fee it signs.
                fun estimate(dst: String, amount: BigInteger) =
                    CardanoHelper.estimateFee(
                        coin = token,
                        toAmount = amount,
                        toAddress = dst,
                        sendMaxAmount = false,
                        ttl = cardano.ttl.toLong(),
                        utxos = utxos,
                        memo = memo,
                    )
                val probe = inputTotal - floor
                val (dst, probeFee) =
                    enteredDst?.let { entered ->
                        runCatching { entered to estimate(entered, probe) }.getOrNull()
                    } ?: (token.address to estimate(token.address, probe))

                val start = inputTotal - probeFee.toBigInteger() - floor
                if (start.signum() <= 0) return@withContext BigDecimal.ZERO
                // The exact plan may spend only some inputs, so its change can need more than the
                // floor; fit the amount to that plan.
                val (fitted, _) =
                    CardanoHelper.fitAdaAmountToChange(
                        coin = token,
                        amount = start,
                        toAddress = dst,
                        ttl = cardano.ttl.toLong(),
                        utxos = utxos,
                        memo = memo,
                        minFee = probeFee,
                    )
                val max = fitted.max(BigInteger.ZERO)
                TokenValue.createDecimal(max, token.decimal).stripTrailingZeros()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to plan the Cardano max that keeps native assets")
            null
        }
    }

    private suspend fun fetchPercentageOfAvailableBalance(percentage: Float): BigDecimal {
        val selectedAccount = accountProvider() ?: return BigDecimal.ZERO
        val currentGasFee = gasFee.value ?: return BigDecimal.ZERO
        val defiType = defiTypeProvider()

        if (defiType == DeFiNavActions.UNFREEZE_TRX) {
            return frozenTrxFraction(percentage, selectedAccount.token.decimal)
        }

        val availableTokenBalance =
            if (reservesFeeFromBalance(defiType)) {
                getAvailableTokenBalance(selectedAccount, currentGasFee.value)
            } else {
                getAvailableTokenBalance(
                    selectedAccount,
                    BigInteger.ZERO, // Subtraction should not happen to DeFi Balance (Unbond,
                    // Staked, Rewards, etc...)
                )
            }

        return availableTokenBalance
            ?.decimal
            ?.multiply(percentage.toBigDecimal())
            ?.setScale(selectedAccount.token.decimal, RoundingMode.DOWN)
            ?.stripTrailingZeros() ?: BigDecimal.ZERO
    }

    private fun reservesFeeFromBalance(defiType: DeFiNavActions?): Boolean =
        defiType == null ||
            defiType == DeFiNavActions.STAKE_RUJI ||
            defiType == DeFiNavActions.STAKE_SRUJI ||
            defiType == DeFiNavActions.STAKE_TCY ||
            defiType == DeFiNavActions.STAKE_STCY ||
            defiType == DeFiNavActions.MINT_YRUNE ||
            defiType == DeFiNavActions.REDEEM_YRUNE ||
            defiType == DeFiNavActions.MINT_YTCY ||
            defiType == DeFiNavActions.REDEEM_YTCY ||
            defiType == DeFiNavActions.FREEZE_TRX

    private fun frozenTrxFraction(percentage: Float, decimals: Int): BigDecimal {
        val frozen = currentTronFrozenBalanceProvider() ?: return BigDecimal.ZERO
        return frozen
            .multiply(percentage.toBigDecimal())
            .setScale(decimals, RoundingMode.DOWN)
            .stripTrailingZeros()
    }
}
