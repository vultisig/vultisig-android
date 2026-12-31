package com.vultisig.wallet.data.blockchain.cosmos.qbtc.claim

import com.vultisig.wallet.data.blockchain.cosmos.qbtc.QbtcNetworkConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class QbtcProofModelsTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `ClaimProofRequest serializes to the snake_case wire contract`() {
        val request =
            ClaimProofRequest.create(
                signature =
                    QbtcClaimBtcRoundResult(rHex = "01", sHex = "02", recoveryIdHex = "00"),
                bitcoinAddress = "1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2",
                utxos = listOf(ClaimableUtxo(txid = "aa".repeat(32), vout = 0, amount = 60_000)),
                claimerAddress = "qbtc1abc",
                chainId = QbtcNetworkConfig.CHAIN_ID,
            )
        val encoded = json.encodeToString(ClaimProofRequest.serializer(), request)
        val decoded = json.parseToJsonElement(encoded).jsonObject

        assertEquals(
            setOf(
                "signature",
                "bitcoin_address",
                "utxos",
                "claimer_address",
                "chain_id",
                "broadcast",
            ),
            decoded.keys,
        )
        // Header 31 (P2PKH, recid 0), then r and s left-padded to 32 bytes each.
        assertEquals(
            "HwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAI=",
            request.signature,
        )
        assertEquals("1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2", request.bitcoinAddress)
        assertTrue(request.broadcast)
        assertEquals(QbtcNetworkConfig.CHAIN_ID, request.chainId)
        assertEquals(listOf(ClaimProofUtxoRef("aa".repeat(32), 0)), request.utxos)
    }

    @Test
    fun `ClaimProofResponse decodes the echoed claim`() {
        val body =
            """
            {
              "proof": "ff00",
              "pub_key_hash_sha256": "${"ee".repeat(32)}",
              "message_text": "qbtc-claim-v1|qbtc|1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2|qbtc1abc",
              "bitcoin_address": "1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2",
              "claimer_address": "qbtc1abc",
              "utxos": [{"txid": "${"aa".repeat(32)}"}],
              "tx_hash": "${"ab".repeat(32)}"
            }
            """
                .trimIndent()
        val response = json.decodeFromString(ClaimProofResponse.serializer(), body)
        assertEquals(
            "qbtc-claim-v1|qbtc|1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2|qbtc1abc",
            response.messageText,
        )
        assertEquals("1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2", response.bitcoinAddress)
        assertEquals("qbtc1abc", response.claimerAddress)
        assertNull(response.receiverAddress)
        assertEquals("ab".repeat(32), response.txHash)
    }

    @Test
    fun `ClaimProofResponse accepts a tx_hash-only broadcast answer`() {
        val response =
            json.decodeFromString(
                ClaimProofResponse.serializer(),
                """{"tx_hash":"${"ab".repeat(32)}"}""",
            )
        assertEquals("ab".repeat(32), response.txHash)
        assertNull(response.messageText)
        assertNull(response.bitcoinAddress)
        assertNull(response.claimerAddress)
    }

    @Test
    fun `ProofServiceHealth is healthy only when status and setup agree`() {
        assertTrue(ProofServiceHealth(status = "healthy", setupLoaded = true).isHealthy)
        assertFalse(ProofServiceHealth(status = "degraded", setupLoaded = true).isHealthy)
        assertFalse(ProofServiceHealth(status = "healthy", setupLoaded = false).isHealthy)
    }
}
