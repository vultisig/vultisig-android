package com.vultisig.wallet.ui.models.send

import com.vultisig.wallet.R
import com.vultisig.wallet.data.api.BittensorApi
import com.vultisig.wallet.data.api.NearApi
import com.vultisig.wallet.data.api.RippleApi
import com.vultisig.wallet.data.api.matches
import com.vultisig.wallet.data.api.requiresDestinationTag
import com.vultisig.wallet.data.api.storageReserve
import com.vultisig.wallet.data.blockchain.near.NearAccountId
import com.vultisig.wallet.data.chains.helpers.BittensorHelper
import com.vultisig.wallet.data.chains.helpers.PolkadotHelper
import com.vultisig.wallet.data.chains.helpers.RippleHelper
import com.vultisig.wallet.data.models.Account
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coin
import com.vultisig.wallet.data.models.Coins
import com.vultisig.wallet.data.models.TokenValue
import com.vultisig.wallet.data.models.getDustThreshold
import com.vultisig.wallet.data.models.hasReaping
import com.vultisig.wallet.data.models.nativeTokenTicker
import com.vultisig.wallet.data.models.payload.BlockChainSpecific
import com.vultisig.wallet.data.models.payload.UtxoInfo
import com.vultisig.wallet.data.models.rippleTokenIdentity
import com.vultisig.wallet.data.models.toValue
import com.vultisig.wallet.data.repositories.BlockChainSpecificAndUtxo
import com.vultisig.wallet.ui.utils.UiText
import com.vultisig.wallet.ui.utils.asUiText
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import timber.log.Timber
import wallet.core.jni.proto.Bitcoin
import wallet.core.jni.proto.Common.SigningError

/** Validates chain-specific transaction constraints for the send form. */
internal class ChainValidationService
@Inject
constructor(
    private val rippleApi: RippleApi,
    private val bittensorApi: BittensorApi,
    private val nearApi: NearApi,
) {

    // 1 ADA = 1,000,000 lovelace; kept as a local constant to avoid a WalletCore JNI call
    // (CoinTypeConfiguration.getDecimals) which is unavailable in unit tests.
    private val cardanoLovelaceDecimals = 6

    /**
     * Validates a slippage percentage string.
     *
     * @return A [UiText] error, or null if the value is valid.
     */
    fun validateSlippage(slippage: String?): UiText? {
        if (slippage.isNullOrBlank()) {
            return UiText.StringResource(R.string.slippage_required_error)
        }

        return try {
            val value = slippage.toBigDecimal()
            if (value < BigDecimal.ZERO || value > BigDecimal("100")) {
                UiText.StringResource(R.string.slippage_invalid_error)
            } else {
                null
            }
        } catch (e: NumberFormatException) {
            UiText.StringResource(R.string.slippage_format_error)
        }
    }

    /**
     * Converts a slippage percentage string to its decimal form (e.g. "1.0" → "0.01").
     *
     * Defaults to "0.01" if parsing fails.
     */
    fun formatSlippage(slippage: String): String {
        val divider = "100".toBigDecimal()
        return try {
            slippage.toBigDecimal().setScale(2, RoundingMode.DOWN).divide(divider).toPlainString()
        } catch (_: NumberFormatException) {
            "0.01"
        }
    }

    /**
     * Validates Cardano-specific UTXO constraints.
     *
     * Throws [InvalidTransactionDataException] if the amount, balance, or change output would
     * violate the minimum UTXO value requirement.
     *
     * [tokenChangeShortfall] is set when an input carries native assets: how many lovelace the
     * planned change output, the one that keeps those assets at the vault, falls short of its
     * min-ADA (`CardanoHelper.adaSendChangeShortfall`). Any shortfall rejects the send, a missing
     * change output included. Such a send is also checked against [signedFee], the fee it will
     * carry, rather than the form's estimate.
     */
    fun validateCardanoUTXORequirements(
        sendAmount: BigInteger,
        totalBalance: BigInteger,
        estimatedFee: BigInteger,
        tokenChangeShortfall: BigInteger? = null,
        signedFee: BigInteger = estimatedFee,
    ) {
        val minUTXOValue: BigInteger = Chain.Cardano.getDustThreshold

        // 1. Check send amount meets minimum
        if (sendAmount < minUTXOValue) {
            val minAmountADA = cardanoLovelaceToAda(minUTXOValue)
            throw InvalidTransactionDataException(
                UiText.FormattedText(R.string.minimum_send_amount_is_ada, listOf(minAmountADA))
            )
        }

        // 2. Check sufficient balance
        val totalNeeded = sendAmount + estimatedFee
        if (totalBalance < totalNeeded) {
            val totalBalanceADA = cardanoLovelaceToAda(totalBalance)
            val errorMessage =
                if (totalBalance > estimatedFee && totalBalance > BigInteger.ZERO) {
                    UiText.FormattedText(
                        R.string.insufficient_balance_try_send,
                        listOf(totalBalanceADA),
                    )
                } else {
                    UiText.FormattedText(R.string.insufficient_balance_ada, listOf(totalBalanceADA))
                }
            throw InvalidTransactionDataException(errorMessage)
        }

        // 3. Check remaining balance (change) meets minimum UTXO requirement
        // A token-holding Max is fitted to the signed fee, which can sit below the form's estimate.
        val changeFee = if (tokenChangeShortfall != null) signedFee else estimatedFee
        val remainingBalance = totalBalance - sendAmount - changeFee
        if (remainingBalance > BigInteger.ZERO && remainingBalance < minUTXOValue) {
            throw tooLittleCardanoChange(totalBalance)
        }

        // 4. With native assets on the inputs, the change output has to carry them and its min-ADA
        if (tokenChangeShortfall != null && tokenChangeShortfall.signum() > 0) {
            throw tooLittleCardanoChange(totalBalance)
        }
    }

    private fun tooLittleCardanoChange(totalBalance: BigInteger) =
        InvalidTransactionDataException(
            UiText.FormattedText(
                R.string.this_amount_would_leave_too_little_change,
                listOf(cardanoLovelaceToAda(totalBalance)),
            )
        )

    private fun cardanoLovelaceToAda(lovelace: BigInteger): BigDecimal =
        lovelace.toBigDecimal().divide(BigDecimal.TEN.pow(cardanoLovelaceDecimals))

    /**
     * Validates a BTC-like UTXO send amount against the dust threshold and transaction plan.
     *
     * Throws [InvalidTransactionDataException] if the amount is below dust or the plan has errors.
     */
    fun validateBtcLikeAmount(
        tokenAmountInt: BigInteger,
        chain: Chain,
        plan: Bitcoin.TransactionPlan?,
    ) {
        val minAmount = chain.getDustThreshold
        if (tokenAmountInt < minAmount) {
            val symbol = chain.nativeTokenTicker
            val name = chain.raw
            val formattedMinAmount = chain.toValue(minAmount).toString()
            throw InvalidTransactionDataException(
                UiText.FormattedText(
                    R.string.send_form_minimum_send_amount_is_requires_this,
                    listOf(formattedMinAmount, symbol, name),
                )
            )
        }

        if (plan?.error != SigningError.OK) {
            Timber.e("BTC-like transaction plan error: %s", plan?.error)
            throw InvalidTransactionDataException(R.string.insufficient_utxos_error.asUiText())
        }
    }

    /**
     * Checks whether the send would leave the source account below the existential deposit on
     * Polkadot or Bittensor.
     *
     * XRP is intentionally excluded: [RippleApi.getBalance] already returns the owner-aware,
     * reserve-net balance (base + owner-count increment reserves subtracted live from
     * `server_state`), so the spendable amount can never drop the account below its reserve.
     * Subtracting a second static 1 XRP here would double-count the reserve and fire a spurious
     * warning — always on a MAX send, where the remainder is exactly the netted reserve.
     *
     * @return A [UiText] warning, or null if there is no reaping risk.
     */
    fun checkIsReapable(
        selectedAccount: Account?,
        selectedToken: Coin,
        tokenAmount: String,
        gasFee: TokenValue,
    ): UiText? {
        if (selectedAccount == null) return null
        val selectedChain = selectedToken.chain
        if (!selectedChain.hasReaping) return null

        val balance = selectedAccount.tokenValue?.value ?: BigInteger.ZERO
        val tokenAmountInt =
            tokenAmount.toBigDecimalOrNull()?.movePointRight(selectedToken.decimal)?.toBigInteger()
                ?: BigInteger.ZERO

        val existentialDeposit =
            when {
                selectedChain == Chain.Polkadot &&
                    selectedToken.ticker == Coins.Polkadot.DOT.ticker ->
                    PolkadotHelper.DEFAULT_EXISTENTIAL_DEPOSIT.toBigInteger()

                selectedChain == Chain.Bittensor &&
                    selectedToken.ticker == Coins.Bittensor.TAO.ticker ->
                    BittensorHelper.DEFAULT_EXISTENTIAL_DEPOSIT.toBigInteger()

                else -> return null
            }

        if (balance - (gasFee.value + tokenAmountInt) >= existentialDeposit) return null

        return when (selectedChain) {
            Chain.Polkadot -> UiText.StringResource(R.string.send_form_polka_reaping_warning)
            Chain.Bittensor -> UiText.StringResource(R.string.send_form_bittensor_reaping_warning)
            else -> null
        }
    }

    /**
     * Blocks a TAO transfer that would leave the destination below Bittensor's existential deposit.
     * The runtime refuses to create an account holding less than the deposit, so such a transfer is
     * dropped on-chain with the keysign ceremony already run and the fee already paid.
     *
     * Only a dust-sized amount can fail this, so the destination lookup stays off the normal send
     * path: an amount at or above the deposit funds any account, new or existing. Fails closed on a
     * lookup error, like [validateRippleDestinationReserve] — assuming the destination is funded
     * would reopen the exact on-chain rejection this guards.
     *
     * No-ops for every other chain and for non-native tokens (Bittensor has none today).
     */
    suspend fun validateBittensorDestinationExistentialDeposit(
        selectedToken: Coin,
        dstAddress: String,
        tokenAmountInt: BigInteger,
    ) {
        if (selectedToken.chain != Chain.Bittensor || !selectedToken.isNativeToken) return

        val existentialDeposit = BittensorHelper.DEFAULT_EXISTENTIAL_DEPOSIT.toBigInteger()
        if (tokenAmountInt >= existentialDeposit) return

        val destinationBalance =
            try {
                bittensorApi.getBalance(dstAddress)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Failed to fetch Bittensor balance for %s", dstAddress)
                throw InvalidTransactionDataException(
                    UiText.StringResource(R.string.network_connection_lost)
                )
            }

        if (destinationBalance + tokenAmountInt >= existentialDeposit) return

        throw InvalidTransactionDataException(
            UiText.FormattedText(
                R.string.send_error_tao_destination_below_existential_deposit,
                listOf(
                    existentialDeposit
                        .toBigDecimal()
                        .movePointLeft(selectedToken.decimal)
                        .stripTrailingZeros()
                        .toPlainString(),
                    selectedToken.ticker,
                ),
            )
        )
    }

    /**
     * Blocks a native NEAR send to a named account the chain does not know: nearcore includes the
     * transfer, refunds the deposit and burns the gas. An implicit (64-hex) receiver is created by
     * the transfer itself and is not looked up. Fails closed when the lookup fails.
     */
    suspend fun validateNearDestinationExists(selectedToken: Coin, dstAddress: String) {
        if (selectedToken.chain != Chain.Near || !selectedToken.isNativeToken) return
        if (NearAccountId.isImplicit(dstAddress)) return

        val destination =
            try {
                nearApi.getAccount(dstAddress)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Failed to fetch NEAR account %s", dstAddress)
                throw InvalidTransactionDataException(
                    UiText.StringResource(R.string.network_connection_lost)
                )
            }
        if (destination != null) return

        throw InvalidTransactionDataException(
            UiText.StringResource(R.string.send_error_near_destination_not_found)
        )
    }

    /**
     * Refuses a native NEAR send or swap deposit the sender cannot cover, before any keysign
     * session starts: the amount, the gas reservation frozen into [specific] and the account's
     * storage reserve must fit the balance read now. Fails closed when the read fails.
     */
    suspend fun validateNearSendAffordable(
        selectedToken: Coin,
        tokenAmountInt: BigInteger,
        specific: BlockChainSpecific,
    ) {
        if (selectedToken.chain != Chain.Near || !selectedToken.isNativeToken) return
        val gasReservation = (specific as BlockChainSpecific.Near).gasFee

        val (available, storageReserve) =
            readNearAccount(selectedToken.address) {
                val account = nearApi.getAccount(selectedToken.address)
                (account?.amount ?: BigInteger.ZERO) to
                    (account?.let { nearApi.storageReserve(it) } ?: BigInteger.ZERO)
            }

        val required = tokenAmountInt + gasReservation + storageReserve
        if (required <= available) return
        throw InvalidTransactionDataException(
            UiText.FormattedText(
                R.string.send_error_insufficient_native_balance_with_fees,
                listOf(selectedToken.ticker),
            )
        )
    }

    private suspend fun <T> readNearAccount(address: String, read: suspend () -> T): T =
        try {
            read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to fetch NEAR account %s", address)
            throw InvalidTransactionDataException(
                UiText.StringResource(R.string.network_connection_lost)
            )
        }

    /**
     * Ensures an XRP payment to a not-yet-activated destination meets the ledger's account reserve,
     * otherwise the destination stays unfunded and the payment is rejected on-chain with
     * `tecNO_DST_INSUF_XRP`.
     *
     * No-ops for non-Ripple sends, non-native tokens, and destinations that already exist. An
     * account is created by receiving the base reserve in XRP, which a token Payment delivers none
     * of, so [validateRippleDestinationTrustLine] covers those instead.
     *
     * Throws [InvalidTransactionDataException] if the destination is unfunded and [tokenAmountInt]
     * is below the account reserve.
     */
    suspend fun validateRippleDestinationReserve(
        selectedToken: Coin,
        dstAddress: String,
        tokenAmountInt: BigInteger,
    ) {
        if (selectedToken.chain != Chain.Ripple || !selectedToken.isNativeToken) return

        // Fail closed on a lookup failure rather than assuming the destination is funded —
        // skipping the check here would silently reopen the exact on-chain rejection this
        // validator exists to prevent.
        val accountInfo =
            try {
                rippleApi.fetchAccountsInfo(dstAddress)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Failed to fetch Ripple account info for %s", dstAddress)
                throw InvalidTransactionDataException(
                    UiText.StringResource(R.string.network_connection_lost)
                )
            }
        if (accountInfo?.result?.accountData != null) return

        val baseReserve = RippleHelper.DEFAULT_EXISTENTIAL_DEPOSIT.toBigInteger()
        if (tokenAmountInt < baseReserve) {
            throw InvalidTransactionDataException(
                UiText.FormattedText(
                    R.string.send_error_xrp_destination_not_activated,
                    listOf(
                        selectedToken.chain.toValue(baseReserve).toString(),
                        selectedToken.ticker,
                    ),
                )
            )
        }
    }

    /**
     * Blocks an XRP send to a destination that has `lsfRequireDestTag` set when no destination tag
     * is supplied — the ledger rejects such a payment with `tecDST_TAG_NEEDED` and, on an exchange
     * deposit address, the funds are credited to the wrong account (effective loss).
     *
     * No-ops for non-Ripple sends. The flag belongs to the destination account, not the asset, so
     * it gates an issued currency exactly as it gates native XRP. Fails closed on a lookup failure:
     * skipping the check would reopen the loss it guards.
     */
    suspend fun validateRippleDestinationTag(
        selectedToken: Coin,
        dstAddress: String,
        destinationTag: UInt?,
    ) {
        if (selectedToken.chain != Chain.Ripple) return
        if (destinationTag != null) return

        val accountInfo =
            try {
                rippleApi.fetchAccountsInfo(dstAddress)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Failed to fetch Ripple account flags for %s", dstAddress)
                throw InvalidTransactionDataException(
                    UiText.StringResource(R.string.network_connection_lost)
                )
            }

        if (accountInfo?.requiresDestinationTag() == true) {
            throw InvalidTransactionDataException(
                UiText.StringResource(R.string.send_error_xrp_destination_tag_required)
            )
        }
    }

    /**
     * Blocks an issued-currency send to a destination holding no trust line for the token, which
     * the ledger answers with `tecPATH_DRY` after the ceremony with the fee burned. The issuer is
     * exempt — paying an obligation back to it redeems the balance. Fails open, unlike its two
     * siblings: this lookup is a read the send never needed before.
     */
    suspend fun validateRippleDestinationTrustLine(selectedToken: Coin, dstAddress: String) {
        val identity = selectedToken.rippleTokenIdentity() ?: return
        if (dstAddress == identity.issuer) return

        val lines =
            try {
                rippleApi.fetchAccountLines(dstAddress)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Failed to fetch Ripple trust lines for %s", dstAddress)
                return
            }

        if (lines.none { it.matches(identity) }) {
            throw InvalidTransactionDataException(
                UiText.FormattedText(
                    R.string.send_error_xrp_destination_no_trust_line,
                    listOf(selectedToken.ticker),
                )
            )
        }
    }

    /**
     * Replaces the UTXOs in [specific] with those from [plan], if available.
     *
     * No-ops for non-UTXO chains or when [plan] is null.
     */
    fun selectUtxosIfNeeded(
        chain: Chain,
        specific: BlockChainSpecificAndUtxo,
        plan: Bitcoin.TransactionPlan?,
    ): BlockChainSpecificAndUtxo {
        specific.blockChainSpecific as? BlockChainSpecific.UTXO ?: return specific

        val updatedUtxo =
            plan?.utxosOrBuilderList?.map { planUtxo ->
                UtxoInfo(
                    hash = planUtxo.outPoint.hash.toByteArray().reversedArray().toHexString(),
                    index = planUtxo.outPoint.index.toUInt(),
                    amount = planUtxo.amount,
                )
            } ?: return specific

        return specific.copy(utxos = updatedUtxo)
    }
}
