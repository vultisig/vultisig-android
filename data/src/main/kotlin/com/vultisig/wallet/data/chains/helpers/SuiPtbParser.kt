package com.vultisig.wallet.data.chains.helpers

import com.vultisig.wallet.data.common.toLittleEndianBigInteger
import com.vultisig.wallet.data.crypto.SuiHelper
import com.vultisig.wallet.data.models.Coin
import java.math.BigInteger
import java.util.Base64

private const val SUI_ADDRESS_LENGTH = 32

// Sui caps serialized transactions at 128 KiB; bounding base64 input before decode prevents
// hostile payloads from allocating unbounded buffers on the verify screen.
private const val MAX_PTB_BASE64_LENGTH = 350_000
private const val MAX_PTB_BYTES = 256 * 1024

// Real Move type tags rarely nest more than 2-3 levels (e.g. Coin<vector<u8>>); this stays well
// above any legitimate PTB while still bounding a hostile/degenerate one.
private const val MAX_TYPE_TAG_DEPTH = 32

/**
 * Best-effort pure-Kotlin decoder for a Sui `TransactionData::V1` BCS payload — a dApp-supplied
 * Programmable Transaction Block (PTB). Used only to render a human-readable summary on the keysign
 * verify screen; WalletCore signs the original bytes verbatim regardless of whether this succeeds,
 * so a decode failure must never block signing — callers should catch [IllegalArgumentException] /
 * [IllegalStateException] and fall back to the raw bytes. Byte layout cross-verified against the
 * official Sui BCS schema and the iOS/Windows decoders of the same PTB.
 */
object SuiPtbParser {

    fun parse(base64TransactionData: String): ParsedSuiTransaction {
        require(base64TransactionData.length <= MAX_PTB_BASE64_LENGTH) {
            "Sui PTB exceeds maximum allowed size"
        }
        val bytes =
            runCatching { Base64.getDecoder().decode(base64TransactionData) }.getOrNull()
                ?: throw IllegalArgumentException("Invalid base64 Sui PTB")
        require(bytes.size <= MAX_PTB_BYTES) { "Sui PTB exceeds maximum allowed size" }
        require(Base64.getEncoder().encodeToString(bytes) == base64TransactionData) {
            "Non-canonical base64 Sui PTB"
        }
        val reader = SuiBcsReader(bytes)

        check(reader.readULEB128() == 0) { "Unsupported TransactionData variant" }
        check(reader.readULEB128() == 0) { "Unsupported TransactionKind variant" }

        val inputs = reader.readVector { readCallArg(reader) }
        val commands = reader.readVector { readCommand(reader) }
        val sender = reader.readAddress()

        // GasData: each payment entry's id/version/digest is only read to advance the cursor.
        // The owner IS surfaced — for a sponsored transaction it can differ from sender, and a
        // dApp-supplied PTB naming a gas owner other than this vault is worth flagging to the
        // co-signer just as much as a sender mismatch is.
        reader.readVector {
            reader.readAddress()
            reader.readU64()
            reader.readByteVector()
        }
        val gasOwner = reader.readAddress()
        val gasPrice = reader.readU64()
        val gasBudget = reader.readU64()
        val expiration = readExpiration(reader)
        require(reader.isExhausted) { "Trailing bytes after Sui PTB expiration" }

        return ParsedSuiTransaction(
            sender = sender,
            gasOwner = gasOwner,
            gasPrice = gasPrice,
            gasBudget = gasBudget,
            inputs = inputs,
            commands = commands,
            expiration = expiration,
        )
    }

    private fun readCallArg(reader: SuiBcsReader): SuiPtbInput =
        when (val tag = reader.readULEB128()) {
            0 -> SuiPtbInput.Pure(decodePureValue(reader.readByteVector()))
            1 -> readObjectArg(reader)
            2 -> readFundsWithdrawal(reader)
            else -> error("Unsupported CallArg variant $tag")
        }

    private fun readFundsWithdrawal(reader: SuiBcsReader): SuiPtbInput.FundsWithdrawal {
        val reservationTag = reader.readULEB128()
        check(reservationTag == 0) { "Unsupported Reservation variant $reservationTag" }
        val maxAmount = reader.readU64()
        val typeTag = reader.readULEB128()
        check(typeTag == 0) { "Unsupported WithdrawalType variant $typeTag" }
        val coinType = readTypeTag(reader)
        val source =
            when (val sourceTag = reader.readULEB128()) {
                0 -> SuiWithdrawSource.Sender
                1 -> SuiWithdrawSource.Sponsor
                2 -> {
                    val funder = reader.readAddress()
                    val allowance = reader.readAddress()
                    SuiWithdrawSource.SenderAllowance(funder, allowance)
                }
                else -> error("Unsupported WithdrawFrom variant $sourceTag")
            }
        return SuiPtbInput.FundsWithdrawal(maxAmount, coinType, source)
    }

    private fun readExpiration(reader: SuiBcsReader): SuiTransactionExpiration =
        when (val tag = reader.readULEB128()) {
            0 -> SuiTransactionExpiration.None
            1 -> SuiTransactionExpiration.Epoch(reader.readU64())
            2,
            3 -> {
                val minEpoch = reader.readOptionalU64()
                val maxEpoch = reader.readOptionalU64()
                reader.readOptionalU64()
                reader.readOptionalU64()
                require(reader.readByteVector().size == SUI_ADDRESS_LENGTH) {
                    "ValidDuring chain digest must be 32 bytes"
                }
                reader.readU32()
                // Validity only: Option<AllowedProposers { epoch: u64, proposers: vector<u32> }>
                if (tag == 3 && reader.readOption()) {
                    reader.readU64()
                    reader.readVector { reader.readU32() }
                }
                SuiTransactionExpiration.EpochWindow(minEpoch, maxEpoch)
            }
            else -> error("Unsupported TransactionExpiration variant $tag")
        }

    private fun readObjectArg(reader: SuiBcsReader): SuiPtbInput.Object =
        when (val tag = reader.readULEB128()) {
            0 -> {
                val objectId = reader.readAddress()
                reader.readU64()
                reader.readByteVector()
                SuiPtbInput.Object(SuiObjectKind.IMM_OR_OWNED, objectId, mutable = null)
            }
            1 -> {
                val objectId = reader.readAddress()
                reader.readU64()
                val mutable = reader.readBool()
                SuiPtbInput.Object(SuiObjectKind.SHARED, objectId, mutable = mutable)
            }
            2 -> {
                val objectId = reader.readAddress()
                reader.readU64()
                reader.readByteVector()
                SuiPtbInput.Object(SuiObjectKind.RECEIVING, objectId, mutable = null)
            }
            else -> error("Unsupported ObjectArg variant $tag")
        }

    private fun readCommand(reader: SuiBcsReader): SuiCommand =
        when (val tag = reader.readULEB128()) {
            0 -> readMoveCall(reader)
            1 ->
                SuiCommand.TransferObjects(
                    objects = reader.readVector { readArgument(reader) },
                    address = readArgument(reader),
                )
            2 ->
                SuiCommand.SplitCoins(
                    coin = readArgument(reader),
                    amounts = reader.readVector { readArgument(reader) },
                )
            3 ->
                SuiCommand.MergeCoins(
                    destination = readArgument(reader),
                    sources = reader.readVector { readArgument(reader) },
                )
            4 ->
                SuiCommand.Publish(
                    moduleCount = reader.readVector { reader.readByteVector() }.size,
                    dependencyCount = reader.readVector { reader.readAddress() }.size,
                )
            5 -> {
                val elementType = readOptionalTypeTag(reader)
                SuiCommand.MakeMoveVec(
                    elementType = elementType,
                    elementCount = reader.readVector { readArgument(reader) }.size,
                )
            }
            6 -> {
                val moduleCount = reader.readVector { reader.readByteVector() }.size
                val dependencyCount = reader.readVector { reader.readAddress() }.size
                val packageId = reader.readAddress()
                val ticket = readArgument(reader)
                SuiCommand.Upgrade(packageId, moduleCount, dependencyCount, ticket)
            }
            else -> error("Unsupported Command variant $tag")
        }

    private fun readMoveCall(reader: SuiBcsReader): SuiCommand.MoveCall {
        val packageId = reader.readAddress()
        val module = reader.readString()
        val function = reader.readString()
        val typeArguments = reader.readVector { readTypeTag(reader) }
        val arguments = reader.readVector { readArgument(reader) }
        return SuiCommand.MoveCall(packageId, module, function, typeArguments, arguments)
    }

    private fun readArgument(reader: SuiBcsReader): SuiArgument =
        when (val tag = reader.readULEB128()) {
            0 -> SuiArgument.GasCoin
            1 -> SuiArgument.Input(reader.readU16())
            2 -> SuiArgument.Result(reader.readU16())
            3 -> SuiArgument.NestedResult(reader.readU16(), reader.readU16())
            else -> error("Unsupported Argument variant $tag")
        }

    private fun readOptionalTypeTag(reader: SuiBcsReader): String? =
        when (val tag = reader.readULEB128()) {
            0 -> null
            1 -> readTypeTag(reader)
            else -> error("Unsupported Option variant $tag")
        }

    // vector<...> and struct type-params recurse into readTypeTag; a hostile PTB with thousands
    // of nested `vector` tags would otherwise overflow the stack with a StackOverflowError, which
    // is an Error (not Exception) and so isn't caught by SignSuiDisplayView's fallback.
    private fun readTypeTag(reader: SuiBcsReader, depth: Int = 0): String {
        check(depth < MAX_TYPE_TAG_DEPTH) { "Sui type tag nested too deeply" }
        return when (val tag = reader.readULEB128()) {
            0 -> "bool"
            1 -> "u8"
            2 -> "u64"
            3 -> "u128"
            4 -> "address"
            5 -> "signer"
            6 -> "vector<${readTypeTag(reader, depth + 1)}>"
            7 -> readStructTag(reader, depth + 1)
            8 -> "u16"
            9 -> "u32"
            10 -> "u256"
            else -> error("Unsupported TypeTag variant $tag")
        }
    }

    private fun readStructTag(reader: SuiBcsReader, depth: Int): String {
        val address = reader.readAddress()
        val module = reader.readString()
        val name = reader.readString()
        val typeParams = reader.readVector { readTypeTag(reader, depth + 1) }
        val generics = if (typeParams.isEmpty()) "" else "<${typeParams.joinToString(", ")}>"
        return "$address::$module::$name$generics"
    }

    private fun decodePureValue(bytes: ByteArray): SuiPureValue =
        when (bytes.size) {
            1 ->
                if (bytes[0].toInt() == 0 || bytes[0].toInt() == 1) {
                    SuiPureValue("bool", (bytes[0].toInt() == 1).toString())
                } else {
                    SuiPureValue("u8", (bytes[0].toInt() and 0xFF).toString())
                }
            8 -> SuiPureValue("u64", bytes.toLittleEndianBigInteger().toString())
            16 -> SuiPureValue("u128", bytes.toLittleEndianBigInteger().toString())
            32 -> SuiPureValue("address", "0x" + bytes.toHexString())
            else -> SuiPureValue("bytes(${bytes.size})", "0x" + bytes.toHexString())
        }
}

data class ParsedSuiTransaction(
    val sender: String,
    val gasOwner: String,
    val gasPrice: BigInteger,
    val gasBudget: BigInteger,
    val inputs: List<SuiPtbInput>,
    val commands: List<SuiCommand>,
    val expiration: SuiTransactionExpiration,
)

/** When a transaction stops being valid. */
sealed class SuiTransactionExpiration {
    data object None : SuiTransactionExpiration()

    data class Epoch(val epoch: BigInteger) : SuiTransactionExpiration()

    /** `ValidDuring` / `Validity`: valid only within these epochs, inclusive (null = unbounded). */
    data class EpochWindow(val minEpoch: BigInteger?, val maxEpoch: BigInteger?) :
        SuiTransactionExpiration()
}

/** Whose address balance a `FundsWithdrawal` input draws on. */
sealed class SuiWithdrawSource {
    data object Sender : SuiWithdrawSource()

    data object Sponsor : SuiWithdrawSource()

    data class SenderAllowance(val funder: String, val allowance: String) : SuiWithdrawSource()
}

data class SuiPureValue(val type: String, val display: String)

enum class SuiObjectKind {
    IMM_OR_OWNED,
    SHARED,
    RECEIVING,
}

sealed class SuiPtbInput {
    data class Pure(val value: SuiPureValue) : SuiPtbInput()

    data class Object(val kind: SuiObjectKind, val objectId: String, val mutable: Boolean?) :
        SuiPtbInput()

    /** SIP-58: up to [maxAmount] of [coinType] taken from an address balance. */
    data class FundsWithdrawal(
        val maxAmount: BigInteger,
        val coinType: String,
        val source: SuiWithdrawSource,
    ) : SuiPtbInput()
}

sealed class SuiArgument {
    data object GasCoin : SuiArgument()

    data class Input(val index: Int) : SuiArgument()

    data class Result(val index: Int) : SuiArgument()

    data class NestedResult(val commandIndex: Int, val resultIndex: Int) : SuiArgument()
}

sealed class SuiCommand {
    data class MoveCall(
        val packageId: String,
        val module: String,
        val function: String,
        val typeArguments: List<String>,
        val arguments: List<SuiArgument>,
    ) : SuiCommand()

    data class TransferObjects(val objects: List<SuiArgument>, val address: SuiArgument) :
        SuiCommand()

    data class SplitCoins(val coin: SuiArgument, val amounts: List<SuiArgument>) : SuiCommand()

    data class MergeCoins(val destination: SuiArgument, val sources: List<SuiArgument>) :
        SuiCommand()

    data class Publish(val moduleCount: Int, val dependencyCount: Int) : SuiCommand()

    data class MakeMoveVec(val elementType: String?, val elementCount: Int) : SuiCommand()

    data class Upgrade(
        val packageId: String,
        val moduleCount: Int,
        val dependencyCount: Int,
        val ticket: SuiArgument,
    ) : SuiCommand()
}

/**
 * Byte-cursor reader for Sui's BCS wire format: ULEB128 for enum discriminants/vector lengths,
 * fixed-width little-endian integers, and fixed 32-byte addresses. Every read is bounds-checked so
 * a truncated or hostile (dApp-supplied) buffer fails with [IllegalArgumentException] /
 * [IllegalStateException] rather than an unchecked array access.
 */
private class SuiBcsReader(private val bytes: ByteArray) {
    private var cursor = 0

    private val remaining: Int
        get() = bytes.size - cursor

    val isExhausted: Boolean
        get() = cursor == bytes.size

    fun readByte(): Int {
        require(cursor < bytes.size) { "Truncated Sui PTB: expected a byte" }
        return bytes[cursor++].toInt() and 0xFF
    }

    fun readULEB128(): Int {
        var result = 0
        var shift = 0
        while (true) {
            val byte = readByte()
            require(shift < 28 || (shift == 28 && byte <= 0x07)) { "ULEB128 value too large" }
            require(shift == 0 || byte != 0) { "Non-canonical ULEB128 encoding" }
            result = result or ((byte and 0x7F) shl shift)
            if (byte and 0x80 == 0) break
            shift += 7
        }
        return result
    }

    fun readU16(): Int {
        val low = readByte()
        val high = readByte()
        return low or (high shl 8)
    }

    fun readU32(): Long = readBytes(4).toLittleEndianBigInteger().toLong()

    fun readU64(): BigInteger = readBytes(8).toLittleEndianBigInteger()

    fun readOption(): Boolean =
        when (val tag = readULEB128()) {
            0 -> false
            1 -> true
            else -> error("Unsupported Option variant $tag")
        }

    fun readOptionalU64(): BigInteger? = if (readOption()) readU64() else null

    fun readBool(): Boolean = readByte() != 0

    fun readBytes(length: Int): ByteArray {
        require(length in 0..remaining) { "Truncated Sui PTB: expected $length bytes" }
        val result = bytes.copyOfRange(cursor, cursor + length)
        cursor += length
        return result
    }

    fun readByteVector(): ByteArray = readBytes(readULEB128())

    fun readAddress(): String = "0x" + readBytes(SUI_ADDRESS_LENGTH).toHexString()

    fun readString(): String = readByteVector().toString(Charsets.UTF_8)

    fun <T> readVector(readElement: () -> T): List<T> {
        val count = readULEB128()
        // Each element is at least 1 byte, so a declared count that can't fit in the remaining
        // buffer is proof of a malformed/hostile payload — reject before allocating/looping.
        require(count in 0..remaining) { "Vector count exceeds remaining buffer" }
        return List(count) { readElement() }
    }
}

/** The one recipient and amount a plain Sui coin transfer PTB pays, read from its signed bytes. */
data class SuiSignedTransfer(
    val recipient: String,
    val amount: BigInteger,
    /** The coin type of an address-balance withdrawal, when the transfer redeems one. */
    val withdrawnCoinType: String?,
)

/**
 * The transfer this PTB makes of [coin] when the BCS bytes themselves prove the full transfer graph
 * AND the asset type:
 * - bare `redeem_funds<T>(FundsWithdrawal(Sender))` -> `TransferObjects([Result(0)], Pure(addr))`
 * - `SplitCoins(target, [Pure(u64)])` -> `TransferObjects([NestedResult(split, 0)], Pure(addr))`,
 *   optionally preceded by `redeem_funds<T>` and/or `MergeCoins(target, ...)` where every command
 *   feeds `target`, AND either a `FundsWithdrawal(Sender)` proves `T` matches [coin] (via Move type
 *   checking of the merge into `target`) or `target == GasCoin` with [coin] being native SUI.
 *
 * Returns null for any other shape, unverified object-only split, or mismatched coin type so the
 * co-signer reviews the raw decoded commands instead of an unverified summary.
 */
fun ParsedSuiTransaction.singleTransferOf(coin: Coin): SuiSignedTransfer? {
    val transfer = singleTransferOrNull(coin) ?: return null
    val expectedType =
        if (coin.isNativeToken) SuiHelper.NATIVE_SUI_COIN_TYPE else coin.contractAddress
    val provenType = transfer.withdrawnCoinType ?: return null
    return transfer.takeIf { SuiHelper.isSameSuiCoinType(provenType, expectedType) }
}

private fun ParsedSuiTransaction.singleTransferOrNull(coin: Coin): SuiSignedTransfer? {
    val transfer = commands.lastOrNull() as? SuiCommand.TransferObjects ?: return null
    val recipient = pureInput(transfer.address, type = "address") ?: return null
    val withdrawalIndices =
        inputs.mapIndexedNotNull { idx, input ->
            if (input is SuiPtbInput.FundsWithdrawal) idx to input else null
        }
    if (
        withdrawalIndices.size > 1 ||
            withdrawalIndices.any { it.second.source != SuiWithdrawSource.Sender }
    ) {
        return null
    }
    val withdrawalEntry = withdrawalIndices.singleOrNull()

    return when (val transferred = transfer.objects.singleOrNull()) {
        is SuiArgument.Result -> {
            // Bare redeem_funds<T>(Input(w)) -> TransferObjects([Result(0)], recipient)
            if (commands.size != 2 || transferred.index != 0 || withdrawalEntry == null) return null
            val (wIndex, withdrawal) = withdrawalEntry
            if (!commands[0].isMatchingRedeemFunds(wIndex, withdrawal.coinType)) return null
            SuiSignedTransfer(recipient, withdrawal.maxAmount, withdrawal.coinType)
        }
        is SuiArgument.NestedResult -> {
            val splitIndex = commands.size - 2
            if (transferred.commandIndex != splitIndex || transferred.resultIndex != 0) return null
            val split = commands.getOrNull(splitIndex) as? SuiCommand.SplitCoins ?: return null
            val amount =
                pureInput(split.amounts.singleOrNull() ?: return null, type = "u64")
                    ?.toBigIntegerOrNull() ?: return null
            val targetCoin = split.coin
            val validTarget =
                targetCoin == SuiArgument.GasCoin ||
                    (targetCoin is SuiArgument.Input &&
                        inputs.getOrNull(targetCoin.index) is SuiPtbInput.Object)
            if (!validTarget) return null
            val seenCoinInputs = mutableSetOf<Int>()
            if (targetCoin is SuiArgument.Input) seenCoinInputs += targetCoin.index

            fun validMergeCoinInput(arg: SuiArgument): Boolean =
                arg is SuiArgument.Input &&
                    inputs.getOrNull(arg.index) is SuiPtbInput.Object &&
                    seenCoinInputs.add(arg.index)

            val prefix = commands.subList(0, splitIndex)
            val expectedCoinType: String?
            if (withdrawalEntry != null) {
                val (wIndex, withdrawal) = withdrawalEntry
                // Accept both single-merge (`redeem_funds`, `MergeCoins(target, [Result(0), ...])`)
                // and WalletCore 4.10's two-merge (`MergeCoins(target, [Input...])`, `redeem_funds`,
                // `MergeCoins(target, [Result(1)])`).
                val redeemIndex =
                    when (prefix.size) {
                        2 -> 0
                        3 -> {
                            val preMerge = prefix[0] as? SuiCommand.MergeCoins ?: return null
                            if (
                                preMerge.destination != targetCoin ||
                                    preMerge.sources.isEmpty() ||
                                    !preMerge.sources.all(::validMergeCoinInput)
                            ) {
                                return null
                            }
                            1
                        }
                        else -> return null
                    }
                if (!prefix[redeemIndex].isMatchingRedeemFunds(wIndex, withdrawal.coinType)) {
                    return null
                }
                val redeemResult = SuiArgument.Result(redeemIndex)
                val merge = prefix[redeemIndex + 1] as? SuiCommand.MergeCoins ?: return null
                if (merge.destination != targetCoin) return null
                if (merge.sources.count { it == redeemResult } != 1) return null
                if (
                    !merge.sources.all {
                        it == redeemResult || validMergeCoinInput(it)
                    }
                ) {
                    return null
                }
                if (
                    targetCoin == SuiArgument.GasCoin &&
                        !SuiHelper.isNativeSuiCoinType(withdrawal.coinType)
                ) {
                    return null
                }
                expectedCoinType = withdrawal.coinType
            } else {
                if (prefix.size > 1) return null
                if (prefix.size == 1) {
                    val merge = prefix[0] as? SuiCommand.MergeCoins ?: return null
                    if (merge.destination != targetCoin) return null
                    if (merge.sources.isEmpty() || !merge.sources.all(::validMergeCoinInput)) {
                        return null
                    }
                }
                // Without FundsWithdrawal, only GasCoin is protocol-guaranteed to be native SUI.
                expectedCoinType =
                    if (targetCoin == SuiArgument.GasCoin && coin.isNativeToken)
                        SuiHelper.NATIVE_SUI_COIN_TYPE
                    else null
            }
            SuiSignedTransfer(recipient, amount, expectedCoinType)
        }
        else -> null
    }
}

private fun SuiCommand.isMatchingRedeemFunds(withdrawalInputIndex: Int, coinType: String): Boolean =
    this is SuiCommand.MoveCall &&
        packageId.removePrefix("0x").trimStart('0') == "2" &&
        module == "coin" &&
        function == "redeem_funds" &&
        typeArguments.size == 1 &&
        SuiHelper.isSameSuiCoinType(typeArguments[0], coinType) &&
        arguments == listOf(SuiArgument.Input(withdrawalInputIndex))

private fun ParsedSuiTransaction.pureInput(argument: SuiArgument, type: String): String? {
    val index = (argument as? SuiArgument.Input)?.index ?: return null
    val pure = inputs.getOrNull(index) as? SuiPtbInput.Pure ?: return null
    return pure.value.takeIf { it.type == type }?.display
}
