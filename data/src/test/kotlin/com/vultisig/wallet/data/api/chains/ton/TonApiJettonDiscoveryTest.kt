package com.vultisig.wallet.data.api.chains.ton

import com.vultisig.wallet.data.testutils.MockHttpClient
import com.vultisig.wallet.data.utils.NetworkException
import io.ktor.http.HttpStatusCode
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

internal class TonApiJettonDiscoveryTest {

    @Test
    fun `account listing decodes verified jettons and scaled UI metadata in one request`() =
        runTest {
            val capture = MockHttpClient.RequestCapture()
            val entries =
                listOf(
                    holding(1),
                    holding(2, decimals = "{}"),
                    holding(3, extra = ""","scaled_ui":{"numerator":"2","denominator":"1"}"""),
                )
            val api =
                TonApiImpl(
                    MockHttpClient.capturingRequestSequence(
                        capture,
                        HttpStatusCode.OK to page(entries),
                    )
                )

            val holdings = api.getAccountJettons(OWNER)

            assertEquals("/v2/accounts/$OWNER/jettons", capture.lastPath)
            assertEquals(listOf("limit=1000"), capture.queries)
            assertEquals(3, holdings.size)
            val first = holdings.first()
            assertEquals("0:wallet1", first.walletAddress.address)
            assertEquals("25000000", first.balance)
            assertEquals("TOKEN1", first.jetton.ticker)
            assertEquals(8, first.jetton.rawUnitDecimals)
            assertTrue(first.jetton.isWhitelisted)
            assertNull(holdings[1].jetton.rawUnitDecimals)
            assertTrue(holdings[2].jetton.usesScaledUi)
        }

    @Test
    fun `a full page fetches the next 1000 holdings`() = runTest {
        val capture = MockHttpClient.RequestCapture()
        val api =
            TonApiImpl(
                MockHttpClient.capturingRequestSequence(
                    capture,
                    HttpStatusCode.OK to page(List(1000) { holding(it) }),
                    HttpStatusCode.OK to page(listOf(holding(1000))),
                )
            )

        val holdings = api.getAccountJettons(OWNER)

        assertEquals(listOf("limit=1000", "limit=1000&offset=1000"), capture.queries)
        assertEquals(1001, holdings.size)
        assertEquals("0:master1000", holdings.last().jetton.address)
    }

    @Test
    fun `single holding looks up the owner's wallet for the requested master`() = runTest {
        val capture = MockHttpClient.RequestCapture()
        val api =
            TonApiImpl(
                MockHttpClient.capturingRequestSequence(capture, HttpStatusCode.OK to holding(1))
            )

        val holding = api.getAccountJetton(OWNER, "EQ_master")

        assertEquals("/v2/accounts/$OWNER/jettons/EQ_master", capture.lastPath)
        assertEquals("TOKEN1", holding?.jetton?.ticker)
    }

    @Test
    fun `an unindexed holding returns null and rate limit failures propagate`() = runTest {
        val missing = TonApiImpl(MockHttpClient.respondingWith(HttpStatusCode.NotFound, "{}"))
        val limited =
            TonApiImpl(MockHttpClient.respondingWith(HttpStatusCode.TooManyRequests, "{}"))

        assertNull(missing.getAccountJetton(OWNER, "EQ_missing"))
        val error = assertFailsWith<NetworkException> { limited.getAccountJettons(OWNER) }
        assertEquals(429, error.httpStatusCode)
    }

    @Test
    fun `TON Center metadata with an object decimals is unknown instead of failing`() = runTest {
        val api =
            TonApiImpl(
                MockHttpClient.respondingWith(
                    HttpStatusCode.OK,
                    """{"jetton_masters":[{"address":"0:m","jetton_content":{"uri":"https://x"}}],""" +
                        """"metadata":{"0:m":{"token_info":[{"valid":true,"symbol":"ODD",""" +
                        """"extra":{"decimals":{"value":"9"}}}]}}}""",
                )
            )

        assertNull(api.getJettonMetadata("0:m"))
    }

    private fun page(entries: List<String>) = """{"balances":[${entries.joinToString(",")}]}"""

    private fun holding(index: Int, decimals: String = "8", extra: String = "") =
        """{"balance":"25000000","wallet_address":{"address":"0:wallet$index"},"jetton":""" +
            """{"address":"0:master$index","symbol":"TOKEN$index","decimals":$decimals,"verification":"whitelist"$extra}}"""

    private companion object {
        const val OWNER = "UQD6I8TsONciAWiRHNiYSfZMzhBTRrbK4jW1Emc3UqjWhWuB"
    }
}
