package com.vultisig.wallet.data.blockchain.cosmos.qbtc.claim

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class QbtcClaimChainServiceTest {

    private val jsonHeaders =
        headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())

    private fun client(handler: (path: String) -> Pair<HttpStatusCode, String>): HttpClient =
        HttpClient(
            MockEngine { request ->
                val (status, body) = handler(request.url.encodedPath)
                respond(content = body, status = status, headers = jsonHeaders)
            }
        ) {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        }

    private fun utxoBody(txid: String, entitled: String, blockHeight: String? = null) =
        if (blockHeight == null) """{"utxo":{"txid":"$txid","entitled_amount":"$entitled"}}"""
        else
            """{"utxo":{"txid":"$txid","entitled_amount":"$entitled",""" +
                """"block_height":"$blockHeight"}}"""

    @Test
    fun `isClaimWithProofDisabled parses the param value`() = runTest {
        val disabled =
            QbtcClaimChainServiceImpl(
                    client {
                        HttpStatusCode.OK to
                            """{"param":{"key":"ClaimWithProofDisabled","value":"1"}}"""
                    }
                )
                .isClaimWithProofDisabled()
        assertTrue(disabled)

        val enabled =
            QbtcClaimChainServiceImpl(
                    client {
                        HttpStatusCode.OK to
                            """{"param":{"key":"ClaimWithProofDisabled","value":"0"}}"""
                    }
                )
                .isClaimWithProofDisabled()
        assertFalse(enabled)
    }

    @Test
    fun `getMinUtxoConfirmationBlocks reads the chain param`() = runTest {
        var requestedPath = ""
        val value =
            QbtcClaimChainServiceImpl(
                    client { path ->
                        requestedPath = path
                        HttpStatusCode.OK to
                            """{"param":{"key":"MinUtxoConfirmationBlocks","value":"72"}}"""
                    }
                )
                .getMinUtxoConfirmationBlocks()
        assertEquals(72L, value)
        assertTrue(requestedPath.endsWith("/qbtc/v1/params/MinUtxoConfirmationBlocks"))
    }

    @Test
    fun `getLastProcessedBlock parses the string height`() = runTest {
        var requestedPath = ""
        val height =
            QbtcClaimChainServiceImpl(
                    client { path ->
                        requestedPath = path
                        HttpStatusCode.OK to """{"height":"981042"}"""
                    }
                )
                .getLastProcessedBlock()
        assertEquals(981_042L, height)
        assertTrue(requestedPath.endsWith("/qbtc/v1/last_processed_block"))
    }

    @Test
    fun `an omitted block_height reads as a genesis-snapshot UTXO`() = runTest {
        val utxo = ClaimableUtxo(txid = "aa".repeat(32), vout = 0, amount = 1_000)
        val statuses =
            QbtcClaimChainServiceImpl(
                    client { HttpStatusCode.OK to utxoBody(utxo.txid, "1000") }
                )
                .getUtxoStatuses(listOf(utxo))
        assertEquals(listOf(QbtcUtxoStatus.Claimable(entitledAmount = 1_000, blockHeight = 0)), statuses)
    }

    @Test
    fun `getUtxoStatuses maps each chain answer in input order`() =
        runTest {
            val claimableTxid = "aa".repeat(32)
            val claimedTxid = "bb".repeat(32)
            val notIndexedTxid = "cc".repeat(32)
            val transientTxid = "dd".repeat(32)
            val negativeTxid = "ee".repeat(32)

            val claimable =
                ClaimableUtxo(txid = claimableTxid, vout = 0, amount = 500_000) // chain says 400k
            val claimed =
                ClaimableUtxo(txid = claimedTxid, vout = 1, amount = 300_000) // entitled 0
            val notIndexed = ClaimableUtxo(txid = notIndexedTxid, vout = 2, amount = 200_000) // 404
            val transient =
                ClaimableUtxo(txid = transientTxid, vout = 3, amount = 100_000) // 500 → keep
            val negative =
                ClaimableUtxo(txid = negativeTxid, vout = 4, amount = 50_000) // entitled -1 → drop

            val service =
                QbtcClaimChainServiceImpl(
                    client { path ->
                        when {
                            path.contains(claimableTxid) ->
                                HttpStatusCode.OK to utxoBody(claimableTxid, "400000", "950000")
                            path.contains(claimedTxid) ->
                                HttpStatusCode.OK to utxoBody(claimedTxid, "0")
                            path.contains(notIndexedTxid) -> HttpStatusCode.NotFound to ""
                            path.contains(negativeTxid) ->
                                HttpStatusCode.OK to utxoBody(negativeTxid, "-1")
                            else -> HttpStatusCode.InternalServerError to "boom"
                        }
                    }
                )

            val result =
                service.getUtxoStatuses(listOf(claimable, claimed, notIndexed, transient, negative))

            // A non-positive entitlement is never claimable; a transient failure is null.
            assertEquals(
                listOf(
                    QbtcUtxoStatus.Claimable(entitledAmount = 400_000, blockHeight = 950_000),
                    QbtcUtxoStatus.Claimed,
                    QbtcUtxoStatus.NotIndexed,
                    null,
                    QbtcUtxoStatus.Claimed,
                ),
                result,
            )
        }

    @Test
    fun `getUtxoStatuses reads a key-not-found 500 as not indexed`() = runTest {
        val unregistered = ClaimableUtxo(txid = "aa".repeat(32), vout = 1, amount = 365)
        val otherOutpoint = ClaimableUtxo(txid = "bb".repeat(32), vout = 0, amount = 3716)

        val service =
            QbtcClaimChainServiceImpl(
                client { path ->
                    // The second UTXO gets a not-found error for a different outpoint, which is
                    // not an answer about it, so it still fails open.
                    val txid = if (path.contains(unregistered.txid)) unregistered.txid else "cc"
                    HttpStatusCode.InternalServerError to
                        """{"code":2,"message":"codespace sdk code 22: key not found: """ +
                            """UTXO not found: txid=$txid vout=1","details":[]}"""
                }
            )

        assertEquals(
            listOf(QbtcUtxoStatus.NotIndexed, null),
            service.getUtxoStatuses(listOf(unregistered, otherOutpoint)),
        )
    }
}
