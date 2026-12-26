package com.vultisig.wallet.data.usecases

import com.vultisig.wallet.data.api.chains.ton.TonApi
import com.vultisig.wallet.data.api.chains.ton.TonApiAccountAddressJson
import com.vultisig.wallet.data.api.chains.ton.TonApiJettonBalanceJson
import com.vultisig.wallet.data.api.chains.ton.TonApiJettonPreviewJson
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coins
import com.vultisig.wallet.data.utils.NetworkException
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Test

class TonJettonFinderTest {

    private val tonApi = mockk<TonApi>()
    private val finder =
        TonJettonFinderImpl(tonApi) { address ->
            when (address) {
                "invalid" -> null
                RAW_TOKEN,
                UQ_TOKEN -> TOKEN
                RAW_USDT -> Coins.Ton.USDT.contractAddress
                else -> address
            }
        }

    @Test
    fun `a curated jetton uses catalog metadata and a whitelisted jetton uses TonAPI metadata`() =
        runTest {
            givenHoldings(holding(RAW_USDT, verification = "none"), holding(RAW_TOKEN))

            val (curated, discovered) = finder.find(OWNER)

            assertEquals(Coins.Ton.USDT, curated)
            assertEquals(TOKEN, discovered.contractAddress)
            assertEquals("TOKEN", discovered.ticker)
            assertEquals(8, discovered.decimal)
            assertEquals("Token name", discovered.name)
            assertEquals("https://example.com/token.png", discovered.logo)
            assertEquals("", discovered.priceProviderID)
        }

    @Test
    fun `holding must be positive and the master valid and whitelisted`() = runTest {
        givenHoldings(
            holding("0:fake_usdt", verification = "none", ticker = "USDT"),
            holding("0:unknown", verification = "graylist"),
            holding("0:blocked", verification = "blacklist"),
            holding("0:zero", balance = "0"),
            holding("0:negative", balance = "-1"),
            holding("0:not_a_balance", balance = "NaN"),
            holding("invalid"),
            holding(RAW_TOKEN, balance = "18446744073709551616"),
            holding(TOKEN),
        )

        assertEquals(listOf(TOKEN), finder.find(OWNER).map { it.contractAddress })
    }

    @Test
    fun `scaled jettons and jettons missing usable metadata are skipped`() = runTest {
        val scaled = JsonObject(mapOf("numerator" to JsonPrimitive("2")))
        givenHoldings(
            holding(RAW_USDT, scaledUi = scaled),
            holding("0:scaled", scaledUi = scaled),
            holding("0:missing_decimals", decimals = null),
            holding("0:invalid_decimals", decimals = JsonObject(emptyMap())),
            holding("0:too_many_decimals", decimals = JsonPrimitive(256)),
            holding("0:missing_ticker", ticker = " "),
            holding(TOKEN),
        )

        assertEquals(listOf(TOKEN), finder.find(OWNER).map { it.contractAddress })
    }

    @Test
    fun `a saved TON jetton keeps its original ticker and spelling`() = runTest {
        givenHoldings(holding(RAW_TOKEN))
        val saved = Coins.Ton.USDT.copy(ticker = "OldToken", contractAddress = UQ_TOKEN)
        val unrelated = saved.copy(chain = Chain.Ethereum, ticker = "Unrelated")

        val discovered = finder.find(OWNER, savedCoins = listOf(saved, unrelated)).single()

        assertEquals(saved.id, discovered.id)
        assertEquals(8, discovered.decimal)
    }

    @Test
    fun `a disabled TON jetton keeps its original ticker and spelling`() = runTest {
        givenHoldings(holding(RAW_TOKEN))
        val disabled = Coins.Ton.USDT.copy(ticker = "Old-Ton-Token", contractAddress = UQ_TOKEN)

        val discovered = finder.find(OWNER, disabledCoinIds = setOf(disabled.id)).single()

        assertEquals(disabled.id, discovered.id)
    }

    @Test
    fun `network failure yields an empty list and the next call can succeed`() = runTest {
        coEvery { tonApi.getAccountJettons(OWNER) } throws
            NetworkException(429, "Too many requests") andThen
            listOf(holding(TOKEN))

        assertTrue(finder.find(OWNER).isEmpty())
        assertEquals(TOKEN, finder.find(OWNER).single().contractAddress)
    }

    @Test
    fun `cancellation propagates and an invalid owner makes no request`() = runTest {
        assertTrue(finder.find("invalid").isEmpty())
        coVerify(exactly = 0) { tonApi.getAccountJettons(any()) }

        coEvery { tonApi.getAccountJettons(OWNER) } throws CancellationException()
        assertFailsWith<CancellationException> { finder.find(OWNER) }
    }

    private fun givenHoldings(vararg holdings: TonApiJettonBalanceJson) {
        coEvery { tonApi.getAccountJettons(OWNER) } returns holdings.toList()
    }

    private fun holding(
        master: String,
        balance: String = "25000000",
        verification: String = "whitelist",
        ticker: String = "TOKEN",
        decimals: JsonElement? = JsonPrimitive(8),
        scaledUi: JsonElement? = null,
    ) =
        TonApiJettonBalanceJson(
            balance = balance,
            walletAddress = TonApiAccountAddressJson("0:wallet"),
            jetton =
                TonApiJettonPreviewJson(
                    address = master,
                    symbol = ticker,
                    name = "Token name",
                    image = "https://example.com/token.png",
                    verification = verification,
                    decimals = decimals,
                    scaledUi = scaledUi,
                ),
        )

    private companion object {
        const val OWNER = "EQ_vault"
        const val TOKEN = "EQ_token"
        const val RAW_TOKEN = "0:token"
        const val UQ_TOKEN = "UQ_token"
        const val RAW_USDT = "0:usdt"
    }
}
