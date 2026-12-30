@file:OptIn(ExperimentalUuidApi::class)

package com.vultisig.wallet.ui.models.send.submit

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.snapshots.Snapshot
import com.vultisig.wallet.R
import com.vultisig.wallet.data.blockchain.cosmos.TerraClassicTax
import com.vultisig.wallet.data.blockchain.tron.TRON_STAKING_MEMO_REGEX
import com.vultisig.wallet.data.chains.helpers.CardanoHelper
import com.vultisig.wallet.data.chains.helpers.RippleDestinationTag
import com.vultisig.wallet.data.models.Account
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coin
import com.vultisig.wallet.data.models.FiatValue
import com.vultisig.wallet.data.models.GasFeeParams
import com.vultisig.wallet.data.models.TokenStandard
import com.vultisig.wallet.data.models.TokenValue
import com.vultisig.wallet.data.models.Transaction
import com.vultisig.wallet.data.models.getDustThreshold
import com.vultisig.wallet.data.models.isRippleIssuedToken
import com.vultisig.wallet.data.models.payload.BlockChainSpecific
import com.vultisig.wallet.data.models.settings.AppCurrency
import com.vultisig.wallet.data.models.toRepresentableRippleTokenUnits
import com.vultisig.wallet.data.repositories.BlockChainSpecificAndUtxo
import com.vultisig.wallet.data.repositories.BlockChainSpecificRepository
import com.vultisig.wallet.data.repositories.ChainAccountAddressRepository
import com.vultisig.wallet.data.repositories.RecipientValidity
import com.vultisig.wallet.data.repositories.TransactionRepository
import com.vultisig.wallet.data.usecases.GasFeeToEstimatedFeeUseCase
import com.vultisig.wallet.data.usecases.GetAvailableTokenBalanceUseCase
import com.vultisig.wallet.ui.models.send.AddressManager
import com.vultisig.wallet.ui.models.send.AmountManager
import com.vultisig.wallet.ui.models.send.ChainValidationService
import com.vultisig.wallet.ui.models.send.GasSettings
import com.vultisig.wallet.ui.models.send.InvalidTransactionDataException
import com.vultisig.wallet.ui.models.send.SendFocusField
import com.vultisig.wallet.ui.models.send.SendSections
import com.vultisig.wallet.ui.models.send.evmSettingsFor
import com.vultisig.wallet.ui.models.send.forChain
import com.vultisig.wallet.ui.models.send.memoLengthErrorOrNull
import com.vultisig.wallet.ui.models.send.selectGasFeeForFeeEstimation
import com.vultisig.wallet.ui.models.send.toPlainBigDecimalOrNull
import com.vultisig.wallet.ui.navigation.Destination
import com.vultisig.wallet.ui.navigation.Navigator
import com.vultisig.wallet.ui.navigation.Route
import com.vultisig.wallet.ui.screens.v2.defi.model.DeFiNavActions
import com.vultisig.wallet.ui.utils.UiText
import com.vultisig.wallet.ui.utils.asAddressInput
import com.vultisig.wallet.ui.utils.asUiText
import com.vultisig.wallet.ui.utils.nearErrorTextOrNull
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import wallet.core.jni.proto.Bitcoin
import wallet.core.jni.proto.Common.SigningError

internal class DefaultSendStrategy(
    private val scope: CoroutineScope,
    private val addressFieldState: TextFieldState,
    private val tokenAmountFieldState: TextFieldState,
    private val fiatAmountFieldState: TextFieldState,
    private val memoFieldState: TextFieldState,
    private val destinationTagFieldState: TextFieldState,
    private val accountValidator: AccountValidator,
    private val chainAccountAddressRepository: ChainAccountAddressRepository,
    private val blockChainSpecificRepository: BlockChainSpecificRepository,
    private val transactionRepository: TransactionRepository,
    private val bitcoinPlanService: BitcoinPlanService,
    private val getAvailableTokenBalance: GetAvailableTokenBalanceUseCase,
    private val gasFeeToEstimatedFee: GasFeeToEstimatedFeeUseCase,
    private val chainValidationService: ChainValidationService,
    private val addressManager: AddressManager,
    private val amountManager: AmountManager,
    private val gasSettings: StateFlow<GasSettings?>,
    private val planBtc: MutableStateFlow<Bitcoin.TransactionPlan?>,
    private val planFee: MutableStateFlow<Long?>,
    private val accounts: StateFlow<List<Account>>,
    private val appCurrency: StateFlow<AppCurrency>,
    private val vaultIdProvider: () -> String?,
    private val selectedAccountProvider: () -> Account?,
    private val defiTypeProvider: () -> DeFiNavActions?,
    private val currentTronFrozenBalanceProvider: () -> BigDecimal?,
    private val navigator: Navigator<Destination>,
    private val expandSection: (SendSections) -> Unit,
    private val emitFocusField: (SendFocusField) -> Unit,
    private val showLoading: () -> Unit,
    private val hideLoading: () -> Unit,
    private val showError: (UiText) -> Unit,
) : SendSubmitStrategy {

    private var submitJob: Job? = null

    override fun submit() {
        if (submitJob?.isActive == true) return
        if (addressFieldState.text.isBlank()) {
            expandSection(SendSections.Address)
            emitFocusField(SendFocusField.ADDRESS)
            return
        }
        if (tokenAmountFieldState.text.isBlank()) {
            expandSection(SendSections.Amount)
            emitFocusField(SendFocusField.AMOUNT)
            return
        }

        submitJob =
            scope.launch {
                showLoading()
                try {
                    // Snapshot both amount fields before the first suspension point. AmountManager
                    // owns these fields and blanks the fiat mirror whenever a price fetch fails,
                    // and validate() suspends for a while — awaitGasFee waits up to five seconds
                    // for an unloaded fee, resolveName goes to the network for an ENS/THORName. A
                    // read taken after that wait can pair a $0.00 estimate with a correctly signed
                    // amount; taken here, the two sides are the pair the user actually saw.
                    val enteredTokenText = tokenAmountFieldState.text.toString()
                    val enteredFiatText = fiatAmountFieldState.text.toString()

                    val validated = accountValidator.validate()
                    val vaultId = validated.vaultId
                    val chain = validated.chain
                    val dstAddress = validated.dstAddress
                    val selectedAccount = validated.selectedAccount
                    val gasFee = validated.gasFee

                    val rawInput = addressFieldState.text.asAddressInput()
                    val labelCandidate = addressManager.dstAddressLabel.value ?: rawInput
                    val dstLabel =
                        labelCandidate.takeIf {
                            it.isNotBlank() &&
                                !chainAccountAddressRepository.isValid(chain, it) &&
                                chainAccountAddressRepository.isValid(chain, dstAddress)
                        }

                    // The form's own recipient check is debounced and drives nothing but the
                    // Continue button, and this path re-resolves the address from the raw field
                    // rather than reading what the form resolved. Re-check here so a submit that
                    // races that debounce still can't build a transaction for a recipient the
                    // form would have refused — a Solana token account above all, which strands
                    // an SPL transfer for good.
                    when (chainAccountAddressRepository.validateRecipient(chain, dstAddress)) {
                        RecipientValidity.Valid -> Unit
                        RecipientValidity.InvalidForChain ->
                            throw InvalidTransactionDataException(
                                UiText.StringResource(R.string.send_error_no_address)
                            )
                        RecipientValidity.NotAWalletAddress ->
                            throw InvalidTransactionDataException(
                                UiText.StringResource(R.string.error_recipient_not_a_wallet_address)
                            )
                        RecipientValidity.BurnAddress ->
                            throw InvalidTransactionDataException(
                                UiText.StringResource(R.string.error_recipient_burn_address)
                            )
                    }

                    val selectedTokenValue =
                        selectedAccount.tokenValue
                            ?: throw InvalidTransactionDataException(
                                UiText.StringResource(R.string.send_error_no_token)
                            )

                    // isNotBlank (not isNotEmpty) so a whitespace-only memo is treated as absent,
                    // matching RippleHelper's own isNotBlank check — otherwise a blank memo would
                    // suppress the dual-write here while the signer still drops it, and a
                    // not-yet-updated co-signer would rebuild an untagged payment.
                    val userMemo = memoFieldState.text.toString().takeIf { it.isNotBlank() }

                    // The form already disables Continue on an over-long memo; re-check here so a
                    // submit that races the form's per-keystroke validation still can't start a
                    // keysign the chain rejects at broadcast with "memo too large" (issue #5435).
                    memoLengthErrorOrNull(chain, userMemo ?: "")?.let {
                        throw InvalidTransactionDataException(it)
                    }

                    // XRP destination tag: from its own field, carried in the first-class proto
                    // field (not the memo). A non-empty non-canonical value is rejected so a bad
                    // paste can't send an untagged (or wrongly tagged) payment to an exchange.
                    val rawTag = destinationTagFieldState.text.toString().takeIf { it.isNotEmpty() }
                    val destinationTag =
                        if (chain == Chain.Ripple) {
                            if (RippleDestinationTag.isNonCanonicalTag(rawTag)) {
                                throw InvalidTransactionDataException(
                                    UiText.StringResource(
                                        R.string.send_error_xrp_invalid_destination_tag
                                    )
                                )
                            }
                            RippleDestinationTag.parseCanonicalDestinationTag(rawTag)
                        } else null

                    // Dual-write the tag into the memo when a tag is set and there's no distinct
                    // memo, so a not-yet-updated co-signer that only reads the legacy memo-as-tag
                    // carrier rebuilds the same DestinationTag (byte-identical sighash). Mirrors
                    // iOS
                    // dualWritingRippleTag; RippleHelper's memoEchoesTag drops this echo from the
                    // signed tx, so no on-chain Memos blob is added.
                    val memo =
                        if (chain == Chain.Ripple && destinationTag != null && userMemo == null) {
                            destinationTag.toString()
                        } else {
                            userMemo
                        }

                    val selectedToken = selectedAccount.token

                    val tokenAmount = enteredTokenText.toPlainBigDecimalOrNull()
                    if (tokenAmount == null || tokenAmount <= BigDecimal.ZERO) {
                        throw InvalidTransactionDataException(
                            UiText.StringResource(R.string.send_error_no_amount)
                        )
                    }

                    val srcAddress = selectedToken.address
                    val isMaxAmount = tokenAmount.compareTo(amountManager.currentMaxAmount) == 0

                    // Parsed from the pre-validate snapshot, never re-read from the field: the
                    // suspension points between there and the Transaction below are exactly where
                    // a failed price fetch would blank it.
                    val enteredFiat = enteredFiatText.toPlainBigDecimalOrNull()
                    val spendableGasFee = withEvmGasSettings(chain, gasFee)

                    val enteredAmount =
                        tokenAmount.movePointRight(selectedToken.decimal).toBigInteger()
                    // Trimmed before anything reads it, so the balance checks, the verify
                    // screen and the signed amount all describe one value XRPL can carry.
                    val enteredAmountInt =
                        if (selectedToken.isRippleIssuedToken) {
                            enteredAmount.toRepresentableRippleTokenUnits(selectedToken.decimal)
                        } else {
                            enteredAmount
                        }
                    val tokenAmountInt =
                        clampToSpendableBalance(
                            entered = enteredAmountInt,
                            account = selectedAccount,
                            balance = selectedTokenValue.value,
                            gasFee = spendableGasFee,
                            isMaxAmount = isMaxAmount,
                        )

                    // XRPL rejects a same-currency Payment to the sending account as
                    // temREDUNDANT and then caches that tx id as bad, so a co-signer's re-submit
                    // of the same blob comes back as a misleading temBAD_SIGNATURE.
                    if (chain == Chain.Ripple && srcAddress == dstAddress) {
                        throw InvalidTransactionDataException(
                            UiText.StringResource(R.string.send_error_same_address)
                        )
                    }

                    if (chain == Chain.Tron) {
                        val isTronStakingOp =
                            memo != null &&
                                selectedToken.isNativeToken &&
                                TRON_STAKING_MEMO_REGEX.matches(memo)
                        if (!isTronStakingOp && srcAddress == dstAddress) {
                            throw InvalidTransactionDataException(
                                UiText.StringResource(R.string.send_error_same_address)
                            )
                        }
                    }

                    val isThorchainRouterDeposit =
                        defiTypeProvider() == DeFiNavActions.ADD_LP &&
                            !selectedToken.isNativeToken &&
                            selectedToken.chain.standard == TokenStandard.EVM

                    val (specificAfterPlan, btcPlan) =
                        withContext(Dispatchers.IO) {
                                blockChainSpecificRepository.getSpecific(
                                    chain = chain,
                                    address = srcAddress,
                                    token = selectedToken,
                                    gasFee = gasFee,
                                    // Reuse the memo captured above rather than re-reading the
                                    // field
                                    // on Dispatchers.IO: a keystroke landing between the two reads
                                    // could size the byteFee for a different memo than the one
                                    // embedded in Transaction.memo and signed.
                                    memo = memo,
                                    tokenAmountValue = tokenAmountInt,
                                    isSwap = false,
                                    isMaxAmountEnabled = isMaxAmount,
                                    isDeposit = false,
                                    dstAddress = dstAddress,
                                    isThorchainRouterDeposit = isThorchainRouterDeposit,
                                )
                            }
                            .let { applyGasSettings(chain, it) }
                            .let {
                                applyBitcoinPlan(
                                    it,
                                    vaultId,
                                    selectedToken,
                                    dstAddress,
                                    tokenAmountInt,
                                    memo,
                                    chain,
                                )
                            }
                    val specificWithTag =
                        applyRippleDestinationTag(specificAfterPlan, destinationTag)

                    // The one Cardano gate of this flow: an ADA send whose inputs carry native
                    // assets keeps them in a change output and may need its Max re-fitted. Every
                    // other send passes straight through.
                    val cardanoFit =
                        if (chain == Chain.Cardano && selectedToken.isNativeToken) {
                            fitCardanoAdaSend(
                                amount = tokenAmountInt,
                                token = selectedToken,
                                srcAddress = srcAddress,
                                dstAddress = dstAddress,
                                memo = memo,
                                specific = specificWithTag,
                                isMaxAmount = isMaxAmount,
                            )
                        } else {
                            null
                        }
                    val cardanoFittedAmountInt = cardanoFit?.amount ?: tokenAmountInt
                    val specific = cardanoFit?.specific ?: specificWithTag
                    // The re-fit can raise the fee it signs above the form's; Verify and the
                    // stored transaction show the fee that is signed.
                    val signedGasFee =
                        cardanoFit?.refitFee?.let { gasFee.copy(value = it) } ?: gasFee

                    // For a SIP-58 Sui send, `specific` just built and simulated the exact PTB
                    // bytes (`specific.suiSignData`) that Blockaid scans and every device signs.
                    // Align the initiator's fee ceiling, affordability checks, and native MAX
                    // amount to those bytes instead of the earlier form estimate.
                    val suiSignData = specific.suiSignData
                    val suiSpecific = specific.blockChainSpecific as? BlockChainSpecific.Sui
                    val effectiveGasFee =
                        if (suiSignData != null && suiSpecific != null) {
                            gasFee.copy(value = suiSpecific.gasBudget)
                        } else {
                            signedGasFee
                        }
                    val effectiveSpendableGasFee =
                        if (suiSignData != null && suiSpecific != null) {
                            spendableGasFee.copy(value = suiSpecific.gasBudget)
                        } else {
                            spendableGasFee
                        }
                    val suiSignedMaxAmount =
                        if (isMaxAmount && selectedToken.isNativeToken && suiSignData != null) {
                            specific.suiSignedAmount
                        } else {
                            null
                        }

                    // getSpecific() re-prices EVM gas against the live base fee, so the amount
                    // sized against the earlier estimate can no longer fit under the bond that is
                    // about to be signed. Re-fit it here, against the specific itself.
                    val refittedAmountInt =
                        suiSignedMaxAmount
                            ?: refitToSignedEvmFee(
                                amount = cardanoFittedAmountInt,
                                account = selectedAccount,
                                balance = selectedTokenValue.value,
                                specific = specific,
                                isMaxAmount = isMaxAmount,
                            )
                    // The fields are only rewritten once every validation below has passed — see
                    // the showAdjustedAmount call before Verify.
                    val isAmountAdjusted = refittedAmountInt < enteredAmountInt
                    val fiatAmount =
                        if (isAmountAdjusted) {
                            scaleFiat(
                                enteredFiat,
                                refittedAmountInt,
                                enteredAmountInt,
                                selectedToken,
                            )
                        } else {
                            enteredFiat
                        }

                    // sendMaxAmount=true tells WalletCore's planner to sweep the real
                    // balance-minus-fee itself, ignoring the requested amount — so for a Max UTXO
                    // send, tokenAmountInt (built from the approximate fee estimate above) can
                    // differ from what the plan actually signs. Stage the plan's own amount so the
                    // Verify screen shows the amount that will really be sent, not the estimate.
                    val stagedAmountInt =
                        if (isMaxAmount && btcPlan != null && btcPlan.error == SigningError.OK) {
                            BigInteger.valueOf(btcPlan.amount)
                        } else {
                            refittedAmountInt
                        }

                    if (selectedToken.isNativeToken) {
                        val defiType = defiTypeProvider()
                        val availableTokenBalance =
                            if (defiType == DeFiNavActions.UNFREEZE_TRX) {
                                currentTronFrozenBalanceProvider()
                                    ?.movePointRight(selectedToken.decimal)
                                    ?.toBigInteger() ?: BigInteger.ZERO
                            } else {
                                getAvailableTokenBalance(
                                        selectedAccount,
                                        effectiveSpendableGasFee.value,
                                    )
                                    ?.value ?: BigInteger.ZERO
                            }

                        if (stagedAmountInt > availableTokenBalance) {
                            val errorRes =
                                if (defiType == DeFiNavActions.UNFREEZE_TRX) {
                                    R.string.send_error_insufficient_frozen_balance
                                } else {
                                    R.string.send_error_insufficient_native_balance_with_fees
                                }
                            throw InvalidTransactionDataException(
                                UiText.FormattedText(errorRes, listOf(selectedToken.ticker))
                            )
                        }

                        if (defiType == DeFiNavActions.UNFREEZE_TRX) {
                            val liquidForGas =
                                getAvailableTokenBalance(selectedAccount, BigInteger.ZERO)?.value
                                    ?: BigInteger.ZERO
                            if (liquidForGas < gasFee.value) {
                                throw InvalidTransactionDataException(
                                    UiText.FormattedText(
                                        R.string.send_error_insufficient_native_balance_with_fees,
                                        listOf(selectedToken.ticker),
                                    )
                                )
                            }
                        }

                        if (chain == Chain.Cardano) {
                            chainValidationService.validateCardanoUTXORequirements(
                                sendAmount = refittedAmountInt,
                                totalBalance = selectedTokenValue.value,
                                estimatedFee = gasFee.value,
                                tokenChangeShortfall =
                                    if (cardanoFit?.keepsTokenChange == true) {
                                        cardanoTokenChangeShortfall(
                                            amount = refittedAmountInt,
                                            token = selectedToken,
                                            dstAddress = dstAddress,
                                            memo = memo,
                                            specific = specific,
                                        )
                                    } else {
                                        null
                                    },
                                signedFee =
                                    (specific.blockChainSpecific as? BlockChainSpecific.Cardano)
                                        ?.byteFee
                                        ?.toBigInteger() ?: gasFee.value,
                            )
                        }

                        if (chain.standard == TokenStandard.UTXO && chain != Chain.Cardano) {
                            chainValidationService.validateBtcLikeAmount(
                                tokenAmountInt,
                                chain,
                                planBtc.value,
                            )
                        }

                        withContext(Dispatchers.IO) {
                            chainValidationService.validateNearSendAffordable(
                                selectedToken = selectedToken,
                                tokenAmountInt = stagedAmountInt,
                                specific = specific.blockChainSpecific,
                            )
                        }
                    } else if (
                        chain == Chain.TerraClassic &&
                            TerraClassicTax.isBankDenom(
                                selectedToken.contractAddress,
                                selectedToken.isNativeToken,
                            )
                    ) {
                        // Terra Classic bank denoms (USTC/uusd) pay gas + burn tax in their OWN
                        // denom, not in native LUNC, so gate on the token's own balance covering
                        // amount + fee. Requiring a LUNC balance here (as the generic non-native
                        // branch below does) would wrongly block a USTC send from a vault with ~0
                        // LUNC, even though the chain deducts the fee from the USTC being sent.
                        if (selectedTokenValue.value < tokenAmountInt + gasFee.value) {
                            throw InvalidTransactionDataException(
                                UiText.FormattedText(
                                    R.string.send_error_insufficient_native_balance_with_fees,
                                    listOf(selectedToken.ticker),
                                )
                            )
                        }
                    } else {
                        val nativeTokenAccount =
                            accounts.value.find {
                                it.token.isNativeToken && it.token.chain == chain
                            }
                        val nativeTokenValue =
                            nativeTokenAccount?.tokenValue?.value
                                ?: throw InvalidTransactionDataException(
                                    UiText.StringResource(R.string.send_error_no_token)
                                )

                        if (selectedTokenValue.value < tokenAmountInt) {
                            // Token gas is paid in the native coin, not this token, so this is a
                            // pure token-balance shortfall — keep the message free of any "with
                            // fees" framing that would wrongly suggest reserving tokens for gas.
                            throw InvalidTransactionDataException(
                                UiText.FormattedText(
                                    R.string.send_error_insufficient_token_balance,
                                    listOf(selectedToken.ticker),
                                )
                            )
                        } else {
                            // Gate on the fee this send actually pays, not the base gas fee:
                            // raised Advanced Gas Settings are what an ERC-20 transfer reserves,
                            // so checking the unraised value would let a native balance that
                            // cannot cover them through to a full MPC keysign that only fails at
                            // broadcast. A Cardano native-token send also pins its recipient
                            // output to CardanoHelper.MIN_LOVELACE_ON_TOKEN_OUTPUT, so that floor
                            // must be reserved on top of the fee or WalletCore's planner rejects
                            // the plan mid-keysign instead of here. Cardano's fee is read from
                            // `specific`, not `spendableGasFee`: it was just re-planned by
                            // getSpecific() for this exact send and can differ from the earlier
                            // validation-step estimate.
                            val requiredNativeValue =
                                if (chain == Chain.Cardano) {
                                    val cardanoByteFee =
                                        (specific.blockChainSpecific as? BlockChainSpecific.Cardano)
                                            ?.byteFee ?: error("Cardano-specific fee is missing")
                                    BigInteger.valueOf(cardanoByteFee) +
                                        BigInteger.valueOf(
                                            CardanoHelper.MIN_LOVELACE_ON_TOKEN_OUTPUT
                                        )
                                } else {
                                    effectiveSpendableGasFee.value
                                }
                            if (nativeTokenValue < requiredNativeValue) {
                                throw InvalidTransactionDataException(
                                    UiText.FormattedText(
                                        R.string.insufficient_native_token,
                                        listOf(nativeTokenAccount.token.ticker),
                                    )
                                )
                            }
                        }
                    }

                    // Outside the balance branches: destination-side guards, where what the
                    // sender holds is irrelevant. A destination that rejects untagged payments or
                    // holds no trust line rejects a token exactly as it does native XRP, and a TAO
                    // transfer too small to create the destination account is dropped on-chain.
                    withContext(Dispatchers.IO) {
                        chainValidationService.validateRippleDestinationReserve(
                            selectedToken = selectedToken,
                            dstAddress = dstAddress,
                            tokenAmountInt = tokenAmountInt,
                        )
                        chainValidationService.validateRippleDestinationTag(
                            selectedToken = selectedToken,
                            dstAddress = dstAddress,
                            // A canonical numeric memo (no dedicated tag) is signed as a
                            // DestinationTag by RippleHelper, so treat it as a present tag here
                            // instead of falsely blocking the send.
                            destinationTag =
                                destinationTag
                                    ?: RippleDestinationTag.parseCanonicalDestinationTag(memo),
                        )
                        chainValidationService.validateRippleDestinationTrustLine(
                            selectedToken = selectedToken,
                            dstAddress = dstAddress,
                        )
                        chainValidationService.validateBittensorDestinationExistentialDeposit(
                            selectedToken = selectedToken,
                            dstAddress = dstAddress,
                            tokenAmountInt = tokenAmountInt,
                        )
                        chainValidationService.validateNearDestinationExists(
                            selectedToken = selectedToken,
                            dstAddress = dstAddress,
                        )
                    }

                    val evmGasSettings = gasSettings.value.evmSettingsFor(chain)
                    val totalGasAndFee =
                        gasFeeToEstimatedFee(
                            GasFeeParams(
                                gasLimit =
                                    if (evmGasSettings != null) evmGasSettings.gasLimit
                                    else BigInteger.valueOf(1),
                                gasFee =
                                    selectGasFeeForFeeEstimation(
                                        chain = chain,
                                        gasFee = effectiveGasFee,
                                        planFee = btcPlan?.fee ?: planFee.value,
                                        evmGasSettings = evmGasSettings,
                                    ),
                                selectedToken = selectedToken,
                            )
                        )

                    val transaction =
                        Transaction(
                            id = Uuid.random().toString(),
                            vaultId = vaultId,
                            chainId = chain.raw,
                            token = selectedToken,
                            srcAddress = srcAddress,
                            dstAddress = dstAddress,
                            dstLabel = dstLabel,
                            tokenValue =
                                TokenValue(
                                    value = stagedAmountInt,
                                    unit = selectedTokenValue.unit,
                                    decimals = selectedToken.decimal,
                                ),
                            fiatValue =
                                FiatValue(
                                    value = fiatAmount ?: BigDecimal.ZERO,
                                    currency = appCurrency.value.ticker,
                                ),
                            gasFee = effectiveGasFee,
                            blockChainSpecific = specific.blockChainSpecific,
                            utxos = specific.utxos,
                            memo = memo,
                            signSui = specific.suiSignData,
                            estimatedFee = totalGasAndFee.formattedFiatValue,
                            totalGas = totalGasAndFee.formattedTokenValue,
                        )

                    transactionRepository.addTransaction(transaction)

                    // Only now, with every balance/dust/reserve check behind us, does the amount
                    // the user sees change. Rewriting it at clamp time would strand the form on a
                    // number they never typed whenever a later validator rejected the send — a
                    // Cardano clamp landing under the minimum-send floor, say.
                    if (isAmountAdjusted) {
                        showAdjustedAmount(
                            adjusted = refittedAmountInt,
                            adjustedFiat = fiatAmount,
                            token = selectedToken,
                            isMaxAmount = isMaxAmount,
                        )
                    }

                    navigator.route(
                        Route.VerifySend(transactionId = transaction.id, vaultId = vaultId)
                    )
                } catch (e: InvalidTransactionDataException) {
                    showError(e.text)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    showError(
                        e.nearErrorTextOrNull()
                            ?: e.message?.asUiText()
                            ?: UiText.StringResource(R.string.dialog_default_error_body)
                    )
                } finally {
                    hideLoading()
                }
            }
    }

    /**
     * Clamps [entered] down to the balance that is spendable right now — `balance − fee − chain
     * reserve`, per `GetAvailableTokenBalanceUseCase`. Two situations land here:
     * - a stale "Max": the tap captures balance and gas fee once and never re-clamps if either
     *   moves before submit (a cached balance correcting downward after network hydration, or EVM
     *   gas rising), so the snapshot ends up above what's actually spendable;
     * - a hand-typed native amount that fits the balance but not `amount + fee` — the send used to
     *   dead-end on "insufficient balance" instead of adjusting to the affordable maximum.
     *
     * Only ever reduces, so we never send more than the user asked for. An amount that overshoots
     * the balance on its own is left untouched for the balance checks in `submit` to reject — that
     * is a real over-entry, not a fee edge. DeFi flows are excluded: staking/unbond/frozen TRX
     * carry different balance semantics and compute their own max.
     */
    private suspend fun clampToSpendableBalance(
        entered: BigInteger,
        account: Account,
        balance: BigInteger,
        gasFee: TokenValue,
        isMaxAmount: Boolean,
    ): BigInteger {
        if (defiTypeProvider() != null) return entered
        // Non-native tokens pay gas in the native coin, so their shortfall is never fee-caused.
        val isFeeOnlyShortfall = account.token.isNativeToken && entered <= balance
        if (!isMaxAmount && !isFeeOnlyShortfall) return entered
        val available = getAvailableTokenBalance(account, gasFee.value)?.value ?: return entered
        if (available <= BigInteger.ZERO) return entered
        return entered.coerceAtMost(available)
    }

    /**
     * Re-fits a native EVM [amount] to the fee that is about to be signed.
     *
     * An amount the app derived from the balance sits at exactly `balance − fee`, and that fee came
     * from `GasFeeOrchestrator`'s cached estimate — one reading of the fee market. `getSpecific()`
     * then takes a second, live reading to build the payload. The node admits a transaction only
     * when `value + gasLimit × maxFeePerGas + L1 data fee ≤ balance`, so an upward tick between the
     * two readings — near-constant on ~2s-block L2s — leaves the derived value no longer
     * affordable, and the send is refused at broadcast with the MPC ceremony already spent.
     *
     * Reduces only: a fee that fell leaves more room than the user was shown, and signing more than
     * they were shown is never right. An amount that overshoots the balance on its own is left for
     * the balance checks in `submit` to reject, as in [clampToSpendableBalance] — that is an
     * over-entry, not a fee edge. A fee that leaves nothing at all raises rather than signing a
     * transaction the chain will refuse.
     */
    private suspend fun refitToSignedEvmFee(
        amount: BigInteger,
        account: Account,
        balance: BigInteger,
        specific: BlockChainSpecificAndUtxo,
        isMaxAmount: Boolean,
    ): BigInteger {
        if (defiTypeProvider() != null) return amount
        val token = account.token
        // An ERC-20 pays its gas from the native sibling, so its amount is never fee-derived.
        if (!token.isNativeToken) return amount
        val eth = specific.blockChainSpecific as? BlockChainSpecific.Ethereum ?: return amount
        if (!isMaxAmount && amount > balance) return amount
        // Read off the specific rather than recomputed, so Advanced Gas Settings — patched into it
        // by applyGasSettings — are already accounted for. l1Amount is what op-geth adds to its own
        // balance check beyond the bond; it is zero off the OP stack.
        val signedFee = eth.gasLimit * eth.maxFeePerGasWei + specific.l1Amount
        val affordable = getAvailableTokenBalance(account, signedFee)?.value ?: return amount
        if (affordable >= amount) return amount
        if (affordable <= BigInteger.ZERO) {
            throw InvalidTransactionDataException(
                UiText.FormattedText(
                    R.string.send_error_insufficient_native_balance_with_fees,
                    listOf(token.ticker),
                )
            )
        }
        return affordable
    }

    /**
     * What `submit` sends for an ADA send.
     *
     * @property keepsTokenChange the inputs carry native assets, so the change output has to keep
     *   them and its min-ADA
     * @property refitFee the fee the Max re-fit signs, or null when [amount] and [specific] are the
     *   ones passed in
     */
    private data class CardanoAdaFit(
        val amount: BigInteger,
        val specific: BlockChainSpecificAndUtxo,
        val keepsTokenChange: Boolean,
        val refitFee: BigInteger?,
    )

    /**
     * Sizes an ADA send for the change output its inputs need. When no input carries a native
     * asset, the send passes through unchanged.
     *
     * Otherwise a Max is re-fitted to the fee about to be signed, so the change output keeps its
     * floor: the larger of the assets' min-ADA and the 1.4 ADA change minimum, then whatever the
     * exact plan's change needs on top (`CardanoHelper.fitAdaAmountToChange`). The form sizes that
     * Max before Continue, possibly before the address was entered or with the flat fee estimate,
     * so the fee `getSpecific()` just planned can be higher. Reduces only, and the fee it signs
     * never drops below the one on [specific]. A send with no room left keeps its amount for the
     * validation in `submit` to reject.
     */
    private suspend fun fitCardanoAdaSend(
        amount: BigInteger,
        token: Coin,
        srcAddress: String,
        dstAddress: String,
        memo: String?,
        specific: BlockChainSpecificAndUtxo,
        isMaxAmount: Boolean,
    ): CardanoAdaFit {
        val unchanged =
            CardanoAdaFit(amount, specific, keepsTokenChange = false, refitFee = null)
        if (!CardanoHelper.carriesNativeAssets(specific.utxos)) return unchanged
        val changeMinAda =
            withContext(Dispatchers.IO) { CardanoHelper.changeMinAda(srcAddress, specific.utxos) }
                ?: return unchanged
        val kept = unchanged.copy(keepsTokenChange = true)

        if (!isMaxAmount || defiTypeProvider() != null) return kept
        val cardano = specific.blockChainSpecific as? BlockChainSpecific.Cardano ?: return kept
        val inputTotal =
            specific.utxos.fold(BigInteger.ZERO) { sum, utxo -> sum + utxo.amount.toBigInteger() }
        val floor = changeMinAda.max(Chain.Cardano.getDustThreshold)
        val start = amount.min(inputTotal - cardano.byteFee.toBigInteger() - floor)
        if (start.signum() <= 0) return kept

        val (fitted, fee) =
            withContext(Dispatchers.IO) {
                CardanoHelper.fitAdaAmountToChange(
                    coin = token,
                    amount = start,
                    toAddress = dstAddress,
                    ttl = cardano.ttl.toLong(),
                    utxos = specific.utxos,
                    memo = memo,
                    minFee = cardano.byteFee,
                )
            }
        if (fitted.signum() <= 0) return kept
        if (fitted == amount && fee == cardano.byteFee) return kept
        return kept.copy(
            amount = fitted,
            specific = specific.copy(blockChainSpecific = cardano.copy(byteFee = fee)),
            refitFee = fee.toBigInteger(),
        )
    }

    /**
     * How far the planned change output of an ADA send over token-bearing inputs falls short of
     * its min-ADA, planned with the fee about to be signed.
     */
    private suspend fun cardanoTokenChangeShortfall(
        amount: BigInteger,
        token: Coin,
        dstAddress: String,
        memo: String?,
        specific: BlockChainSpecificAndUtxo,
    ): BigInteger? {
        val cardano = specific.blockChainSpecific as? BlockChainSpecific.Cardano ?: return null
        return withContext(Dispatchers.IO) {
            CardanoHelper.adaSendChangeShortfall(
                coin = token,
                toAmount = amount,
                toAddress = dstAddress,
                byteFee = cardano.byteFee,
                ttl = cardano.ttl.toLong(),
                utxos = specific.utxos,
                memo = memo,
            )
        }
    }

    /**
     * The fee an EVM send actually reserves once Advanced Gas Settings are in play. `adjustGasFee`
     * folds UTXO byte fees and Cardano fees back into `gasFee` but deliberately leaves
     * `GasSettings.Eth` out, while [applyGasSettings] still patches the signed `maxFeePerGasWei`
     * and `gasLimit` — so an amount sized on `gasFee` alone reserves less than the transaction
     * spends and can be adjusted to a clean-looking value the chain then rejects for insufficient
     * funds.
     */
    private fun withEvmGasSettings(chain: Chain, gasFee: TokenValue): TokenValue {
        // Resolved through evmSettingsFor so a GasSettings.Eth saved on another chain can't be
        // read here: on Bitcoin its wei-denominated product would land as satoshis and swallow the
        // whole balance, and on another EVM chain it would reserve a fee priced for the wrong one.
        val eth = gasSettings.value.evmSettingsFor(chain) ?: return gasFee
        return gasFee.copy(value = eth.maxFeePerGasWei * eth.gasLimit)
    }

    /** Moves the fiat mirror by the same ratio the token amount was clamped by. */
    private fun scaleFiat(
        fiat: BigDecimal?,
        adjusted: BigInteger,
        entered: BigInteger,
        token: Coin,
    ): BigDecimal? {
        if (fiat == null || fiat.signum() <= 0 || entered.signum() <= 0) return fiat
        return fiat
            .multiply(BigDecimal(adjusted))
            .divide(BigDecimal(entered), token.decimal, RoundingMode.DOWN)
            .stripTrailingZeros()
    }

    /**
     * Reflects an [adjusted] amount back into the amount fields so the form — and the Verify screen
     * built from them — shows what will actually be signed. The user must never sign an amount they
     * weren't shown. Call this only once the send is committed: see the call site in `submit`.
     */
    private fun showAdjustedAmount(
        adjusted: BigInteger,
        adjustedFiat: BigDecimal?,
        token: Coin,
        isMaxAmount: Boolean,
    ) {
        val adjustedDecimal = BigDecimal(adjusted).movePointLeft(token.decimal).stripTrailingZeros()
        // The clamped value is still the true maximum, so re-snapshot it — otherwise the form's
        // "100%" selection would drop just because the fee moved.
        if (isMaxAmount) {
            amountManager.markMax(adjustedDecimal)
        }
        val adjustedText = adjustedDecimal.toPlainString()
        val adjustedFiatText = adjustedFiat?.toPlainString()
        // These fields are AmountManager's too, and its conversion collector would otherwise read
        // the writes below as typing: it re-fetches the price and blanks the fiat mirror when that
        // fails, so a resubmit without retyping could persist a $0.00 estimate. Hand it the pair
        // first so the settled state matches its caches.
        amountManager.markProgrammaticAmount(adjustedText, adjustedFiatText)
        // Both fields move in one atomic apply. Written separately, `textAsFlow` (a snapshotFlow)
        // exposes the half-updated pair, and the collector reads the not-yet-written side as a
        // cleared field — clearing its counterpart in turn, which empties the very amount we are
        // trying to show.
        Snapshot.withMutableSnapshot {
            tokenAmountFieldState.setTextAndPlaceCursorAtEnd(adjustedText)
            if (adjustedFiatText != null) {
                fiatAmountFieldState.setTextAndPlaceCursorAtEnd(adjustedFiatText)
            }
        }
    }

    private fun applyRippleDestinationTag(
        specific: BlockChainSpecificAndUtxo,
        destinationTag: UInt?,
    ): BlockChainSpecificAndUtxo {
        val ripple = specific.blockChainSpecific as? BlockChainSpecific.Ripple ?: return specific
        return specific.copy(blockChainSpecific = ripple.copy(destinationTag = destinationTag))
    }

    private fun applyGasSettings(
        chain: Chain,
        it: BlockChainSpecificAndUtxo,
    ): BlockChainSpecificAndUtxo {
        // Matching the spec type alone is not enough: Ethereum and Base share
        // BlockChainSpecific.Ethereum, Bitcoin and Dogecoin share BlockChainSpecific.UTXO.
        val gs = gasSettings.value.forChain(chain) ?: return it
        val spec = it.blockChainSpecific
        return when {
            gs is GasSettings.Eth && spec is BlockChainSpecific.Ethereum ->
                it.copy(
                    blockChainSpecific =
                        spec.copy(
                            maxFeePerGasWei = gs.maxFeePerGasWei,
                            priorityFeeWei = gs.priorityFee,
                            gasLimit = gs.gasLimit,
                        )
                )

            gs is GasSettings.UTXO && spec is BlockChainSpecific.UTXO ->
                it.copy(blockChainSpecific = spec.copy(byteFee = gs.byteFee))

            else -> it
        }
    }

    /**
     * Returns the freshly-planned specific together with the plan itself, so the caller can use the
     * plan's own amount/fee directly instead of reading them back from the shared
     * `planBtc`/`planFee` flows — those are also written by `GasFeeOrchestrator`'s background
     * collector, which can interleave during a real dispatcher hop (e.g. the Ripple validation's
     * `withContext(Dispatchers.IO)` a few lines below this call) and clobber them before submit
     * gets a chance to read them back.
     */
    private suspend fun applyBitcoinPlan(
        specific: BlockChainSpecificAndUtxo,
        vaultId: String,
        selectedToken: Coin,
        dstAddress: String,
        tokenAmountInt: BigInteger,
        memo: String?,
        chain: Chain,
    ): Pair<BlockChainSpecificAndUtxo, Bitcoin.TransactionPlan?> {
        if (chain.standard != TokenStandard.UTXO || chain == Chain.Cardano) return specific to null

        // Always re-plan against this submit's `specific` (correct isMaxAmountEnabled, freshest
        // amount) rather than trusting a background-collected planBtc snapshot — it may have
        // been computed with a stale sendMaxAmount flag or a since-changed amount (#5504). This
        // also covers a clamped amount (#5509): GasFeeOrchestrator.collectPlanFee refills planBtc
        // on every keystroke from the raw field, so after a clamp the cached plan still describes
        // the pre-clamp amount — re-planning unconditionally means validateBtcLikeAmount never sees
        // that stale, over-fee plan.
        val plan =
            bitcoinPlanService.getPlan(
                vaultId = vaultId,
                selectedToken = selectedToken,
                dstAddress = dstAddress,
                tokenAmountInt = tokenAmountInt,
                specific = specific,
                memo = memo,
            )
        planBtc.value = plan
        planFee.value = plan.fee

        val updatedSpecific =
            chainValidationService.selectUtxosIfNeeded(
                chain = chain,
                specific = specific,
                plan = plan,
            )

        return updatedSpecific to plan
    }
}
