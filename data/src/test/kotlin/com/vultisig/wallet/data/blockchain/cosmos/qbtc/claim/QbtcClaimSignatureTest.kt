package com.vultisig.wallet.data.blockchain.cosmos.qbtc.claim

import java.util.Base64
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class QbtcClaimSignatureTest {

    // Bitcoin Core's signmessagewithprivkey vector: a compressed-key P2PKH signature, header 32.
    private val coreR = "d6d59d6e1ee8f7919acbf6420bbc36ea29beb56391cc686feb17f0e7191b4480"
    private val coreS = "2e15b26d48f330b3dd02c5c8e3a61919bd0a4134628bec16210cd1a46fd4f92d"
    private val p2pkh = "1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2"
    private val p2wpkh = "bc1qatknmeca5p0fy5decdj5704hf7prt47e0e7e9n"

    @Test
    fun `a P2PKH signature reproduces Bitcoin Core's compact encoding`() {
        assertEquals(
            "INbVnW4e6PeRmsv2Qgu8NuopvrVjkcxob+sX8OcZG0SALhWybUjzMLPdAsXI46YZGb0KQTRii+wWIQzRpG/U+S0=",
            QbtcClaimSignature.encode(coreR, coreS, recoveryIdHex = "01", bitcoinAddress = p2pkh),
        )
    }

    @Test
    fun `a P2WPKH signature uses header 39 plus the recovery id`() {
        val signature =
            Base64.getDecoder()
                .decode(QbtcClaimSignature.encode(coreR, coreS, "01", bitcoinAddress = p2wpkh))

        assertEquals(65, signature.size)
        assertEquals(40, signature[0].toInt())
    }

    @Test
    fun `short scalars are left-padded to 32 bytes`() {
        assertEquals(
            "HwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAI=",
            QbtcClaimSignature.encode("1", "02", recoveryIdHex = "00", bitcoinAddress = p2pkh),
        )
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "04", "zz", "001"])
    fun `a recovery id outside 0-3 is refused`(recoveryId: String) {
        assertThrows<IllegalArgumentException> {
            QbtcClaimSignature.encode(coreR, coreS, recoveryId, p2wpkh)
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "",
                "00",
                // The curve order n itself, and a 33-byte value.
                "fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141",
                "01d6d59d6e1ee8f7919acbf6420bbc36ea29beb56391cc686feb17f0e7191b4480",
                "-1",
            ]
    )
    fun `a scalar outside 1 to n-1 is refused`(scalar: String) {
        assertThrows<IllegalArgumentException> {
            QbtcClaimSignature.encode(scalar, coreS, "01", p2wpkh)
        }
        assertThrows<IllegalArgumentException> {
            QbtcClaimSignature.encode(coreR, scalar, "01", p2wpkh)
        }
    }

    @Test
    fun `an unclaimable address type is refused`() {
        assertThrows<UnsupportedBtcAddressException> {
            QbtcClaimSignature.encode(coreR, coreS, "01", "3J98t1WpEZ73CNmQviecrnyiWrnqRhWNLy")
        }
    }
}
