package com.vultisig.wallet.data.blockchain.cosmos.qbtc.claim

import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/**
 * The QBTC claim message and the digest the vault's Bitcoin key signs over it. Mirrors
 * `vultisig-sdk/.../claim/computeClaimHashes.ts` (vultisig-sdk#2604); the chain rebuilds the same
 * text from on-chain data (`ClaimMessageText` in `x/qbtc/zk/message.go`, btcq-org/qbtc#210), so
 * every field must match byte for byte.
 */
internal object QbtcClaimMessage {

    /** Must match `ClaimMessageVersion` on the chain. */
    private const val VERSION = "qbtc-claim-v1"

    private const val BITCOIN_SIGNED_MESSAGE_MAGIC = "Bitcoin Signed Message:\n"

    /**
     * `qbtc-claim-v1|<chain-id>|<bitcoin address>|<qbtc address>`, where [qbtcAddress] is the
     * destination (the claimer, as no receiver is set).
     */
    fun text(chainId: String, bitcoinAddress: String, qbtcAddress: String): String =
        listOf(VERSION, chainId, bitcoinAddress, qbtcAddress).joinToString("|")

    /**
     * The 32-byte digest a claim signature covers: the BIP-137 digest of [text]. Both the
     * initiating device and a co-signer derive the inputs from their own vault, so they sign the
     * same value and neither signs anything carried on the wire.
     *
     * @throws UnsupportedBtcAddressException unless [bitcoinAddress] is P2PKH or P2WPKH, the only
     *   types whose Hash160 the chain recovers from the signing key.
     */
    fun digest(chainId: String, bitcoinAddress: String, qbtcAddress: String): ByteArray {
        val type = BtcAddressType.detect(bitcoinAddress)
        if (!type.isClaimable) {
            throw UnsupportedBtcAddressException(
                "QBTC claims support P2PKH and P2WPKH addresses only, got $type"
            )
        }
        return bitcoinSignedMessageDigest(text(chainId, bitcoinAddress, qbtcAddress))
    }

    /**
     * The digest a Bitcoin wallet's "Sign message" signs for [text]:
     * `SHA256d(varstr("Bitcoin Signed Message:\n") ‖ varstr(UTF-8 text))`.
     */
    fun bitcoinSignedMessageDigest(text: String): ByteArray {
        val preimage =
            ByteArrayOutputStream().apply {
                writeVarString(BITCOIN_SIGNED_MESSAGE_MAGIC.toByteArray(Charsets.UTF_8))
                writeVarString(text.toByteArray(Charsets.UTF_8))
            }
        return sha256(sha256(preimage.toByteArray()))
    }

    private fun ByteArrayOutputStream.writeVarString(bytes: ByteArray) {
        val length = bytes.size
        when {
            length < 0xfd -> write(length)
            length <= 0xffff -> {
                write(0xfd)
                write(length and 0xff)
                write(length ushr 8)
            }
            else -> throw IllegalArgumentException("Bitcoin signed message too long: $length bytes")
        }
        write(bytes)
    }

    private fun sha256(data: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(data)
}
