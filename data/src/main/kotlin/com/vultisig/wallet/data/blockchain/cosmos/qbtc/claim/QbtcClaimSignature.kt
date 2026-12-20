package com.vultisig.wallet.data.blockchain.cosmos.qbtc.claim

import java.math.BigInteger
import java.util.Base64

/**
 * Encodes the vault's ECDSA signature over the claim digest as the 65-byte BIP-137 compact
 * signature the proof service takes: `header ‖ r(32) ‖ s(32)`, base64. The header is `31 + recid`
 * for P2PKH and `39 + recid` for P2WPKH (a compressed key). Mirrors vultisig-windows#5236
 * `encodeClaimSignature`.
 */
internal object QbtcClaimSignature {

    private const val P2PKH_HEADER_BASE = 31
    private const val P2WPKH_HEADER_BASE = 39
    private const val SCALAR_BYTES = 32

    private val SECP256K1_ORDER =
        BigInteger("fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141", 16)

    /**
     * @param rHex the signature's `r`, hex, at most 32 bytes.
     * @param sHex the signature's `s`, hex, at most 32 bytes.
     * @param recoveryIdHex the recovery id (0-3) as the keysign reports it, e.g. `"01"`.
     * @param bitcoinAddress the claimed address, which picks the header base.
     */
    fun encode(
        rHex: String,
        sHex: String,
        recoveryIdHex: String,
        bitcoinAddress: String,
    ): String {
        val headerBase =
            when (val type = BtcAddressType.detect(bitcoinAddress)) {
                BtcAddressType.P2PKH -> P2PKH_HEADER_BASE
                BtcAddressType.P2WPKH -> P2WPKH_HEADER_BASE
                else ->
                    throw UnsupportedBtcAddressException(
                        "QBTC claims support P2PKH and P2WPKH addresses only, got $type"
                    )
            }
        val recoveryId =
            recoveryIdHex.takeIf { it.length in 1..2 }?.toIntOrNull(16)?.takeIf { it in 0..3 }
                ?: throw IllegalArgumentException("Invalid claim signature recovery id")

        val signature = ByteArray(1 + 2 * SCALAR_BYTES)
        signature[0] = (headerBase + recoveryId).toByte()
        scalar(rHex).copyInto(signature, destinationOffset = 1)
        scalar(sHex).copyInto(signature, destinationOffset = 1 + SCALAR_BYTES)
        return Base64.getEncoder().encodeToString(signature)
    }

    /** A scalar in `[1, n)`, left-padded to 32 bytes. */
    private fun scalar(hex: String): ByteArray {
        require(hex.length in 1..2 * SCALAR_BYTES && hex.all { it.isHexDigitChar() }) {
            "Invalid claim signature scalar"
        }
        val value = BigInteger(hex, 16)
        require(value.signum() > 0 && value < SECP256K1_ORDER) { "Invalid claim signature scalar" }
        return hex.padStart(2 * SCALAR_BYTES, '0').hexToByteArray()
    }

    private fun Char.isHexDigitChar(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
}
