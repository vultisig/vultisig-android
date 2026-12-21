package com.vultisig.wallet.data.repositories

import com.vultisig.wallet.data.api.models.quotes.EVMSwapQuoteJson
import com.vultisig.wallet.data.api.models.quotes.OneInchSwapTxJson
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coin
import com.vultisig.wallet.data.models.EVMSwapPayloadJson
import com.vultisig.wallet.data.models.SwapKitSwapPayloadJson
import com.vultisig.wallet.data.models.SwapProvider
import com.vultisig.wallet.data.models.getSwapProviderId
import com.vultisig.wallet.data.models.payload.SwapPayload
import java.math.BigDecimal
import java.math.BigInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class ExplorerLinkRepositoryImplTest {

    private val repository = ExplorerLinkRepositoryImpl()

    @Test
    fun `QBTC transaction link points at explorer qbtc net`() {
        assertEquals(
            "https://explorer.qbtc.net/qbtc/tx/ABCDEF123456",
            repository.getTransactionLink(Chain.Qbtc, "ABCDEF123456"),
        )
    }

    @Test
    fun `QBTC address link uses the account path`() {
        assertEquals(
            "https://explorer.qbtc.net/qbtc/account/qbtc1someaddress",
            repository.getAddressLink(Chain.Qbtc, "qbtc1someaddress"),
        )
    }

    @Test
    fun `Zcash transaction link uses the zecblock tx path`() {
        assertEquals(
            "https://zecblock.com/tx/abc123",
            repository.getTransactionLink(Chain.Zcash, "abc123"),
        )
    }

    @Test
    fun `Zcash address link uses the zecblock address path`() {
        assertEquals(
            "https://zecblock.com/address/t1someaddress",
            repository.getAddressLink(Chain.Zcash, "t1someaddress"),
        )
    }

    @Test
    fun `Bitcoin transaction link contains tx hash`() {
        val hash = "abc123"
        val link = repository.getTransactionLink(Chain.Bitcoin, hash)
        assertTrue(link.contains(hash), "Bitcoin tx link should contain hash")
        assertTrue(link.startsWith("https://"), "Bitcoin tx link should be https URL")
    }

    @Test
    fun `Ethereum address link contains address`() {
        val address = "0xDEADBEEF"
        val link = repository.getAddressLink(Chain.Ethereum, address)
        assertTrue(link.contains(address), "Ethereum address link should contain address")
        assertTrue(link.startsWith("https://"), "Ethereum address link should be https URL")
    }

    @Test
    fun `GaiaChain transaction link contains tx hash`() {
        val hash = "COSMOSTX123"
        val link = repository.getTransactionLink(Chain.GaiaChain, hash)
        assertTrue(link.contains(hash))
        assertTrue(link.contains("mintscan.io"))
    }

    @Test
    fun `ThorChain transaction link strips 0x prefix`() {
        val link = repository.getTransactionLink(Chain.ThorChain, "0xABCDEF")
        assertTrue(link.contains("ABCDEF"))
        assertTrue(!link.contains("0x"))
    }

    @Test
    fun `all chains produce transaction links without throwing`() {
        for (chain in Chain.entries) {
            val link = repository.getTransactionLink(chain, "test_hash")
            assertTrue(link.isNotEmpty(), "Transaction link for ${chain.name} should not be empty")
        }
    }

    @Test
    fun `SwapKit native route Track link points to SwapKit tracker with slug chainId`() {
        val hash = "abc123bitcoinhash"
        val link = repository.getSwapProgressLink(hash, swapKitNativePayload(Chain.Bitcoin))
        assertEquals("https://track.swapkit.dev/?hash=$hash&chainId=bitcoin", link)
    }

    @Test
    fun `SwapKit-routed EVM Track link uses decimal chainId and keeps 0x hash`() {
        val hash = "0x0ae1d2cacbc01f3f1326e8affaddc8dc9718e8cd3e9ca2770f9cbeae5635f90b"
        val link =
            repository.getSwapProgressLink(
                hash,
                evmPayload(Chain.Ethereum, SwapProvider.SWAPKIT.getSwapProviderId()),
            )
        assertEquals("https://track.swapkit.dev/?hash=$hash&chainId=1", link)
    }

    @Test
    fun `non-SwapKit EVM route Track link is unchanged`() {
        val hash = "0xdeadbeef"
        val link =
            repository.getSwapProgressLink(
                hash,
                evmPayload(Chain.Ethereum, SwapProvider.LIFI.getSwapProviderId()),
            )
        assertEquals("https://scan.li.fi/tx/$hash", link)
    }

    @Test
    fun `KyberSwap EVM route Track link uses the chain explorer`() {
        val hash = "0xdeadbeef"
        val link =
            repository.getSwapProgressLink(
                hash,
                evmPayload(Chain.Ethereum, SwapProvider.KYBER.getSwapProviderId()),
            )
        assertEquals("https://etherscan.io/tx/$hash", link)
    }

    @Test
    fun `SwapKit-routed HyperEVM tracks on SwapKit under chain 999`() {
        // HyperEVM used to fall through to the source-chain link because `/track` carried a
        // hand-written chain list it was missing from. EVM ids are derived now, so it tracks on
        // SwapKit like any other EVM source. The tracker does not depend on swapFee, so a feeless
        // route still gets a Track link.
        val link =
            repository.getSwapProgressLink(
                "0xabc",
                evmPayload(
                    Chain.Hyperliquid,
                    SwapProvider.SWAPKIT.getSwapProviderId(),
                    swapFee = "",
                ),
            )
        assertEquals("https://track.swapkit.dev/?hash=0xabc&chainId=999", link)
    }

    @Test
    fun `SwapKit-routed Robinhood tracks on SwapKit under chain 4663`() {
        val link =
            repository.getSwapProgressLink(
                "0xabc",
                evmPayload(Chain.Robinhood, SwapProvider.SWAPKIT.getSwapProviderId()),
            )
        assertEquals("https://track.swapkit.dev/?hash=0xabc&chainId=4663", link)
    }

    @Test
    fun `same-chain Solana swap with empty swapFee still yields Helius Track link`() {
        // Regression for #5202: feeless routes (swapFee defaults to "") must not drop the tracker.
        val hash = "solanaTxHash123"
        val link =
            repository.getSwapProgressLink(
                hash,
                evmPayload(
                    Chain.Solana,
                    SwapProvider.ONEINCH.getSwapProviderId(),
                    toChain = Chain.Solana,
                    swapFee = "",
                ),
            )
        assertEquals("https://orb.helius.dev/tx/$hash", link)
    }

    @Test
    fun `non-SwapKit EVM route with empty swapFee still yields LiFi Track link`() {
        val hash = "0xdeadbeef"
        val link =
            repository.getSwapProgressLink(
                hash,
                evmPayload(Chain.Ethereum, SwapProvider.LIFI.getSwapProviderId(), swapFee = ""),
            )
        assertEquals("https://scan.li.fi/tx/$hash", link)
    }

    @Test
    fun `all chains produce address links without throwing`() {
        for (chain in Chain.entries) {
            val link = repository.getAddressLink(chain, "test_address")
            assertTrue(link.isNotEmpty(), "Address link for ${chain.name} should not be empty")
        }
    }

    @Test
    fun `Etherscan-family token link points at the contract page`() {
        val contract = "0xdAC17F958D2ee523a2206206994597C13D831ec7"
        assertEquals(
            "https://etherscan.io/token/$contract",
            repository.getTokenLink(Chain.Ethereum, contract),
        )
    }

    @Test
    fun `chains whose explorer uses its own token path get that path`() {
        assertEquals(
            "https://tronscan.org/#/token20/TR7NHq",
            repository.getTokenLink(Chain.Tron, "TR7NHq"),
        )
        assertEquals(
            "https://suiscan.xyz/mainnet/coin/0x2::sui::SUI",
            repository.getTokenLink(Chain.Sui, "0x2::sui::SUI"),
        )
        assertEquals(
            "https://orb.helius.dev/address/EPjFWmint",
            repository.getTokenLink(Chain.Solana, "EPjFWmint"),
        )
    }

    @Test
    fun `chains with no per-token page have no token link`() {
        // The UTXO family, the Cosmos-SDK chains and the Substrate chains have no contract to
        // address, so the caller falls back to the holder's address page instead of linking to a
        // URL that would 404.
        assertEquals(null, repository.getTokenLink(Chain.Bitcoin, "whatever"))
        assertEquals(null, repository.getTokenLink(Chain.GaiaChain, "whatever"))
        assertEquals(null, repository.getTokenLink(Chain.ThorChain, "whatever"))
        assertEquals(null, repository.getTokenLink(Chain.Qbtc, "whatever"))
    }

    @Test
    fun `an empty contract address has no token link`() {
        assertEquals(null, repository.getTokenLink(Chain.Ethereum, ""))
    }

    @Test
    fun `every token link that exists is an https URL carrying the contract`() {
        for (chain in Chain.entries) {
            val link = repository.getTokenLink(chain, "CONTRACT123") ?: continue
            assertTrue(link.startsWith("https://"), "Token link for ${chain.name} should be https")
            assertTrue(
                link.contains("CONTRACT123"),
                "Token link for ${chain.name} should carry the contract",
            )
        }
    }

    private fun coin(chain: Chain) = Coin.EMPTY.copy(chain = chain)

    private fun swapKitNativePayload(srcChain: Chain) =
        SwapPayload.SwapKit(
            SwapKitSwapPayloadJson(
                fromCoin = coin(srcChain),
                toCoin = coin(Chain.Ethereum),
                fromAmount = BigInteger.ONE,
                toAmountDecimal = BigDecimal.ONE,
                txType = SwapKitSwapPayloadJson.TX_TYPE_PSBT,
                txPayload = ByteArray(0),
                targetAddress = "addr",
            )
        )

    private fun evmPayload(
        srcChain: Chain,
        provider: String,
        toChain: Chain = Chain.Solana,
        swapFee: String = "0",
    ) =
        SwapPayload.EVM(
            EVMSwapPayloadJson(
                fromCoin = coin(srcChain),
                toCoin = coin(toChain),
                fromAmount = BigInteger.ONE,
                toAmountDecimal = BigDecimal.ONE,
                quote =
                    EVMSwapQuoteJson(
                        dstAmount = "1",
                        tx =
                            OneInchSwapTxJson(
                                from = "from",
                                to = "to",
                                gas = 0,
                                data = "0x",
                                value = "0",
                                gasPrice = "0",
                                swapFee = swapFee,
                            ),
                    ),
                provider = provider,
            )
        )
}
