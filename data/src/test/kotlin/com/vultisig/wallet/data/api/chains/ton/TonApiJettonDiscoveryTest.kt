package com.vultisig.wallet.data.api.chains.ton

import com.vultisig.wallet.data.testutils.MockHttpClient
import com.vultisig.wallet.data.utils.NetworkException
import io.ktor.http.HttpStatusCode
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

import org.junit.jupiter.api.Test

internal class TonApiJettonDiscoveryTest {

    @Test
    fun `owner listing pages until a short page and merges the pages`() = runTest {
        val capture = MockHttpClient.RequestCapture()
        val api =
            TonApiImpl(
                MockHttpClient.capturingRequestSequence(
                    capture,
                    HttpStatusCode.OK to page(from = 0, count = 100),
                    HttpStatusCode.OK to page(from = 100, count = 75),
                )
            )

        val response = api.getJettonWalletsByOwner(OWNER)

        assertEquals("/ton/v3/jetton/wallets", capture.lastPath)
        assertEquals(
            listOf(
                "owner_address=$OWNER&exclude_zero_balance=true&limit=100&offset=0",
                "owner_address=$OWNER&exclude_zero_balance=true&limit=100&offset=100",
            ),
            capture.queries,
        )
        assertEquals(175, response.jettonWallets.size)
        assertEquals(master(0), response.jettonWallets.first().jetton)
        assertEquals(master(174), response.jettonWallets.last().jetton)
        assertEquals(OWNER_RAW, response.jettonWallets.last().owner)
        // Each page's master metadata survives the merge.
        assertEquals("T0", symbolOf(response, master(0)))
        assertEquals("T174", symbolOf(response, master(174)))
        assertEquals("9", decimalsOf(response, master(174)))
    }

    @Test
    fun `owner listing stops after one page when it comes back short`() = runTest {
        val capture = MockHttpClient.RequestCapture()
        val api =
            TonApiImpl(
                MockHttpClient.capturingRequestSequence(
                    capture,
                    HttpStatusCode.OK to page(from = 0, count = 3),
                )
            )

        assertEquals(3, api.getJettonWalletsByOwner(OWNER).jettonWallets.size)
        assertEquals(1, capture.queries.size)
    }

    @Test
    fun `owner listing reads at most 20 pages`() = runTest {
        val capture = MockHttpClient.RequestCapture()
        val api =
            TonApiImpl(
                MockHttpClient.capturingRequestSequence(
                    capture,
                    HttpStatusCode.OK to page(from = 0, count = 100),
                )
            )

        val response = api.getJettonWalletsByOwner(OWNER)

        assertEquals(20, capture.queries.size)
        assertEquals(
            "owner_address=$OWNER&exclude_zero_balance=true&limit=100&offset=1900",
            capture.queries.last(),
        )
        assertEquals(2000, response.jettonWallets.size)
    }

    @Test
    fun `owner listing reports a rejected address as a network error`() = runTest {
        val api =
            TonApiImpl(
                MockHttpClient.respondingWith(
                    HttpStatusCode.UnprocessableEntity,
                    """{"error":"failed to decode: schema: error converting value for index 0 of \"owner_address\""}""",
                )
            )

        val error = assertFailsWith<NetworkException> { api.getJettonWalletsByOwner("nope") }
        assertEquals(422, error.httpStatusCode)
    }

    @Test
    fun `a listing without owner or metadata still decodes`() = runTest {
        val api =
            TonApiImpl(
                MockHttpClient.respondingWith(
                    HttpStatusCode.OK,
                    """{"jetton_wallets":[{"address":"0:wallet","jetton":"0:master","balance":"1"}]}""",
                )
            )

        val response = api.getJettonWalletsByOwner(OWNER)

        assertNull(response.jettonWallets.single().owner)
        assertEquals(emptyMap(), response.metadata)
    }

    @Test
    fun `registry entries decode from a real sample`() = runTest {
        val capture = MockHttpClient.RequestCapture()
        val api =
            TonApiImpl(
                MockHttpClient.capturingRequest(
                    status = HttpStatusCode.OK,
                    body = resource("/ton/jettons_registry_sample.json"),
                    capture = capture,
                )
            )

        val registry = api.getJettonRegistry()

        assertEquals("/tonkeeper/ton-assets/main/jettons.json", capture.lastPath)
        assertEquals(listOf("GTA", "GOATS", "WAT", "JURY"), registry.map { it.symbol })
        val gta = registry.first()
        assertEquals(
            "0:404508f3bbc6674f3249317943aab9da67e087fe7ad5d976f32f6f25ebea7cc4",
            gta.address,
        )
        assertEquals("9", gta.decimals.decimalsText())
        assertEquals("https://files.catbox.moe/jv0xhg.png", gta.image)
        assertNull(registry[1].decimals)
    }

    @Test
    fun `one malformed registry entry does not fail the list`() = runTest {
        val api =
            TonApiImpl(
                MockHttpClient.respondingWith(
                    HttpStatusCode.OK,
                    """[{"name":"no address"},{"address":"0:ab","symbol":"OK","decimals":"6"}]""",
                )
            )

        val registry = api.getJettonRegistry()

        assertNull(registry[0].address)
        assertEquals("6", registry[1].decimals.decimalsText())
    }

    // toncenter's schema doesn't constrain `extra.decimals`. An object there must not fail the page
    // and hide every other jetton; it reads as unreadable, which drops only that jetton.
    @Test
    fun `a listing whose decimals is an object still decodes`() = runTest {
        val api =
            TonApiImpl(
                MockHttpClient.respondingWith(
                    HttpStatusCode.OK,
                    """{"jetton_wallets":[{"address":"0:w","jetton":"0:m","balance":"1","owner":"0:o"}],""" +
                        """"metadata":{"0:m":{"token_info":[{"valid":true,"symbol":"ODD",""" +
                        """"extra":{"decimals":{"value":"9"}}}]}}}""",
                )
            )

        val response = api.getJettonWalletsByOwner(OWNER)

        assertEquals(1, response.jettonWallets.size)
        val decimals = decimalsOf(response, "0:m")
        assertNull(decimals?.toIntOrNull())
        assertEquals("""{"value":"9"}""", decimals)
    }

    @Test
    fun `a registry entry whose decimals is an array still decodes`() = runTest {
        val api =
            TonApiImpl(
                MockHttpClient.respondingWith(
                    HttpStatusCode.OK,
                    """[{"address":"0:ab","symbol":"ODD","decimals":[6]},{"address":"0:cd","symbol":"OK"}]""",
                )
            )

        val registry = api.getJettonRegistry()

        assertEquals(listOf("ODD", "OK"), registry.map { it.symbol })
        assertNull(registry[0].decimals.decimalsText()?.toIntOrNull())
        assertNull(registry[1].decimals.decimalsText())
    }

    @Test
    fun `jetton metadata with an object decimals is unknown instead of failing`() = runTest {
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

    @Test
    fun `decimals text treats null and blank as absent`() {
        assertNull(null.decimalsText())
        assertNull(JsonNull.decimalsText())
        assertNull(JsonPrimitive(" ").decimalsText())
        assertEquals("6", JsonPrimitive(6).decimalsText())
        assertEquals("9", JsonPrimitive(" 9 ").decimalsText())
    }

    private fun symbolOf(response: JettonWalletsJson, master: String) =
        response.metadata.getValue(master).tokenInfo.single().symbol

    private fun decimalsOf(response: JettonWalletsJson, master: String) =
        response.metadata.getValue(master).tokenInfo.single().extra?.decimals.decimalsText()

    /** A listing page shaped like toncenter's: wallet rows, plus master and wallet metadata. */
    private fun page(from: Int, count: Int): String {
        val indices = from until from + count
        val wallets =
            indices.joinToString(",") { i ->
                """{"address":"${wallet(i)}","balance":"${i + 1}","owner":"$OWNER_RAW","jetton":"${master(i)}"}"""
            }
        val metadata =
            indices.joinToString(",") { i ->
                """"${master(i)}":{"is_indexed":true,"token_info":[{"valid":true,"type":"jetton_masters","symbol":"T$i","extra":{"decimals":"9"}}]},""" +
                    """"${wallet(i)}":{"is_indexed":true,"token_info":[{"valid":true,"type":"jetton_wallets"}]}"""
            }
        return """{"jetton_wallets":[$wallets],"address_book":{},"metadata":{$metadata}}"""
    }

    private fun master(i: Int) = "0:A" + i.toString(16).uppercase().padStart(63, '0')

    private fun wallet(i: Int) = "0:B" + i.toString(16).uppercase().padStart(63, '0')

    private fun resource(path: String): String =
        requireNotNull(javaClass.getResourceAsStream(path)) { "missing test resource $path" }
            .bufferedReader()
            .use { it.readText() }

    private companion object {
        const val OWNER = "UQD6I8TsONciAWiRHNiYSfZMzhBTRrbK4jW1Emc3UqjWhWuB"
        const val OWNER_RAW = "0:FA23C4EC38D7220168911CD89849F64CCE105346B6CAE235B512673752A8D685"
    }
}
