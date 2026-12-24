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
import java.util.Base64
import kotlin.test.assertFailsWith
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

    private fun utxoBody(txid: String, entitled: String) =
        """{"utxo":{"txid":"$txid","entitled_amount":"$entitled"}}"""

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
    fun `snapshot is ready when there is no snapshot or no next chunk hash`() = runTest {
        val count = ByteArray(Long.SIZE_BYTES).also { it[7] = 248.toByte() }
        assertTrue(snapshotService(count = null, nextHash = null).isGenesisSnapshotLoaded())
        assertTrue(snapshotService(count = count, nextHash = null).isGenesisSnapshotLoaded())
    }

    @Test
    fun `snapshot is loading when the next chunk hash exists`() = runTest {
        val count = ByteArray(Long.SIZE_BYTES).also { it[7] = 248.toByte() }
        assertFalse(snapshotService(count, ByteArray(32) { 1 }).isGenesisSnapshotLoaded())
    }

    @Test
    fun `snapshot query rejects malformed count and ABCI errors`() = runTest {
        assertFailsWith<IllegalStateException> {
            snapshotService(count = byteArrayOf(1), nextHash = null).isGenesisSnapshotLoaded()
        }
        assertFailsWith<IllegalStateException> {
            snapshotService(count = null, nextHash = null, code = 2).isGenesisSnapshotLoaded()
        }
    }

    private fun snapshotService(
        count: ByteArray?,
        nextHash: ByteArray?,
        code: Int = 0,
    ): QbtcClaimChainServiceImpl {
        val client =
            HttpClient(
                MockEngine { request ->
                    assertTrue(
                        request.url.encodedPath.endsWith(
                            "/cosmos/base/tendermint/v1beta1/abci_query"
                        )
                    )
                    assertEquals("/store/qbtc/key", request.url.parameters["path"])
                    val key = Base64.getDecoder().decode(request.url.parameters["data"])
                    val value =
                        if (key.contentEquals("genesis_chunks_loaded".encodeToByteArray())) {
                            count
                        } else {
                            assertTrue(
                                key.contentEquals(
                                    "genesis_chunk_hashes".encodeToByteArray() +
                                        (count ?: ByteArray(Long.SIZE_BYTES))
                                )
                            )
                            nextHash
                        }
                    val encoded = value?.let { Base64.getEncoder().encodeToString(it) }.orEmpty()
                    respond("""{"code":$code,"value":"$encoded"}""", headers = jsonHeaders)
                }
            ) {
                install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            }
        return QbtcClaimChainServiceImpl(client)
    }

    @Test
    fun `filterClaimable rewrites amounts, drops claimed and not-indexed, and fails open`() =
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
                                HttpStatusCode.OK to utxoBody(claimableTxid, "400000")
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
                service.filterClaimable(listOf(claimable, claimed, notIndexed, transient, negative))

            // Input order preserved; claimed + not-indexed + non-positive dropped; claimable amount
            // rewritten; transient failure keeps the UTXO at its original amount.
            assertEquals(listOf(claimable.copy(amount = 400_000), transient), result)
        }
}
