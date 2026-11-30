package com.vultisig.wallet.data.blockchain.cosmos.qbtc.claim

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/**
 * Pins [QbtcClaimMessage] against vultisig-sdk#2604 `computeClaimHashes.test.ts`. The digests were
 * computed independently of this code, and the Bitcoin Core digest recovers that vector's signer.
 */
class QbtcClaimMessageTest {

    private val chainId = "qbtc-1"
    private val bitcoinAddress = "bc1qatknmeca5p0fy5decdj5704hf7prt47e0e7e9n"
    private val qbtcAddress = "qbtc1qqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqpz7s0q"

    @Test
    fun `the claim text joins version, chain id, Bitcoin address and destination`() {
        assertEquals(
            "qbtc-claim-v1|qbtc-1|bc1qexample|qbtc1dest",
            QbtcClaimMessage.text("qbtc-1", "bc1qexample", "qbtc1dest"),
        )
    }

    @Test
    fun `the digest matches Bitcoin Core's signmessage digest`() {
        // Bitcoin Core test/functional/rpc_signmessagewithprivkey.py, also pinned by
        // btcq-org/qbtc x/qbtc/zk/testdata/bip137_vectors.json.
        assertEquals(
            "0fcc896d51b842ea407bb1ec0eeb6d0ba46d1109037821a8f6c2737767ab1a1c",
            QbtcClaimMessage.bitcoinSignedMessageDigest("This is just a test message")
                .toHexString(),
        )
    }

    @ParameterizedTest
    @CsvSource(
        "0, 80e795d4a4caadd7047af389d9f7f220562feb6196032e2131e10563352c4bcc",
        "252, 4fd331b1e0976fe18ab0c07291658a145348566470925ac3b47568e4d01b5ee5",
        "253, fd004912e3def0dcafc8ac1ac391c296b945f9eba52adb9b39b7f88d7f3b67d1",
        "300, cfaa374801123c07586b32d81c6a355bb6c2b2fe3c0564c8a91c0edbc6bafdc3",
    )
    fun `the length prefix switches to three bytes past 252`(length: Int, expected: String) {
        assertEquals(
            expected,
            QbtcClaimMessage.bitcoinSignedMessageDigest("x".repeat(length)).toHexString(),
        )
    }

    @Test
    fun `the claim digest is the BIP-137 digest of the claim text`() {
        assertEquals(
            "be1283b67da358e9439214e3aff4da3f80e5c0e64a80b33dddbd10deadd77aa1",
            QbtcClaimMessage.digest(chainId, bitcoinAddress, qbtcAddress).toHexString(),
        )
    }

    @Test
    fun `a P2PKH address is claimable`() {
        assertEquals(
            32,
            QbtcClaimMessage.digest(chainId, "1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2", qbtcAddress).size,
        )
    }

    @Test
    fun `the digest binds the chain id, the Bitcoin address and the destination`() {
        val digest = QbtcClaimMessage.digest(chainId, bitcoinAddress, qbtcAddress).toHexString()

        listOf(
                QbtcClaimMessage.digest("other-chain-1", bitcoinAddress, qbtcAddress),
                QbtcClaimMessage.digest(chainId, "1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2", qbtcAddress),
                QbtcClaimMessage.digest(chainId, bitcoinAddress, "qbtc1attacker"),
            )
            .forEach { assertNotEquals(digest, it.toHexString()) }
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "3J98t1WpEZ73CNmQviecrnyiWrnqRhWNLy",
                "bc1qrp33g0q5c5txsp9arysrx4k6zdkfs4nce4xj0gdcccefvpysxf3qccfmv3",
                "bc1p5d7rjq7g6rdk2yhzks9smlaqtedr4dekq08ge8ztwac72sfr9rusxg3297",
            ]
    )
    fun `P2SH-P2WPKH, P2WSH and P2TR addresses are refused`(address: String) {
        assertThrows<UnsupportedBtcAddressException> {
            QbtcClaimMessage.digest(chainId, address, qbtcAddress)
        }
    }
}
