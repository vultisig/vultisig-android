package com.vultisig.wallet.data.api

import com.vultisig.wallet.data.utils.NetworkException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.TestTimeSource
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class ZcashApiTest {

    private val jsonHeaders =
        headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())

    @Test
    fun `getConsensusBranchIdHex reverses the big-endian nextblock to little-endian hex`() =
        runBlocking {
            val api =
                zcashApi(
                    MockEngine {
                        respond(
                            content =
                                """
                                {"jsonrpc":"1.0","result":{"chain":"main","blocks":3373922,
                                "consensus":{"chaintip":"5437f330","nextblock":"5437f330"}},"id":"1"}
                                """
                                    .trimIndent(),
                            status = HttpStatusCode.OK,
                            headers = jsonHeaders,
                        )
                    }
                )

            assertEquals("30f33754", api.getConsensusBranchIdHex())
        }

    @Test
    fun `getConsensusBranchIdHex returns null when consensus block is missing`() = runBlocking {
        val api =
            zcashApi(
                MockEngine {
                    respond(
                        content = """{"jsonrpc":"1.0","result":{"chain":"main"},"id":"1"}""",
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders,
                    )
                }
            )

        assertNull(api.getConsensusBranchIdHex())
    }

    @Test
    fun `getConsensusBranchIdHex returns null on a malformed branch id`() = runBlocking {
        val api =
            zcashApi(
                MockEngine {
                    respond(
                        content = """{"result":{"consensus":{"nextblock":"not-hex!"}},"id":"1"}""",
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders,
                    )
                }
            )

        assertNull(api.getConsensusBranchIdHex())
    }

    @Test
    fun `getConsensusBranchIdHex returns null on a server error instead of throwing`() =
        runBlocking {
            val api =
                zcashApi(
                    MockEngine {
                        respond(content = "", status = HttpStatusCode.InternalServerError)
                    }
                )

            assertNull(api.getConsensusBranchIdHex())
        }

    @Test
    fun `getConsensusBranchIdHex posts to the vultisig zcash proxy`() = runBlocking {
        lateinit var requestedUrl: String
        val api =
            zcashApi(
                MockEngine { request ->
                    requestedUrl = request.url.toString()
                    respond(
                        content = """{"result":{"consensus":{"nextblock":"5437f330"}},"id":"1"}""",
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders,
                    )
                }
            )

        api.getConsensusBranchIdHex()
        assertEquals("https://api.vultisig.com/zcash/", requestedUrl)
    }

    @Test
    fun `getConsensusBranchIdHex caches a successful fetch and skips the second request`() =
        runBlocking {
            var calls = 0
            val api =
                zcashApi(
                    MockEngine {
                        calls++
                        respond(
                            content =
                                """{"result":{"consensus":{"nextblock":"5437f330"}},"id":"1"}""",
                            status = HttpStatusCode.OK,
                            headers = jsonHeaders,
                        )
                    }
                )

            assertEquals("30f33754", api.getConsensusBranchIdHex())
            assertEquals("30f33754", api.getConsensusBranchIdHex())
            assertEquals(1, calls)
        }

    @Test
    fun `getConsensusBranchIdHex does not cache a failure and retries on the next call`() =
        runBlocking {
            var calls = 0
            val api =
                zcashApi(
                    MockEngine {
                        calls++
                        if (calls == 1) {
                            respond(content = "", status = HttpStatusCode.InternalServerError)
                        } else {
                            respond(
                                content =
                                    """{"result":{"consensus":{"nextblock":"5437f330"}},"id":"1"}""",
                                status = HttpStatusCode.OK,
                                headers = jsonHeaders,
                            )
                        }
                    }
                )

            assertNull(api.getConsensusBranchIdHex())
            assertEquals("30f33754", api.getConsensusBranchIdHex())
            assertEquals(2, calls)
        }

    private val outpoints = listOf("aa" to 0, "bb" to 3)

    private fun replyingWith(body: String, onRequest: (String) -> Unit = {}): ZcashApi =
        zcashApi(
            MockEngine { request ->
                onRequest(String(request.body.toByteArray()))
                respond(content = body, status = HttpStatusCode.OK, headers = jsonHeaders)
            }
        )

    @Test
    fun `getUnspentOutpoints sends one gettxout per outpoint with ids by position`() = runTest {
        lateinit var sent: String
        val api =
            replyingWith(
                """[{"result":null,"id":0},{"result":{"value":1.5},"id":1}]""",
                onRequest = { sent = it },
            )

        api.getUnspentOutpoints(outpoints)

        Json.parseToJsonElement(sent) shouldBe
            Json.parseToJsonElement(
                """
                [{"jsonrpc":"1.0","id":0,"method":"gettxout","params":["aa",0]},
                 {"jsonrpc":"1.0","id":1,"method":"gettxout","params":["bb",3]}]
                """
            )
    }

    @Test
    fun `getUnspentOutpoints keeps object results and drops null results`() = runTest {
        val api =
            replyingWith(
                """[{"jsonrpc":"1.0","result":null,"id":0},
                {"jsonrpc":"1.0","result":{"bestblock":"00","confirmations":41046,
                "value":0.59414188,"scriptPubKey":{"hex":"76a9"}},"id":1}]"""
            )

        api.getUnspentOutpoints(outpoints) shouldBe setOf("bb" to 3)
    }

    @Test
    fun `getUnspentOutpoints matches out-of-order replies by id`() = runTest {
        val api = replyingWith("""[{"result":{"value":1.0},"id":1},{"result":null,"id":0}]""")

        api.getUnspentOutpoints(outpoints) shouldBe setOf("bb" to 3)
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                """[{"result":{"value":1.0},"id":0}]""",
                """[{"result":{"value":1.0},"id":0},{"result":null,"id":0}]""",
                """[{"result":null,"id":0},{"result":null,"id":1},{"result":{"value":1.0},"id":0}]""",
                """[{"result":{"value":1.0},"id":0},{"result":null,"id":2}]""",
                """[{"result":null,"id":0},{"result":null,"id":1},{"result":{"value":1.0},"id":2}]""",
                """[{"result":{"value":1.0},"id":0},{"result":null}]""",
                """[{"result":null,"id":0},{"result":null,"error":{"code":-8,"message":"bad"},"id":1}]""",
            ]
    )
    fun `getUnspentOutpoints throws on a missing, duplicate, unknown or failed reply`(
        body: String
    ) {
        shouldThrow<IllegalStateException> {
            runBlocking { replyingWith(body).getUnspentOutpoints(outpoints) }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["false", "[]", "{}", "\"x\""])
    fun `getUnspentOutpoints throws on a non-object result`(result: String) {
        shouldThrow<NetworkException> {
            runBlocking {
                replyingWith("""[{"result":null,"id":0},{"result":$result,"id":1}]""")
                    .getUnspentOutpoints(outpoints)
            }
        }
    }

    @Test
    fun `getUnspentOutpoints throws on a reply without a result instead of reading it spent`() {
        shouldThrow<NetworkException> {
            runBlocking {
                replyingWith("""[{"result":null,"id":0},{"id":1}]""").getUnspentOutpoints(outpoints)
            }
        }
    }

    @Test
    fun `getUnspentOutpoints throws on a server error`() {
        val api =
            zcashApi(MockEngine { respond(content = "", status = HttpStatusCode.BadGateway) })

        shouldThrow<NetworkException> { runBlocking { api.getUnspentOutpoints(outpoints) } }
    }

    private fun zcashApi(engine: MockEngine): ZcashApi =
        ZcashApiImpl(
            HttpClient(engine) {
                install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            },
            TestTimeSource(),
        )
}
