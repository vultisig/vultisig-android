package com.vultisig.wallet.data.chains.helpers

import com.vultisig.wallet.data.models.Chain
import java.math.BigInteger
import vultisig.keysign.v1.CustomMessagePayload

/**
 * A Cardano dApp `signTx` sent as a custom message under [METHOD]. The `message` is `0x` followed by
 * the hex of the full transaction CBOR, `[body, witness_set, is_valid?, auxiliary_data]`.
 *
 * Every signer signs `blake2b_256(body)`, with the body taken byte for byte as sent: that is the
 * transaction id, and what the extension's `cardanoTxBodyHash` hashes. The body is never
 * re-encoded. The items after it are measured so the envelope is known to be complete, but never
 * interpreted: the witness set and auxiliary data may hold indefinite-length Plutus data.
 */
object CardanoSignTx {

    const val METHOD = "cardano_signTx"

    private const val HEX_PREFIX = "0x"

    fun isSignTx(payload: CustomMessagePayload): Boolean = isSignTx(payload.method)

    fun isSignTx(method: String): Boolean = method.equals(METHOD, ignoreCase = true)

    /**
     * True when [payload] is for Cardano and its transaction body can be read in full and has the
     * inputs, outputs and fee every transaction carries, so the hash that gets signed comes from a
     * transaction the Verify screen can show.
     */
    fun isWellFormed(payload: CustomMessagePayload): Boolean {
        val chain = payload.chain?.let(Chain::fromRawOrNull)
        if (chain != Chain.Cardano) return false
        val body = runCatching { decode(body(payload.message)) }.getOrNull() ?: return false
        return body.inputCount != null && body.outputs != null && body.fee != null
    }

    /** The keysign message: the hex of `blake2b_256(body)`, the transaction id. */
    fun digest(message: String): String = CardanoCbor.blake2b256(body(message)).toHexString()

    /**
     * Item 0 of the transaction array, exactly as encoded in [message]. The whole envelope has to
     * be there: `[body, witness_set, is_valid, auxiliary_data]`, or the pre-Alonzo form without
     * `is_valid`, ending where the message ends. A body cut loose from its envelope is refused even
     * though its hash would be the same.
     */
    fun body(message: String): ByteArray {
        if (!message.startsWith(HEX_PREFIX)) {
            throw CardanoCborException("$METHOD message is not 0x-prefixed hex")
        }
        val tx =
            runCatching { message.removePrefix(HEX_PREFIX).hexToByteArray() }.getOrNull()
                ?: throw CardanoCborException("$METHOD message is not valid hex")
        if (tx.isEmpty()) throw CardanoCborException("$METHOD message is empty")

        // array(3) is pre-Alonzo, array(4) adds is_valid; an indefinite array is accepted too.
        val head = tx[0].toInt() and 0xFF
        if (head != ARRAY_3 && head != ARRAY_4 && head != ARRAY_INDEFINITE) {
            throw CardanoCborException(
                "expected a transaction array, got 0x${head.toString(16).padStart(2, '0')}"
            )
        }
        val bodyStart = 1
        if (bodyStart >= tx.size || (tx[bodyStart].toInt() and 0xFF) shr 5 != CardanoCbor.MAJOR_MAP) {
            throw CardanoCborException("transaction body is not a map")
        }
        val bodyLength = CardanoCbor.itemLength(tx, bodyStart, allowIndefinite = true)
        checkEnvelope(tx, head, bodyStart + bodyLength)
        return tx.copyOfRange(bodyStart, bodyStart + bodyLength)
    }

    /**
     * Checks the items after the body: a witness-set map, `is_valid` when the array has four items
     * (optional in an indefinite one), the auxiliary data, then the array's end and the message's.
     * Each item is only measured.
     */
    private fun checkEnvelope(tx: ByteArray, head: Int, afterBody: Int) {
        var cursor = afterBody
        fun requireItem(): Int {
            if (cursor >= tx.size) throw CardanoCborException("transaction envelope is truncated")
            return tx[cursor].toInt() and 0xFF
        }

        if (requireItem() shr 5 != CardanoCbor.MAJOR_MAP) {
            throw CardanoCborException("transaction witness set is not a map")
        }
        cursor += CardanoCbor.itemLength(tx, cursor, allowIndefinite = true)

        val hasIsValid =
            when (head) {
                ARRAY_4 -> true
                ARRAY_3 -> false
                else -> requireItem().let { it == CBOR_FALSE || it == CBOR_TRUE }
            }
        if (hasIsValid) {
            val isValid = requireItem()
            if (isValid != CBOR_FALSE && isValid != CBOR_TRUE) {
                throw CardanoCborException("transaction is_valid is not a boolean")
            }
            cursor += 1
        }

        requireItem()
        cursor += CardanoCbor.itemLength(tx, cursor, allowIndefinite = true)

        if (head == ARRAY_INDEFINITE) {
            if (requireItem() != CBOR_BREAK) {
                throw CardanoCborException("transaction array has extra items")
            }
            cursor += 1
        }
        if (cursor != tx.size) throw CardanoCborException("transaction has trailing bytes")
    }

    /**
     * Reads [body] into what the Verify screen shows. Fields with no dedicated reading are kept as
     * [CardanoTxBody.otherFields] rather than dropped, and a repeated field is refused, so nothing
     * that gets signed is hidden.
     */
    fun decode(body: ByteArray): CardanoTxBody {
        val reader = CardanoCborReader(body, allowIndefinite = true)
        val seen = mutableSetOf<Long>()
        var inputCount: Int? = null
        var outputs: List<CardanoTxOutput>? = null
        var fee: BigInteger? = null
        var validUntil: BigInteger? = null
        var validFrom: BigInteger? = null
        var mint = emptyList<CardanoAsset>()
        var certificates = emptyList<CardanoCertificate>()
        var withdrawals = emptyList<CardanoWithdrawal>()
        val otherFields = mutableListOf<CardanoRawField>()

        reader.forEachMapEntry {
            val key = reader.readUInt()
            if (!seen.add(key)) throw CardanoCborException("transaction body repeats field $key")
            when (key) {
                BODY_INPUTS -> inputCount = countInputs(reader)
                BODY_OUTPUTS -> outputs = readOutputs(reader)
                BODY_FEE -> fee = reader.readBigUInt()
                BODY_TTL -> validUntil = reader.readBigUInt()
                BODY_CERTIFICATES -> {
                    reader.skipSetTag()
                    certificates = readCertificates(reader)
                }
                BODY_WITHDRAWALS -> withdrawals = readWithdrawals(reader)
                BODY_VALIDITY_START -> validFrom = reader.readBigUInt()
                BODY_MINT -> mint = readMultiAsset(reader, signed = true)
                else -> otherFields += CardanoRawField(key, reader.readRaw().toHexString())
            }
        }
        if (!reader.isAtEnd) throw CardanoCborException("transaction body has trailing bytes")

        return CardanoTxBody(
            inputCount = inputCount,
            outputs = outputs,
            fee = fee,
            validFrom = validFrom,
            validUntil = validUntil,
            mint = mint,
            certificates = certificates,
            withdrawals = withdrawals,
            otherFields = otherFields,
        )
    }

    /**
     * True when [addressHex] is a mainnet Shelley address whose payment credential is the hash of
     * [eddsaPublicKeyHex], the key Vultisig derives its Cardano address from.
     */
    fun isPaidToKey(addressHex: String, eddsaPublicKeyHex: String): Boolean {
        val address = runCatching { addressHex.hexToByteArray() }.getOrNull() ?: return false
        val key = runCatching { eddsaPublicKeyHex.hexToByteArray() }.getOrNull() ?: return false
        if (address.size < 1 + KEY_HASH_LENGTH || key.size != PUBLIC_KEY_LENGTH) return false
        val header = address[0].toInt() and 0xFF
        val type = header shr 4
        val network = header and 0x0F
        // Types 0, 2, 4 and 6 (base, base, pointer, enterprise) pay to a key hash.
        if (type > 7 || type % 2 != 0 || network != MAINNET) return false
        return address.copyOfRange(1, 1 + KEY_HASH_LENGTH).contentEquals(CardanoCbor.blake2b224(key))
    }

    /** Bech32 for Shelley addresses and reward accounts, Base58 for Byron ones, hex otherwise. */
    fun formatAddress(address: ByteArray): String {
        if (address.isEmpty()) return ""
        val header = address[0].toInt() and 0xFF
        val type = header shr 4
        val mainnet = (header and 0x0F) == MAINNET
        return when (type) {
            in 0..7 -> Bech32.encode(if (mainnet) "addr" else "addr_test", address)
            BYRON_TYPE -> Base58.encode(address)
            14,
            15 -> Bech32.encode(if (mainnet) "stake" else "stake_test", address)
            else -> address.toHexString()
        }
    }

    /** Each input is `[transaction_id, index]`: a 32-byte hash and an unsigned index. */
    private fun countInputs(reader: CardanoCborReader): Int {
        reader.skipSetTag()
        var count = 0
        reader.forEachArrayItem {
            var fields = 0
            reader.forEachArrayItem { index ->
                when (index) {
                    0 ->
                        if (reader.readBytes().size != TX_ID_LENGTH) {
                            throw CardanoCborException("input transaction id is not 32 bytes")
                        }
                    1 -> reader.readUInt()
                    else -> throw CardanoCborException("input has too many items")
                }
                fields++
            }
            if (fields != 2) throw CardanoCborException("input is not [transaction_id, index]")
            count++
        }
        return count
    }

    private fun readOutputs(reader: CardanoCborReader): List<CardanoTxOutput> {
        val outputs = mutableListOf<CardanoTxOutput>()
        reader.forEachArrayItem { outputs += readOutput(reader) }
        return outputs
    }

    /** Legacy `[address, value, datum_hash?]` or post-Alonzo `{0: address, 1: value, …}`. */
    private fun readOutput(reader: CardanoCborReader): CardanoTxOutput {
        var address: ByteArray? = null
        var value: Pair<BigInteger, List<CardanoAsset>>? = null
        val extras = mutableListOf<CardanoRawField>()
        when (reader.peekMajorType()) {
            CardanoCbor.MAJOR_ARRAY ->
                reader.forEachArrayItem { index ->
                    when (index) {
                        0 -> address = reader.readBytes()
                        1 -> value = readValue(reader)
                        else -> extras += CardanoRawField(index.toLong(), reader.readRaw().toHexString())
                    }
                }
            CardanoCbor.MAJOR_MAP -> {
                val seen = mutableSetOf<Long>()
                reader.forEachMapEntry {
                    val key = reader.readUInt()
                    if (!seen.add(key)) throw CardanoCborException("output repeats field $key")
                    when (key) {
                        OUTPUT_ADDRESS -> address = reader.readBytes()
                        OUTPUT_VALUE -> value = readValue(reader)
                        else -> extras += CardanoRawField(key, reader.readRaw().toHexString())
                    }
                }
            }
            else -> throw CardanoCborException("output is not an array or map")
        }
        val outputAddress = address ?: throw CardanoCborException("output has no address")
        if (!isOutputAddress(outputAddress)) {
            throw CardanoCborException("output address is not a payment address")
        }
        val (lovelace, assets) = value ?: throw CardanoCborException("output has no value")
        return CardanoTxOutput(
            address = formatAddress(outputAddress),
            addressHex = outputAddress.toHexString(),
            lovelace = lovelace,
            assets = assets,
            extras = extras,
        )
    }

    /** `coin` or `[coin, multiasset]`. */
    private fun readValue(reader: CardanoCborReader): Pair<BigInteger, List<CardanoAsset>> {
        if (reader.peekMajorType() == CardanoCbor.MAJOR_UINT) {
            return reader.readBigUInt() to emptyList()
        }
        var lovelace: BigInteger? = null
        var assets: List<CardanoAsset>? = null
        reader.forEachArrayItem { index ->
            when (index) {
                0 -> lovelace = reader.readBigUInt()
                1 -> assets = readMultiAsset(reader, signed = false)
                else -> throw CardanoCborException("output value has too many items")
            }
        }
        return (lovelace ?: throw CardanoCborException("output value has no coin")) to
            (assets ?: throw CardanoCborException("output value has no assets"))
    }

    /**
     * `{ policy_id => { asset_name => quantity } }`. A mint quantity is [signed] (a burn is
     * negative); an output carries only positive quantities.
     */
    private fun readMultiAsset(reader: CardanoCborReader, signed: Boolean): List<CardanoAsset> {
        val assets = mutableListOf<CardanoAsset>()
        reader.forEachMapEntry {
            val policyId = reader.readBytes().toHexString()
            reader.forEachMapEntry {
                val name = reader.readBytes()
                val quantity = if (signed) reader.readBigInt() else reader.readBigUInt()
                if (!signed && quantity.signum() == 0) {
                    throw CardanoCborException("output asset quantity is zero")
                }
                assets +=
                    CardanoAsset(
                        policyId = policyId,
                        nameHex = name.toHexString(),
                        name = assetName(name),
                        quantity = quantity,
                    )
            }
        }
        return assets
    }

    /**
     * Whether [address] can receive an output: a Shelley payment address of the length its type
     * has (CIP-19), or a Byron address. Reward accounts and anything shorter or unknown can't.
     */
    private fun isOutputAddress(address: ByteArray): Boolean {
        if (address.isEmpty()) return false
        val credentials = address.size - 1
        return when ((address[0].toInt() and 0xFF) shr 4) {
            in 0..3 -> credentials == 2 * KEY_HASH_LENGTH
            4,
            5 -> credentials > KEY_HASH_LENGTH
            6,
            7 -> credentials == KEY_HASH_LENGTH
            BYRON_TYPE -> address.size > 1
            else -> false
        }
    }

    /**
     * The CIP-14 fingerprint, `asset1…`: one identifier for a policy and the asset name's raw
     * bytes, since a readable name alone can't tell `h'FF'` from the text `"ff"`.
     */
    fun assetFingerprint(policyIdHex: String, nameHex: String): String =
        Bech32.encode(
            "asset",
            CardanoCbor.blake2b160(policyIdHex.hexToByteArray() + nameHex.hexToByteArray()),
        )

    private fun readCertificates(reader: CardanoCborReader): List<CardanoCertificate> {
        val certificates = mutableListOf<CardanoCertificate>()
        reader.forEachArrayItem {
            val raw = reader.readRaw()
            val certReader = CardanoCborReader(raw, allowIndefinite = true)
            var type: Long? = null
            certReader.forEachArrayItem { index ->
                if (index == 0) type = certReader.readUInt() else certReader.skip()
            }
            val certType = type ?: throw CardanoCborException("certificate has no type")
            certificates +=
                CardanoCertificate(
                    type = certType,
                    name = CERTIFICATE_NAMES[certType] ?: "certificate_$certType",
                    rawHex = raw.toHexString(),
                )
        }
        return certificates
    }

    private fun readWithdrawals(reader: CardanoCborReader): List<CardanoWithdrawal> {
        val withdrawals = mutableListOf<CardanoWithdrawal>()
        reader.forEachMapEntry {
            val account = reader.readBytes()
            withdrawals +=
                CardanoWithdrawal(
                    rewardAccount = formatAddress(account),
                    lovelace = reader.readBigUInt(),
                )
        }
        return withdrawals
    }

    /** UTF-8 when the name is printable text, hex otherwise (CIP-68 labels, binary names). */
    private fun assetName(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val decoder = Charsets.UTF_8.newDecoder()
        val text =
            runCatching { decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString() }.getOrNull()
        return if (text != null && text.none { it.isISOControl() }) text else bytes.toHexString()
    }

    private const val ARRAY_3 = 0x83
    private const val ARRAY_4 = 0x84
    private const val ARRAY_INDEFINITE = 0x9F
    private const val CBOR_FALSE = 0xF4
    private const val CBOR_TRUE = 0xF5
    private const val CBOR_BREAK = 0xFF
    private const val TX_ID_LENGTH = 32

    private const val BODY_INPUTS = 0L
    private const val BODY_OUTPUTS = 1L
    private const val BODY_FEE = 2L
    private const val BODY_TTL = 3L
    private const val BODY_CERTIFICATES = 4L
    private const val BODY_WITHDRAWALS = 5L
    private const val BODY_VALIDITY_START = 8L
    private const val BODY_MINT = 9L

    private const val OUTPUT_ADDRESS = 0L
    private const val OUTPUT_VALUE = 1L

    private const val MAINNET = 1
    private const val BYRON_TYPE = 8
    private const val KEY_HASH_LENGTH = 28
    private const val PUBLIC_KEY_LENGTH = 32

    /** Conway CDDL certificate names, by their leading type tag. */
    private val CERTIFICATE_NAMES =
        mapOf(
            0L to "stake_registration",
            1L to "stake_deregistration",
            2L to "stake_delegation",
            3L to "pool_registration",
            4L to "pool_retirement",
            5L to "genesis_key_delegation",
            6L to "move_instantaneous_rewards",
            7L to "reg_cert",
            8L to "unreg_cert",
            9L to "vote_deleg_cert",
            10L to "stake_vote_deleg_cert",
            11L to "stake_reg_deleg_cert",
            12L to "vote_reg_deleg_cert",
            13L to "stake_vote_reg_deleg_cert",
            14L to "auth_committee_hot_cert",
            15L to "resign_committee_cold_cert",
            16L to "reg_drep_cert",
            17L to "unreg_drep_cert",
            18L to "update_drep_cert",
        )
}

/** A Cardano transaction body, as read for the Verify screen. */
data class CardanoTxBody(
    val inputCount: Int?,
    /** Null when the body has no outputs field; an explicit empty array is a list. */
    val outputs: List<CardanoTxOutput>?,
    val fee: BigInteger?,
    /** Body field 8, the first slot the transaction is valid in. */
    val validFrom: BigInteger?,
    /** Body field 3, the slot the transaction stops being valid in. */
    val validUntil: BigInteger?,
    /** Minted (positive) and burned (negative) assets. */
    val mint: List<CardanoAsset>,
    val certificates: List<CardanoCertificate>,
    val withdrawals: List<CardanoWithdrawal>,
    /** Body fields with no dedicated reading, in the order they appear. */
    val otherFields: List<CardanoRawField>,
)

data class CardanoTxOutput(
    val address: String,
    val addressHex: String,
    val lovelace: BigInteger,
    val assets: List<CardanoAsset>,
    /** Datum, script reference and any other output field, kept as encoded. */
    val extras: List<CardanoRawField>,
)

/**
 * [nameHex] is the asset name's raw bytes and identifies the asset; [name] is only a label for
 * them, UTF-8 when printable.
 */
data class CardanoAsset(
    val policyId: String,
    val nameHex: String,
    val name: String,
    val quantity: BigInteger,
) {
    /** The CIP-14 `asset1…` id of this policy and name. */
    val fingerprint: String
        get() = CardanoSignTx.assetFingerprint(policyId, nameHex)
}

data class CardanoCertificate(val type: Long, val name: String, val rawHex: String)

data class CardanoWithdrawal(val rewardAccount: String, val lovelace: BigInteger)

data class CardanoRawField(val key: Long, val rawHex: String)

/** BIP-173 Bech32 without the 90-character limit, which Cardano addresses exceed. */
private object Bech32 {
    private const val CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
    private val GENERATOR = intArrayOf(0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3)

    fun encode(hrp: String, data: ByteArray): String {
        val values = convertBits(data)
        val checksum = checksum(hrp, values)
        return buildString {
            append(hrp)
            append('1')
            (values + checksum).forEach { append(CHARSET[it]) }
        }
    }

    private fun convertBits(data: ByteArray): IntArray {
        val result = mutableListOf<Int>()
        var accumulator = 0
        var bits = 0
        for (byte in data) {
            accumulator = (accumulator shl 8) or (byte.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                result += (accumulator shr bits) and 0x1F
            }
        }
        if (bits > 0) result += (accumulator shl (5 - bits)) and 0x1F
        return result.toIntArray()
    }

    private fun checksum(hrp: String, values: IntArray): IntArray {
        val expanded =
            hrp.map { it.code shr 5 } + 0 + hrp.map { it.code and 0x1F } + values.toList() +
                List(6) { 0 }
        val polymod = polymod(expanded) xor 1
        return IntArray(6) { (polymod shr (5 * (5 - it))) and 0x1F }
    }

    private fun polymod(values: List<Int>): Int {
        var checksum = 1
        for (value in values) {
            val top = checksum shr 25
            checksum = ((checksum and 0x1ffffff) shl 5) xor value
            for (i in 0 until 5) {
                if ((top shr i) and 1 == 1) checksum = checksum xor GENERATOR[i]
            }
        }
        return checksum
    }
}

private object Base58 {
    private const val ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
    private val BASE = BigInteger.valueOf(58)

    fun encode(data: ByteArray): String {
        var number = BigInteger(1, data)
        val result = StringBuilder()
        while (number.signum() > 0) {
            val (quotient, remainder) = number.divideAndRemainder(BASE)
            result.append(ALPHABET[remainder.toInt()])
            number = quotient
        }
        repeat(data.takeWhile { it == 0.toByte() }.size) { result.append(ALPHABET[0]) }
        return result.reverse().toString()
    }
}
