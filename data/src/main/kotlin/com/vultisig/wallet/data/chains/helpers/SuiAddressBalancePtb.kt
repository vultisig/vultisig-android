package com.vultisig.wallet.data.chains.helpers

import com.vultisig.wallet.data.crypto.SuiHelper
import com.vultisig.wallet.data.crypto.checkError
import java.math.BigInteger
import java.util.Base64
import wallet.core.jni.CoinType
import wallet.core.jni.TransactionCompiler
import wallet.core.jni.proto.Sui

/** A sender-owned `Coin<T>` object referenced as an `ImmOrOwnedObject` input. */
internal data class SuiOwnedObjectRef(val objectId: String, val version: Long, val digest: String)

/**
 * One SIP-58 send: [amount] of [coinType] to [recipient], built from [withdrawal] taken out of the
 * sender's address balance plus every object in [ownedCoins] (worth [ownedCoinTotal] in total).
 *
 * [gasPayment] null means gas is paid from the sender's SUI address balance (`ValidDuring`).
 */
internal data class SuiAddressBalanceTransfer(
    val sender: String,
    val recipient: String,
    val coinType: String,
    val amount: BigInteger,
    val withdrawal: BigInteger,
    val ownedCoins: List<SuiOwnedObjectRef>,
    val ownedCoinTotal: BigInteger,
    val gasPayment: SuiOwnedObjectRef?,
    val gasPrice: BigInteger,
    val gasBudget: BigInteger,
    val epoch: Long,
    val chainIdentifier: String,
    val nonce: Int,
) {
    init {
        require(amount > BigInteger.ZERO) { "Sui address-balance send needs a positive amount" }
        require(gasPrice > BigInteger.ZERO) { "Sui gas price must be positive" }
        require(gasBudget > BigInteger.ZERO) { "Sui gas budget must be positive" }
        require(ownedCoinTotal >= BigInteger.ZERO) { "Negative owned coin total" }
        require(withdrawal >= BigInteger.ZERO) { "Negative address-balance withdrawal" }
        require(epoch >= 0L) { "Negative Sui epoch" }
        require(withdrawal + ownedCoinTotal >= amount) { "Transfer inputs do not cover the amount" }
        require(withdrawal == BigInteger.ZERO || withdrawal + ownedCoinTotal == amount) {
            "An address-balance withdrawal must top owned coins up to exactly the amount"
        }
        require(
            ownedCoins.isNotEmpty() ||
                (gasPayment != null && SuiHelper.isNativeSuiCoinType(coinType)) ||
                withdrawal == amount
        ) {
            "Without owned coins the withdrawal must be the whole amount"
        }
    }
}

/**
 * Builds and BCS-encodes [SuiAddressBalanceTransfer] via WalletCore 4.10.0's native SIP-58
 * `Sui.SigningInput` (`address_balance_amount` + `valid_during`), returning the base64
 * `TransactionData` BCS bytes every co-signer signs verbatim through `SignSui`.
 */
internal object SuiAddressBalancePtb {

    private const val SUI_INTENT_PREFIX_BYTES = 3

    fun buildSigningInput(transfer: SuiAddressBalanceTransfer): Sui.SigningInput {
        val builder =
            Sui.SigningInput.newBuilder()
                .setSigner(transfer.sender)
                .setGasBudget(transfer.gasBudget.toUInt64Long())
                .setReferenceGasPrice(transfer.gasPrice.toUInt64Long())

        if (transfer.gasPayment == null) {
            builder.setValidDuring(
                Sui.ValidDuring.newBuilder()
                    .setMinEpoch(transfer.epoch)
                    .setMaxEpoch(transfer.epoch + 1L)
                    .setChain(transfer.chainIdentifier)
                    .setNonce(transfer.nonce)
            )
        }

        if (SuiHelper.isNativeSuiCoinType(transfer.coinType)) {
            val paySui =
                Sui.PaySui.newBuilder()
                    .addRecipients(transfer.recipient)
                    .addAmounts(transfer.amount.toUInt64Long())
            transfer.gasPayment?.let { paySui.addInputCoins(toObjectRef(it)) }
            paySui.addAllInputCoins(transfer.ownedCoins.map(::toObjectRef))
            if (transfer.withdrawal > BigInteger.ZERO) {
                paySui.setAddressBalanceAmount(transfer.withdrawal.toUInt64Long())
            }
            builder.setPaySui(paySui)
        } else {
            val pay =
                Sui.Pay.newBuilder()
                    .addAllInputCoins(transfer.ownedCoins.map(::toObjectRef))
                    .addRecipients(transfer.recipient)
                    .addAmounts(transfer.amount.toUInt64Long())
            if (transfer.withdrawal > BigInteger.ZERO) {
                pay.setCoinType(transfer.coinType)
                pay.setAddressBalanceAmount(transfer.withdrawal.toUInt64Long())
            }
            transfer.gasPayment?.let { pay.setGas(toObjectRef(it)) }
            builder.setPay(pay)
        }

        return builder.build()
    }

    fun encodeBase64(transfer: SuiAddressBalanceTransfer): String {
        val hashes =
            TransactionCompiler.preImageHashes(
                CoinType.SUI,
                buildSigningInput(transfer).toByteArray(),
            )
        val output =
            wallet.core.jni.proto.TransactionCompiler.PreSigningOutput.parseFrom(hashes)
                .checkError()
        require(output.errorMessage.isEmpty()) { output.errorMessage }
        val data = output.data.toByteArray()
        require(data.size > SUI_INTENT_PREFIX_BYTES) {
            "WalletCore Sui pre-signing output missing TransactionData bytes"
        }
        return Base64.getEncoder().encodeToString(data.copyOfRange(SUI_INTENT_PREFIX_BYTES, data.size))
    }

    private fun toObjectRef(ref: SuiOwnedObjectRef): Sui.ObjectRef =
        Sui.ObjectRef.newBuilder()
            .setObjectId(ref.objectId)
            .setVersion(ref.version)
            .setObjectDigest(ref.digest)
            .build()

    // BigInteger.longValueExact() requires API 31+ (minSdk is 30) and caps at Long.MAX_VALUE.
    private fun BigInteger.toUInt64Long(): Long {
        require(signum() >= 0 && bitLength() <= Long.SIZE_BITS) {
            "Sui uint64 value out of range: $this"
        }
        return toLong()
    }
}
