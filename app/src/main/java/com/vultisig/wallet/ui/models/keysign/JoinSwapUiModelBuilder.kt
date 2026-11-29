package com.vultisig.wallet.ui.models.keysign

import com.vultisig.wallet.data.api.LiFiChainApi
import com.vultisig.wallet.data.api.errors.SwapKitError
import com.vultisig.wallet.data.api.swapAggregators.swapKitDepositRecipient
import com.vultisig.wallet.data.blockchain.FeeServiceComposite
import com.vultisig.wallet.data.blockchain.model.Swap
import com.vultisig.wallet.data.blockchain.model.VaultData
import com.vultisig.wallet.data.chains.helpers.EvmHelper
import com.vultisig.wallet.data.chains.helpers.UtxoHelper
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coin
import com.vultisig.wallet.data.models.EstimatedGasFee
import com.vultisig.wallet.data.models.GasFeeParams
import com.vultisig.wallet.data.models.SwapProvider
import com.vultisig.wallet.data.models.SwapQuote
import com.vultisig.wallet.data.models.TokenStandard
import com.vultisig.wallet.data.models.TokenValue
import com.vultisig.wallet.data.models.Vault
import com.vultisig.wallet.data.models.getPubKeyByChain
import com.vultisig.wallet.data.models.getSwapProviderId
import com.vultisig.wallet.data.models.payload.BlockChainSpecific
import com.vultisig.wallet.data.models.payload.KeysignPayload
import com.vultisig.wallet.data.models.payload.SwapPayload
import com.vultisig.wallet.data.models.settings.AppCurrency
import com.vultisig.wallet.data.models.swapAssetComparisonName
import com.vultisig.wallet.data.models.swapProviderFromWireId
import com.vultisig.wallet.data.repositories.ChainAccountAddressRepository
import com.vultisig.wallet.data.repositories.SwapQuoteRepository
import com.vultisig.wallet.data.repositories.TokenRepository
import com.vultisig.wallet.data.repositories.swap.SwapQuoteRequest
import com.vultisig.wallet.data.repositories.swap.convertToTokenValue
import com.vultisig.wallet.data.swap.limit.LimitSwapMemo
import com.vultisig.wallet.data.swap.limit.toThorchainFixedPoint
import com.vultisig.wallet.data.usecases.ConvertTokenValueToFiatUseCase
import com.vultisig.wallet.data.usecases.GasFeeToEstimatedFeeUseCase
import com.vultisig.wallet.data.usecases.GetDiscountBpsUseCase
import com.vultisig.wallet.ui.models.mappers.FiatValueToStringMapper
import com.vultisig.wallet.ui.models.mappers.SwapTransactionToHistoryDataMapper
import com.vultisig.wallet.ui.models.mappers.TokenValueToDecimalUiStringMapper
import com.vultisig.wallet.ui.models.swap.FormatLimitOrderLabelsUseCase
import com.vultisig.wallet.ui.models.swap.LimitOrderLabels
import com.vultisig.wallet.ui.models.swap.PriceImpactDisplay
import com.vultisig.wallet.ui.models.swap.SwapDiscountBps
import com.vultisig.wallet.ui.models.swap.SwapFeeRow
import com.vultisig.wallet.ui.models.swap.SwapTransactionUiModel
import com.vultisig.wallet.ui.models.swap.ValuedToken
import com.vultisig.wallet.ui.models.swap.VerifySwapUiModel
import com.vultisig.wallet.ui.models.swap.evmSwapDisplayGasLimit
import com.vultisig.wallet.ui.models.swap.formatAffiliatePercent
import com.vultisig.wallet.ui.models.swap.formatPriceImpact
import com.vultisig.wallet.ui.models.swap.formatSwapKitProviderLabel
import com.vultisig.wallet.ui.models.swap.hasSwapNetworkFeeCeiling
import com.vultisig.wallet.ui.models.swap.parseThorchainMemoDestination
import com.vultisig.wallet.ui.models.swap.resolveExternalSwapRecipient
import com.vultisig.wallet.ui.models.swap.resolveSwapPayoutAddress
import com.vultisig.wallet.ui.models.swap.signedLimitOrder
import com.vultisig.wallet.ui.models.swap.signedMinimumOutput
import com.vultisig.wallet.ui.models.swap.swapFeeRow
import com.vultisig.wallet.ui.models.swap.swapKitInboundFeeIsNetworkFee
import java.math.BigDecimal
import java.math.BigInteger
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Builds the [VerifyUiModel.Swap] model for the join-keysign verify screen. Extracted verbatim from
 * `JoinKeysignViewModel.loadTransaction`'s swap branch (including its per-provider sub-branches and
 * the shared [buildSwapUiModel]) — behavior is unchanged.
 */
internal class JoinSwapUiModelBuilder
@Inject
constructor(
    private val tokenRepository: TokenRepository,
    private val chainAccountAddressRepository: ChainAccountAddressRepository,
    private val feeServiceComposite: FeeServiceComposite,
    private val gasFeeToEstimatedFee: GasFeeToEstimatedFeeUseCase,
    private val convertTokenValueToFiat: ConvertTokenValueToFiatUseCase,
    private val fiatValueToStringMapper: FiatValueToStringMapper,
    private val mapTokenValueToDecimalUiString: TokenValueToDecimalUiStringMapper,
    private val swapQuoteRepository: SwapQuoteRepository,
    private val mapSwapTransactionToHistoryData: SwapTransactionToHistoryDataMapper,
    private val formatLimitOrderLabels: FormatLimitOrderLabelsUseCase,
    private val getDiscountBps: GetDiscountBpsUseCase,
) {

    /**
     * Builds the swap [JoinKeysignVerifyResult] from [payload] and [swapPayload] for [vault],
     * computing network/provider fees across providers and chains.
     *
     * @param currency fiat currency used for value conversion.
     */
    suspend fun build(
        payload: KeysignPayload,
        swapPayload: SwapPayload,
        vault: Vault,
        currency: AppCurrency,
    ): JoinKeysignVerifyResult {
        val srcToken = swapPayload.srcToken
        val dstToken = swapPayload.dstToken

        val srcTokenValue = swapPayload.srcTokenValue
        val dstTokenValue = swapPayload.dstTokenValue

        val nativeToken = tokenRepository.getNativeToken(srcToken.chain.id)

        val chain = srcToken.chain
        val blockChainSpecific = payload.blockChainSpecific
        // EVM aggregator display gas limit, computed with the same rule as the initiator so both
        // co-signers show the same fee; null for native deposits and OP-stack L2s (#5056).
        val aggregatorDisplayGasLimit =
            (swapPayload as? SwapPayload.EVM)?.let {
                evmSwapDisplayGasLimit(srcToken, it.data.quote.tx.gas)
            }
        val gasFee =
            when {
                chain.standard == TokenStandard.UTXO && chain != Chain.Cardano -> {
                    val utxoHelper = UtxoHelper.getHelper(vault, srcToken.coinType)
                    val plan = utxoHelper.getBitcoinTransactionPlan(payload)
                    if (plan.error != wallet.core.jni.proto.Common.SigningError.OK) {
                        Timber.e("UTXO plan error: ${plan.error.name}")
                    }
                    TokenValue(value = BigInteger.valueOf(plan.fee), token = nativeToken)
                }
                blockChainSpecific is BlockChainSpecific.Ethereum ||
                    blockChainSpecific is BlockChainSpecific.THORChain ->
                    computeJoinKeysignSwapNetworkFee(
                        blockChainSpecific = blockChainSpecific,
                        nativeCoin = nativeToken,
                        aggregatorDisplayGasLimit = aggregatorDisplayGasLimit,
                    )
                else -> {
                    val (nativeTokenAddress, _) =
                        chainAccountAddressRepository.getAddress(nativeToken, vault)
                    val blockchainTransaction =
                        Swap(
                            coin = srcToken,
                            vault =
                                VaultData(
                                    vaultHexPublicKey = vault.getPubKeyByChain(chain),
                                    vaultHexChainCode = vault.hexChainCode,
                                ),
                            amount = swapPayload.srcTokenValue.value,
                            to = nativeTokenAddress,
                            callData = "",
                            approvalData = null,
                        )
                    val calculatedFee =
                        withContext(Dispatchers.IO) {
                            feeServiceComposite.calculateFees(blockchainTransaction)
                        }
                    TokenValue(value = calculatedFee.amount, token = nativeToken)
                }
            }
        val estimatedNetworkGasFee: EstimatedGasFee =
            gasFeeToEstimatedFee(
                GasFeeParams(
                    gasLimit = BigInteger.valueOf(1),
                    gasFee = gasFee,
                    selectedToken = srcToken,
                )
            )
        val networkGasFeeFiatValue = estimatedNetworkGasFee.fiatValue

        val vaultName = vault.name

        val provider =
            when (swapPayload) {
                is SwapPayload.ThorChain -> SwapProvider.THORCHAIN.getSwapProviderId()
                is SwapPayload.MayaChain -> SwapProvider.MAYA.getSwapProviderId()
                is SwapPayload.EVM ->
                    swapProviderFromWireId(swapPayload.data.provider)?.getSwapProviderId()
                        ?: swapPayload.data.provider
                is SwapPayload.SwapKit -> SwapProvider.SWAPKIT.getSwapProviderId()
            }

        // Display-only label. `provider` above stays the canonical id (the behavioral key
        // that gates SwapKit `/track` settlement); native SwapKit routes render their
        // sub-provider (`SwapKit (NEAR)`). All other providers reuse the canonical id.
        val providerLabel =
            when (swapPayload) {
                is SwapPayload.SwapKit -> formatSwapKitProviderLabel(swapPayload.data.subProvider)
                else -> provider
            }

        // The vault's own address on the destination chain, read once so the custom-recipient
        // check and the payout row compare against the same value. A failed lookup falls back to
        // the payload's destination coin, which the initiator filled with that same address.
        val vaultDstAddress =
            runCatching { chainAccountAddressRepository.getAddress(dstToken, vault).first }
                .getOrNull()
                .orEmpty()
                .ifBlank { dstToken.address }
        // Surface a custom recipient on the cosigner's verify screen too — null for routes that
        // don't carry one (#4858 review). Reused across the provider branches below.
        val externalRecipient =
            resolveExternalRecipient(payload, swapPayload, dstToken.chain, vaultDstAddress)
        // Where the output lands, so the co-signer names it as the initiator does (#6212). A
        // SwapKit route takes its recipient at quote time and the payload does not carry it, so
        // the co-signer cannot tell the vault's own address from a custom one: no row rather than
        // a vault address the swap may not pay.
        val payoutAddress =
            if (isSwapKitRoute(swapPayload) && parseThorchainMemoDestination(payload.memo) == null) {
                null
            } else {
                resolveSwapPayoutAddress(
                    memo = payload.memo,
                    externalRecipient = externalRecipient,
                    vaultDestinationAddress = vaultDstAddress,
                )
            }

        return when (swapPayload) {
            is SwapPayload.EVM -> {
                val oneInchSwapTxJson = swapPayload.data.quote.tx
                val hasJupiterSwapProvider =
                    srcToken.chain == Chain.Solana && dstToken.chain == Chain.Solana
                // LI.FI and SwapKit both produce cross-chain EVM swaps. Detect LI.FI by
                // wire id first; fall back to the cross-chain heuristic only for
                // non-SwapKit
                // providers so a SwapKit Ethereum→Solana swap reads `swapFee` instead of
                // the
                // LI.FI integrator-fee formula.
                val isLiFi =
                    provider == SwapProvider.LIFI.getSwapProviderId() ||
                        (srcToken.chain != dstToken.chain &&
                            provider != SwapProvider.SWAPKIT.getSwapProviderId())

                // When the initiator stamped the swap-fee coin context (commondata
                // swap_fee_chain / swap_fee_token_id / swap_fee_decimals, surfaced here as
                // swapFeeChain / swapFeeTokenContract / swapFeeDecimals), trust it instead
                // of guessing the fee coin. This is what lets a payload whose affiliate fee
                // is in the destination token (e.g. KyberSwap USDC, 6 decimals) render the
                // right fiat value rather than misreading a 6-decimal amount as 18-decimal
                // native and overshooting by ~10^12. Empty chain / null decimals means a
                // sender that predates the field, so we fall back to the heuristic below.
                val explicitSwapFee: Pair<Coin, BigInteger>? = run {
                    val feeChain = oneInchSwapTxJson.swapFeeChain
                    val feeRaw = oneInchSwapTxJson.swapFee.toBigIntegerOrNull()
                    if (
                        feeChain.isEmpty() ||
                            oneInchSwapTxJson.swapFeeDecimals == null ||
                            feeRaw == null
                    ) {
                        return@run null
                    }
                    val feeTokenId = oneInchSwapTxJson.swapFeeTokenContract
                    val coin =
                        listOf(dstToken, srcToken, nativeToken).firstOrNull {
                            it.chain.id == feeChain &&
                                it.contractAddress.equals(feeTokenId, ignoreCase = true)
                        } ?: return@run null
                    coin to feeRaw
                }

                val feeToken =
                    explicitSwapFee?.first
                        ?: when {
                            // Mirror iOS / SwapFormViewModel: LI.FI integrator fee is a
                            // percentage of the destination amount, denominated in the
                            // destination token. The raw "LIFI Fixed Fee" amount has no
                            // chainId and cannot be safely interpreted as source-native wei
                            // for cross-chain swaps (#3300).
                            isLiFi -> dstToken
                            hasJupiterSwapProvider -> srcToken
                            else -> nativeToken
                        }

                // The co-signer resolves the initiator's VULT tier itself instead of reading it off
                // the wire, which carries only the net fee (#5329). The discount is a function of
                // the vault's VULT balance and tier NFT, and both devices are the same vault, so
                // the same inputs give the same bps — letting this screen show the list rate and
                // the discount row the initiator's verify screen shows, rather than a bare net fee
                // that disagreed with it by the discount (#5803).
                //
                // A balance that crosses a tier boundary between the initiator's quote and this
                // read would price the row differently; that is the same approximate parity the
                // Thor/Maya/SwapKit fee re-fetches on this path already accept. A failed or
                // unresolvable read yields no discount, which leaves the row exactly as it was
                // before: the charged fee, claiming no rate.
                //
                // Only the VULT tier is re-derivable, and only it is needed: the referral discount
                // applies to THORChain alone, which is a payload of its own, and its code is the
                // initiator's local state rather than anything the vault can recompute.
                val evmProvider = swapProviderFromWireId(swapPayload.data.provider)
                val vultBps = evmProvider?.let { getDiscountBps(vault.id, it) }?.takeIf { it > 0 }

                val value =
                    when {
                        explicitSwapFee != null -> explicitSwapFee.second
                        // Charges the tier the same way the initiator's own quote does
                        // (`SwapQuoteManager` passes the identical bps), so this is the net
                        // fee — which is what the row below grosses back up to the list rate.
                        // Left undiscounted it would already BE the list rate, and grossing
                        // it would bill the discount a second time.
                        isLiFi ->
                            LiFiChainApi.integratorFeeAmount(
                                dstAmount = dstTokenValue.value,
                                bpsDiscount = vultBps ?: 0,
                            )
                        oneInchSwapTxJson.swapFee.isNotEmpty() &&
                            oneInchSwapTxJson.swapFee.toBigIntegerOrNull() != null ->
                            oneInchSwapTxJson.swapFee.toBigInteger()
                        else ->
                            (oneInchSwapTxJson.gasPrice.toBigIntegerOrNull() ?: BigInteger.ZERO) *
                                (oneInchSwapTxJson.gas.takeIf { it != 0L }
                                        ?: EvmHelper.DEFAULT_ETH_SWAP_GAS_UNIT)
                                    .toBigInteger()
                    }

                val estimatedTokenFees = TokenValue(value = value, token = feeToken)

                val estimatedFee = convertTokenValueToFiat(feeToken, estimatedTokenFees, currency)

                // Literal 1inch bakes the affiliate fee into the quoted rate and never itemizes it,
                // so the co-signer shows "included in quoted rate" — matching the initiator —
                // instead of the gas placeholder the else-branch above computes for `value`
                // (#5358, #5329).
                val isOneInchIncludedInRate = provider == SwapProvider.ONEINCH.getSwapProviderId()
                val swapFeeExcludingNetwork =
                    if (isOneInchIncludedInRate) {
                        networkGasFeeFiatValue.copy(value = BigDecimal.ZERO)
                    } else {
                        estimatedFee
                    }
                val swapFeeForTotal = swapFeeExcludingNetwork + networkGasFeeFiatValue

                val feeRow =
                    evmProvider?.let {
                        swapFeeRow(
                            provider = it,
                            netFee = estimatedFee,
                            listRate = formatAffiliatePercent(),
                            srcFiat = convertTokenValueToFiat(srcToken, srcTokenValue, currency),
                            discounts = SwapDiscountBps(vult = vultBps),
                            feeIncludedInRate = isOneInchIncludedInRate,
                        )
                    } ?: SwapFeeRow(fee = estimatedFee, percent = null, isListRate = false)

                val swapTransaction =
                    SwapTransactionUiModel(
                        src =
                            ValuedToken(
                                value = mapTokenValueToDecimalUiString(srcTokenValue),
                                token = srcToken,
                                fiatValue =
                                    fiatValueToStringMapper(
                                        convertTokenValueToFiat(srcToken, srcTokenValue, currency)
                                    ),
                            ),
                        dst =
                            ValuedToken(
                                value = mapTokenValueToDecimalUiString(dstTokenValue),
                                token = dstToken,
                                fiatValue =
                                    fiatValueToStringMapper(
                                        convertTokenValueToFiat(dstToken, dstTokenValue, currency)
                                    ),
                            ),
                        providerFee =
                            ValuedToken(
                                token = feeToken,
                                value = value.toString(),
                                fiatValue = fiatValueToStringMapper(feeRow.fee, asFee = true),
                            ),
                        networkFee =
                            ValuedToken(
                                token = srcToken,
                                value =
                                    mapTokenValueToDecimalUiString(
                                        estimatedNetworkGasFee.tokenValue
                                    ),
                                fiatValue =
                                    fiatValueToStringMapper(
                                        estimatedNetworkGasFee.fiatValue,
                                        asFee = true,
                                    ),
                            ),
                        networkFeeFormatted =
                            mapTokenValueToDecimalUiString(estimatedNetworkGasFee.tokenValue) +
                                " ${estimatedNetworkGasFee.tokenValue.unit}",
                        isNetworkFeeMax = srcToken.chain.hasSwapNetworkFeeCeiling,
                        totalFee = fiatValueToStringMapper(swapFeeForTotal, asFee = true),
                        totalFeeExcludingNetwork = swapFeeExcludingNetwork,
                        provider = provider,
                        payoutAddress = payoutAddress,
                        depositAddress =
                            swapPayload.data.swapKitDepositRecipient(payload.coin.chain),
                        swapFeeIncludedInRate = isOneInchIncludedInRate,
                        swapFeePercent = feeRow.percent,
                        // Shown exactly when [swapFeeRow] priced a row, so the co-signer itemizes
                        // the same discount the initiator does.
                        vultBpsDiscount = vultBps?.takeIf { feeRow.vultDiscount != null },
                        vultBpsDiscountFiatValue =
                            feeRow.vultDiscount?.let { fiatValueToStringMapper(it, asFee = true) },
                    )

                JoinKeysignVerifyResult(
                    verifyUiModel =
                        VerifyUiModel.Swap(
                            VerifySwapUiModel(tx = swapTransaction, vaultName = vaultName)
                        ),
                    transactionTypeUiModel = TransactionTypeUiModel.Swap(swapTransaction),
                    transactionHistoryData = mapSwapTransactionToHistoryData(swapTransaction),
                )
            }

            is SwapPayload.ThorChain -> {
                if (srcToken.swapAssetComparisonName() == dstToken.swapAssetComparisonName()) {
                    val lpAddUiModel =
                        buildSwapUiModel(
                            srcToken = srcToken,
                            srcTokenValue = srcTokenValue,
                            dstToken = dstToken,
                            dstTokenValue = dstTokenValue,
                            payoutAddress = payoutAddress,
                            estimatedNetworkGasFee = estimatedNetworkGasFee,
                            provider = provider,
                            providerFee = TokenValue(value = BigInteger.ZERO, token = srcToken),
                            providerFeeToken = srcToken,
                            currency = currency,
                        )
                    return JoinKeysignVerifyResult(
                        verifyUiModel =
                            VerifyUiModel.Swap(
                                VerifySwapUiModel(tx = lpAddUiModel, vaultName = vaultName)
                            ),
                        transactionTypeUiModel = TransactionTypeUiModel.Swap(lpAddUiModel),
                        transactionHistoryData = mapSwapTransactionToHistoryData(lpAddUiModel),
                    )
                }
                // Re-fetching with no discount quoted the co-signer the full 50 bps while the
                // initiator had signed a discounted one, so the two devices disagreed on the
                // affiliate fee AND on the Total Fee built from it. The tier is a function of the
                // vault's VULT balance and tier NFT and both devices are the same vault, so
                // resolving it here reproduces the initiator's quote — the same derivation the EVM
                // branch uses, for the same #5329 reason.
                //
                // The referral code is the one input that stays out of reach: it is the
                // initiator's local state, not anything the vault can recompute, so a referred
                // swap still prices its referral leg undiscounted here.
                val thorVultBps = getDiscountBps(vault.id, SwapProvider.THORCHAIN).takeIf { it > 0 }
                val quote =
                    swapQuoteRepository
                        .getQuote(
                            SwapProvider.THORCHAIN,
                            SwapQuoteRequest(
                                srcToken = srcToken,
                                dstToken = dstToken,
                                tokenValue = srcTokenValue,
                                dstAddress = swapPayload.data.toAddress,
                                bpsDiscount = thorVultBps ?: 0,
                            ),
                        )
                        .expectNative(SwapProvider.THORCHAIN)
                val rawFees = (quote as? SwapQuote.ThorChain)?.data?.fees
                val limitMemo = signedLimitOrder(memo = payload.memo, dstToken = dstToken)
                val swapTransactionUiModel =
                    buildSwapUiModel(
                        srcToken = srcToken,
                        srcTokenValue = srcTokenValue,
                        dstToken = dstToken,
                        dstTokenValue = dstTokenValue,
                        payoutAddress = payoutAddress,
                        estimatedNetworkGasFee = estimatedNetworkGasFee,
                        provider = provider,
                        providerFee = quote.fees,
                        providerFeeToken = dstToken,
                        currency = currency,
                        externalRecipient = externalRecipient,
                        swapFee = rawFees?.let { dstToken.convertToTokenValue(it.affiliate) },
                        outboundFee = rawFees?.let { dstToken.convertToTokenValue(it.outbound) },
                        minPayout =
                            signedMinimumOutput(
                                payload = swapPayload,
                                memo = payload.memo,
                                dstToken = dstToken,
                            ),
                        isLimitOrder = limitMemo != null,
                        limitOrderLabels =
                            resolveLimitOrderLabels(
                                parsed = limitMemo,
                                srcToken = srcToken,
                                srcTokenValue = srcTokenValue,
                                dstToken = dstToken,
                                currency = currency,
                            ),
                        feeProvider = SwapProvider.THORCHAIN,
                        vultBps = thorVultBps,
                        priceImpact = formatPriceImpact(swapPayload.data.priceImpact),
                    )
                JoinKeysignVerifyResult(
                    verifyUiModel =
                        VerifyUiModel.Swap(
                            VerifySwapUiModel(tx = swapTransactionUiModel, vaultName = vaultName)
                        ),
                    transactionTypeUiModel = TransactionTypeUiModel.Swap(swapTransactionUiModel),
                    transactionHistoryData = mapSwapTransactionToHistoryData(swapTransactionUiModel),
                )
            }

            is SwapPayload.MayaChain -> {
                if (srcToken.swapAssetComparisonName() == dstToken.swapAssetComparisonName()) {
                    val lpAddUiModel =
                        buildSwapUiModel(
                            srcToken = srcToken,
                            srcTokenValue = srcTokenValue,
                            dstToken = dstToken,
                            dstTokenValue = dstTokenValue,
                            payoutAddress = payoutAddress,
                            estimatedNetworkGasFee = estimatedNetworkGasFee,
                            provider = provider,
                            providerFee = TokenValue(value = BigInteger.ZERO, token = srcToken),
                            providerFeeToken = srcToken,
                            currency = currency,
                        )
                    return JoinKeysignVerifyResult(
                        verifyUiModel =
                            VerifyUiModel.Swap(
                                VerifySwapUiModel(tx = lpAddUiModel, vaultName = vaultName)
                            ),
                        transactionTypeUiModel = TransactionTypeUiModel.Swap(lpAddUiModel),
                        transactionHistoryData = mapSwapTransactionToHistoryData(lpAddUiModel),
                    )
                }
                // Re-fetching with no discount quoted the co-signer the full 50 bps while the
                // initiator had signed a discounted one, so the two devices disagreed on the
                // affiliate fee AND on the Total Fee built from it. The tier is a function of the
                // vault's VULT balance and tier NFT and both devices are the same vault, so
                // resolving it here reproduces the initiator's quote — the same derivation the EVM
                // branch uses, for the same #5329 reason.
                //
                // The referral code is the one input that stays out of reach: it is the
                // initiator's local state, not anything the vault can recompute, so a referred
                // swap still prices its referral leg undiscounted here.
                val mayaVultBps = getDiscountBps(vault.id, SwapProvider.MAYA).takeIf { it > 0 }
                val quote =
                    swapQuoteRepository
                        .getQuote(
                            SwapProvider.MAYA,
                            SwapQuoteRequest(
                                srcToken = srcToken,
                                dstToken = dstToken,
                                tokenValue = srcTokenValue,
                                dstAddress = swapPayload.data.toAddress,
                                isAffiliate = true,
                                bpsDiscount = mayaVultBps ?: 0,
                            ),
                        )
                        .expectNative(SwapProvider.MAYA)
                val rawFees = (quote as? SwapQuote.MayaChain)?.data?.fees
                val swapTransactionUiModel =
                    buildSwapUiModel(
                        srcToken = srcToken,
                        srcTokenValue = srcTokenValue,
                        dstToken = dstToken,
                        dstTokenValue = dstTokenValue,
                        payoutAddress = payoutAddress,
                        estimatedNetworkGasFee = estimatedNetworkGasFee,
                        provider = provider,
                        providerFee = quote.fees,
                        providerFeeToken = dstToken,
                        currency = currency,
                        externalRecipient = externalRecipient,
                        swapFee = rawFees?.let { dstToken.convertToTokenValue(it.affiliate) },
                        outboundFee = rawFees?.let { dstToken.convertToTokenValue(it.outbound) },
                        minPayout =
                            signedMinimumOutput(
                                payload = swapPayload,
                                memo = payload.memo,
                                dstToken = dstToken,
                            ),
                        feeProvider = SwapProvider.MAYA,
                        vultBps = mayaVultBps,
                        priceImpact = formatPriceImpact(swapPayload.data.priceImpact),
                    )
                JoinKeysignVerifyResult(
                    verifyUiModel =
                        VerifyUiModel.Swap(
                            VerifySwapUiModel(tx = swapTransactionUiModel, vaultName = vaultName)
                        ),
                    transactionTypeUiModel = TransactionTypeUiModel.Swap(swapTransactionUiModel),
                    transactionHistoryData = mapSwapTransactionToHistoryData(swapTransactionUiModel),
                )
            }

            is SwapPayload.SwapKit -> {
                // The provider fee the initiator saw, when its payload carries one. Read off the
                // wire rather than re-quoted: a fresh quote can disagree with what the initiator
                // approved, and a failed fetch would show a confident zero on the one screen whose
                // purpose is to state the cost.
                val payloadFee =
                    swapKitPayloadFee(swapPayload.data, srcToken, dstToken, nativeToken)
                // BTC/Cardano/NEAR SwapKit deposits report the deposit cost as their inbound fee,
                // already shown as the Network Fee — hide the Swap Fee row so it isn't
                // double-counted, matching the initiator and the form (#5358, #5321). A provider
                // fee stated on the wire is a separate charge and shows on every source chain.
                val swapFeeHidden =
                    when (payloadFee) {
                        is SwapKitPayloadFee.Stated -> false
                        SwapKitPayloadFee.NotRenderable -> true
                        SwapKitPayloadFee.Absent -> srcToken.chain.swapKitInboundFeeIsNetworkFee
                    }
                // For a sender that predates the field, re-fetch only the SwapKit inbound fee at
                // join time so the co-signer sees the same non-zero swap fee as the initiator
                // (mirrors the Thor/Maya branches). Uses the quote-only `getSwapKitInboundFee`
                // (`POST /v3/quote`) rather than the full `getQuote`, which would also fire
                // `POST /v3/swap` and mint a throwaway swap route — a fresh `swapId` and deposit
                // address — per cosigner just to read the fee. Display-only: the signing bytes
                // come from the payload and are never touched. The quote may reprice slightly
                // between fetches (approximate parity, the same trade-off Thor/Maya accept); a
                // fetch failure degrades to a zero fee rather than stalling the verify screen. The
                // initiator's `affiliateBps` / `srcAddress` are intentionally omitted — the inbound
                // fee doesn't depend on the affiliate fee and the join device can't know the
                // initiator's `vultBPSDiscount`, so approximate parity holds. Skipped entirely
                // when the row is hidden (UTXO, NEAR): the fetched fee would be neither shown nor
                // added to the total, so the round-trip is waste (#5358 review).
                val swapKitVultBps =
                    getDiscountBps(vault.id, SwapProvider.SWAPKIT).takeIf { it > 0 }
                val swapKitProviderFeeToken =
                    (payloadFee as? SwapKitPayloadFee.Stated)?.coin ?: srcToken
                val swapKitProviderFee =
                    when {
                        payloadFee is SwapKitPayloadFee.Stated -> payloadFee.fee
                        swapFeeHidden -> TokenValue(value = BigInteger.ZERO, token = srcToken)
                        else ->
                            try {
                                swapQuoteRepository.getSwapKitInboundFee(
                                    SwapQuoteRequest(
                                        srcToken = srcToken,
                                        dstToken = dstToken,
                                        tokenValue = srcTokenValue,
                                        dstAddress = dstToken.address,
                                    )
                                )
                            } catch (e: SwapKitError) {
                                // The SwapKit API layer wraps network/timeout/decoding failures
                                // into SwapKitError and rethrows CancellationException un-wrapped,
                                // so this narrow catch degrades quote failures to a zero fee while
                                // letting cancellation (and any genuinely unexpected exception)
                                // propagate.
                                Timber.w(e, "SwapKit join fee re-fetch failed; showing zero fee")
                                TokenValue(value = BigInteger.ZERO, token = srcToken)
                            }
                    }
                val swapTransactionUiModel =
                    buildSwapUiModel(
                        srcToken = srcToken,
                        srcTokenValue = srcTokenValue,
                        dstToken = dstToken,
                        dstTokenValue = dstTokenValue,
                        payoutAddress = payoutAddress,
                        estimatedNetworkGasFee = estimatedNetworkGasFee,
                        provider = provider,
                        providerFee = swapKitProviderFee,
                        providerFeeToken = swapKitProviderFeeToken,
                        currency = currency,
                        providerLabel = providerLabel,
                        depositAddress =
                            swapPayload.data.swapKitDepositRecipient(payload.toAddress),
                        swapFeeHidden = swapFeeHidden,
                        feeProvider = SwapProvider.SWAPKIT,
                        vultBps = swapKitVultBps,
                    )
                JoinKeysignVerifyResult(
                    verifyUiModel =
                        VerifyUiModel.Swap(
                            VerifySwapUiModel(tx = swapTransactionUiModel, vaultName = vaultName)
                        ),
                    transactionTypeUiModel = TransactionTypeUiModel.Swap(swapTransactionUiModel),
                    transactionHistoryData = mapSwapTransactionToHistoryData(swapTransactionUiModel),
                )
            }
        }
    }

    private suspend fun buildSwapUiModel(
        srcToken: Coin,
        srcTokenValue: TokenValue,
        dstToken: Coin,
        dstTokenValue: TokenValue,
        estimatedNetworkGasFee: EstimatedGasFee,
        provider: String,
        providerFee: TokenValue,
        providerFeeToken: Coin,
        currency: AppCurrency,
        providerLabel: String = provider,
        externalRecipient: String? = null,
        payoutAddress: String? = null,
        depositAddress: String? = null,
        swapFee: TokenValue? = null,
        outboundFee: TokenValue? = null,
        // Hides the Swap Fee row and drops it from the total for a SwapKit UTXO deposit whose cost
        // is already the Network Fee — matching the initiator's verify screen and the form (#5358).
        swapFeeHidden: Boolean = false,
        // Floor the memo THIS device is about to sign enforces, read out of those literal bytes
        // rather than from the initiator's quote — confirming what it signs is the co-signer's
        // whole job. Null on every route that enforces none (#5711).
        minPayout: TokenValue? = null,
        // True when the signed memo IS a `=<` order, which is what makes the destination amount a
        // floor rather than an expectation. Kept independent of [limitOrderLabels]: an order whose
        // expiry this app has no pill for still has to read as an order (CodeRabbit, #5734).
        isLimitOrder: Boolean = false,
        // Non-null only for a THORChain `=<` limit order, recovered from the signed memo. Drives
        // the Target Price / expiry row (#4154).
        limitOrderLabels: LimitOrderLabels? = null,
        // The provider whose affiliate rate titles the Swap Fee row, and the vault's tier in bps.
        // Both null for a branch with no affiliate charge to label (an LP add), which leaves the
        // row exactly as it was: the charged fee, claiming no rate. SwapKit passes both so its
        // VULT row is itemized, while [swapFeeRow] keeps its inbound cost ungrossed and unrated.
        feeProvider: SwapProvider? = null,
        vultBps: Int? = null,
        // Price impact read off the wire, never re-quoted: pools move between initiating and
        // joining, so a fresh figure would make this the one row the two devices disagree on.
        // Null hides the row.
        priceImpact: PriceImpactDisplay? = null,
    ): SwapTransactionUiModel {
        val estimatedFee = convertTokenValueToFiat(providerFeeToken, providerFee, currency)

        // Affiliate-only "Swap Fee" + separate "Outbound Fee" breakdown for the co-signer (#5061).
        val swapFeeFiat = swapFee?.let { convertTokenValueToFiat(providerFeeToken, it, currency) }
        val outboundFeeFiat =
            outboundFee?.let { convertTokenValueToFiat(providerFeeToken, it, currency) }
        val displaySwapFee = swapFeeFiat ?: estimatedFee
        val srcFiat = convertTokenValueToFiat(srcToken, srcTokenValue, currency)
        // Grossed back up to the list rate with the discount itemized beneath it, the same row the
        // initiator's verify screen shows. [feesFiatForTotal] deliberately keeps the *net* fee: the
        // total is what both devices are signing, and the row minus its discount is what reconciles
        // to it.
        val feeRow =
            feeProvider?.let {
                swapFeeRow(
                    provider = it,
                    netFee = displaySwapFee,
                    listRate = formatAffiliatePercent(),
                    srcFiat = srcFiat,
                    discounts = SwapDiscountBps(vult = vultBps),
                )
            } ?: SwapFeeRow(fee = displaySwapFee, percent = null, isListRate = false)
        // Total mirrors the swap form: gas + affiliate + outbound (liquidity already in dst
        // amount).
        val feesFiatForTotal =
            if (swapFeeFiat != null) {
                outboundFeeFiat?.let { swapFeeFiat + it } ?: swapFeeFiat
            } else {
                estimatedFee
            }
        val totalFeeExcludingNetwork =
            if (swapFeeHidden) {
                estimatedNetworkGasFee.fiatValue.copy(value = BigDecimal.ZERO)
            } else {
                feesFiatForTotal
            }
        return SwapTransactionUiModel(
            src =
                ValuedToken(
                    value = mapTokenValueToDecimalUiString(srcTokenValue),
                    token = srcToken,
                    fiatValue = fiatValueToStringMapper(srcFiat),
                ),
            dst =
                ValuedToken(
                    value = mapTokenValueToDecimalUiString(dstTokenValue),
                    token = dstToken,
                    fiatValue =
                        fiatValueToStringMapper(
                            convertTokenValueToFiat(dstToken, dstTokenValue, currency)
                        ),
                ),
            networkFee =
                ValuedToken(
                    token = srcToken,
                    value = mapTokenValueToDecimalUiString(estimatedNetworkGasFee.tokenValue),
                    fiatValue =
                        fiatValueToStringMapper(estimatedNetworkGasFee.fiatValue, asFee = true),
                ),
            providerFee =
                ValuedToken(
                    token = providerFeeToken,
                    value = (swapFee ?: providerFee).value.toString(),
                    fiatValue = fiatValueToStringMapper(feeRow.fee, asFee = true),
                ),
            outboundFee = outboundFeeFiat?.let { fiatValueToStringMapper(it, asFee = true) },
            networkFeeFormatted =
                mapTokenValueToDecimalUiString(estimatedNetworkGasFee.tokenValue) +
                    " ${estimatedNetworkGasFee.tokenValue.unit}",
            isNetworkFeeMax = srcToken.chain.hasSwapNetworkFeeCeiling,
            totalFee =
                fiatValueToStringMapper(
                    totalFeeExcludingNetwork + estimatedNetworkGasFee.fiatValue,
                    asFee = true,
                ),
            totalFeeExcludingNetwork = totalFeeExcludingNetwork,
            provider = provider,
            providerLabel = providerLabel,
            externalRecipient = externalRecipient,
            payoutAddress = payoutAddress,
            depositAddress = depositAddress,
            swapFeeHidden = swapFeeHidden,
            swapFeePercent = feeRow.percent,
            // Shown exactly when [swapFeeRow] priced a row, so the co-signer itemizes the same
            // discount the initiator does.
            vultBpsDiscount = vultBps?.takeIf { feeRow.vultDiscount != null },
            vultBpsDiscountFiatValue =
                feeRow.vultDiscount?.let { fiatValueToStringMapper(it, asFee = true) },
            minPayout = minPayout?.let { mapTokenValueToDecimalUiString(it) },
            isLimitOrder = isLimitOrder,
            limitTargetPriceLabel = limitOrderLabels?.targetPriceLabel,
            limitExpiryLabel = limitOrderLabels?.expiryLabel,
            priceImpactPercent = priceImpact?.percent,
            priceImpactLevel = priceImpact?.level,
        )
    }

    /**
     * Recovers the limit order a cosigner would otherwise sign as an ordinary swap (#4154).
     *
     * A `=<` order reaches the joining device as a plain THORChain swap payload plus its memo, so
     * without this it reads "You're swapping" with no target price and no expiry — the two terms
     * that make the order an order. The memo is the order, so both are recoverable from it: the LIM
     * against the sold amount gives the target price, the interval blocks give the lifetime.
     *
     * Null when [parsed] is a market swap, and also when the order's lifetime is one this app has
     * no pill for — a memo another client could have built. That drops only the row: the order is
     * still classified as one by its caller, off the same parse.
     */
    private suspend fun resolveLimitOrderLabels(
        parsed: LimitSwapMemo.Parsed?,
        srcToken: Coin,
        srcTokenValue: TokenValue,
        dstToken: Coin,
        currency: AppCurrency,
    ): LimitOrderLabels? {
        if (parsed == null) return null
        val targetPrice =
            LimitSwapMemo.targetPrice(
                limit = parsed.limit,
                sourceAmount = toThorchainFixedPoint(srcTokenValue.value, srcToken.decimal),
            ) ?: return null
        val expiryHours = LimitSwapMemo.expiryHours(parsed.expiryBlocks) ?: return null
        return formatLimitOrderLabels(
            srcToken = srcToken,
            dstToken = dstToken,
            targetPrice = targetPrice,
            expiryHours = expiryHours,
        )
    }

    /**
     * Recovers the custom external recipient a cosigner would otherwise never see (#4858
     * review, #4972). Only the native protocols (THORChain / Maya) carry it, as the swap memo's
     * `destination` segment; a value matching the vault's own destination address is the normal
     * case, so only a differing address is surfaced. Parsing and the chain-aware own-address
     * comparison are delegated to the unit-tested [resolveExternalSwapRecipient]. When the vault's
     * own address is unknown, the memo's destination is treated as custom, so it keeps its warning
     * rather than reading as the vault's. Returns null when it can't be determined (EVM aggregators
     * bake the vault address into calldata; SwapKit's route isn't recoverable here).
     */
    private fun resolveExternalRecipient(
        payload: KeysignPayload,
        swapPayload: SwapPayload,
        destinationChain: Chain,
        vaultDstAddress: String,
    ): String? {
        if (swapPayload !is SwapPayload.ThorChain && swapPayload !is SwapPayload.MayaChain) {
            return null
        }
        if (vaultDstAddress.isBlank()) return parseThorchainMemoDestination(payload.memo)
        return resolveExternalSwapRecipient(
            memo = payload.memo,
            destinationChain = destinationChain,
            vaultDestinationAddress = vaultDstAddress,
        )
    }

    /**
     * A swap SwapKit routes, either on its own payload or on the EVM envelope its EVM and Solana
     * routes ride. A custom recipient is honoured only by THORChain, Maya and SwapKit, and SwapKit
     * is the one whose recipient never reaches the keysign payload.
     */
    private fun isSwapKitRoute(swapPayload: SwapPayload): Boolean =
        when (swapPayload) {
            is SwapPayload.SwapKit -> true
            is SwapPayload.EVM ->
                swapProviderFromWireId(swapPayload.data.provider) == SwapProvider.SWAPKIT
            else -> false
        }
}
