@file:OptIn(ExperimentalCoroutinesApi::class)

package com.vultisig.wallet.data.blockchain.ton

import com.vultisig.wallet.data.api.chains.ton.TonAccountStakingInfoJson
import com.vultisig.wallet.data.api.chains.ton.TonStakingApi
import com.vultisig.wallet.data.api.chains.ton.TonStakingPoolInfoJson
import com.vultisig.wallet.data.blockchain.model.StakingDetails
import com.vultisig.wallet.data.blockchain.model.StakingDetails.Companion.generateId
import com.vultisig.wallet.data.models.Coin
import com.vultisig.wallet.data.models.Coins
import com.vultisig.wallet.data.repositories.StakingDetailsRepository
import com.vultisig.wallet.data.utils.NetworkException
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.math.BigInteger
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

internal class TonDeFiBalanceServiceTest {

    private val api: TonStakingApi = mockk(relaxed = true)
    private val liquid: TonLiquidStakingService = mockk()
    private val repo: StakingDetailsRepository = mockk(relaxed = true)
    private val service = TonDeFiBalanceService(api, liquid, repo)

    private val address = "EQself"
    private val vaultId = "vault-1"

    @BeforeEach
    fun setUp() {
        // Default: no Tonstakers position. Individual tests override.
        coEvery { liquid.getPosition(address) } returns
            TonLiquidPosition(tsTonBalance = BigInteger.ZERO, jettonWalletAddress = null)
        // Default: nothing persisted. The relaxed repo would otherwise answer with mock rows.
        coEvery { repo.getStakingDetailsByCoindId(vaultId, Coins.Ton.TON.id) } returns null
        coEvery { repo.getStakingDetailsByCoindId(vaultId, Coins.Ton.TSTON.id) } returns null
    }

    @Test
    fun `a Tonstakers position is its own balance alongside the nominator stake`() = runTest {
        coEvery { api.getNominatorPools(address) } returns
            listOf(position(pool = "0:big", amount = 50_000_000_000, pendingDeposit = 0))
        coEvery { api.getStakingPool("0:big") } returns TonStakingPoolInfoJson(apy = 5.0)
        coEvery { liquid.getPosition(address) } returns
            TonLiquidPosition(
                tsTonBalance = BigInteger.valueOf(4_300_000_000),
                jettonWalletAddress = "EQjettonWallet",
            )

        val balances = service.getRemoteDeFiBalance(address, vaultId).single().balances

        assertEquals(2, balances.size)
        assertEquals(
            BigInteger.valueOf(50_000_000_000),
            balances.first { it.coin == Coins.Ton.TON }.amount,
        )
        // Reported in tsTON, so the row prices it against the tsTON rate rather than TON's.
        assertEquals(
            BigInteger.valueOf(4_300_000_000),
            balances.first { it.coin == Coins.Ton.TSTON }.amount,
        )
    }

    @Test
    fun `a liquid-only holder still gets a position`() = runTest {
        coEvery { api.getNominatorPools(address) } returns emptyList()
        coEvery { liquid.getPosition(address) } returns
            TonLiquidPosition(
                tsTonBalance = BigInteger.valueOf(4_300_000_000),
                jettonWalletAddress = "EQjettonWallet",
            )

        val balance = service.getRemoteDeFiBalance(address, vaultId).single().balances.single()

        assertEquals(Coins.Ton.TSTON, balance.coin)
        assertEquals(BigInteger.valueOf(4_300_000_000), balance.amount)
    }

    @Test
    fun `a failed Tonstakers read does not cost the nominator position its row`() = runTest {
        coEvery { api.getNominatorPools(address) } returns
            listOf(position(pool = "0:big", amount = 50_000_000_000, pendingDeposit = 0))
        coEvery { api.getStakingPool("0:big") } returns TonStakingPoolInfoJson(apy = 5.0)
        coEvery { liquid.getPosition(address) } throws RuntimeException("tonapi down")

        val balance = service.getRemoteDeFiBalance(address, vaultId).single().balances.single()

        assertEquals(Coins.Ton.TON, balance.coin)
        assertEquals(BigInteger.valueOf(50_000_000_000), balance.amount)
    }

    @Test
    fun `staked balance is the largest pool's amount plus pending deposit`() = runTest {
        coEvery { api.getNominatorPools(address) } returns
            listOf(
                position(pool = "0:small", amount = 10, pendingDeposit = 0),
                position(pool = "0:big", amount = 50_000_000_000, pendingDeposit = 800_000_000),
            )
        coEvery { api.getStakingPool("0:big") } returns TonStakingPoolInfoJson(apy = 5.0)
        coEvery { repo.getStakingDetailsByCoindId(vaultId, Coins.Ton.TON.id) } returns null

        val result = service.getRemoteDeFiBalance(address, vaultId)

        val balance = result.single().balances.single()
        assertEquals(Coins.Ton.TON, balance.coin)
        assertEquals(BigInteger.valueOf(50_800_000_000), balance.amount)
        // tonapi `apy` is a percentage (5.0 = 5%); it must persist as a fraction (0.05) since the
        // DeFi screen's formatPercentage multiplies by 100.
        coVerify {
            repo.saveStakingDetails(
                vaultId,
                match { it.stakeAmount == balance.amount && it.apr == 0.05 },
            )
        }
    }

    @Test
    fun `APY lookup failure still surfaces the staked position`() = runTest {
        coEvery { api.getNominatorPools(address) } returns
            listOf(position(pool = "0:big", amount = 50_000_000_000, pendingDeposit = 0))
        coEvery { api.getStakingPool(any()) } throws NetworkException(500, "boom")

        val result = service.getRemoteDeFiBalance(address, vaultId)

        assertEquals(BigInteger.valueOf(50_000_000_000), result.single().balances.single().amount)
    }

    @Test
    fun `network failure falls back to the cached stake instead of erasing it`() = runTest {
        coEvery { api.getNominatorPools(address) } throws NetworkException(503, "down")
        coEvery { repo.getStakingDetailsByCoindId(vaultId, Coins.Ton.TON.id) } returns
            stakingDetails(BigInteger.valueOf(42_000_000_000))

        val result = service.getRemoteDeFiBalance(address, vaultId)

        assertEquals(BigInteger.valueOf(42_000_000_000), result.single().balances.single().amount)
    }

    @Test
    fun `a failed nominator read keeps the Tonstakers position it already had`() = runTest {
        coEvery { api.getNominatorPools(address) } throws NetworkException(503, "down")
        coEvery { repo.getStakingDetailsByCoindId(vaultId, Coins.Ton.TON.id) } returns
            stakingDetails(BigInteger.valueOf(42_000_000_000))
        coEvery { liquid.getPosition(address) } returns
            TonLiquidPosition(
                tsTonBalance = BigInteger.valueOf(4_300_000_000),
                jettonWalletAddress = "EQjettonWallet",
            )

        val balances = service.getRemoteDeFiBalance(address, vaultId).single().balances

        assertEquals(2, balances.size)
        assertEquals(
            BigInteger.valueOf(42_000_000_000),
            balances.first { it.coin == Coins.Ton.TON }.amount,
        )
        assertEquals(
            BigInteger.valueOf(4_300_000_000),
            balances.first { it.coin == Coins.Ton.TSTON }.amount,
        )
    }

    @Test
    fun `liquid-staking position is excluded and persisted as zero`() = runTest {
        coEvery { api.getNominatorPools(address) } returns
            listOf(position(pool = "0:tonstakers", amount = 50_000_000_000, pendingDeposit = 0))
        coEvery { api.getStakingPool("0:tonstakers") } returns
            TonStakingPoolInfoJson(
                apy = 5.0,
                implementation = TonNominatorPool.IMPLEMENTATION_LIQUID_TF,
            )
        coEvery { repo.getStakingDetailsByCoindId(vaultId, Coins.Ton.TON.id) } returns null

        val result = service.getRemoteDeFiBalance(address, vaultId)

        assertEquals(emptyList(), result)
        coVerify { repo.saveStakingDetails(vaultId, match { it.stakeAmount == BigInteger.ZERO }) }
    }

    @Test
    fun `a ready-only withdrawal is emitted as stake`() = runTest {
        coEvery { api.getNominatorPools(address) } returns
            listOf(
                TonAccountStakingInfoJson(pool = "0:whales", amount = 0, readyWithdraw = 50_000_000_000)
            )
        coEvery { api.getStakingPool("0:whales") } returns TonStakingPoolInfoJson(apy = 5.0)
        coEvery { repo.getStakingDetailsByCoindId(vaultId, Coins.Ton.TON.id) } returns null

        val balances = service.getRemoteDeFiBalance(address, vaultId).single().balances

        assertEquals(BigInteger.valueOf(50_000_000_000), balances.single().amount)
    }

    @Test
    fun `no positions yields an empty balance`() = runTest {
        coEvery { api.getNominatorPools(address) } returns emptyList()

        assertEquals(emptyList(), service.getRemoteDeFiBalance(address, vaultId))
    }

    @Test
    fun `the cached read returns the persisted Tonstakers position alongside the stake`() =
        runTest {
            coEvery { repo.getStakingDetailsByCoindId(vaultId, Coins.Ton.TON.id) } returns
                stakingDetails(BigInteger.valueOf(42_000_000_000))
            coEvery { repo.getStakingDetailsByCoindId(vaultId, Coins.Ton.TSTON.id) } returns
                stakingDetails(BigInteger.valueOf(4_300_000_000), coin = Coins.Ton.TSTON)

            val balances = service.getCacheDeFiBalance(address, vaultId).single().balances

            assertEquals(2, balances.size)
            assertEquals(
                BigInteger.valueOf(42_000_000_000),
                balances.first { it.coin == Coins.Ton.TON }.amount,
            )
            assertEquals(
                BigInteger.valueOf(4_300_000_000),
                balances.first { it.coin == Coins.Ton.TSTON }.amount,
            )
            coVerify(exactly = 0) { liquid.getPosition(any()) }
        }

    @Test
    fun `the cached read keeps a liquid-only holder's position`() = runTest {
        coEvery { repo.getStakingDetailsByCoindId(vaultId, Coins.Ton.TSTON.id) } returns
            stakingDetails(BigInteger.valueOf(4_300_000_000), coin = Coins.Ton.TSTON)

        val balance = service.getCacheDeFiBalance(address, vaultId).single().balances.single()

        assertEquals(Coins.Ton.TSTON, balance.coin)
        assertEquals(BigInteger.valueOf(4_300_000_000), balance.amount)
    }

    @Test
    fun `a Tonstakers read is persisted under the tsTON coin`() = runTest {
        coEvery { api.getNominatorPools(address) } returns emptyList()
        coEvery { liquid.getPosition(address) } returns
            TonLiquidPosition(
                tsTonBalance = BigInteger.valueOf(4_300_000_000),
                jettonWalletAddress = "EQjettonWallet",
            )

        service.getRemoteDeFiBalance(address, vaultId)

        coVerify {
            repo.saveStakingDetails(
                vaultId,
                match {
                    it.coin == Coins.Ton.TSTON &&
                        it.stakeAmount == BigInteger.valueOf(4_300_000_000) &&
                        it.id == Coins.Ton.TSTON.generateId(nodeAddress = vaultId)
                },
            )
        }
    }

    @Test
    fun `a failed Tonstakers read falls back to the persisted position without overwriting it`() =
        runTest {
            coEvery { api.getNominatorPools(address) } returns
                listOf(position(pool = "0:big", amount = 50_000_000_000, pendingDeposit = 0))
            coEvery { api.getStakingPool("0:big") } returns TonStakingPoolInfoJson(apy = 5.0)
            coEvery { liquid.getPosition(address) } throws RuntimeException("tonapi down")
            coEvery { repo.getStakingDetailsByCoindId(vaultId, Coins.Ton.TSTON.id) } returns
                stakingDetails(BigInteger.valueOf(4_300_000_000), coin = Coins.Ton.TSTON)

            val balances = service.getRemoteDeFiBalance(address, vaultId).single().balances

            assertEquals(
                BigInteger.valueOf(4_300_000_000),
                balances.first { it.coin == Coins.Ton.TSTON }.amount,
            )
            coVerify(exactly = 0) {
                repo.saveStakingDetails(vaultId, match { it.coin == Coins.Ton.TSTON })
            }
            coVerify(exactly = 0) {
                repo.updateStakingDetails(vaultId, match { it.coin == Coins.Ton.TSTON })
            }
        }

    @Test
    fun `a closed Tonstakers position clears the persisted amount`() = runTest {
        coEvery { api.getNominatorPools(address) } returns emptyList()
        coEvery { repo.getStakingDetailsByCoindId(vaultId, Coins.Ton.TSTON.id) } returns
            stakingDetails(BigInteger.valueOf(4_300_000_000), coin = Coins.Ton.TSTON)

        assertEquals(emptyList(), service.getRemoteDeFiBalance(address, vaultId))
        coVerify {
            repo.updateStakingDetails(
                vaultId,
                match { it.coin == Coins.Ton.TSTON && it.stakeAmount == BigInteger.ZERO },
            )
        }
    }

    @Test
    fun `an unchanged Tonstakers position is not rewritten`() = runTest {
        coEvery { api.getNominatorPools(address) } returns emptyList()
        coEvery { liquid.getPosition(address) } returns
            TonLiquidPosition(
                tsTonBalance = BigInteger.valueOf(4_300_000_000),
                jettonWalletAddress = "EQjettonWallet",
            )
        coEvery { repo.getStakingDetailsByCoindId(vaultId, Coins.Ton.TSTON.id) } returns
            stakingDetails(BigInteger.valueOf(4_300_000_000), coin = Coins.Ton.TSTON)

        service.getRemoteDeFiBalance(address, vaultId)

        coVerify(exactly = 0) {
            repo.saveStakingDetails(vaultId, match { it.coin == Coins.Ton.TSTON })
        }
        coVerify(exactly = 0) {
            repo.updateStakingDetails(vaultId, match { it.coin == Coins.Ton.TSTON })
        }
    }

    @Test
    fun `two vaults holding tsTON each keep their own cached position`() = runTest {
        val table = InMemoryStakingDetailsRepository()
        val liquidA: TonLiquidStakingService = mockk()
        val liquidB: TonLiquidStakingService = mockk()
        coEvery { liquidA.getPosition("EQa") } returns
            TonLiquidPosition(BigInteger.valueOf(1_000_000_000), "EQjettonA")
        coEvery { liquidB.getPosition("EQb") } returns
            TonLiquidPosition(BigInteger.valueOf(2_000_000_000), "EQjettonB")
        coEvery { api.getNominatorPools(any()) } returns emptyList()
        val serviceA = TonDeFiBalanceService(api, liquidA, table)
        val serviceB = TonDeFiBalanceService(api, liquidB, table)

        serviceA.getRemoteDeFiBalance("EQa", "vault-a")
        serviceB.getRemoteDeFiBalance("EQb", "vault-b")

        assertEquals(
            BigInteger.valueOf(1_000_000_000),
            serviceA.getCacheDeFiBalance("EQa", "vault-a").single().balances.single().amount,
        )
        assertEquals(
            BigInteger.valueOf(2_000_000_000),
            serviceB.getCacheDeFiBalance("EQb", "vault-b").single().balances.single().amount,
        )
    }

    /**
     * Mirrors `StakingDetailsDao`: one table keyed on the row id alone, insert as REPLACE, update
     * matching on the id, reads by vault and coin.
     */
    private class InMemoryStakingDetailsRepository : StakingDetailsRepository {
        private val rows = linkedMapOf<String, Pair<String, StakingDetails>>()

        override suspend fun getStakingDetails(vaultId: String) =
            rows.values.filter { it.first == vaultId }.map { it.second }

        override suspend fun getStakingDetailsByCoindId(vaultId: String, coinId: String) =
            rows.values.firstOrNull { it.first == vaultId && it.second.coin.id == coinId }?.second

        override suspend fun getStakingDetailsById(vaultId: String, id: String) =
            rows[id]?.takeIf { it.first == vaultId }?.second

        override suspend fun saveStakingDetails(vaultId: String, stakingDetails: StakingDetails) {
            rows[stakingDetails.id] = vaultId to stakingDetails
        }

        override suspend fun saveAllStakingDetails(
            vaultId: String,
            stakingDetailsList: List<StakingDetails>,
        ) = stakingDetailsList.forEach { saveStakingDetails(vaultId, it) }

        override suspend fun updateStakingDetails(vaultId: String, stakingDetails: StakingDetails) {
            if (stakingDetails.id in rows) rows[stakingDetails.id] = vaultId to stakingDetails
        }

        override suspend fun deleteStakingDetails(vaultId: String) {
            rows.values.removeAll { it.first == vaultId }
        }

        override suspend fun deleteStakingDetails(vaultId: String, coinId: String) {
            rows.values.removeAll { it.first == vaultId && it.second.coin.id == coinId }
        }
    }

    private fun position(pool: String, amount: Long, pendingDeposit: Long) =
        TonAccountStakingInfoJson(pool = pool, amount = amount, pendingDeposit = pendingDeposit)

    private fun stakingDetails(amount: BigInteger, coin: Coin = Coins.Ton.TON) =
        StakingDetails(
            id = coin.generateId(),
            coin = coin,
            stakeAmount = amount,
            apr = null,
            estimatedRewards = null,
            nextPayoutDate = null,
            rewards = null,
            rewardsCoin = null,
        )
}
