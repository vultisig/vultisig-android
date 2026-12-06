package com.vultisig.wallet.data.blockchain.sui

import com.vultisig.wallet.data.api.chains.SuiAddressBalanceContext
import com.vultisig.wallet.data.api.chains.SuiApi
import com.vultisig.wallet.data.api.chains.SuiApiImpl.Companion.NATIVE_SUI_COIN_TYPE
import com.vultisig.wallet.data.blockchain.sui.SuiFeeService.Companion.MIN_NETWORK_GAS_BUDGET
import com.vultisig.wallet.data.blockchain.sui.SuiFeeService.Companion.SUI_DEFAULT_GAS_BUDGET
import com.vultisig.wallet.data.blockchain.sui.SuiFeeService.Companion.safeGasBudget
import com.vultisig.wallet.data.chains.helpers.SuiAddressBalancePtb
import com.vultisig.wallet.data.chains.helpers.SuiAddressBalanceTransfer
import com.vultisig.wallet.data.chains.helpers.SuiOwnedObjectRef
import com.vultisig.wallet.data.crypto.SuiHelper
import com.vultisig.wallet.data.models.Coin
import com.vultisig.wallet.data.utils.increaseByPercent
import java.io.IOException
import java.math.BigInteger
import java.security.SecureRandom
import timber.log.Timber
import vultisig.keysign.v1.SuiCoin

private const val FALLBACK_BUDGET_MARGIN_PERCENT = 15
private const val MAX_RESIMULATION_ROUNDS = 3

/** A dry-run-priced SIP-58 send, ready to carry in `KeysignPayload.signSui`. */
internal data class SuiAddressBalanceSend(
    /** Base64 `TransactionData` BCS bytes every co-signer signs verbatim. */
    val transactionBytes: String,
    val amount: BigInteger,
    val gasBudget: BigInteger,
    val referenceGasPrice: BigInteger,
)

/**
 * Builds a send that spends SIP-58 address balance, for when the sender's `Coin<T>` objects alone
 * cannot cover the amount and gas (WalletCore Pay/PaySui can only spend objects).
 */
internal class SuiAddressBalanceSendPreparer(
    private val suiApi: SuiApi,
    private val nextNonce: () -> Int = { SecureRandom().nextInt() },
    private val encodeTx: (SuiAddressBalanceTransfer) -> String = SuiAddressBalancePtb::encodeBase64,
) {

    /**
     * Plans the send against a headroom-capped draft budget, dry-runs it for the real budget, and
     * re-plans (re-simulating if the plan shape changes, up to [MAX_RESIMULATION_ROUNDS] rounds).
     * Returns null when owned coins plus address balance cannot cover amount + gas. RPC refusals
     * (`SuiRpcException`) and simulation aborts (`IllegalStateException`) fail closed; only
     * transient transport (`IOException`) failures fall back to the padded default budget.
     */
    suspend fun prepare(
        coin: Coin,
        recipient: String,
        amount: BigInteger,
        coins: List<SuiCoin>,
        isMax: Boolean = false,
    ): SuiAddressBalanceSend? {
        if (amount <= BigInteger.ZERO) return null
        val coinType = if (coin.isNativeToken) NATIVE_SUI_COIN_TYPE else coin.contractAddress
        if (!coin.isNativeToken && coinType.isBlank()) return null
        val context = suiApi.getAddressBalanceContext(coin.address, coinType)
        val nonce = nextNonce()

        fun plan(sendAmount: BigInteger, gasBudget: BigInteger) =
            SuiAddressBalancePlanner.plan(
                coins = coins,
                isNativeToken = coin.isNativeToken,
                coinType = coinType,
                sender = coin.address,
                recipient = recipient,
                amount = sendAmount,
                gasBudget = gasBudget,
                context = context,
                nonce = nonce,
            )

        val nativeCoins =
            coins.filter {
                SuiHelper.isNativeSuiCoinType(it.coinType) &&
                    (it.balance.toBigIntegerOrNull() ?: BigInteger.ZERO) > BigInteger.ZERO
            }
        val ownedNativeSum = nativeCoins.sumOf { it.balance.toBigInteger() }
        val totalNative = ownedNativeSum + context.suiAddressBalance
        val draftBudget: BigInteger
        val effectiveAmount: BigInteger
        if (isMax && coin.isNativeToken) {
            val maxSingleGas =
                nativeCoins.maxOfOrNull { it.balance.toBigInteger() } ?: BigInteger.ZERO
            val maxGasHeadroom =
                context.suiAddressBalance.max(maxSingleGas).min(totalNative - BigInteger.ONE)
            draftBudget = SUI_DEFAULT_GAS_BUDGET.min(maxGasHeadroom)
            if (draftBudget < MIN_NETWORK_GAS_BUDGET) return null
            effectiveAmount = amount.min(totalNative - draftBudget)
            if (effectiveAmount <= BigInteger.ZERO) return null
        } else {
            val headroom =
                if (coin.isNativeToken) {
                    val totalHeadroom = (totalNative - amount).max(BigInteger.ZERO)
                    val addrHeadroom =
                        (context.suiAddressBalance - (amount - ownedNativeSum).max(BigInteger.ZERO))
                            .max(BigInteger.ZERO)
                    val maxSingleGas =
                        nativeCoins.maxOfOrNull { it.balance.toBigInteger() } ?: BigInteger.ZERO
                    val usableSingleCoinGas = maxSingleGas.min(totalHeadroom)
                    addrHeadroom.max(usableSingleCoinGas)
                } else {
                    val maxSingleGas =
                        nativeCoins.maxOfOrNull { it.balance.toBigInteger() } ?: BigInteger.ZERO
                    context.suiAddressBalance.max(maxSingleGas)
                }
            draftBudget = SUI_DEFAULT_GAS_BUDGET.min(headroom)
            if (draftBudget < MIN_NETWORK_GAS_BUDGET) return null
            effectiveAmount = amount
        }

        var current = plan(effectiveAmount, draftBudget) ?: return null
        repeat(MAX_RESIMULATION_ROUNDS) {
            val nextBudget = estimateGasBudget(current)
            val nextAmount =
                if (isMax && coin.isNativeToken) {
                    val clamped = amount.min(totalNative - nextBudget)
                    if (clamped <= BigInteger.ZERO) return null
                    clamped
                } else {
                    effectiveAmount
                }
            val next = plan(nextAmount, nextBudget) ?: return null
            val sameShape =
                next.ownedCoins == current.ownedCoins &&
                    next.withdrawal == current.withdrawal &&
                    next.gasPayment == current.gasPayment &&
                    next.amount == current.amount &&
                    next.spendFromGasCoin == current.spendFromGasCoin
            current = next
            if (sameShape) {
                return SuiAddressBalanceSend(
                    transactionBytes = encodeTx(current),
                    amount = current.amount,
                    gasBudget = nextBudget,
                    referenceGasPrice = context.referenceGasPrice,
                )
            }
        }
        error("Sui address-balance gas plan did not converge within $MAX_RESIMULATION_ROUNDS rounds")
    }

    private suspend fun estimateGasBudget(draft: SuiAddressBalanceTransfer): BigInteger =
        try {
            safeGasBudget(suiApi.dryRunTransaction(encodeTx(draft)))
        } catch (e: IOException) {
            Timber.w(e, "Sui address-balance dry run failed; using padded default gas budget")
            SUI_DEFAULT_GAS_BUDGET.increaseByPercent(FALLBACK_BUDGET_MARGIN_PERCENT)
        }
}

/**
 * Decides how much of a send comes from owned coins, address balance, and which source pays gas.
 */
internal object SuiAddressBalancePlanner {

    /**
     * Native SUI: owned SUI coins plus a withdrawal, gas from the SUI address balance or else a
     * covering SUI coin object when address balance alone cannot pay gas. Token: owned token coins
     * plus a withdrawal, gas from the smallest covering SUI coin or else the SUI address balance.
     *
     * Returns null when the combined balance cannot cover the send.
     */
    fun plan(
        coins: List<SuiCoin>,
        isNativeToken: Boolean,
        coinType: String,
        sender: String,
        recipient: String,
        amount: BigInteger,
        gasBudget: BigInteger,
        context: SuiAddressBalanceContext,
        nonce: Int,
    ): SuiAddressBalanceTransfer? {
        if (amount <= BigInteger.ZERO || gasBudget <= BigInteger.ZERO) return null
        if (!isNativeToken && coinType.isBlank()) return null
        val nonZeroCoins = coins.filter { it.amount() > BigInteger.ZERO }

        if (isNativeToken) {
            val nativeObjects = nonZeroCoins.filter { SuiHelper.isNativeSuiCoinType(it.coinType) }
            val selected =
                if (nativeObjects.isEmpty()) emptyList()
                else SuiHelper.selectInputCoins(nativeObjects, amount)
            val ownedTotal = selected.sumOf { it.amount() }
            val withdrawal = (amount - ownedTotal).max(BigInteger.ZERO)
            if (context.suiAddressBalance >= withdrawal + gasBudget) {
                return SuiAddressBalanceTransfer(
                    sender = sender,
                    recipient = recipient,
                    coinType = coinType,
                    amount = amount,
                    withdrawal = withdrawal,
                    ownedCoins = selected.map { it.toObjectRef() },
                    ownedCoinTotal = ownedTotal,
                    gasPayment = null,
                    gasPrice = context.referenceGasPrice,
                    gasBudget = gasBudget,
                    epoch = context.epoch,
                    chainIdentifier = context.chainIdentifier,
                    nonce = nonce,
                )
            }
            val gasCoin = SuiHelper.selectSuiGasCoin(nativeObjects, gasBudget) ?: return null
            val remaining = nativeObjects.filter { it.coinObjectId != gasCoin.coinObjectId }
            val spendSelected =
                if (remaining.isEmpty()) emptyList()
                else SuiHelper.selectInputCoins(remaining, amount)
            val spendOwnedTotal = spendSelected.sumOf { it.amount() }
            val spendWithdrawal = (amount - spendOwnedTotal).max(BigInteger.ZERO)
            if (context.suiAddressBalance >= spendWithdrawal) {
                return SuiAddressBalanceTransfer(
                    sender = sender,
                    recipient = recipient,
                    coinType = coinType,
                    amount = amount,
                    withdrawal = spendWithdrawal,
                    ownedCoins = spendSelected.map { it.toObjectRef() },
                    ownedCoinTotal = spendOwnedTotal,
                    gasPayment = gasCoin.toObjectRef(),
                    gasPrice = context.referenceGasPrice,
                    gasBudget = gasBudget,
                    epoch = context.epoch,
                    chainIdentifier = context.chainIdentifier,
                    nonce = nonce,
                )
            }
            // Also spend the excess balance left inside `gasCoin` after reserving `gasBudget`
            // (merging any remaining owned objects + address-balance withdrawal into `GasCoin`
            // before splitting `amount`).
            val gasCoinExcess = gasCoin.amount() - gasBudget
            val neededBeyondGasExcess = (amount - gasCoinExcess).max(BigInteger.ZERO)
            val extraSelected =
                if (remaining.isEmpty() || neededBeyondGasExcess == BigInteger.ZERO) emptyList()
                else SuiHelper.selectInputCoins(remaining, neededBeyondGasExcess)
            val spendableOwnedTotal = gasCoinExcess + extraSelected.sumOf { it.amount() }
            val gasCoinWithdrawal = (amount - spendableOwnedTotal).max(BigInteger.ZERO)
            if (context.suiAddressBalance < gasCoinWithdrawal) return null
            return SuiAddressBalanceTransfer(
                sender = sender,
                recipient = recipient,
                coinType = coinType,
                amount = amount,
                withdrawal = gasCoinWithdrawal,
                ownedCoins = extraSelected.map { it.toObjectRef() },
                ownedCoinTotal = spendableOwnedTotal,
                gasPayment = gasCoin.toObjectRef(),
                gasPrice = context.referenceGasPrice,
                gasBudget = gasBudget,
                epoch = context.epoch,
                chainIdentifier = context.chainIdentifier,
                nonce = nonce,
                spendFromGasCoin = true,
            )
        }

        val transferCoins =
            nonZeroCoins.filter {
                SuiHelper.isSameSuiCoinType(it.coinType, coinType) &&
                    !SuiHelper.isNativeSuiCoinType(it.coinType)
            }
        val selected =
            if (transferCoins.isEmpty()) emptyList()
            else SuiHelper.selectInputCoins(transferCoins, amount)
        val ownedTotal = selected.sumOf { it.amount() }
        val withdrawal = (amount - ownedTotal).max(BigInteger.ZERO)
        if (context.tokenAddressBalance < withdrawal) return null

        val gasCoin = SuiHelper.selectSuiGasCoin(nonZeroCoins, gasBudget)
        if (gasCoin == null && context.suiAddressBalance < gasBudget) return null

        return SuiAddressBalanceTransfer(
            sender = sender,
            recipient = recipient,
            coinType = coinType,
            amount = amount,
            withdrawal = withdrawal,
            ownedCoins = selected.map { it.toObjectRef() },
            ownedCoinTotal = ownedTotal,
            gasPayment = gasCoin?.toObjectRef(),
            gasPrice = context.referenceGasPrice,
            gasBudget = gasBudget,
            epoch = context.epoch,
            chainIdentifier = context.chainIdentifier,
            nonce = nonce,
        )
    }

    private fun SuiCoin.amount(): BigInteger =
        balance.toBigIntegerOrNull() ?: error("Sui coin $coinObjectId has no readable balance")

    private fun SuiCoin.toObjectRef() =
        SuiOwnedObjectRef(objectId = coinObjectId, version = version.toLong(), digest = digest)
}
