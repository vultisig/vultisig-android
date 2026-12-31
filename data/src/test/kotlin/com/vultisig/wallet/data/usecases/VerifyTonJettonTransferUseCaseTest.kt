package com.vultisig.wallet.data.usecases

import com.vultisig.wallet.data.api.chains.ton.AddressEntryJson
import com.vultisig.wallet.data.api.chains.ton.JettonWalletJson
import com.vultisig.wallet.data.api.chains.ton.JettonWalletsJson
import com.vultisig.wallet.data.api.chains.ton.TonApi
import com.vultisig.wallet.data.api.chains.ton.TonApiAccountAddressJson
import com.vultisig.wallet.data.api.chains.ton.TonApiJettonBalanceJson
import com.vultisig.wallet.data.api.chains.ton.TonApiJettonPreviewJson
import com.vultisig.wallet.data.api.chains.ton.TonJettonMetadata
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coin
import com.vultisig.wallet.data.models.Coins
import com.vultisig.wallet.data.models.Vault
import com.vultisig.wallet.data.models.payload.BlockChainSpecific
import com.vultisig.wallet.data.models.payload.KeysignPayload
import com.vultisig.wallet.data.repositories.ChainAccountAddressRepository
import com.vultisig.wallet.data.usecases.TonJettonTransferRefusedException.Reason
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.math.BigInteger
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows

class VerifyTonJettonTransferUseCaseTest {

    private val tonApi: TonApi = mockk()
    private val chainAccountAddressRepository: ChainAccountAddressRepository = mockk()

    // WalletCore's converter is native, so the test normalizes only the spellings it uses.
    private val useCase =
        VerifyTonJettonTransferUseCase(tonApi, chainAccountAddressRepository) { address ->
            CANONICAL[address] ?: address.ifEmpty { null }
        }

    @BeforeEach
    fun setUp() {
        coEvery { tonApi.getAccountJetton(any(), any()) } returns null
        coEvery { chainAccountAddressRepository.getAddress(any<Chain>(), any()) } returns
            (VAULT_ADDRESS to VAULT_PUBLIC_KEY)
        coEvery { tonApi.getJettonWallet(VAULT_ADDRESS, any()) } answers
            {
                val master = secondArg<String>()
                JettonWalletsJson(
                    jettonWallets =
                        listOf(
                            JettonWalletJson(
                                address = RAW_JETTON_WALLET,
                                jetton = master,
                                balance = "1",
                            )
                        ),
                    addressBook = mapOf(RAW_JETTON_WALLET to AddressEntryJson(JETTON_WALLET)),
                )
            }
    }

    @Test
    fun `curated USDT passes on a vault without USDT without reading metadata`() = runTest {
        assertDoesNotThrow { useCase(payload(Coins.Ton.USDT), emptyVault()) }

        coVerify(exactly = 0) { tonApi.getJettonMetadata(any()) }
    }

    @Test
    fun `curated stTON passes on a vault without stTON without reading metadata`() = runTest {
        assertDoesNotThrow { useCase(payload(Coins.Ton.STTON), emptyVault()) }

        coVerify(exactly = 0) { tonApi.getJettonMetadata(any()) }
    }

    @Test
    fun `curated master matches when the payload spells it raw`() = runTest {
        val coin = Coins.Ton.USDT.copy(contractAddress = RAW_USDT_MASTER)

        assertDoesNotThrow { useCase(payload(coin), emptyVault()) }

        coVerify(exactly = 0) { tonApi.getJettonMetadata(any()) }
    }

    @Test
    fun `metadata symbol passes against a vault that names the master differently`() = runTest {
        coEvery { tonApi.getJettonMetadata(STTON_MASTER) } returns metadata("stGRAM", 9)
        val vault = emptyVault().copy(coins = listOf(Coins.Ton.STTON))

        assertDoesNotThrow { useCase(payload(Coins.Ton.STTON.copy(ticker = "stGRAM")), vault) }
    }

    @Test
    fun `a curated ticker on another master is refused`() = runTest {
        coEvery { tonApi.getJettonMetadata(FOO_MASTER) } returns metadata("FOO", 6)
        val coin = Coins.Ton.USDT.copy(contractAddress = FOO_MASTER)

        val error = assertThrows<TonJettonTransferRefusedException> { useCase(payload(coin), emptyVault()) }

        assertEquals(Reason.TokenMismatch, error.reason)
    }

    @Test
    fun `USDT with the wrong decimals is refused`() = runTest {
        val coin = Coins.Ton.USDT.copy(decimal = 9)

        val error = assertThrows<TonJettonTransferRefusedException> { useCase(payload(coin), emptyVault()) }

        assertEquals(Reason.TokenMismatch, error.reason)
    }

    @Test
    fun `the vault coin's decimals win over the curated entry's`() = runTest {
        val vault = emptyVault().copy(coins = listOf(Coins.Ton.USDT.copy(decimal = 9)))

        val error =
            assertThrows<TonJettonTransferRefusedException> {
                useCase(payload(Coins.Ton.USDT), vault)
            }

        assertEquals(Reason.TokenMismatch, error.reason)
    }

    @Test
    fun `an unlisted jetton passes on its metadata symbol and decimals`() = runTest {
        coEvery { tonApi.getJettonMetadata(FOO_MASTER) } returns metadata("FOO", 6)
        val coin = Coins.Ton.USDT.copy(ticker = "foo", contractAddress = FOO_MASTER)

        assertDoesNotThrow { useCase(payload(coin), emptyVault()) }
    }

    @Test
    fun `an unlisted jetton with the wrong decimals is refused`() = runTest {
        coEvery { tonApi.getJettonMetadata(FOO_MASTER) } returns metadata("FOO", 9)
        val coin = Coins.Ton.USDT.copy(ticker = "FOO", contractAddress = FOO_MASTER)

        val error = assertThrows<TonJettonTransferRefusedException> { useCase(payload(coin), emptyVault()) }

        assertEquals(Reason.TokenMismatch, error.reason)
    }

    @Test
    fun `unreadable metadata is refused as unverifiable`() = runTest {
        coEvery { tonApi.getJettonMetadata(FOO_MASTER) } returns null
        val coin = Coins.Ton.USDT.copy(ticker = "FOO", contractAddress = FOO_MASTER)

        val error = assertThrows<TonJettonTransferRefusedException> { useCase(payload(coin), emptyVault()) }

        assertEquals(Reason.Unverifiable, error.reason)
    }

    @Test
    fun `TonAPI's verified ticker passes for the same wallet and master`() = runTest {
        val holding = tonApiHolding()
        coEvery { tonApi.getJettonMetadata(FOO_MASTER) } returns metadata("FOO", 6)
        coEvery { tonApi.getAccountJetton(VAULT_ADDRESS, FOO_MASTER) } returns holding
        val coin = Coins.Ton.USDT.copy(ticker = "FOOTOKEN", contractAddress = FOO_MASTER)

        assertDoesNotThrow { useCase(payload(coin), emptyVault()) }
    }

    @Test
    fun `TonAPI alias must match the verified wallet, master, decimals and scale`() = runTest {
        val holding = tonApiHolding()
        val coin = Coins.Ton.USDT.copy(ticker = "FOOTOKEN", contractAddress = FOO_MASTER)
        coEvery { tonApi.getJettonMetadata(FOO_MASTER) } returns metadata("FOO", 6)
        val invalidHoldings =
            listOf(
                holding.copy(walletAddress = TonApiAccountAddressJson(OTHER_JETTON_WALLET)),
                holding.copy(jetton = holding.jetton.copy(address = "EQ_other_master")),
                holding.copy(jetton = holding.jetton.copy(verification = "none")),
                holding.copy(jetton = holding.jetton.copy(decimals = JsonPrimitive(9))),
                holding.copy(jetton = holding.jetton.copy(scaledUi = JsonObject(emptyMap()))),
            )

        invalidHoldings.forEach {
            coEvery { tonApi.getAccountJetton(VAULT_ADDRESS, FOO_MASTER) } returns it

            val error =
                assertThrows<TonJettonTransferRefusedException> {
                    useCase(payload(coin), emptyVault())
                }

            assertEquals(Reason.TokenMismatch, error.reason)
        }
    }

    @Test
    fun `a TonAPI ticker cannot override mismatched decimals from the master metadata`() = runTest {
        val coin = Coins.Ton.USDT.copy(ticker = "FOOTOKEN", contractAddress = FOO_MASTER)
        coEvery { tonApi.getJettonMetadata(FOO_MASTER) } returns metadata("FOO", 9)

        val error =
            assertThrows<TonJettonTransferRefusedException> { useCase(payload(coin), emptyVault()) }

        assertEquals(Reason.TokenMismatch, error.reason)
        coVerify(exactly = 0) { tonApi.getAccountJetton(any(), any()) }
    }

    private fun tonApiHolding() =
        TonApiJettonBalanceJson(
            balance = "1",
            walletAddress = TonApiAccountAddressJson(RAW_JETTON_WALLET),
            jetton =
                TonApiJettonPreviewJson(
                    address = FOO_MASTER,
                    symbol = "Footoken",
                    verification = "whitelist",
                    decimals = JsonPrimitive(6),
                ),
        )

    @Test
    fun `a jetton wallet that is not the vault's is still refused`() = runTest {
        val error =
            assertThrows<TonJettonTransferRefusedException> {
                useCase(payload(Coins.Ton.USDT, jettonAddress = OTHER_JETTON_WALLET), emptyVault())
            }

        assertEquals(Reason.TokenMismatch, error.reason)
    }

    private fun emptyVault() = Vault(id = "vault", name = "vault")

    private fun metadata(ticker: String, decimals: Int) =
        TonJettonMetadata(ticker = ticker, decimals = decimals, logo = null)

    private fun payload(coin: Coin, jettonAddress: String = JETTON_WALLET) =
        KeysignPayload(
            coin = coin.copy(address = VAULT_ADDRESS, hexPublicKey = VAULT_PUBLIC_KEY),
            toAddress = "EQ_recipient",
            toAmount = BigInteger.ONE,
            blockChainSpecific =
                BlockChainSpecific.Ton(
                    sequenceNumber = 1u,
                    expireAt = 2u,
                    bounceable = true,
                    jettonAddress = jettonAddress,
                ),
            vaultPublicKeyECDSA = "",
            vaultLocalPartyID = "",
            libType = null,
            wasmExecuteContractPayload = null,
        )

    private companion object {
        const val VAULT_ADDRESS = "EQ_vault"
        const val VAULT_PUBLIC_KEY = "abcdef"
        const val JETTON_WALLET = "EQ_vault_jetton_wallet"
        const val RAW_JETTON_WALLET = "0:vault_jetton_wallet"
        const val OTHER_JETTON_WALLET = "EQ_other_jetton_wallet"
        const val STTON_MASTER = "EQDNhy-nxYFgUqzfUzImBEP67JqsyMIcyk2S5_RwNNEYku0k"
        const val RAW_USDT_MASTER = "0:usdt_master"
        const val FOO_MASTER = "EQ_foo_master"

        val CANONICAL =
            mapOf(
                RAW_USDT_MASTER to Coins.Ton.USDT.contractAddress,
                RAW_JETTON_WALLET to JETTON_WALLET,
            )
    }
}
