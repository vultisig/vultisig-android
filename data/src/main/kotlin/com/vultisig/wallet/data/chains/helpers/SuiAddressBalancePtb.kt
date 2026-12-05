package com.vultisig.wallet.data.chains.helpers

import com.vultisig.wallet.data.crypto.Base58Codec
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.util.Base64

private const val SUI_ADDRESS_BYTES = 32
private const val SUI_DIGEST_BYTES = 32
private const val MAX_TYPE_TAG_DEPTH = 8
private val U64_LIMIT = BigInteger.ONE.shiftLeft(64)

// Enum discriminants from the Sui BCS schema (@mysten/sui 3.1.1 `src/bcs/bcs.ts`).
private const val TRANSACTION_DATA_V1 = 0
private const val KIND_PROGRAMMABLE = 0
private const val CALL_ARG_PURE = 0
private const val CALL_ARG_OBJECT = 1
private const val CALL_ARG_FUNDS_WITHDRAWAL = 2
private const val OBJECT_ARG_IMM_OR_OWNED = 0
private const val RESERVATION_MAX_AMOUNT_U64 = 0
private const val WITHDRAWAL_TYPE_BALANCE = 0
private const val WITHDRAW_FROM_SENDER = 0
private const val COMMAND_MOVE_CALL = 0
private const val COMMAND_TRANSFER_OBJECTS = 1
private const val COMMAND_SPLIT_COINS = 2
private const val COMMAND_MERGE_COINS = 3
private const val ARGUMENT_GAS_COIN = 0
private const val ARGUMENT_INPUT = 1
private const val ARGUMENT_RESULT = 2
private const val ARGUMENT_NESTED_RESULT = 3
private const val EXPIRATION_NONE = 0
private const val EXPIRATION_VALID_DURING = 2
private const val OPTION_NONE = 0
private const val OPTION_SOME = 1

private const val SUI_FRAMEWORK_ADDRESS = "0x2"
private const val COIN_MODULE = "coin"
private const val REDEEM_FUNDS_FUNCTION = "redeem_funds"

/** A sender-owned `Coin<T>` object referenced as an `ImmOrOwnedObject` input. */
internal data class SuiOwnedObjectRef(val objectId: String, val version: Long, val digest: String)

/**
 * One SIP-58 send: [amount] of [coinType] to [recipient], built from [withdrawal] taken out of the
 * sender's address balance plus every object in [ownedCoins] (worth [ownedCoinTotal] in total).
 *
 * [gasPayment] null means gas is paid from the sender's SUI address balance (`payment = []`).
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
    /**
     * True for native SUI sends that split the transfer out of `GasCoin` (after merging any extra
     * [ownedCoins] and [withdrawal] into `GasCoin`), keeping `gasBudget` reserved in `GasCoin`.
     */
    val spendFromGasCoin: Boolean = false,
) {
    init {
        require(amount > BigInteger.ZERO) { "Sui address-balance send needs a positive amount" }
        require(gasPrice > BigInteger.ZERO) { "Sui gas price must be positive" }
        require(gasBudget > BigInteger.ZERO) { "Sui gas budget must be positive" }
        require(ownedCoinTotal >= BigInteger.ZERO) { "Negative owned coin total" }
        require(withdrawal >= BigInteger.ZERO) { "Negative address-balance withdrawal" }
        require(!spendFromGasCoin || gasPayment != null) {
            "spendFromGasCoin requires a gasPayment object"
        }
        require(withdrawal + ownedCoinTotal >= amount) { "Transfer inputs do not cover the amount" }
        require(withdrawal == BigInteger.ZERO || withdrawal + ownedCoinTotal == amount) {
            "An address-balance withdrawal must top owned coins up to exactly the amount"
        }
        require(ownedCoins.isNotEmpty() || spendFromGasCoin || withdrawal == amount) {
            "Without owned coins the withdrawal must be the whole amount"
        }
    }
}

/**
 * Encodes [SuiAddressBalanceTransfer] as Sui `TransactionData::V1` BCS, the bytes every co-signer
 * signs verbatim through `SignSui`.
 *
 * Shapes, each stating the amount in its own bytes so a co-signer can read it back:
 * - no owned coins: `redeem_funds<T>(FundsWithdrawal(amount))`, then `TransferObjects`.
 * - owned coins: an optional `redeem_funds<T>` top-up, everything merged into the first owned coin,
 *   `SplitCoins` of the `Pure` amount, then `TransferObjects` of the split.
 *
 * Expiration is `ValidDuring(epoch, epoch + 1)` whenever gas comes from the address balance or no
 * owned object is an input, since nothing else then makes the bytes single-use.
 */
internal object SuiAddressBalancePtb {

    fun encode(transfer: SuiAddressBalanceTransfer): ByteArray {
        val writer = SuiBcsWriter()
        writer.uleb128(TRANSACTION_DATA_V1)
        writer.uleb128(KIND_PROGRAMMABLE)
        writeProgrammableTransaction(writer, transfer)
        writer.address(transfer.sender)
        writeGasData(writer, transfer)
        writeExpiration(writer, transfer)
        return writer.toByteArray()
    }

    fun encodeBase64(transfer: SuiAddressBalanceTransfer): String =
        Base64.getEncoder().encodeToString(encode(transfer))

    private fun writeProgrammableTransaction(
        writer: SuiBcsWriter,
        transfer: SuiAddressBalanceTransfer,
    ) {
        if (transfer.ownedCoins.isEmpty() && !transfer.spendFromGasCoin) {
            writeWithdrawalTransfer(writer, transfer)
        } else {
            writeOwnedCoinTransfer(writer, transfer)
        }
    }

    // inputs: [FundsWithdrawal, recipient]
    private fun writeWithdrawalTransfer(writer: SuiBcsWriter, transfer: SuiAddressBalanceTransfer) {
        val coinTypeTag = SuiTypeTag.parse(transfer.coinType)
        writer.uleb128(2)
        writeFundsWithdrawal(writer, transfer.withdrawal, coinTypeTag)
        writePureAddress(writer, transfer.recipient)

        writer.uleb128(2)
        writeRedeemFunds(writer, coinTypeTag, withdrawalInput = 0)
        writer.uleb128(COMMAND_TRANSFER_OBJECTS)
        writer.uleb128(1)
        writer.result(0)
        writer.input(1)
    }

    // inputs: [recipient, owned coins..., FundsWithdrawal when topping up, amount]
    private fun writeOwnedCoinTransfer(writer: SuiBcsWriter, transfer: SuiAddressBalanceTransfer) {
        val coinCount = transfer.ownedCoins.size
        val withdraws = transfer.withdrawal > BigInteger.ZERO
        val withdrawalInput = coinCount + 1
        val amountInput = if (withdraws) coinCount + 2 else coinCount + 1
        val coinTypeTag = if (withdraws) SuiTypeTag.parse(transfer.coinType) else null

        writer.uleb128(amountInput + 1)
        writePureAddress(writer, transfer.recipient)
        transfer.ownedCoins.forEach { writeOwnedObject(writer, it) }
        coinTypeTag?.let { writeFundsWithdrawal(writer, transfer.withdrawal, it) }
        writer.uleb128(CALL_ARG_PURE)
        writer.uleb128(Long.SIZE_BYTES)
        writer.u64(transfer.amount)

        val destination: SuiBcsArgument =
            if (transfer.spendFromGasCoin) SuiBcsArgument.GasCoin else SuiBcsArgument.Input(1)
        val firstOwnedSourceIndex = if (transfer.spendFromGasCoin) 1 else 2
        val ownedSources = (firstOwnedSourceIndex..coinCount).map { SuiBcsArgument.Input(it) }
        val mergeSources = if (withdraws) ownedSources + SuiBcsArgument.Result(0) else ownedSources
        val splitCommand = (if (withdraws) 1 else 0) + (if (mergeSources.isEmpty()) 0 else 1)
        writer.uleb128(splitCommand + 2)
        coinTypeTag?.let { writeRedeemFunds(writer, it, withdrawalInput) }
        if (mergeSources.isNotEmpty()) {
            writer.uleb128(COMMAND_MERGE_COINS)
            destination.write(writer)
            writer.uleb128(mergeSources.size)
            mergeSources.forEach { it.write(writer) }
        }
        writer.uleb128(COMMAND_SPLIT_COINS)
        destination.write(writer)
        writer.uleb128(1)
        writer.input(amountInput)
        writer.uleb128(COMMAND_TRANSFER_OBJECTS)
        writer.uleb128(1)
        writer.nestedResult(splitCommand, 0)
        writer.input(0)
    }

    private fun writeFundsWithdrawal(writer: SuiBcsWriter, amount: BigInteger, type: SuiTypeTag) {
        writer.uleb128(CALL_ARG_FUNDS_WITHDRAWAL)
        writer.uleb128(RESERVATION_MAX_AMOUNT_U64)
        writer.u64(amount)
        writer.uleb128(WITHDRAWAL_TYPE_BALANCE)
        type.write(writer)
        writer.uleb128(WITHDRAW_FROM_SENDER)
    }

    private fun writeRedeemFunds(writer: SuiBcsWriter, type: SuiTypeTag, withdrawalInput: Int) {
        writer.uleb128(COMMAND_MOVE_CALL)
        writer.address(SUI_FRAMEWORK_ADDRESS)
        writer.string(COIN_MODULE)
        writer.string(REDEEM_FUNDS_FUNCTION)
        writer.uleb128(1)
        type.write(writer)
        writer.uleb128(1)
        writer.input(withdrawalInput)
    }

    private fun writePureAddress(writer: SuiBcsWriter, address: String) {
        writer.uleb128(CALL_ARG_PURE)
        writer.uleb128(SUI_ADDRESS_BYTES)
        writer.address(address, requireFullLength = true)
    }

    private fun writeOwnedObject(writer: SuiBcsWriter, ref: SuiOwnedObjectRef) {
        writer.uleb128(CALL_ARG_OBJECT)
        writer.uleb128(OBJECT_ARG_IMM_OR_OWNED)
        writeObjectRef(writer, ref)
    }

    private fun writeObjectRef(writer: SuiBcsWriter, ref: SuiOwnedObjectRef) {
        writer.address(ref.objectId, requireFullLength = true)
        writer.u64(BigInteger.valueOf(ref.version))
        writer.digest(ref.digest)
    }

    private fun writeGasData(writer: SuiBcsWriter, transfer: SuiAddressBalanceTransfer) {
        val payment = listOfNotNull(transfer.gasPayment)
        writer.uleb128(payment.size)
        payment.forEach { writeObjectRef(writer, it) }
        writer.address(transfer.sender)
        writer.u64(transfer.gasPrice)
        writer.u64(transfer.gasBudget)
    }

    private fun writeExpiration(writer: SuiBcsWriter, transfer: SuiAddressBalanceTransfer) {
        val singleUseByObjects = transfer.gasPayment != null && transfer.ownedCoins.isNotEmpty()
        if (singleUseByObjects) {
            writer.uleb128(EXPIRATION_NONE)
            return
        }
        require(transfer.epoch >= 0) { "Negative Sui epoch" }
        writer.uleb128(EXPIRATION_VALID_DURING)
        writer.optionU64(BigInteger.valueOf(transfer.epoch))
        writer.optionU64(BigInteger.valueOf(transfer.epoch) + BigInteger.ONE)
        writer.optionU64(null)
        writer.optionU64(null)
        writer.digest(transfer.chainIdentifier)
        writer.u32(transfer.nonce)
    }
}

private sealed class SuiBcsArgument {
    abstract fun write(writer: SuiBcsWriter)

    data object GasCoin : SuiBcsArgument() {
        override fun write(writer: SuiBcsWriter) = writer.uleb128(ARGUMENT_GAS_COIN)
    }

    data class Input(val index: Int) : SuiBcsArgument() {
        override fun write(writer: SuiBcsWriter) = writer.input(index)
    }

    data class Result(val index: Int) : SuiBcsArgument() {
        override fun write(writer: SuiBcsWriter) = writer.result(index)
    }
}

/** A Move `TypeTag`, parsed from its canonical string form (`0x2::sui::SUI`, `vector<u8>`, …). */
internal sealed class SuiTypeTag {
    abstract fun write(writer: SuiBcsWriter)

    data class Primitive(val tag: Int) : SuiTypeTag() {
        override fun write(writer: SuiBcsWriter) = writer.uleb128(tag)
    }

    data class Vector(val element: SuiTypeTag) : SuiTypeTag() {
        override fun write(writer: SuiBcsWriter) {
            writer.uleb128(TAG_VECTOR)
            element.write(writer)
        }
    }

    data class Struct(
        val address: String,
        val module: String,
        val name: String,
        val typeParams: List<SuiTypeTag>,
    ) : SuiTypeTag() {
        override fun write(writer: SuiBcsWriter) {
            writer.uleb128(TAG_STRUCT)
            writer.address(address)
            writer.string(module)
            writer.string(name)
            writer.uleb128(typeParams.size)
            typeParams.forEach { it.write(writer) }
        }
    }

    companion object {
        private const val TAG_VECTOR = 6
        private const val TAG_STRUCT = 7
        private val PRIMITIVES =
            mapOf(
                "bool" to 0,
                "u8" to 1,
                "u64" to 2,
                "u128" to 3,
                "address" to 4,
                "signer" to 5,
                "u16" to 8,
                "u32" to 9,
                "u256" to 10,
            )
        private val IDENTIFIER = Regex("[A-Za-z_][A-Za-z0-9_]*")

        fun parse(type: String): SuiTypeTag {
            val compact = type.filterNot(Char::isWhitespace)
            val (tag, end) = parseAt(compact, 0, depth = 0)
            require(end == compact.length) { "Trailing characters in Sui type $type" }
            return tag
        }

        private fun parseAt(text: String, start: Int, depth: Int): Pair<SuiTypeTag, Int> {
            require(depth < MAX_TYPE_TAG_DEPTH) { "Sui type nested too deeply" }
            val tokenEnd =
                text.indexOfAny(charArrayOf('<', '>', ','), start).takeIf { it >= 0 } ?: text.length
            val head = text.substring(start, tokenEnd)
            PRIMITIVES[head]?.let {
                return Primitive(it) to tokenEnd
            }
            val params = mutableListOf<SuiTypeTag>()
            var cursor = tokenEnd
            if (cursor < text.length && text[cursor] == '<') {
                do {
                    val (param, next) = parseAt(text, cursor + 1, depth + 1)
                    params += param
                    cursor = next
                    require(cursor < text.length) { "Unterminated type arguments in $text" }
                } while (text[cursor] == ',')
                require(text[cursor] == '>') { "Malformed type arguments in $text" }
                cursor += 1
            }
            if (head == "vector") {
                require(params.size == 1) { "vector takes exactly one type argument" }
                return Vector(params.single()) to cursor
            }
            val parts = head.split("::")
            require(parts.size == 3) { "Not a Move struct type: $head" }
            val (address, module, name) = parts
            require(IDENTIFIER.matches(module) && IDENTIFIER.matches(name)) {
                "Invalid Move identifier in $head"
            }
            return Struct(address, module, name, params) to cursor
        }
    }
}

/**
 * Minimal BCS writer: ULEB128 lengths and discriminants, fixed-width little-endian integers, and
 * 32-byte addresses. Every narrowing write is range-checked rather than truncated.
 */
internal class SuiBcsWriter {
    private val out = ByteArrayOutputStream()

    fun toByteArray(): ByteArray = out.toByteArray()

    fun uleb128(value: Int) {
        require(value >= 0) { "ULEB128 value must be non-negative" }
        var remaining = value
        do {
            var byte = remaining and 0x7F
            remaining = remaining ushr 7
            if (remaining != 0) byte = byte or 0x80
            out.write(byte)
        } while (remaining != 0)
    }

    fun u16(value: Int) {
        require(value in 0..0xFFFF) { "u16 out of range: $value" }
        out.write(value and 0xFF)
        out.write(value ushr 8)
    }

    fun u32(value: Int) {
        for (shift in 0 until Int.SIZE_BITS step Byte.SIZE_BITS) {
            out.write((value ushr shift) and 0xFF)
        }
    }

    fun u64(value: BigInteger) {
        require(value.signum() >= 0 && value < U64_LIMIT) { "u64 out of range: $value" }
        for (index in 0 until Long.SIZE_BYTES) {
            out.write(value.shiftRight(index * Byte.SIZE_BITS).toInt() and 0xFF)
        }
    }

    fun optionU64(value: BigInteger?) {
        if (value == null) {
            uleb128(OPTION_NONE)
        } else {
            uleb128(OPTION_SOME)
            u64(value)
        }
    }

    fun byteVector(bytes: ByteArray) {
        uleb128(bytes.size)
        out.write(bytes)
    }

    fun string(value: String) = byteVector(value.toByteArray(Charsets.UTF_8))

    /**
     * Writes a Sui address as 32 bytes. Short forms (`0x2`) are left-padded; with
     * [requireFullLength] only the canonical 64-hex-digit form is accepted.
     */
    fun address(value: String, requireFullLength: Boolean = false) {
        val hex = value.removePrefix("0x").removePrefix("0X")
        require(hex.isNotEmpty() && hex.length <= SUI_ADDRESS_BYTES * 2) {
            "Invalid Sui address: $value"
        }
        require(!requireFullLength || hex.length == SUI_ADDRESS_BYTES * 2) {
            "Sui address must be 32 bytes: $value"
        }
        require(hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
            "Invalid Sui address: $value"
        }
        out.write(hex.padStart(SUI_ADDRESS_BYTES * 2, '0').hexToByteArray())
    }

    /** A base58 32-byte digest (object digest, chain identifier), length-prefixed. */
    fun digest(base58: String) {
        val bytes = Base58Codec.decode(base58)
        require(bytes != null && bytes.size == SUI_DIGEST_BYTES) {
            "Sui digest must be 32 base58-encoded bytes: $base58"
        }
        byteVector(bytes)
    }

    fun input(index: Int) {
        uleb128(ARGUMENT_INPUT)
        u16(index)
    }

    fun result(index: Int) {
        uleb128(ARGUMENT_RESULT)
        u16(index)
    }

    fun nestedResult(command: Int, index: Int) {
        uleb128(ARGUMENT_NESTED_RESULT)
        u16(command)
        u16(index)
    }
}
