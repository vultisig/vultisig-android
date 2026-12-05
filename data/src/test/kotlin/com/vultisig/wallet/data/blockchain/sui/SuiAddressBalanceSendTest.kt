package com.vultisig.wallet.data.blockchain.sui

import com.vultisig.wallet.data.api.chains.SuiAddressBalanceContext
import com.vultisig.wallet.data.api.chains.SuiApi
import com.vultisig.wallet.data.api.chains.SuiCoinMetadata
import com.vultisig.wallet.data.api.chains.SuiDryRunResponse
import com.vultisig.wallet.data.api.chains.SuiEffectGasUsed
import com.vultisig.wallet.data.api.chains.SuiEffectStatus
import com.vultisig.wallet.data.api.chains.SuiRpcException
import com.vultisig.wallet.data.api.chains.SuiTransactionEffects
import com.vultisig.wallet.data.api.models.SuiTransactionBlockResponse
import com.vultisig.wallet.data.chains.helpers.SuiPtbInput
import com.vultisig.wallet.data.chains.helpers.SuiPtbParser
import com.vultisig.wallet.data.crypto.Base58Codec
import com.vultisig.wallet.data.models.Coins
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.IOException
import java.math.BigInteger
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import vultisig.keysign.v1.SuiCoin

class SuiAddressBalanceSendTest {

    private val sui = Coins.Sui.SUI.copy(address = SENDER)
    private val usdc =
        sui.copy(ticker = "USDC", decimal = 6, contractAddress = USDC_TYPE, isNativeToken = false)

    @Test
    fun `native send from address balance only withdraws the amount and pays gas from it`() {
        val plan = plan(sui, coins = emptyList(), suiBalance = "2000000000", amount = "1000000000")

        plan.shouldNotBeNull()
        plan.withdrawal shouldBe BigInteger("1000000000")
        plan.ownedCoins shouldBe emptyList()
        plan.gasPayment.shouldBeNull()
    }

    @Test
    fun `native send tops owned coins up from address balance`() {
        val plan =
            plan(
                sui,
                coins = listOf(suiCoin(1, "600000000")),
                suiBalance = "500000000",
                amount = "1000000000",
            )

        plan.shouldNotBeNull()
        plan.withdrawal shouldBe BigInteger("400000000")
        plan.ownedCoins.map { it.objectId } shouldBe listOf(objectId(1))
        plan.gasPayment.shouldBeNull()
    }

    @Test
    fun `native send is refused when coins plus address balance miss amount plus gas by one`() {
        // 600M in coins + 403M - 1 in address balance is one MIST short of 1000M + 3M gas.
        val plan =
            plan(
                sui,
                coins = listOf(suiCoin(1, "600000000")),
                suiBalance = "402999999",
                amount = "1000000000",
            )

        plan.shouldBeNull()
    }

    @Test
    fun `token send pays gas from a covering SUI coin when one exists`() {
        val plan =
            plan(
                usdc,
                coins = listOf(suiCoin(7, "5000000")),
                suiBalance = "0",
                tokenBalance = "1000000",
                amount = "1000000",
            )

        plan.shouldNotBeNull()
        plan.gasPayment?.objectId shouldBe objectId(7)
        plan.withdrawal shouldBe BigInteger("1000000")
    }

    @Test
    fun `token send pays gas from the SUI address balance when no coin covers it`() {
        val plan =
            plan(
                usdc,
                coins = listOf(suiCoin(7, "2999999")),
                suiBalance = "3000000",
                tokenBalance = "1000000",
                amount = "1000000",
            )

        plan.shouldNotBeNull()
        plan.gasPayment.shouldBeNull()
    }

    @Test
    fun `token send is refused when nothing can pay gas`() {
        val plan =
            plan(
                usdc,
                coins = listOf(suiCoin(7, "2999999")),
                suiBalance = "2999999",
                tokenBalance = "1000000",
                amount = "1000000",
            )

        plan.shouldBeNull()
    }

    @Test
    fun `token send is refused when token coins plus address balance miss the amount`() {
        val plan =
            plan(
                usdc,
                coins = listOf(suiCoin(7, "5000000"), usdcCoin(2, "400000")),
                suiBalance = "0",
                tokenBalance = "599999",
                amount = "1000000",
            )

        plan.shouldBeNull()
    }

    @Test
    fun `prepare refines the gas budget from the dry run and signs that budget`() = runTest {
        val api = FakeSuiApi(context(suiBalance = "2000000000"), gasUsed = 1_000_000 to 1_000_000)

        val send =
            SuiAddressBalanceSendPreparer(api) { NONCE }
                .prepare(sui, RECIPIENT, BigInteger("1000000000"), coins = emptyList())

        send.shouldNotBeNull()
        val refined = BigInteger("2300000") // (1_000_000 + 1_000_000) * 115 / 100
        send.gasBudget shouldBe refined
        send.referenceGasPrice shouldBe BigInteger("100")
        SuiPtbParser.parse(send.transactionBytes).gasBudget shouldBe refined
        SuiPtbParser.parse(api.dryRuns.single()).gasBudget shouldBe
            SuiFeeService.SUI_DEFAULT_GAS_BUDGET
    }

    @Test
    fun `prepare withdraws exactly the amount of the requested token`() = runTest {
        val api =
            FakeSuiApi(
                context(suiBalance = "5000000", tokenBalance = "1000000"),
                gasUsed = 1_000_000 to 0,
            )

        val send =
            SuiAddressBalanceSendPreparer(api) { NONCE }
                .prepare(usdc, RECIPIENT, BigInteger("1000000"), coins = emptyList())

        val withdrawal =
            SuiPtbParser.parse(send.shouldNotBeNull().transactionBytes)
                .inputs
                .first()
                .shouldBeInstanceOf<SuiPtbInput.FundsWithdrawal>()
        withdrawal.maxAmount shouldBe BigInteger("1000000")
        withdrawal.coinType shouldBe USDC_TYPE
        api.requestedCoinType shouldBe USDC_TYPE
    }

    @Test
    fun `prepare returns null without a dry run when the combined balance falls short`() = runTest {
        val api = FakeSuiApi(context(suiBalance = "1000000"), gasUsed = 1 to 1)

        SuiAddressBalanceSendPreparer(api) { NONCE }
            .prepare(sui, RECIPIENT, BigInteger("1000000000"), coins = emptyList())
            .shouldBeNull()
        api.dryRuns shouldBe emptyList()
    }

    @Test
    fun `prepare re-checks coverage against the refined budget`() = runTest {
        // Covers amount + the 3M draft budget, but the dry run prices gas above what is left.
        val api = FakeSuiApi(context(suiBalance = "1003000000"), gasUsed = 3_000_000 to 0)

        SuiAddressBalanceSendPreparer(api) { NONCE }
            .prepare(sui, RECIPIENT, BigInteger("1000000000"), coins = emptyList())
            .shouldBeNull()
    }

    @Test
    fun `a simulation that reports an abort is not signed with a fallback budget`() = runTest {
        val api =
            FakeSuiApi(
                context(suiBalance = "2000000000"),
                dryRunError =
                    IllegalStateException("Simulation Error: InsufficientFundsForWithdraw"),
            )

        shouldThrow<IllegalStateException> {
            SuiAddressBalanceSendPreparer(api) { NONCE }
                .prepare(sui, RECIPIENT, BigInteger("1000000000"), coins = emptyList())
        }
    }

    @Test
    fun `a GraphQL RPC refusal fails closed rather than signing with a fallback budget`() =
        runTest {
            val api =
                FakeSuiApi(
                    context(suiBalance = "2000000000"),
                    dryRunError = SuiRpcException("simulation rejected"),
                )

            shouldThrow<SuiRpcException> {
                SuiAddressBalanceSendPreparer(api) { NONCE }
                    .prepare(sui, RECIPIENT, BigInteger("1000000000"), coins = emptyList())
            }
        }

    @Test
    fun `a transient transport failure falls back to the padded default budget`() = runTest {
        val api =
            FakeSuiApi(
                context(suiBalance = "2000000000"),
                dryRunError = IOException("node unreachable"),
            )

        val send =
            SuiAddressBalanceSendPreparer(api) { NONCE }
                .prepare(sui, RECIPIENT, BigInteger("1000000000"), coins = emptyList())

        send.shouldNotBeNull().gasBudget shouldBe BigInteger("3450000")
    }

    @Test
    fun `native MAX fee quote reserves gas from address balance and succeeds`() = runTest {
        val api = FakeSuiApi(context(suiBalance = "10000000"), gasUsed = 1_000_000 to 1_000_000)

        val send =
            SuiAddressBalanceSendPreparer(api) { NONCE }
                .prepare(sui, RECIPIENT, BigInteger("10000000"), coins = emptyList(), isMax = true)

        send.shouldNotBeNull().gasBudget shouldBe BigInteger("2300000")
    }

    @Test
    fun `native send falls back to covering SUI gas coin when address balance alone is short`() {
        val plan =
            plan(
                sui,
                coins = listOf(suiCoin(1, "0"), suiCoin(2, "2000000"), suiCoin(3, "3000000")),
                suiBalance = "2000000",
                amount = "4000000",
            )

        plan.shouldNotBeNull()
        plan.gasPayment?.objectId shouldBe objectId(3)
        plan.ownedCoins.map { it.objectId } shouldBe listOf(objectId(2))
        plan.withdrawal shouldBe BigInteger("2000000")
    }

    @Test
    fun `mixed native send spends excess from gas coin plus address balance withdrawal`() {
        // 9M SUI object + 1M address balance covers 7M send + 3M gas via MergeCoins/SplitCoins(GasCoin).
        val plan =
            plan(
                sui,
                coins = listOf(suiCoin(9, "9000000")),
                suiBalance = "1000000",
                amount = "7000000",
            )

        plan.shouldNotBeNull()
        plan.spendFromGasCoin shouldBe true
        plan.gasPayment?.objectId shouldBe objectId(9)
        plan.ownedCoins shouldBe emptyList()
        plan.withdrawal shouldBe BigInteger("1000000")
    }

    private fun plan(
        coin: com.vultisig.wallet.data.models.Coin,
        coins: List<SuiCoin>,
        suiBalance: String,
        amount: String,
        tokenBalance: String = suiBalance,
    ) =
        SuiAddressBalancePlanner.plan(
            coins = coins,
            isNativeToken = coin.isNativeToken,
            coinType = if (coin.isNativeToken) "0x2::sui::SUI" else coin.contractAddress,
            sender = SENDER,
            recipient = RECIPIENT,
            amount = BigInteger(amount),
            gasBudget = BigInteger("3000000"),
            context = context(suiBalance, tokenBalance),
            nonce = NONCE,
        )

    private fun context(suiBalance: String, tokenBalance: String = suiBalance) =
        SuiAddressBalanceContext(
            suiAddressBalance = BigInteger(suiBalance),
            tokenAddressBalance = BigInteger(tokenBalance),
            epoch = 1332,
            referenceGasPrice = BigInteger("100"),
            chainIdentifier = "4btiuiMPvEENsttpZC7CZ53DruC3MAgfznDbASZ7DR6S",
        )

    private fun suiCoin(seed: Int, balance: String) = coin(seed, balance, "0x2::sui::SUI")

    private fun usdcCoin(seed: Int, balance: String) = coin(seed, balance, USDC_TYPE)

    private fun coin(seed: Int, balance: String, coinType: String) =
        SuiCoin(
            coinType = coinType,
            coinObjectId = objectId(seed),
            version = seed.toString(),
            digest = Base58Codec.encode(ByteArray(32) { (seed + it).toByte() }),
            balance = balance,
            previousTransaction = "",
        )

    private fun objectId(seed: Int) = "0x" + "%064x".format(seed)

    /** Answers only the calls an address-balance send makes; anything else is a wiring bug. */
    private class FakeSuiApi(
        private val context: SuiAddressBalanceContext,
        private val gasUsed: Pair<Int, Int> = 0 to 0,
        private val dryRunError: Exception? = null,
    ) : SuiApi {
        val dryRuns = mutableListOf<String>()
        var requestedCoinType: String? = null

        override suspend fun getAddressBalanceContext(
            address: String,
            coinType: String,
        ): SuiAddressBalanceContext {
            requestedCoinType = coinType
            return context
        }

        override suspend fun dryRunTransaction(transactionBytes: String): SuiDryRunResponse {
            dryRuns += transactionBytes
            dryRunError?.let { throw it }
            return SuiDryRunResponse(
                SuiTransactionEffects(
                    status = SuiEffectStatus("success"),
                    gasUsed =
                        SuiEffectGasUsed(
                            computationCost = gasUsed.first.toString(),
                            storageCost = gasUsed.second.toString(),
                        ),
                )
            )
        }

        override suspend fun getBalance(address: String, contractAddress: String): BigInteger =
            unexpected()

        override suspend fun getReferenceGasPrice(): BigInteger = unexpected()

        override suspend fun getAllCoins(address: String): List<SuiCoin> = unexpected()

        override suspend fun getHeldCoinTypes(address: String): List<String> = unexpected()

        override suspend fun getCoinMetadata(coinType: String): SuiCoinMetadata? = unexpected()

        override suspend fun executeTransactionBlock(
            unsignedTransaction: String,
            signature: String,
        ): String = unexpected()

        override suspend fun checkStatus(txHash: String): SuiTransactionBlockResponse? =
            unexpected()

        override suspend fun getLatestCheckpointSequenceNumber(): Long? = unexpected()

        private fun unexpected(): Nothing = error("not part of an address-balance send")
    }

    private companion object {
        const val SENDER = "0x000000000000000000000000000000000000000000000000000000000000000a"
        const val RECIPIENT = "0x0000000000000000000000000000000000000000000000000000000000000001"
        const val USDC_TYPE =
            "0xdba34672e30cb065b1f93e3ab55318768fd6fef66c15942c9f7cb846e2f900e7::usdc::USDC"
        const val NONCE = 12345678
    }
}
