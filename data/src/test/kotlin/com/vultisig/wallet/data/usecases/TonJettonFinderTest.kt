package com.vultisig.wallet.data.usecases

import com.vultisig.wallet.data.api.chains.ton.JettonTokenInfoExtraJson
import com.vultisig.wallet.data.api.chains.ton.JettonWalletJson
import com.vultisig.wallet.data.api.chains.ton.JettonWalletsJson
import com.vultisig.wallet.data.api.chains.ton.TonApi
import com.vultisig.wallet.data.api.chains.ton.TonRegistryJettonJson
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coin
import com.vultisig.wallet.data.models.Coins
import com.vultisig.wallet.data.utils.NetworkException
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.IOException
import java.util.Base64
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test

/**
 * Discovery rules for the jettons a TON vault holds (issue #6257).
 *
 * The listing and registry fixtures are real mainnet responses, trimmed to five jettons held by one
 * account: GTA, WAT and GOATS (in the registry, each publishing its decimals differently), a scam
 * airdrop named `GRAM AT GRAMEVENT.ORG` (not in the registry), and USDT (curated).
 */
class TonJettonFinderTest {

    private val tonApi = mockk<TonApi>()
    private val timeSource = TestTimeSource()
    private val finder = TonJettonFinderImpl(tonApi, ::fakeBounceable, timeSource)

    private val listing: JettonWalletsJson = json.decodeFromString(resource(LISTING_FIXTURE))
    private val registry: List<TonRegistryJettonJson> =
        json.decodeFromString(resource(REGISTRY_FIXTURE))

    private fun givenListing(response: JettonWalletsJson = listing) {
        coEvery { tonApi.getJettonWalletsByOwner(VAULT_ADDRESS) } returns response
    }

    private fun givenRegistry(entries: List<TonRegistryJettonJson> = registry) {
        coEvery { tonApi.getJettonRegistry() } returns entries
    }

    private fun listingOf(vararg wallets: JettonWalletJson) =
        listing.copy(jettonWallets = wallets.toList())

    private fun row(master: String, balance: String = "1000", owner: String = OWNER_RAW) =
        JettonWalletJson(address = "0:${"1".repeat(64)}", jetton = master, balance = balance, owner = owner)

    // The fake converter is what lets this suite run without WalletCore, so it must spell
    // addresses exactly as WalletCore does. These pairs come from the curated catalog and from
    // toncenter's own address book.
    @Test
    fun `the test converter spells addresses as WalletCore does`() {
        assertEquals(Coins.Ton.USDT.contractAddress, fakeBounceable(USDT_RAW))
        assertEquals(GTA, fakeBounceable(GTA_RAW))
        assertEquals(GTA, fakeBounceable(GTA_RAW.lowercase()))
        assertEquals(fakeBounceable(OWNER_RAW), fakeBounceable(VAULT_ADDRESS))
    }

    @Test
    fun `a held registry jetton is returned with the indexer's ticker, decimals and logo`() =
        runTest {
            givenListing()
            givenRegistry()

            val gta = finder.find(VAULT_ADDRESS).single { it.contractAddress == GTA }

            assertEquals(Chain.Ton, gta.chain)
            assertEquals("GTA", gta.ticker)
            assertEquals("Grand Ton Ape", gta.name)
            assertEquals(9, gta.decimal)
            assertEquals(
                "https://cdn.prod.blum.codes/01ff5d90-1c01-42b8-875d-7e68f37af1fe/" +
                    "d590a464-fdde-4ff1-9900-a2e8fae86927",
                gta.logo,
            )
            assertEquals("", gta.priceProviderID)
            assertEquals(false, gta.isNativeToken)
        }

    @Test
    fun `the vault's held registry and curated jettons are all found, and nothing else`() =
        runTest {
            givenListing()
            givenRegistry()

            val coins = finder.find(VAULT_ADDRESS)

            assertEquals(
                setOf("GTA", "WAT", "GOATS", "USDT"),
                coins.map { it.ticker }.toSet(),
            )
            assertEquals(4, coins.size)
        }

    @Test
    fun `a held jetton outside the registry is not added`() = runTest {
        givenListing()
        givenRegistry()

        val coins = finder.find(VAULT_ADDRESS)

        assertTrue(coins.none { it.contractAddress == fakeBounceable(SCAM_RAW) })
    }

    @Test
    fun `an unlisted jetton named USDT is not added`() = runTest {
        // Valid indexer metadata, like the real USDT's, so only the registry gate keeps it out.
        val fakeUsdt = "0:${"AB".repeat(32)}"
        val usdtMetadata = listing.metadata.getValue(USDT_RAW)
        givenListing(
            listingOf(row(fakeUsdt))
                .copy(metadata = mapOf(fakeUsdt to usdtMetadata.copy(tokenInfo = usdtMetadata.tokenInfo.map { it.copy(symbol = "USDT") })))
        )
        givenRegistry()

        assertTrue(finder.find(VAULT_ADDRESS).isEmpty())
    }

    @Test
    fun `zero balances and rows owned by another account are dropped`() = runTest {
        givenListing(
            listingOf(
                row(GTA_RAW, balance = "0"),
                row(GOATS_RAW, owner = "0:${"CD".repeat(32)}"),
                row(WAT_RAW, balance = "not a number"),
            )
        )
        givenRegistry()

        assertTrue(finder.find(VAULT_ADDRESS).isEmpty())
    }

    @Test
    fun `two rows for one master collapse into one coin`() = runTest {
        givenListing(listingOf(row(GTA_RAW), row(GTA_RAW.lowercase())))
        givenRegistry()

        assertEquals(listOf(GTA), finder.find(VAULT_ADDRESS).map { it.contractAddress })
    }

    // The indexer spells USDT `USD₮`; the catalog entry keeps the ticker, logo and price id.
    @Test
    fun `a curated master returns the catalog entry unchanged without reading the registry`() =
        runTest {
            givenListing(listingOf(row(USDT_RAW)))

            assertEquals(listOf(Coins.Ton.USDT), finder.find(VAULT_ADDRESS))
            coVerify(exactly = 0) { tonApi.getJettonRegistry() }
        }

    @Test
    fun `registry decimals apply when the indexer publishes none`() = runTest {
        givenListing()
        givenRegistry(
            registry.map {
                if (it.symbol == "GOATS") it.copy(decimals = JsonPrimitive(6)) else it
            }
        )

        assertEquals(6, finder.find(VAULT_ADDRESS).single { it.ticker == "GOATS" }.decimal)
    }

    @Test
    fun `9 decimals apply only when neither the indexer nor the registry publish them`() =
        runTest {
            givenListing()
            givenRegistry()

            val coins = finder.find(VAULT_ADDRESS)

            // GOATS: neither publishes. WAT: only the indexer does ("9").
            assertEquals(9, coins.single { it.ticker == "GOATS" }.decimal)
            assertEquals(9, coins.single { it.ticker == "WAT" }.decimal)
        }

    // An unindexed jetton can have 8 decimals on chain, so 9 would be a guess.
    @Test
    fun `a jetton with no metadata and no registry decimals is dropped`() = runTest {
        givenListing(listing.copy(metadata = listing.metadata - GOATS_RAW))
        givenRegistry()

        val coins = finder.find(VAULT_ADDRESS)

        assertTrue(coins.none { it.ticker == "GOATS" })
        assertTrue(coins.any { it.ticker == "GTA" })
    }

    @Test
    fun `a jetton whose published decimals can't be read is dropped rather than guessed`() =
        runTest {
            givenListing()
            givenRegistry(
                registry.map {
                    if (it.symbol == "GOATS") it.copy(decimals = JsonPrimitive("six")) else it
                }
            )

            val coins = finder.find(VAULT_ADDRESS)

            assertTrue(coins.none { it.ticker == "GOATS" })
            assertTrue(coins.any { it.ticker == "GTA" })
        }

    @Test
    fun `invalid indexer metadata falls back to the registry entry`() = runTest {
        val master = listing.metadata.getValue(GTA_RAW)
        val invalid =
            master.copy(tokenInfo = master.tokenInfo.map { it.copy(valid = false, symbol = "X") })
        givenListing(listing.copy(metadata = listing.metadata + (GTA_RAW to invalid)))
        givenRegistry()

        val gta = finder.find(VAULT_ADDRESS).single { it.contractAddress == GTA }

        assertEquals("GTA", gta.ticker)
        assertEquals("https://files.catbox.moe/jv0xhg.png", gta.logo)
    }

    @Test
    fun `a failed registry fetch still finds curated jettons`() = runTest {
        givenListing()
        coEvery { tonApi.getJettonRegistry() } throws NetworkException(0, "No internet connection")

        assertEquals(listOf(Coins.Ton.USDT), finder.find(VAULT_ADDRESS))
    }

    @Test
    fun `a failed registry fetch is not cached`() = runTest {
        givenListing()
        coEvery { tonApi.getJettonRegistry() } throws
            IOException("unreachable") andThen
            registry

        finder.find(VAULT_ADDRESS)
        val coins = finder.find(VAULT_ADDRESS)

        assertTrue(coins.any { it.ticker == "GTA" })
        coVerify(exactly = 2) { tonApi.getJettonRegistry() }
    }

    @Test
    fun `an empty registry is not cached`() = runTest {
        givenListing()
        coEvery { tonApi.getJettonRegistry() } returns emptyList() andThen registry

        assertEquals(listOf(Coins.Ton.USDT), finder.find(VAULT_ADDRESS))
        assertTrue(finder.find(VAULT_ADDRESS).any { it.ticker == "GTA" })
    }

    @Test
    fun `the registry is kept for an hour`() = runTest {
        givenListing()
        givenRegistry()

        finder.find(VAULT_ADDRESS)
        timeSource += 59.minutes
        finder.find(VAULT_ADDRESS)
        coVerify(exactly = 1) { tonApi.getJettonRegistry() }

        timeSource += 1.hours
        finder.find(VAULT_ADDRESS)
        coVerify(exactly = 2) { tonApi.getJettonRegistry() }
    }

    @Test
    fun `registry entries that are not addresses are skipped`() = runTest {
        givenListing()
        givenRegistry(registry + TonRegistryJettonJson(address = null, symbol = "NOPE"))

        assertTrue(finder.find(VAULT_ADDRESS).any { it.ticker == "GTA" })
        // The sample keeps the registry's one masterchain (`-1:`) entry.
        assertTrue(registry.any { it.address?.startsWith("-1:") == true })
    }

    @Test
    fun `a failed listing yields no tokens instead of throwing`() = runTest {
        coEvery { tonApi.getJettonWalletsByOwner(VAULT_ADDRESS) } throws
            NetworkException(422, "failed to decode")

        assertTrue(finder.find(VAULT_ADDRESS).isEmpty())
    }

    @Test
    fun `cancellation is not swallowed`() = runTest {
        coEvery { tonApi.getJettonWalletsByOwner(VAULT_ADDRESS) } throws
            CancellationException("cancelled")

        assertFailsWith<CancellationException> { finder.find(VAULT_ADDRESS) }
    }

    @Test
    fun `a vault address that does not convert is not listed`() = runTest {
        assertTrue(finder.find("not an address").isEmpty())
        coVerify(exactly = 0) { tonApi.getJettonWalletsByOwner(any()) }
    }

    // A jetton added by hand keeps the spelling that was pasted. Returning the discovered coin in
    // that spelling gives it the saved coin's id, so it is not added a second time.
    @Test
    fun `a jetton the vault already holds keeps its saved spelling`() = runTest {
        givenListing()
        givenRegistry()
        val savedGta = nonBounceable(GTA)
        val savedUsdt = USDT_RAW.lowercase()

        val coins =
            finder.find(
                VAULT_ADDRESS,
                savedCoins =
                    listOf(savedCoin("GTA", savedGta), savedCoin("USDT", savedUsdt), Coins.Ton.TON),
            )

        assertEquals(savedGta, coins.single { it.ticker == "GTA" }.contractAddress)
        assertEquals(savedUsdt, coins.single { it.ticker == "USDT" }.contractAddress)
        assertEquals(fakeBounceable(WAT_RAW), coins.single { it.ticker == "WAT" }.contractAddress)
    }

    // A ticker given on manual add can differ from the indexer's. Returning the indexer's would
    // change the id, and the refresh worker would delete the saved coin to add a renamed one.
    @Test
    fun `a jetton the vault already holds keeps its saved ticker`() = runTest {
        givenListing()
        givenRegistry()
        val saved = savedCoin("WATCOIN", WAT_RAW.lowercase())

        val wat =
            finder.find(VAULT_ADDRESS, savedCoins = listOf(saved)).single {
                it.contractAddress == saved.contractAddress
            }

        assertEquals(saved.id, wat.id)
        assertEquals("WATCOIN", wat.ticker)
    }

    @Test
    fun `a saved coin of another chain names no jetton`() = runTest {
        givenListing()
        givenRegistry()

        val coins =
            finder.find(
                VAULT_ADDRESS,
                savedCoins = listOf(Coins.Ethereum.DAI.copy(ticker = "GTAX", contractAddress = GTA)),
            )

        assertEquals("GTA", coins.single { it.contractAddress == GTA }.ticker)
    }

    // The refresh worker skips a turned-off coin only when the refreshed id is the very same
    // string. A jetton added by hand as `UQ…` and then turned off must come back under that id.
    @Test
    fun `a turned-off jetton comes back under exactly its turned-off id`() = runTest {
        givenListing()
        givenRegistry()
        val turnedOff = "WAT-Ton-${nonBounceable(fakeBounceable(WAT_RAW)!!)}"

        val coins = finder.find(VAULT_ADDRESS, disabledCoinIds = setOf(turnedOff))

        assertEquals(turnedOff, coins.single { it.ticker == "WAT" }.id)
    }

    // A ticker saved by manual add can differ from the indexer's; the id must still match.
    @Test
    fun `a turned-off jetton keeps its turned-off ticker`() = runTest {
        givenListing()
        givenRegistry()
        val turnedOff = "WATCOIN-Ton-${WAT_RAW.lowercase()}"

        val wat = finder.find(VAULT_ADDRESS, disabledCoinIds = setOf(turnedOff)).single {
            it.contractAddress == WAT_RAW.lowercase()
        }

        assertEquals(turnedOff, wat.id)
        assertEquals("WATCOIN", wat.ticker)
    }

    @Test
    fun `a turned-off curated jetton keeps its catalog id`() = runTest {
        givenListing()
        givenRegistry()

        val coins = finder.find(VAULT_ADDRESS, disabledCoinIds = setOf(Coins.Ton.USDT.id))

        assertEquals(Coins.Ton.USDT, coins.single { it.ticker == "USDT" })
    }

    @Test
    fun `the vault's saved coin wins over a turned-off one`() = runTest {
        givenListing()
        givenRegistry()
        val saved = nonBounceable(GTA)

        val gta =
            finder
                .find(
                    VAULT_ADDRESS,
                    savedCoins = listOf(savedCoin("GTA", saved)),
                    disabledCoinIds = setOf("OLD-Ton-${GTA_RAW.lowercase()}"),
                )
                .single { it.contractAddress == saved }

        assertEquals("GTA", gta.ticker)
    }

    @Test
    fun `turned-off ids of other shapes change nothing`() = runTest {
        givenListing()
        givenRegistry()
        val untouched = finder.find(VAULT_ADDRESS)

        val coins =
            finder.find(
                VAULT_ADDRESS,
                disabledCoinIds =
                    setOf("GRAM-Ton", "DAI-Ethereum", "garbage", "X-Ton-not an address", "-Ton-"),
            )

        assertEquals(untouched, coins)
    }

    @Test
    fun `an object-valued decimals drops only that jetton`() = runTest {
        val master = listing.metadata.getValue(GTA_RAW)
        val odd =
            master.copy(
                tokenInfo =
                    master.tokenInfo.map {
                        it.copy(
                            extra =
                                JettonTokenInfoExtraJson(
                                    decimals = buildJsonObject { put("value", "9") }
                                )
                        )
                    }
            )
        givenListing(listing.copy(metadata = listing.metadata + (GTA_RAW to odd)))
        givenRegistry()

        val coins = finder.find(VAULT_ADDRESS)

        assertTrue(coins.none { it.ticker == "GTA" })
        assertEquals(setOf("WAT", "GOATS", "USDT"), coins.map { it.ticker }.toSet())
    }

    @Test
    fun `an object-valued registry decimals drops only that jetton`() = runTest {
        givenListing()
        givenRegistry(
            registry.map {
                if (it.symbol == "GOATS") it.copy(decimals = buildJsonArray { add(6) }) else it
            }
        )

        val coins = finder.find(VAULT_ADDRESS)

        assertTrue(coins.none { it.ticker == "GOATS" })
        assertTrue(coins.any { it.ticker == "GTA" })
    }

    private companion object {
        const val LISTING_FIXTURE = "/ton/jetton_wallets_by_owner.json"
        const val REGISTRY_FIXTURE = "/ton/jettons_registry_sample.json"

        const val OWNER_RAW = "0:FA23C4EC38D7220168911CD89849F64CCE105346B6CAE235B512673752A8D685"

        /** [OWNER_RAW] as toncenter's address book spells it: non-bounceable, like a vault's. */
        const val VAULT_ADDRESS = "UQD6I8TsONciAWiRHNiYSfZMzhBTRrbK4jW1Emc3UqjWhWuB"

        const val USDT_RAW = "0:B113A994B5024A16719F69139328EB759596C38A25F59028B146FECDC3621DFE"
        const val GTA_RAW = "0:404508F3BBC6674F3249317943AAB9DA67E087FE7AD5D976F32F6F25EBEA7CC4"
        const val GOATS_RAW = "0:B609442A309B9590EFE2A1713D32F5BD724341BB1A8507B5DC7BB060C059D66A"
        const val WAT_RAW = "0:84AB3DB1DFE51BFC43B8639EFDF0D368A8AC35B4FFED27A6FDCBE5F40B8BAFB3"
        const val SCAM_RAW = "0:55EAD180EB1BBFF5F4F6676B2A5FBF2BC3AE53B5ECBEF39278A6A15566D7B4A7"

        /** [GTA_RAW] as toncenter's address book spells it. */
        const val GTA = "EQBARQjzu8ZnTzJJMXlDqrnaZ-CH_nrV2XbzL28l6-p8xNo9"

        val json = Json { ignoreUnknownKeys = true }

        val RAW_ADDRESS = Regex("(-?\\d+):([0-9a-fA-F]{64})")

        fun resource(path: String): String =
            requireNotNull(TonJettonFinderTest::class.java.getResourceAsStream(path)) {
                    "missing test resource $path"
                }
                .bufferedReader()
                .use { it.readText() }

        /**
         * WalletCore's `TONAddressConverter.toUserFriendly(address, bounceable = true, testnet =
         * false)`, which has no host-JVM binary: tag `0x11`, workchain byte, 32-byte hash and a
         * CRC16/XMODEM checksum, in URL-safe base64.
         */
        fun fakeBounceable(address: String): String? = spell(address, tag = 0x11)

        fun nonBounceable(address: String): String = checkNotNull(spell(address, tag = 0x51))

        /** A TON jetton as the vault stored it: the ticker and contract spelling it was saved with. */
        fun savedCoin(ticker: String, contractAddress: String): Coin =
            Coins.Ton.USDT.copy(ticker = ticker, contractAddress = contractAddress)

        private fun spell(address: String, tag: Int): String? {
            val body =
                RAW_ADDRESS.matchEntire(address)?.let { match ->
                    val workchain = match.groupValues[1].toInt().toByte()
                    byteArrayOf(0, workchain) + match.groupValues[2].hexBytes()
                }
                    ?: runCatching {
                            Base64.getUrlDecoder()
                                .decode(address.replace('+', '-').replace('/', '_'))
                        }
                        .getOrNull()
                        ?.takeIf { it.size == 36 }
                        ?.copyOf(34)
                    ?: return null
            body[0] = tag.toByte()
            val crc = crc16(body)
            return Base64.getUrlEncoder()
                .encodeToString(body + byteArrayOf((crc shr 8).toByte(), crc.toByte()))
        }

        private fun crc16(data: ByteArray): Int {
            var crc = 0
            for (byte in data) {
                crc = crc xor ((byte.toInt() and 0xFF) shl 8)
                repeat(8) {
                    crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1
                }
            }
            return crc and 0xFFFF
        }

        private fun String.hexBytes(): ByteArray =
            chunked(2).map { it.toInt(radix = 16).toByte() }.toByteArray()
    }
}
