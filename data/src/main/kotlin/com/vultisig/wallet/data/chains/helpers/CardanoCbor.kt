package com.vultisig.wallet.data.chains.helpers

import java.math.BigInteger
import org.bouncycastle.crypto.digests.Blake2bDigest

/** A Cardano CBOR payload that is truncated, malformed or nested too deeply to read. */
class CardanoCborException(message: String) : Exception(message)

/**
 * The small slice of CBOR that Cardano transactions need: measuring an item so its bytes can be
 * taken verbatim, and reading one item at a time. Shared by the SwapKit Cardano signer and the dApp
 * `cardano_signTx` path, so both slice a transaction body the same way. Cardano transactions are
 * small, so this stays a hand-rolled reader rather than a CBOR dependency.
 *
 * Indefinite-length items are refused unless a caller opts in: a SwapKit envelope never carries
 * them, while a dApp body may, since dApp serialisers don't always pick definite lengths.
 */
internal object CardanoCbor {

    const val MAJOR_UINT = 0
    const val MAJOR_NEGATIVE = 1
    const val MAJOR_BYTES = 2
    const val MAJOR_TEXT = 3
    const val MAJOR_ARRAY = 4
    const val MAJOR_MAP = 5
    const val MAJOR_TAG = 6
    const val MAJOR_SIMPLE = 7

    private const val INDEFINITE = 31
    private const val BREAK = 0xFF

    /** Deep enough for any real transaction, shallow enough that recursion can't overflow. */
    private const val MAX_DEPTH = 64

    /** Byte length of the CBOR data item at [offset]. */
    fun itemLength(data: ByteArray, offset: Int, allowIndefinite: Boolean = false): Int =
        itemLength(data, offset, allowIndefinite, depth = 0)

    private fun itemLength(data: ByteArray, offset: Int, allowIndefinite: Boolean, depth: Int): Int {
        if (depth > MAX_DEPTH) throw CardanoCborException("CBOR nested too deeply")
        if (offset >= data.size) throw CardanoCborException("CBOR truncated")
        val start = offset
        var cursor = offset
        val head = data[cursor].toInt() and 0xFF
        cursor += 1
        val majorType = head shr 5
        val additionalInfo = head and 0x1F

        if (additionalInfo == INDEFINITE) {
            if (!allowIndefinite || majorType !in MAJOR_BYTES..MAJOR_MAP) {
                throw CardanoCborException(
                    "indefinite-length or reserved CBOR additional-info: $additionalInfo"
                )
            }
            val itemsPerEntry = if (majorType == MAJOR_MAP) 2 else 1
            while (true) {
                if (cursor >= data.size) throw CardanoCborException("CBOR truncated")
                if ((data[cursor].toInt() and 0xFF) == BREAK) return cursor + 1 - start
                repeat(itemsPerEntry) {
                    // A chunk of an indefinite byte or text string must itself be definite and of
                    // the same type.
                    val chunkHead = data[cursor].toInt() and 0xFF
                    if (
                        majorType <= MAJOR_TEXT &&
                            (chunkHead shr 5 != majorType || chunkHead and 0x1F == INDEFINITE)
                    ) {
                        throw CardanoCborException("malformed indefinite-length string")
                    }
                    cursor += itemLength(data, cursor, allowIndefinite, depth + 1)
                }
            }
        }

        val argument: Long =
            when (additionalInfo) {
                in 0..23 -> additionalInfo.toLong()
                24 -> readBE(data, cursor, 1).also { cursor += 1 }
                25 -> readBE(data, cursor, 2).also { cursor += 2 }
                26 -> readBE(data, cursor, 4).also { cursor += 4 }
                27 -> readBE(data, cursor, 8).also { cursor += 8 }
                else ->
                    throw CardanoCborException(
                        "indefinite-length or reserved CBOR additional-info: $additionalInfo"
                    )
            }

        if (majorType in MAJOR_BYTES..MAJOR_MAP && (argument < 0 || argument > data.size))
            throw CardanoCborException("CBOR truncated")

        return when (majorType) {
            // unsigned int / negative int / simple-or-float: header only.
            MAJOR_UINT,
            MAJOR_NEGATIVE,
            MAJOR_SIMPLE -> cursor - start
            // byte string / text string: header + `argument` bytes payload.
            MAJOR_BYTES,
            MAJOR_TEXT -> {
                if (argument > data.size - cursor) throw CardanoCborException("CBOR truncated")
                (cursor - start) + argument.toInt()
            }
            // array: `argument` items follow.
            MAJOR_ARRAY -> {
                var sub = cursor
                repeat(argument.toInt()) {
                    sub += itemLength(data, sub, allowIndefinite, depth + 1)
                }
                sub - start
            }
            // map: `argument` (key, value) pairs follow.
            MAJOR_MAP -> {
                var sub = cursor
                repeat(argument.toInt() * 2) {
                    sub += itemLength(data, sub, allowIndefinite, depth + 1)
                }
                sub - start
            }
            // tag: header + one tagged item.
            MAJOR_TAG -> (cursor - start) + itemLength(data, cursor, allowIndefinite, depth + 1)
            else -> throw CardanoCborException("unknown CBOR major type: $majorType")
        }
    }

    fun readBE(data: ByteArray, offset: Int, bytes: Int): Long {
        if (offset + bytes > data.size) throw CardanoCborException("CBOR truncated")
        var value = 0L
        for (i in 0 until bytes) {
            value = (value shl 8) or (data[offset + i].toLong() and 0xFF)
        }
        return value
    }

    fun blake2b256(data: ByteArray): ByteArray = blake2b(data, 256)

    fun blake2b224(data: ByteArray): ByteArray = blake2b(data, 224)

    fun blake2b160(data: ByteArray): ByteArray = blake2b(data, 160)

    private fun blake2b(data: ByteArray, bits: Int): ByteArray {
        val blake = Blake2bDigest(bits)
        blake.update(data, 0, data.size)
        return ByteArray(blake.digestSize).also { blake.doFinal(it, 0) }
    }
}

/**
 * Sequential reader over one CBOR item. Tag 258 (a Conway set) is consumed only where a caller
 * reads a field that may be a set, through [skipSetTag]; anywhere else a tag is the wrong type.
 * With [allowIndefinite], [forEachArrayItem], [forEachMapEntry] and [skip] also accept
 * indefinite-length arrays and maps.
 */
internal class CardanoCborReader(
    private val data: ByteArray,
    private val allowIndefinite: Boolean = false,
) {
    var offset = 0
        private set

    val isAtEnd: Boolean
        get() = offset == data.size

    fun peekMajorType(): Int {
        if (offset >= data.size) throw CardanoCborException("CBOR truncated")
        return (data[offset].toInt() and 0xFF) shr 5
    }

    fun readUInt(): Long = readHead(CardanoCbor.MAJOR_UINT)

    /** An unsigned integer of up to 64 bits, which a native-asset quantity may use in full. */
    fun readBigUInt(): BigInteger = readBigHead(CardanoCbor.MAJOR_UINT)

    /** A signed integer (major type 0 or 1), as a mint quantity is. */
    fun readBigInt(): BigInteger =
        when (peekMajorType()) {
            CardanoCbor.MAJOR_UINT -> readBigHead(CardanoCbor.MAJOR_UINT)
            CardanoCbor.MAJOR_NEGATIVE ->
                BigInteger.ONE.negate() - readBigHead(CardanoCbor.MAJOR_NEGATIVE)
            else -> throw CardanoCborException("expected a CBOR integer")
        }

    fun readBytes(): ByteArray {
        val length = readCount(CardanoCbor.MAJOR_BYTES)
        if (length > data.size - offset) throw CardanoCborException("CBOR truncated")
        return data.copyOfRange(offset, offset + length).also { offset += length }
    }

    /** The next item's bytes exactly as encoded. */
    fun readRaw(): ByteArray {
        val length = CardanoCbor.itemLength(data, offset, allowIndefinite)
        return data.copyOfRange(offset, offset + length).also { offset += length }
    }

    fun readArraySize(): Int = readCount(CardanoCbor.MAJOR_ARRAY)

    fun readMapSize(): Int = readCount(CardanoCbor.MAJOR_MAP)

    /** Calls [block] once per array item; [block] must consume exactly one item. */
    fun forEachArrayItem(block: (index: Int) -> Unit) =
        forEachEntry(CardanoCbor.MAJOR_ARRAY, block)

    /** Calls [block] once per map entry; [block] must consume the key and its value. */
    fun forEachMapEntry(block: (index: Int) -> Unit) = forEachEntry(CardanoCbor.MAJOR_MAP, block)

    fun skip() {
        offset += CardanoCbor.itemLength(data, offset, allowIndefinite)
    }

    private fun forEachEntry(majorType: Int, block: (index: Int) -> Unit) {
        if (allowIndefinite && peekMajorType() == majorType && isIndefiniteHead()) {
            offset += 1
            var index = 0
            while (true) {
                if (offset >= data.size) throw CardanoCborException("CBOR truncated")
                if ((data[offset].toInt() and 0xFF) == 0xFF) {
                    offset += 1
                    return
                }
                block(index++)
            }
        }
        repeat(readCount(majorType)) { block(it) }
    }

    private fun isIndefiniteHead(): Boolean = (data[offset].toInt() and 0x1F) == 31

    // Every counted element takes at least one byte, so a count beyond the buffer is truncation.
    private fun readCount(expectedMajorType: Int): Int {
        val count = readHead(expectedMajorType)
        if (count > data.size) throw CardanoCborException("CBOR truncated")
        return count.toInt()
    }

    /**
     * Steps over a tag 258 (a Conway set) wrapping the next item, if there is one. Call it only at
     * a field that may be a set; the caller then reads the array the tag must wrap.
     */
    fun skipSetTag() {
        if (
            offset + 2 < data.size &&
                data[offset] == SET_TAG_HEAD &&
                data[offset + 1] == 0x01.toByte() &&
                data[offset + 2] == 0x02.toByte()
        ) {
            offset += 3
        }
    }

    private fun readHead(expectedMajorType: Int): Long =
        readBigHead(expectedMajorType).also {
            if (it.bitLength() > 63) throw CardanoCborException("CBOR integer out of range")
        }.toLong()

    private fun readBigHead(expectedMajorType: Int): BigInteger {
        val majorType = peekMajorType()
        if (majorType != expectedMajorType) {
            throw CardanoCborException(
                "expected CBOR major type $expectedMajorType, got $majorType"
            )
        }
        val additionalInfo = data[offset].toInt() and 0x1F
        offset += 1
        val width =
            when (additionalInfo) {
                in 0..23 -> return BigInteger.valueOf(additionalInfo.toLong())
                24 -> 1
                25 -> 2
                26 -> 4
                27 -> 8
                else ->
                    throw CardanoCborException(
                        "indefinite-length or reserved CBOR additional-info: $additionalInfo"
                    )
            }
        if (offset + width > data.size) throw CardanoCborException("CBOR truncated")
        val value = BigInteger(1, data.copyOfRange(offset, offset + width))
        offset += width
        return value
    }

    private companion object {
        private const val SET_TAG_HEAD = 0xD9.toByte() // tag(258) = d9 01 02
    }
}
