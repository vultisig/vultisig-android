package com.vultisig.wallet.data.chains.helpers

import com.vultisig.wallet.data.models.SignedTransactionResult
import com.vultisig.wallet.data.tss.getSignature
import java.math.BigInteger
import tss.KeysignResponse
import wallet.core.jni.PublicKey
import wallet.core.jni.PublicKeyType

internal class SwapKitCardanoSignerException(message: String) : Exception(message)

/**
 * Signs SwapKit's pre-built Cardano CBOR transaction. Ported from iOS' `SwapKitCardanoSigner` +
 * `CardanoSignedTxBuilder`. SwapKit performs UTXO selection, change splitting, and fee computation
 * server-side and returns the unsigned tx as a hex-encoded CBOR envelope (routed via NEAR Intents).
 * We sign the body bytes verbatim — never through WalletCore's `Cardano.SigningInput` (which can't
 * take a pre-built envelope) — so the broadcast tx_id matches the one the route tracks by.
 *
 * Cardano signing model (Shelley-era):
 * ```
 *   tx_envelope = [
 *       transaction_body,        // CBOR map — the bytes we hash
 *       transaction_witness_set, // unsigned: empty (a0); we splice the vkey witness here
 *       is_valid,                // true (f5)
 *       auxiliary_data           // null (f6)
 *   ]
 *   tx_id  = blake2b_256(cbor(transaction_body))
 *   digest = tx_id                              // the message MPC's Ed25519 signs
 *   witness_set = { 0: [[vkey_32, signature_64]] }
 * ```
 *
 * The digest path uses Bouncy Castle Blake2b-256 (JNI-free, unit-testable, identical to
 * WalletCore's `Hash.blake2b(_, 32)`); the signing path adds a WalletCore Ed25519 verify before
 * assembly. The body / is_valid / auxiliary_data bytes are re-emitted byte-for-byte — re-encoding
 * could change CBOR integer widths or map ordering and invalidate the signature. A tiny
 * definite-length CBOR walker measures the four envelope items; Cardano envelopes are small and
 * well-formed by construction, so we don't pull in a CBOR library; the walker lives in
 * [CardanoCbor], shared with the dApp `cardano_signTx` path.
 *
 * The 32-byte vkey written into the witness is the vault's Ed25519 public key — the same key
 * Vultisig derives the Cardano enterprise address from (`CardanoUtils.createEnterpriseAddress`), so
 * its blake2b-224 hash matches the payment credential SwapKit built the tx against.
 */
internal class SwapKitCardanoSigner(private val vaultHexPublicKey: String) {

    /**
     * Cardano signing digest = `blake2b_256(cbor(transaction_body))`. Cardano signs the body bytes
     * only (not the whole envelope), so we slice item 0 verbatim and hash. A single-element list: a
     * Cardano transaction signs one hash regardless of input count; hex-encoded to match the
     * keysign message-hash convention.
     */
    fun getPreSignedImageHash(cborBytes: ByteArray, fromAmount: BigInteger): List<String> {
        val parsed = parseEnvelope(cborBytes)
        verifyBody(parsed.body, fromAmount)
        return listOf(CardanoCbor.blake2b256(parsed.body).toHexString())
    }

    /**
     * Assemble the signed broadcast envelope: keep items 0/2/3 verbatim and replace item 1
     * (witness_set) with `{ 0: [[vkey, sig]] }`. [rawTransaction][SignedTransactionResult] is the
     * broadcast hex consumed by the Cardano submit endpoint;
     * [transactionHash][SignedTransactionResult] is the Cardano tx_id (== blake2b_256(body)).
     */
    fun getSignedTransaction(
        cborBytes: ByteArray,
        fromAmount: BigInteger,
        signatures: Map<String, KeysignResponse>,
    ): SignedTransactionResult {
        val pubKeyData = vaultHexPublicKey.hexToByteArray()
        val publicKey = PublicKey(pubKeyData, PublicKeyType.ED25519)

        val parsed = parseEnvelope(cborBytes)
        verifyBody(parsed.body, fromAmount)
        val digest = CardanoCbor.blake2b256(parsed.body)
        val key = digest.toHexString()
        val signature =
            signatures[key]?.getSignature()
                ?: throw SwapKitCardanoSignerException(
                    "Missing signature for Cardano digest ${key.take(16)}…"
                )
        if (!publicKey.verify(signature, digest)) {
            throw SwapKitCardanoSignerException("SwapKit Cardano signature verification failed")
        }

        val assembled = assembleSignedTransaction(parsed, pubKeyData, signature)
        return SignedTransactionResult(
            rawTransaction = assembled.toHexString(),
            transactionHash = key,
        )
    }

    /**
     * Blake2b-256 of `cbor(transaction_body)`. Exposed (internal) so a unit test can pin the digest
     * of a known-good envelope without JNI.
     */
    internal fun digest(cborBytes: ByteArray): ByteArray = CardanoCbor.blake2b256(parseEnvelope(cborBytes).body)

    /**
     * Assemble the broadcast-format envelope from raw signature + vkey bytes. Exposed (internal) so
     * a unit test can verify the witness framing without going through MPC.
     */
    internal fun assembleSignedTransaction(
        cborBytes: ByteArray,
        signature: ByteArray,
        verificationKey: ByteArray,
    ): ByteArray = assembleSignedTransaction(parseEnvelope(cborBytes), verificationKey, signature)

    private fun assembleSignedTransaction(
        parsed: ParsedEnvelope,
        publicKey: ByteArray,
        signature: ByteArray,
    ): ByteArray {
        require(publicKey.size == PUBLIC_KEY_LENGTH) {
            "Cardano vkey must be $PUBLIC_KEY_LENGTH bytes, got ${publicKey.size}"
        }
        require(signature.size == SIGNATURE_LENGTH) {
            "Cardano signature must be $SIGNATURE_LENGTH bytes, got ${signature.size}"
        }

        // witness_set = { 0: [ [vkey, sig] ] }  →  a1 00 81 82 <bytes(vkey)> <bytes(sig)>
        val witness =
            byteArrayOf(0xA1.toByte(), 0x00, 0x81.toByte(), 0x82.toByte()) +
                cborBytes(publicKey) +
                cborBytes(signature)

        // tx_envelope = array(4) [body, witness_set, is_valid, auxiliary_data]
        return byteArrayOf(0x84.toByte()) + parsed.body + witness + parsed.isValid + parsed.auxData
    }

    /**
     * Byte ranges of the four top-level envelope items we re-emit during assembly. The body is also
     * the input to the signing digest.
     */
    private class ParsedEnvelope(
        val body: ByteArray,
        val isValid: ByteArray,
        val auxData: ByteArray,
    )

    private fun parseEnvelope(data: ByteArray): ParsedEnvelope {
        require(data.isNotEmpty()) { "SwapKit Cardano payload is empty" }
        if (data[0] != 0x84.toByte()) {
            throw SwapKitCardanoSignerException(
                "expected top-level array(4) (0x84), got 0x${(data[0].toInt() and 0xFF).toString(16)}"
            )
        }

        var offset = 1
        val bodyLen = CardanoCbor.itemLength(data, offset)
        val body = data.copyOfRange(offset, offset + bodyLen)
        offset += bodyLen

        offset += CardanoCbor.itemLength(data, offset) // witness_set (discarded; we build our own)

        val ivLen = CardanoCbor.itemLength(data, offset)
        val isValid = data.copyOfRange(offset, offset + ivLen)
        offset += ivLen

        val adLen = CardanoCbor.itemLength(data, offset)
        val auxData = data.copyOfRange(offset, offset + adLen)
        offset += adLen

        // Cardano envelopes are well-formed by construction; trailing bytes signal a malformed
        // payload, not forward compatibility.
        if (offset != data.size) {
            throw SwapKitCardanoSignerException(
                "trailing bytes after array(4): consumed $offset, total ${data.size}"
            )
        }

        return ParsedEnvelope(body = body, isValid = isValid, auxData = auxData)
    }

    /**
     * Decodes the transaction body before signing it. Neither device's Verify screen reads the
     * body, so it must be one the displayed quote implies: a plain payment spending the vault's
     * UTXOs, where every output pays back to the vault except a single ADA-only deposit of at most
     * [fromAmount], and the fee is bounded. Fields a plain payment never carries (certificates,
     * withdrawals, minting, collateral, required signers, governance) are refused. The deposit
     * address itself isn't pinned: SwapKit's on-chain deposit address differs from its declared
     * `targetAddress`.
     */
    internal fun verifyBody(body: ByteArray, fromAmount: BigInteger) {
        val vaultAddress = vaultEnterpriseAddress()
        val reader = CardanoCborReader(body)
        var outputsSeen = false
        var fee: Long? = null
        repeat(reader.readMapSize()) {
            when (val key = reader.readUInt()) {
                BODY_OUTPUTS -> {
                    verifyOutputs(reader, vaultAddress, fromAmount)
                    outputsSeen = true
                }
                BODY_FEE -> fee = reader.readUInt()
                in PASSIVE_BODY_KEYS -> reader.skip()
                else ->
                    throw SwapKitCardanoSignerException(
                        "SwapKit Cardano body carries field $key, which a plain payment never " +
                            "uses; refusing to sign"
                    )
            }
        }
        if (!reader.isAtEnd) {
            throw SwapKitCardanoSignerException("SwapKit Cardano body has trailing bytes")
        }
        if (!outputsSeen) throw SwapKitCardanoSignerException("SwapKit Cardano body has no outputs")
        val signedFee =
            fee ?: throw SwapKitCardanoSignerException("SwapKit Cardano body has no fee")
        if (signedFee > MAX_FEE_LOVELACE) {
            throw SwapKitCardanoSignerException(
                "SwapKit Cardano fee $signedFee lovelace exceeds the $MAX_FEE_LOVELACE ceiling"
            )
        }
    }

    private fun verifyOutputs(reader: CardanoCborReader, vaultAddress: ByteArray, fromAmount: BigInteger) {
        var deposits = 0
        repeat(reader.readArraySize()) { index ->
            val output = readOutput(reader)
            if (output.address.contentEquals(vaultAddress)) return@repeat
            deposits++
            if (deposits > 1) {
                throw SwapKitCardanoSignerException(
                    "SwapKit Cardano body pays more than one output outside the vault"
                )
            }
            if (output.hasAssets || output.hasExtras) {
                throw SwapKitCardanoSignerException(
                    "SwapKit Cardano deposit output #$index must carry plain ADA only"
                )
            }
            if (BigInteger.valueOf(output.lovelace) > fromAmount) {
                throw SwapKitCardanoSignerException(
                    "SwapKit Cardano deposit ${output.lovelace} exceeds the quoted swap amount " +
                        "$fromAmount; refusing to sign"
                )
            }
        }
    }

    /** Legacy `[address, value, datum_hash?]` or post-Alonzo `{0: address, 1: value, …}`. */
    private fun readOutput(reader: CardanoCborReader): Output {
        var address: ByteArray? = null
        var value: Pair<Long, Boolean>? = null
        var hasExtras = false
        when (reader.peekMajorType()) {
            CardanoCbor.MAJOR_ARRAY -> {
                val size = reader.readArraySize()
                if (size < 2) throw SwapKitCardanoSignerException("Cardano output is truncated")
                address = reader.readBytes()
                value = readValue(reader)
                repeat(size - 2) {
                    hasExtras = true
                    reader.skip()
                }
            }
            CardanoCbor.MAJOR_MAP ->
                repeat(reader.readMapSize()) {
                    when (reader.readUInt()) {
                        OUTPUT_ADDRESS -> address = reader.readBytes()
                        OUTPUT_VALUE -> value = readValue(reader)
                        else -> {
                            hasExtras = true
                            reader.skip()
                        }
                    }
                }
            else -> throw SwapKitCardanoSignerException("Cardano output is not an array or map")
        }
        val (lovelace, hasAssets) =
            value ?: throw SwapKitCardanoSignerException("Cardano output has no value")
        return Output(
            address = address ?: throw SwapKitCardanoSignerException("Cardano output has no address"),
            lovelace = lovelace,
            hasAssets = hasAssets,
            hasExtras = hasExtras,
        )
    }

    /** `coin` or `[coin, multiasset]`; returns lovelace and whether native tokens are attached. */
    private fun readValue(reader: CardanoCborReader): Pair<Long, Boolean> {
        if (reader.peekMajorType() == CardanoCbor.MAJOR_UINT) return reader.readUInt() to false
        if (reader.readArraySize() != 2) {
            throw SwapKitCardanoSignerException("Cardano output value is malformed")
        }
        val lovelace = reader.readUInt()
        reader.skip()
        return lovelace to true
    }

    /** `0x61 ‖ blake2b-224(vkey)`, the mainnet enterprise address Vultisig derives for Cardano. */
    private fun vaultEnterpriseAddress(): ByteArray {
        val publicKey = vaultHexPublicKey.hexToByteArray()
        if (publicKey.size != PUBLIC_KEY_LENGTH) {
            throw SwapKitCardanoSignerException("Cardano vault key must be $PUBLIC_KEY_LENGTH bytes")
        }
        return byteArrayOf(ENTERPRISE_MAINNET_HEADER) + CardanoCbor.blake2b224(publicKey)
    }

    private class Output(
        val address: ByteArray,
        val lovelace: Long,
        val hasAssets: Boolean,
        val hasExtras: Boolean,
    )

    /**
     * CBOR byte-string length prefix for the 32-byte vkey / 64-byte sig, matching iOS'
     * `CardanoSignedTxBuilder.cborBytes` (and the native send path).
     */
    private fun cborBytes(data: ByteArray): ByteArray {
        val length = data.size
        val header =
            when {
                length < 24 -> byteArrayOf((0x40 or length).toByte())
                length < 256 -> byteArrayOf(0x58.toByte(), length.toByte())
                else ->
                    byteArrayOf(
                        0x59.toByte(),
                        ((length shr 8) and 0xFF).toByte(),
                        (length and 0xFF).toByte(),
                    )
            }
        return header + data
    }

    private companion object {
        private const val PUBLIC_KEY_LENGTH = 32
        private const val SIGNATURE_LENGTH = 64

        private const val BODY_OUTPUTS = 1L
        private const val BODY_FEE = 2L
        private const val OUTPUT_ADDRESS = 0L
        private const val OUTPUT_VALUE = 1L

        /**
         * Body fields a plain payment may carry: inputs (0), ttl (3), auxiliary-data hash (7),
         * validity start (8) and network id (15). Outputs (1) and fee (2) are checked separately.
         */
        private val PASSIVE_BODY_KEYS = setOf(0L, 3L, 7L, 8L, 15L)

        /**
         * A plain Cardano payment's fee is `a + b·size`. At mainnet's current parameters (0.155381
         * ADA + 44 lovelace/byte) even a maximum-size 16 KiB transaction costs about 0.88 ADA.
         */
        private const val MAX_FEE_LOVELACE = 2_000_000L

        private const val ENTERPRISE_MAINNET_HEADER = 0x61.toByte()
    }
}
