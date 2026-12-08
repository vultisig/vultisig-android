package com.vultisig.wallet.data.repositories

import com.vultisig.wallet.data.api.CosmosApi
import com.vultisig.wallet.data.api.CosmosApiFactory
import com.vultisig.wallet.data.api.ThorChainApi
import com.vultisig.wallet.data.api.models.cosmos.CosmosBalance
import com.vultisig.wallet.data.db.dao.TokenValueDao
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coins
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.time.TestTimeSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/**
 * Pins [BalanceRepository.invalidateBankBalance], which the confirmation reload runs so a balance
 * cached between broadcast and the confirming block is not served again as the settled one.
 */
class BalanceRepositoryBankCacheTest {

    private val thorChainApi = mockk<ThorChainApi>(relaxed = true)
    private val cosmosApi = mockk<CosmosApi>(relaxed = true)
    private val cosmosApiFactory =
        mockk<CosmosApiFactory> { every { createCosmosApi(any()) } returns cosmosApi }
    private val tokenValueDao = mockk<TokenValueDao>(relaxed = true)

    private val repository =
        BalanceRepositoryImpl(
            thorChainApi = thorChainApi,
            blockchairApi = mockk(relaxed = true),
            evmApiFactory = mockk(relaxed = true),
            mayaChainApi = mockk(relaxed = true),
            cosmosApiFactory = cosmosApiFactory,
            solanaApi = mockk(relaxed = true),
            splTokenRepository = mockk(relaxed = true),
            tokenPriceRepository = mockk(relaxed = true),
            appCurrencyRepository = mockk(relaxed = true),
            tronResourceDataSource = mockk(relaxed = true),
            polkadotApi = mockk(relaxed = true),
            bittensorApi = mockk(relaxed = true),
            nearApi = mockk(),
            suiApi = mockk(relaxed = true),
            tonApi = mockk(relaxed = true),
            rippleApi = mockk(relaxed = true),
            tronApi = mockk(relaxed = true),
            cardanoApi = mockk(relaxed = true),
            tokenValueDao = tokenValueDao,
            thorchainDeFiBalanceService = mockk(relaxed = true),
            circleDeFiBalanceService = mockk(relaxed = true),
            mayaDeFiBalanceService = mockk(relaxed = true),
            tronDeFiBalanceService = mockk(relaxed = true),
            tonDeFiBalanceService = mockk(relaxed = true),
            cosmosStakingDeFiBalanceService = mockk(relaxed = true),
            solanaDeFiBalanceService = mockk(relaxed = true),
            transactionHistoryRepository = mockk(relaxed = true),
            utxoInFlightRepository = mockk(relaxed = true),
            timeSource = TestTimeSource(),
        )

    @Test
    fun `a dropped THORChain entry is read from the node again`() = runTest {
        coEvery { thorChainApi.getBalance(THOR_ADDRESS) } returns
            listOf(CosmosBalance(denom = "rune", amount = "100"))

        repository.getTokenValue(THOR_ADDRESS, Coins.ThorChain.RUNE).first()
        repository.getTokenValue(THOR_ADDRESS, Coins.ThorChain.RUNE).first()
        coVerify(exactly = 1) { thorChainApi.getBalance(THOR_ADDRESS) }

        repository.invalidateBankBalance(Chain.ThorChain, THOR_ADDRESS)
        repository.getTokenValue(THOR_ADDRESS, Coins.ThorChain.RUNE).first()

        coVerify(exactly = 2) { thorChainApi.getBalance(THOR_ADDRESS) }
    }

    @Test
    fun `dropping a bank entry keeps the stored balance on screen`() = runTest {
        repository.invalidateBankBalance(Chain.ThorChain, THOR_ADDRESS)

        coVerify(exactly = 0) { tokenValueDao.deleteTokenValue(any(), any(), any(), any()) }
    }

    @Test
    fun `a Cosmos chain drops the entry its CosmosApi caches`() = runTest {
        repository.invalidateBankBalance(Chain.GaiaChain, COSMOS_ADDRESS)

        coVerify(exactly = 1) { cosmosApi.invalidateBalance(COSMOS_ADDRESS) }
    }

    @Test
    fun `the broadcast invalidation reaches the CosmosApi cache too`() = runTest {
        repository.invalidateBalance(COSMOS_ADDRESS, Coins.GaiaChain.ATOM)

        coVerify(exactly = 1) { cosmosApi.invalidateBalance(COSMOS_ADDRESS) }
    }

    @Test
    fun `a chain without a bank cache touches no Cosmos API`() = runTest {
        repository.invalidateBankBalance(Chain.Ethereum, "0xabc")

        verify(exactly = 0) { cosmosApiFactory.createCosmosApi(any()) }
    }

    private companion object {
        const val THOR_ADDRESS = "thor1sender"
        const val COSMOS_ADDRESS = "cosmos1sender"
    }
}
