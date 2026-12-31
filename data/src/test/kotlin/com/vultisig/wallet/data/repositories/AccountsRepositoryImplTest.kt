package com.vultisig.wallet.data.repositories

import com.vultisig.wallet.data.mappers.ChainAndTokensToAddressMapperImpl
import com.vultisig.wallet.data.models.Address
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coin
import com.vultisig.wallet.data.models.Coins
import com.vultisig.wallet.data.crypto.QbtcHelper
import com.vultisig.wallet.data.models.FiatValue
import com.vultisig.wallet.data.models.TokenBalance
import com.vultisig.wallet.data.models.TokenBalanceAndPrice
import com.vultisig.wallet.data.models.TokenBalanceWrapped
import com.vultisig.wallet.data.models.TokenValue
import com.vultisig.wallet.data.models.Vault
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.math.BigDecimal
import java.math.BigInteger
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class AccountsRepositoryImplTest {

    private lateinit var vaultRepository: VaultRepository
    private lateinit var balanceRepository: BalanceRepository
    private lateinit var tokenPriceRepository: TokenPriceRepository
    private lateinit var splTokenRepository: SplTokenRepository
    private lateinit var repository: AccountsRepositoryImpl

    @BeforeEach
    fun setUp() {
        vaultRepository = mockk()
        balanceRepository = mockk()
        tokenPriceRepository = mockk()
        splTokenRepository = mockk(relaxed = true)
        repository =
            AccountsRepositoryImpl(
                vaultRepository = vaultRepository,
                balanceRepository = balanceRepository,
                tokenPriceRepository = tokenPriceRepository,
                chainAndTokensToAddressMapper = ChainAndTokensToAddressMapperImpl(),
                splTokenRepository = splTokenRepository,
            )

        // After every chain resolves, loadAddressBalances recomputes fiat from the Room cache once
        // the price refresh lands. Default this read to a zero-priced snapshot; tests that care
        // about the recomputed terminal values override it per coin.
        coEvery { balanceRepository.getCachedTokenBalanceAndPrice(any(), any()) } coAnswers
            {
                balanceWithFiat(
                    amount = 0L,
                    fiat = 0L,
                    coin = secondArg<Coin>(),
                    price = BigDecimal.ZERO,
                )
            }
    }

    @Test
    fun `emits cached DB snapshot before network balances`() = runTest {
        val sol = Coins.Solana.SOL.copy(address = SOL_ADDRESS)
        stubVault(sol)
        coJustRun { tokenPriceRepository.refresh(any()) }

        // Cached DB balance present for SOL.
        coEvery { balanceRepository.getCachedTokenBalances(any(), any()) } returns
            listOf(wrapped(amount = CACHED, coin = sol))

        // Network balance is gated so it cannot win the race against the cached emit.
        val networkGate = CompletableDeferred<Unit>()
        every { balanceRepository.getTokenBalanceAndPrice(SOL_ADDRESS, sol) } returns
            gatedBalance(networkGate, amount = NETWORK, coin = sol)

        val emissions = mutableListOf<List<Address>>()
        val job = launch { repository.loadAddresses(VAULT_ID).collect(emissions::add) }

        advanceUntilIdle()

        // With the network call still blocked, the only thing the UI has seen is the cached row —
        // proving the early DB snapshot is always emitted first.
        assertTrue(emissions.isNotEmpty(), "expected a cached emission before the network returned")
        assertEquals(CACHED, emissions.first().solValue())

        networkGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(NETWORK, emissions.last().solValue())
        job.cancel()
    }

    @Test
    fun `streams each chain as it resolves without waiting for the slowest chain`() = runTest {
        val eth = Coins.Ethereum.ETH.copy(address = ETH_ADDRESS)
        val sol = Coins.Solana.SOL.copy(address = SOL_ADDRESS)
        stubVault(eth, sol)
        coJustRun { tokenPriceRepository.refresh(any()) }

        coEvery { balanceRepository.getCachedTokenBalances(any(), any()) } returns
            listOf(wrapped(amount = CACHED, coin = eth), wrapped(amount = CACHED, coin = sol))

        // ETH (EVM) resolves immediately via the batched Multicall3 path; SOL is gated (slow
        // chain).
        coEvery { balanceRepository.getEvmTokenBalancesAndPrices(ETH_ADDRESS, any()) } returns
            mapOf(eth.id to balance(amount = ETH_NETWORK, coin = eth))
        val solanaGate = CompletableDeferred<Unit>()
        every { balanceRepository.getTokenBalanceAndPrice(SOL_ADDRESS, sol) } returns
            gatedBalance(solanaGate, amount = SOL_NETWORK, coin = sol)

        val emissions = mutableListOf<List<Address>>()
        val job = launch { repository.loadAddresses(VAULT_ID).collect(emissions::add) }

        advanceUntilIdle()

        // ETH's balance must surface while SOL is still pending — the whole point of per-chain
        // streaming. Before the fix, no emission carried ETH's network value until SOL also
        // finished.
        val streamedEth = emissions.firstOrNull { it.value(Chain.Ethereum) == ETH_NETWORK }
        assertNotNull(streamedEth, "ETH balance should stream before the slow SOL chain resolves")
        assertEquals(
            CACHED,
            streamedEth.value(Chain.Solana),
            "SOL should still show its cached value while its network call is in flight",
        )
        // Exactly two emissions while SOL is gated — the cached snapshot and ETH's streamed update.
        // A batched implementation would only have emitted the cached snapshot at this point, so
        // the count, not just the presence of ETH_NETWORK, pins down the streaming behaviour.
        assertEquals(
            2,
            emissions.size,
            "expected cached + ETH-streamed emissions before SOL resolves",
        )

        solanaGate.complete(Unit)
        advanceUntilIdle()

        val finalEmission = emissions.last()
        assertEquals(ETH_NETWORK, finalEmission.value(Chain.Ethereum))
        assertEquals(SOL_NETWORK, finalEmission.value(Chain.Solana))
        job.cancel()
    }

    @Test
    fun `loadAddressBalances marks completion only after every chain resolves`() = runTest {
        val eth = Coins.Ethereum.ETH.copy(address = ETH_ADDRESS)
        val sol = Coins.Solana.SOL.copy(address = SOL_ADDRESS)
        stubVault(eth, sol)
        coJustRun { tokenPriceRepository.refresh(any()) }
        coEvery { balanceRepository.getCachedTokenBalances(any(), any()) } returns
            listOf(wrapped(amount = CACHED, coin = eth), wrapped(amount = CACHED, coin = sol))

        coEvery { balanceRepository.getEvmTokenBalancesAndPrices(ETH_ADDRESS, any()) } returns
            mapOf(eth.id to balance(amount = ETH_NETWORK, coin = eth))
        val solanaGate = CompletableDeferred<Unit>()
        every { balanceRepository.getTokenBalanceAndPrice(SOL_ADDRESS, sol) } returns
            gatedBalance(solanaGate, amount = SOL_NETWORK, coin = sol)

        // The terminal emission recomputes fiat from the cache; mirror the network balances there
        // so the persisted values carry through completion.
        coEvery { balanceRepository.getCachedTokenBalanceAndPrice(ETH_ADDRESS, eth) } returns
            balance(amount = ETH_NETWORK, coin = eth)
        coEvery { balanceRepository.getCachedTokenBalanceAndPrice(SOL_ADDRESS, sol) } returns
            balance(amount = SOL_NETWORK, coin = sol)

        val emissions = mutableListOf<AddressBalancesUpdate>()
        val job = launch { repository.loadAddressBalances(VAULT_ID).collect(emissions::add) }

        advanceUntilIdle()
        // While SOL is still in flight the load is not done, so nothing is marked complete.
        assertTrue(
            emissions.none { it.isComplete },
            "load must not report completion while a chain is still pending",
        )

        solanaGate.complete(Unit)
        advanceUntilIdle()

        // Exactly one terminal emission, it is the last, and it carries every network balance.
        assertEquals(1, emissions.count { it.isComplete })
        val terminal = emissions.last()
        assertTrue(terminal.isComplete)
        assertEquals(ETH_NETWORK, terminal.addresses.value(Chain.Ethereum))
        assertEquals(SOL_NETWORK, terminal.addresses.value(Chain.Solana))
        job.cancel()
    }

    @Test
    fun `loadAddresses drops the redundant terminal completion emission`() = runTest {
        val sol = Coins.Solana.SOL.copy(address = SOL_ADDRESS)
        stubVault(sol)
        coJustRun { tokenPriceRepository.refresh(any()) }
        coEvery { balanceRepository.getCachedTokenBalances(any(), any()) } returns
            listOf(wrapped(amount = CACHED, coin = sol))
        every { balanceRepository.getTokenBalanceAndPrice(SOL_ADDRESS, sol) } returns
            flowOf(balance(amount = NETWORK, coin = sol))

        val listEmissions = mutableListOf<List<Address>>()
        val balanceEmissions = mutableListOf<AddressBalancesUpdate>()
        val listJob = launch { repository.loadAddresses(VAULT_ID).collect(listEmissions::add) }
        val balanceJob = launch {
            repository.loadAddressBalances(VAULT_ID).collect(balanceEmissions::add)
        }

        advanceUntilIdle()

        // loadAddressBalances ends with a terminal completion emission that just repeats the last
        // snapshot; loadAddresses filters it out, so it emits exactly one fewer time while still
        // surfacing the final network balance.
        assertTrue(balanceEmissions.any { it.isComplete })
        assertEquals(balanceEmissions.size - 1, listEmissions.size)
        assertEquals(NETWORK, listEmissions.last().solValue())
        listJob.cancel()
        balanceJob.cancel()
    }

    @Test
    fun `EVM chain fetches all token balances through a single batched multicall`() = runTest {
        val eth = Coins.Ethereum.ETH.copy(address = ETH_ADDRESS)
        val aave = Coins.Ethereum.AAVE.copy(address = ETH_ADDRESS)
        stubVault(eth, aave)
        coJustRun { tokenPriceRepository.refresh(any()) }
        coEvery { balanceRepository.getCachedTokenBalances(any(), any()) } returns
            listOf(wrapped(amount = CACHED, coin = eth), wrapped(amount = CACHED, coin = aave))

        // One batched call resolves every EVM token on the chain.
        coEvery {
            balanceRepository.getEvmTokenBalancesAndPrices(ETH_ADDRESS, listOf(eth, aave))
        } returns
            mapOf(
                eth.id to balance(amount = ETH_NETWORK, coin = eth),
                aave.id to balance(amount = NETWORK, coin = aave),
            )

        val emissions = mutableListOf<List<Address>>()
        val job = launch { repository.loadAddresses(VAULT_ID).collect(emissions::add) }
        advanceUntilIdle()

        val ethAccounts =
            emissions.last().firstOrNull { it.chain == Chain.Ethereum }?.accounts.orEmpty()
        assertEquals(
            ETH_NETWORK,
            ethAccounts.firstOrNull { it.token.id == eth.id }?.tokenValue?.value?.toLong(),
        )
        assertEquals(
            NETWORK,
            ethAccounts.firstOrNull { it.token.id == aave.id }?.tokenValue?.value?.toLong(),
        )

        // Exactly one batched RPC for the chain, and the per-token path is never used for EVM.
        coVerify(exactly = 1) {
            balanceRepository.getEvmTokenBalancesAndPrices(ETH_ADDRESS, listOf(eth, aave))
        }
        verify(exactly = 0) { balanceRepository.getTokenBalanceAndPrice(ETH_ADDRESS, any()) }
        job.cancel()
    }

    @Test
    fun `balances stream before the price refresh completes and fiat updates once prices land`() =
        runTest {
            val sol = Coins.Solana.SOL.copy(address = SOL_ADDRESS)
            stubVault(sol)

            // The price refresh is slow/gated — it must not hold up the crypto amount.
            val priceGate = CompletableDeferred<Unit>()
            coEvery { tokenPriceRepository.refresh(any()) } coAnswers { priceGate.await() }

            coEvery { balanceRepository.getCachedTokenBalances(any(), any()) } returns
                listOf(wrapped(amount = CACHED, coin = sol))
            // Network balance resolves immediately; on a cold start its fiat is $0 because the
            // price
            // StateFlow is still empty.
            every { balanceRepository.getTokenBalanceAndPrice(SOL_ADDRESS, sol) } returns
                flowOf(balanceWithFiat(amount = NETWORK, fiat = 0L, coin = sol))
            // Once prices land, the Room cache yields the same balance, now priced.
            coEvery { balanceRepository.getCachedTokenBalanceAndPrice(SOL_ADDRESS, sol) } returns
                balanceWithFiat(amount = NETWORK, fiat = NETWORK, coin = sol)

            val emissions = mutableListOf<AddressBalancesUpdate>()
            val job = launch { repository.loadAddressBalances(VAULT_ID).collect(emissions::add) }

            advanceUntilIdle()

            // The crypto amount is already streamed even though the price refresh is still blocked
            // —
            // this is the decoupling the issue asks for. Before the fix the balance waited on
            // loadPrices.await().
            val streamed = emissions.last()
            assertEquals(NETWORK, streamed.addresses.solValue())
            assertEquals(0L, streamed.addresses.solFiat(), "fiat is not priced yet on cold start")
            assertTrue(
                emissions.none { it.isComplete },
                "load must not complete while the price refresh is pending",
            )

            priceGate.complete(Unit)
            advanceUntilIdle()

            // Once prices resolve, the terminal emission recomputes fiat from the cache.
            val terminal = emissions.last()
            assertTrue(terminal.isComplete)
            assertEquals(NETWORK, terminal.addresses.solValue())
            assertEquals(
                NETWORK,
                terminal.addresses.solFiat(),
                "fiat should populate once prices land, without a second balance fetch",
            )
            verify(exactly = 1) { balanceRepository.getTokenBalanceAndPrice(SOL_ADDRESS, sol) }
            coVerify(exactly = 1) {
                balanceRepository.getCachedTokenBalanceAndPrice(SOL_ADDRESS, sol)
            }
            job.cancel()
        }

    @Test
    fun `loadAddressBalances still completes when the fiat recompute fails`() = runTest {
        val sol = Coins.Solana.SOL.copy(address = SOL_ADDRESS)
        stubVault(sol)
        coJustRun { tokenPriceRepository.refresh(any()) }
        coEvery { balanceRepository.getCachedTokenBalances(any(), any()) } returns
            listOf(wrapped(amount = CACHED, coin = sol))
        every { balanceRepository.getTokenBalanceAndPrice(SOL_ADDRESS, sol) } returns
            flowOf(balance(amount = NETWORK, coin = sol))
        // The terminal recompute reads the cache; simulate a DB/cache read failure there.
        coEvery { balanceRepository.getCachedTokenBalanceAndPrice(SOL_ADDRESS, sol) } throws
            IllegalStateException("cache read failed")

        val emissions = mutableListOf<AddressBalancesUpdate>()
        val job = launch { repository.loadAddressBalances(VAULT_ID).collect(emissions::add) }
        advanceUntilIdle()

        // Completion must still fire — otherwise the pull-to-refresh spinner hangs — and it carries
        // the already-streamed balance with its last-known fiat.
        val terminal = emissions.last()
        assertTrue(terminal.isComplete, "load must complete even when the fiat recompute fails")
        assertEquals(NETWORK, terminal.addresses.solValue())
        job.cancel()
    }

    @Test
    fun `loadAddress surfaces balances even when the price refresh throws`() = runTest {
        val eth = Coins.Ethereum.ETH.copy(address = ETH_ADDRESS)
        val vault = Vault(id = VAULT_ID, name = "Test Vault", coins = listOf(eth))
        coEvery { vaultRepository.get(VAULT_ID) } returns vault
        // A failing refresh must not tear down the flow (catching await() alone would not, since
        // the async failure cancels the enclosing coroutineScope).
        coEvery { tokenPriceRepository.refresh(any()) } throws RuntimeException("coingecko 429")
        every { balanceRepository.getTokenBalanceAndPrice(ETH_ADDRESS, eth) } returns
            flowOf(balance(amount = ETH_NETWORK, coin = eth))
        coEvery { balanceRepository.getCachedTokenBalanceAndPrice(ETH_ADDRESS, eth) } returns
            balance(amount = ETH_NETWORK, coin = eth)

        val emissions = mutableListOf<Address>()
        // Collecting would throw without the fix; the assertion is that it completes normally.
        repository.loadAddress(VAULT_ID, Chain.Ethereum).collect(emissions::add)

        val finalEth = emissions.lastOrNull()?.accounts?.firstOrNull { it.token.id == eth.id }
        assertEquals(
            ETH_NETWORK,
            finalEth?.tokenValue?.value?.toLong(),
            "balance should surface even though the price refresh failed",
        )
    }

    @Test
    fun `SPL discovery claims each coin id once, the curated mint over a counterfeit`() = runTest {
        val sol = Coins.Solana.SOL.copy(address = SOL_ADDRESS)
        val counterfeit = unknownMint(ticker = "USDC", mint = COUNTERFEIT_USDC_MINT)
        val usdc = Coins.Solana.USDC.copy(address = SOL_ADDRESS)
        // The counterfeit is listed first: whichever mint the RPC happens to enumerate first must
        // not decide which one takes the id.
        stubSplDiscovery(sol, discovered = listOf(counterfeit, usdc))

        val emissions = mutableListOf<Address>()
        repository.loadAddress(VAULT_ID, Chain.Solana).collect(emissions::add)

        emissions.forEach { address ->
            val ids = address.accounts.map { it.token.id }
            assertEquals(ids.distinct(), ids, "every emission must carry each coin id once")
        }
        val discovered = emissions.last().accounts.filterNot { it.token.isNativeToken }
        assertEquals(listOf(usdc.contractAddress), discovered.map { it.token.contractAddress })
        coVerify(exactly = 1) { vaultRepository.addTokenToVault(VAULT_ID, usdc) }
        coVerify(exactly = 0) { vaultRepository.addTokenToVault(VAULT_ID, counterfeit) }
    }

    @Test
    fun `SPL discovery keeps the first of two unknown mints sharing a ticker`() = runTest {
        val sol = Coins.Solana.SOL.copy(address = SOL_ADDRESS)
        val first = unknownMint(ticker = "MEME", mint = "MintFirst111")
        val second = unknownMint(ticker = "MEME", mint = "MintSecond222")
        stubSplDiscovery(sol, discovered = listOf(first, second))

        val emissions = mutableListOf<Address>()
        repository.loadAddress(VAULT_ID, Chain.Solana).collect(emissions::add)

        val discovered = emissions.last().accounts.filterNot { it.token.isNativeToken }
        assertEquals(listOf(first.contractAddress), discovered.map { it.token.contractAddress })
        coVerify(exactly = 1) { vaultRepository.addTokenToVault(VAULT_ID, first) }
        coVerify(exactly = 0) { vaultRepository.addTokenToVault(VAULT_ID, second) }
    }

    @Test
    fun `SPL discovery does not claim an id the vault already holds or has disabled`() = runTest {
        val sol = Coins.Solana.SOL.copy(address = SOL_ADDRESS)
        // Wrapped SOL is an SPL token whose symbol is the native coin's, so it lands on SOL's id.
        val wrappedSol =
            unknownMint(ticker = "SOL", mint = "So11111111111111111111111111111111111111112")
        val usdt = Coins.Solana.USDT.copy(address = SOL_ADDRESS)
        stubSplDiscovery(sol, discovered = listOf(wrappedSol, usdt), disabledIds = listOf(usdt.id))

        val emissions = mutableListOf<Address>()
        repository.loadAddress(VAULT_ID, Chain.Solana).collect(emissions::add)

        assertEquals(listOf(sol.id), emissions.last().accounts.map { it.token.id })
        coVerify(exactly = 0) { vaultRepository.addTokenToVault(any(), any()) }
    }

    @Test
    fun `SPL discovery does not list an unknown mint under a curated id the vault does not hold`() =
        runTest {
            val sol = Coins.Solana.SOL.copy(address = SOL_ADDRESS)
            // Held without the real USDC, the counterfeit has no curated mint to lose the id to;
            // it must still not be persisted, or the vault would show it as USDC.
            val counterfeit = unknownMint(ticker = "USDC", mint = COUNTERFEIT_USDC_MINT)
            val meme = unknownMint(ticker = "MEME", mint = "MintFirst111")
            stubSplDiscovery(sol, discovered = listOf(counterfeit, meme))

            val emissions = mutableListOf<Address>()
            repository.loadAddress(VAULT_ID, Chain.Solana).collect(emissions::add)

            assertEquals(listOf(sol.id, meme.id), emissions.last().accounts.map { it.token.id })
            coVerify(exactly = 1) { vaultRepository.addTokenToVault(VAULT_ID, meme) }
            coVerify(exactly = 0) { vaultRepository.addTokenToVault(VAULT_ID, counterfeit) }
        }

    @Test
    fun `loadAddress swaps a curated id's row carrying another mint for the curated coin`() =
        runTest {
            val sol = Coins.Solana.SOL.copy(address = SOL_ADDRESS)
            // What a vault that lost the pre-#5883 race still holds: the USDC id, the
            // counterfeit's mint, and the derived key every Solana row of the vault shares.
            val drifted =
                unknownMint(ticker = "USDC", mint = COUNTERFEIT_USDC_MINT)
                    .copy(hexPublicKey = SOL_PUBLIC_KEY)
            val corrected =
                Coins.Solana.USDC.copy(address = SOL_ADDRESS, hexPublicKey = SOL_PUBLIC_KEY)
            stubSolanaVault(sol, drifted)

            val emissions = mutableListOf<Address>()
            repository.loadAddress(VAULT_ID, Chain.Solana).collect(emissions::add)

            coVerify(exactly = 1) {
                vaultRepository.replaceTokenInVault(VAULT_ID, drifted, corrected)
            }
            assertTrue(emissions.isNotEmpty())
            emissions.forEach { address ->
                assertEquals(
                    listOf(sol.contractAddress, corrected.contractAddress),
                    address.accounts.map { it.token.contractAddress },
                    "no emission may still read the counterfeit's mint",
                )
            }
            // The vault holds an SPL token, so discovery must not have re-run on the repaired
            // list.
            coVerify(exactly = 0) { splTokenRepository.getTokens(any(), any()) }
        }

    @Test
    fun `loadAddress leaves Solana rows the catalogue cannot correct untouched`() = runTest {
        val sol = Coins.Solana.SOL.copy(address = SOL_ADDRESS)
        val usdc = Coins.Solana.USDC.copy(address = SOL_ADDRESS)
        // Two custom tokens sharing a ticker, distinct only by case: no curated entry owns
        // either id, so there is no ground truth to arbitrate between them.
        val meme = unknownMint(ticker = "MEME", mint = "MintFirst111")
        val memeLower = unknownMint(ticker = "meme", mint = "MintSecond222")
        stubSolanaVault(sol, usdc, meme, memeLower)

        repository.loadAddress(VAULT_ID, Chain.Solana).collect {}

        coVerify(exactly = 0) { vaultRepository.replaceTokenInVault(any(), any(), any()) }
    }

    @Test
    fun `loadAddressBalances settles a drifted Solana row before the vault is observed`() =
        runTest {
            val sol = Coins.Solana.SOL.copy(address = SOL_ADDRESS)
            val drifted = unknownMint(ticker = "USDC", mint = COUNTERFEIT_USDC_MINT)
            val corrected = Coins.Solana.USDC.copy(address = SOL_ADDRESS)
            // Stand in for the coin table, read when collected as Room does: the swap lands
            // before the observed flow starts, so the home screen's first snapshot already
            // reads the curated row.
            var coins = listOf(sol, drifted)
            coEvery { vaultRepository.get(VAULT_ID) } answers { vault(coins) }
            every { vaultRepository.getAsFlow(VAULT_ID) } returns flow { emit(vault(coins)) }
            coEvery { vaultRepository.replaceTokenInVault(VAULT_ID, drifted, corrected) } answers
                {
                    coins = listOf(sol, corrected)
                }
            coJustRun { tokenPriceRepository.refresh(any()) }
            coEvery { balanceRepository.getCachedTokenBalances(any(), any()) } returns emptyList()
            every { balanceRepository.getTokenBalanceAndPrice(SOL_ADDRESS, any()) } answers
                {
                    flowOf(balance(amount = NETWORK, coin = secondArg()))
                }

            val emissions = mutableListOf<AddressBalancesUpdate>()
            val job = launch { repository.loadAddressBalances(VAULT_ID).collect(emissions::add) }
            advanceUntilIdle()

            assertTrue(emissions.isNotEmpty())
            emissions.forEach { update ->
                val solana = update.addresses.first { it.chain == Chain.Solana }
                assertEquals(
                    listOf(sol.contractAddress, corrected.contractAddress),
                    solana.accounts.map { it.token.contractAddress },
                    "even the cached snapshot must read the curated row",
                )
            }
            coVerify(exactly = 1) {
                vaultRepository.replaceTokenInVault(VAULT_ID, drifted, corrected)
            }
            job.cancel()
        }

    @Test
    fun `loadAddress rewrites a QBTC row stored under the old address rule`() = runTest {
        // What a vault stored before the SHA256-truncated address rule holds: the vault's key and
        // the RIPEMD160 address derived from it.
        val stale = Coins.Qbtc.QBTC.copy(address = "qbtc1stale", hexPublicKey = MLDSA65_KEY)
        val corrected =
            Coins.Qbtc.QBTC.copy(address = QBTC_ADDRESS, hexPublicKey = MLDSA65_KEY)
        stubQbtcVault(MLDSA65_KEY, stale)

        val emissions = mutableListOf<Address>()
        repository.loadAddress(VAULT_ID, Chain.Qbtc).collect(emissions::add)

        coVerify(exactly = 1) { vaultRepository.addTokenToVault(VAULT_ID, corrected) }
        assertTrue(emissions.isNotEmpty())
        emissions.forEach { address ->
            assertEquals(QBTC_ADDRESS, address.address, "no emission may read the stale address")
            assertEquals(listOf(corrected), address.accounts.map { it.token })
        }
    }

    @Test
    fun `loadAddress rewrites a QBTC row left by the key the vault re-keyed from`() = runTest {
        // The row still carries the retired ML-DSA-44 key and its address; the vault has since
        // generated an ML-DSA-65 key.
        val stale = Coins.Qbtc.QBTC.copy(address = "qbtc1stale", hexPublicKey = MLDSA44_KEY)
        val corrected =
            Coins.Qbtc.QBTC.copy(address = QBTC_ADDRESS, hexPublicKey = MLDSA65_KEY)
        stubQbtcVault(MLDSA65_KEY, stale)

        repository.loadAddress(VAULT_ID, Chain.Qbtc).collect {}

        coVerify(exactly = 1) { vaultRepository.addTokenToVault(VAULT_ID, corrected) }
    }

    @Test
    fun `loadAddress leaves a QBTC row that matches the vault's key untouched`() = runTest {
        val current = Coins.Qbtc.QBTC.copy(address = QBTC_ADDRESS, hexPublicKey = MLDSA65_KEY)
        stubQbtcVault(MLDSA65_KEY, current)

        repository.loadAddress(VAULT_ID, Chain.Qbtc).collect {}

        coVerify(exactly = 0) { vaultRepository.addTokenToVault(any(), any()) }
    }

    @Test
    fun `loadAddress leaves the QBTC row of a vault without an ML-DSA-65 key untouched`() =
        runTest {
            // Nothing to derive from: the row stays until the vault re-keys, which rewrites it.
            val stale = Coins.Qbtc.QBTC.copy(address = "qbtc1stale", hexPublicKey = MLDSA44_KEY)
            stubQbtcVault(MLDSA44_KEY, stale)

            repository.loadAddress(VAULT_ID, Chain.Qbtc).collect {}

            coVerify(exactly = 0) { vaultRepository.addTokenToVault(any(), any()) }
        }

    @Test
    fun `loadAddressBalances settles a stale QBTC row before the vault is observed`() = runTest {
        val stale = Coins.Qbtc.QBTC.copy(address = "qbtc1stale", hexPublicKey = MLDSA65_KEY)
        val corrected =
            Coins.Qbtc.QBTC.copy(address = QBTC_ADDRESS, hexPublicKey = MLDSA65_KEY)
        // Stand in for the coin table, read when collected as Room does: the rewrite lands before
        // the observed flow starts, so the home screen's first snapshot already reads the
        // corrected row.
        var coins = listOf(stale)
        coEvery { vaultRepository.get(VAULT_ID) } answers { qbtcVault(MLDSA65_KEY, coins) }
        every { vaultRepository.getAsFlow(VAULT_ID) } returns
            flow { emit(qbtcVault(MLDSA65_KEY, coins)) }
        coEvery { vaultRepository.addTokenToVault(VAULT_ID, corrected) } answers
            {
                coins = listOf(corrected)
            }
        coJustRun { tokenPriceRepository.refresh(any()) }
        coEvery { balanceRepository.getCachedTokenBalances(any(), any()) } returns emptyList()
        every { balanceRepository.getTokenBalanceAndPrice(QBTC_ADDRESS, any()) } answers
            {
                flowOf(balance(amount = NETWORK, coin = secondArg()))
            }

        val emissions = mutableListOf<AddressBalancesUpdate>()
        val job = launch { repository.loadAddressBalances(VAULT_ID).collect(emissions::add) }
        advanceUntilIdle()

        assertTrue(emissions.isNotEmpty())
        emissions.forEach { update ->
            val qbtc = update.addresses.first { it.chain == Chain.Qbtc }
            assertEquals(QBTC_ADDRESS, qbtc.address, "even the cached snapshot must read the row")
        }
        coVerify(exactly = 1) { vaultRepository.addTokenToVault(VAULT_ID, corrected) }
        job.cancel()
    }

    @Test
    fun `loadAddress never emits two accounts under one coin id`() = runTest {
        // Whatever upstream produced them — a stale row, a discovery path — two coins that share
        // an id are one coin to the coin table and to every keyed list, so at most one may reach
        // the screen.
        val eth = Coins.Ethereum.ETH.copy(address = ETH_ADDRESS)
        val usdc = Coins.Ethereum.USDC.copy(address = ETH_ADDRESS)
        val impostor = usdc.copy(contractAddress = "0xImpostorUsdc")
        val vault = Vault(id = VAULT_ID, name = "Test Vault", coins = listOf(eth, usdc, impostor))
        coEvery { vaultRepository.get(VAULT_ID) } returns vault
        coJustRun { tokenPriceRepository.refresh(any()) }
        every { balanceRepository.getTokenBalanceAndPrice(ETH_ADDRESS, any()) } answers
            {
                flowOf(balance(amount = NETWORK, coin = secondArg()))
            }

        val emissions = mutableListOf<Address>()
        repository.loadAddress(VAULT_ID, Chain.Ethereum).collect(emissions::add)

        assertTrue(emissions.isNotEmpty())
        emissions.forEach { address ->
            assertEquals(
                listOf(eth.id, usdc.id),
                address.accounts.map { it.token.id },
                "the first coin under a repeated id stays, the later one is dropped",
            )
        }
    }

    @Test
    fun `cached DeFi addresses carry the auto-compounding RUJI position`() = runTest {
        val rune = Coins.ThorChain.RUNE.copy(address = THOR_ADDRESS)
        val ruji = Coins.ThorChain.RUJI.copy(address = THOR_ADDRESS)
        coEvery { vaultRepository.get(VAULT_ID) } returns
            Vault(id = VAULT_ID, name = "Test Vault", coins = listOf(rune, ruji))

        // What THORChain reports for a staker who only auto-compounds: nothing bonded, nothing on
        // the bonded RUJI position, and the whole holding under the sRUJI receipt.
        coEvery {
            balanceRepository.getDeFiCachedTokeBalanceAndPrice(THOR_ADDRESS, any(), VAULT_ID)
        } returns
            listOf(
                defiBalance(Coins.ThorChain.RUNE, amount = 0L, fiat = 0L),
                defiBalance(Coins.ThorChain.RUJI, amount = 0L, fiat = 0L),
                defiBalance(Coins.ThorChain.sRUJI, amount = STAKED, fiat = STAKED_FIAT),
            )

        val thorchain =
            repository.loadDeFiAddresses(VAULT_ID, isRefresh = false).toList().last().first {
                it.chain == Chain.ThorChain
            }

        val compounding = thorchain.accounts.firstOrNull { it.token.id == Coins.ThorChain.sRUJI.id }
        assertNotNull(compounding, "the DeFi row must carry an account for the sRUJI receipt")
        assertEquals(STAKED, compounding.tokenValue?.value?.toLong())
        // The row and the portfolio header above it both sum these accounts, so the position has to
        // reach them or a funded vault reads $0.00 (reported on v1.0.116/117).
        assertEquals(
            STAKED_FIAT,
            thorchain.accounts.sumOf { it.fiatValue?.value?.toLong() ?: 0L },
            "the chain's DeFi total must include the auto-compounding position",
        )
    }

    @Test
    fun `refreshed DeFi addresses fetch and price the auto-compounding RUJI position`() = runTest {
        val rune = Coins.ThorChain.RUNE.copy(address = THOR_ADDRESS)
        coEvery { vaultRepository.get(VAULT_ID) } returns
            Vault(id = VAULT_ID, name = "Test Vault", coins = listOf(rune))
        coJustRun { tokenPriceRepository.refresh(any()) }
        coEvery { balanceRepository.getDeFiCachedTokeBalanceAndPrice(any(), any(), any()) } returns
            emptyList()
        every {
            balanceRepository.getDefiTokenBalanceAndPrice(THOR_ADDRESS, any(), VAULT_ID)
        } returns flowOf(defiBalance(Coins.ThorChain.RUNE, amount = 0L, fiat = 0L))
        every {
            balanceRepository.getDefiTokenBalanceAndPrice(
                THOR_ADDRESS,
                match { it.id == Coins.ThorChain.sRUJI.id },
                VAULT_ID,
            )
        } returns flowOf(defiBalance(Coins.ThorChain.sRUJI, amount = STAKED, fiat = STAKED_FIAT))

        val thorchain =
            repository.loadDeFiAddresses(VAULT_ID, isRefresh = true).toList().last().first {
                it.chain == Chain.ThorChain
            }

        assertEquals(
            STAKED_FIAT,
            thorchain.accounts.sumOf { it.fiatValue?.value?.toLong() ?: 0L },
            "the refreshed total must include the auto-compounding position",
        )
        // Its price is cached under its own token id, so a refresh that skipped it would leave the
        // next cached emission valuing a resolved position at zero.
        coVerify {
            tokenPriceRepository.refresh(
                match { it.any { coin -> coin.id == Coins.ThorChain.sRUJI.id } }
            )
        }
    }

    @Test
    fun `cached DeFi addresses carry the auto-compounding TCY position without wallet sTCY`() =
        runTest {
            val rune = Coins.ThorChain.RUNE.copy(address = THOR_ADDRESS)
            val tcy = Coins.ThorChain.TCY.copy(address = THOR_ADDRESS)
            coEvery { vaultRepository.get(VAULT_ID) } returns
                Vault(id = VAULT_ID, name = "Test Vault", coins = listOf(rune, tcy))

            coEvery {
                balanceRepository.getDeFiCachedTokeBalanceAndPrice(THOR_ADDRESS, any(), VAULT_ID)
            } returns
                listOf(
                    defiBalance(Coins.ThorChain.RUNE, amount = 0L, fiat = 0L),
                    defiBalance(Coins.ThorChain.TCY, amount = 0L, fiat = 0L),
                    defiBalance(Coins.ThorChain.sTCY, amount = STAKED, fiat = STAKED_FIAT),
                )

            val thorchain =
                repository.loadDeFiAddresses(VAULT_ID, isRefresh = false).toList().last().first {
                    it.chain == Chain.ThorChain
                }

            val compounding =
                thorchain.accounts.firstOrNull { it.token.id == Coins.ThorChain.sTCY.id }
            assertNotNull(compounding, "the DeFi row must carry an account for the sTCY receipt")
            assertTrue(compounding.isPositionOnly)
            assertEquals(STAKED, compounding.tokenValue?.value?.toLong())
            assertEquals(
                STAKED_FIAT,
                thorchain.accounts.sumOf { it.fiatValue?.value?.toLong() ?: 0L },
                "the chain's DeFi total must include the auto-compounding TCY position",
            )
        }

    @Test
    fun `refreshed DeFi addresses fetch and price the auto-compounding TCY position without wallet sTCY`() =
        runTest {
            val rune = Coins.ThorChain.RUNE.copy(address = THOR_ADDRESS)
            val tcy = Coins.ThorChain.TCY.copy(address = THOR_ADDRESS)
            coEvery { vaultRepository.get(VAULT_ID) } returns
                Vault(id = VAULT_ID, name = "Test Vault", coins = listOf(rune, tcy))
            coJustRun { tokenPriceRepository.refresh(any()) }
            coEvery {
                balanceRepository.getDeFiCachedTokeBalanceAndPrice(any(), any(), any())
            } returns emptyList()
            every {
                balanceRepository.getDefiTokenBalanceAndPrice(THOR_ADDRESS, any(), VAULT_ID)
            } returns flowOf(defiBalance(Coins.ThorChain.RUNE, amount = 0L, fiat = 0L))
            every {
                balanceRepository.getDefiTokenBalanceAndPrice(
                    THOR_ADDRESS,
                    match { it.id == Coins.ThorChain.sTCY.id },
                    VAULT_ID,
                )
            } returns flowOf(defiBalance(Coins.ThorChain.sTCY, amount = STAKED, fiat = STAKED_FIAT))

            val thorchain =
                repository.loadDeFiAddresses(VAULT_ID, isRefresh = true).toList().last().first {
                    it.chain == Chain.ThorChain
                }

            val compounding =
                thorchain.accounts.firstOrNull { it.token.id == Coins.ThorChain.sTCY.id }
            assertNotNull(compounding, "the refreshed DeFi row must carry the sTCY receipt")
            assertTrue(compounding.isPositionOnly)
            assertEquals(
                STAKED_FIAT,
                thorchain.accounts.sumOf { it.fiatValue?.value?.toLong() ?: 0L },
                "the refreshed total must include the auto-compounding TCY position",
            )
            coVerify {
                tokenPriceRepository.refresh(
                    match { it.any { coin -> coin.id == Coins.ThorChain.sTCY.id } }
                )
            }
        }

    @Test
    fun `a vault holding no DeFi-only position carries no account for it`() = runTest {
        val rune = Coins.ThorChain.RUNE.copy(address = THOR_ADDRESS)
        coEvery { vaultRepository.get(VAULT_ID) } returns
            Vault(id = VAULT_ID, name = "Test Vault", coins = listOf(rune))
        coEvery {
            balanceRepository.getDeFiCachedTokeBalanceAndPrice(THOR_ADDRESS, any(), VAULT_ID)
        } returns
            listOf(
                defiBalance(Coins.ThorChain.RUNE, amount = 0L, fiat = 0L),
                defiBalance(Coins.ThorChain.sRUJI, amount = 0L, fiat = 0L),
            )

        val thorchain =
            repository.loadDeFiAddresses(VAULT_ID, isRefresh = false).toList().last().first {
                it.chain == Chain.ThorChain
            }

        // The account is injected before any balance is known, so an empty one must not survive to
        // the row — it is counted among the chain's assets there.
        assertEquals(
            listOf(Coins.ThorChain.RUNE.id),
            thorchain.accounts.map { it.token.id },
            "an unheld position must not add an asset to the chain's row",
        )
    }

    @Test
    fun `DeFi-only positions are stamped with the chain's derived key`() = runTest {
        val rune = Coins.ThorChain.RUNE.copy(address = THOR_ADDRESS, hexPublicKey = THOR_PUBLIC_KEY)
        coEvery { vaultRepository.get(VAULT_ID) } returns
            Vault(id = VAULT_ID, name = "Test Vault", coins = listOf(rune))
        coEvery {
            balanceRepository.getDeFiCachedTokeBalanceAndPrice(THOR_ADDRESS, any(), VAULT_ID)
        } returns listOf(defiBalance(Coins.ThorChain.sRUJI, amount = STAKED, fiat = STAKED_FIAT))

        val compounding =
            repository
                .loadDeFiAddresses(VAULT_ID, isRefresh = false)
                .toList()
                .last()
                .first { it.chain == Chain.ThorChain }
                .accounts
                .first { it.token.id == Coins.ThorChain.sRUJI.id }
                .token

        // The catalogue entry carries neither, and a signing input built from an empty public key
        // aborts before the keysign QR appears.
        assertEquals(THOR_ADDRESS, compounding.address)
        assertEquals(THOR_PUBLIC_KEY, compounding.hexPublicKey)
    }

    @Test
    fun `a cached DeFi balance lands on its own chain's account, not another chain's`() = runTest {
        // USDC is a DeFi position on two chains at once — Circle on Ethereum, Kamino on Solana —
        // so a ticker that is not qualified by its chain applies one chain's balance to the other.
        val eth = Coins.Ethereum.ETH.copy(address = ETH_ADDRESS)
        val ethUsdc = Coins.Ethereum.USDC.copy(address = ETH_ADDRESS)
        val sol = Coins.Solana.SOL.copy(address = SOL_ADDRESS)
        val solUsdc = Coins.Solana.USDC.copy(address = SOL_ADDRESS)
        stubVault(eth, ethUsdc, sol, solUsdc)
        coEvery { vaultRepository.get(VAULT_ID) } returns
            Vault(id = VAULT_ID, name = "Test Vault", coins = listOf(eth, ethUsdc, sol, solUsdc))

        coEvery {
            balanceRepository.getDeFiCachedTokeBalanceAndPrice(ETH_ADDRESS, any(), VAULT_ID)
        } returns listOf(balanceWithFiat(amount = ETH_DEFI, fiat = ETH_DEFI, coin = ethUsdc))
        coEvery {
            balanceRepository.getDeFiCachedTokeBalanceAndPrice(SOL_ADDRESS, any(), VAULT_ID)
        } returns listOf(balanceWithFiat(amount = SOL_DEFI, fiat = SOL_DEFI, coin = solUsdc))

        val addresses = repository.loadDeFiAddresses(VAULT_ID, isRefresh = false).first()

        assertEquals(ETH_DEFI, addresses.tokenValue(Chain.Ethereum, ethUsdc.ticker))
        assertEquals(SOL_DEFI, addresses.tokenValue(Chain.Solana, solUsdc.ticker))
    }

    @Test
    fun `a Kamino position lands on an account even when the vault holds none of the token`() =
        runTest {
            // The wallet deposited its whole USDC balance, so the vault carries only SOL. Without
            // an account for USDC the position has nowhere to land and the row stays staking-only.
            val sol = Coins.Solana.SOL.copy(address = SOL_ADDRESS)
            val solUsdc = Coins.Solana.USDC.copy(address = SOL_ADDRESS)
            stubVault(sol)
            coEvery { vaultRepository.get(VAULT_ID) } returns
                Vault(id = VAULT_ID, name = "Test Vault", coins = listOf(sol))

            coEvery {
                balanceRepository.getDeFiCachedTokeBalanceAndPrice(SOL_ADDRESS, any(), VAULT_ID)
            } returns
                listOf(
                    balanceWithFiat(amount = SOL_DEFI, fiat = SOL_DEFI, coin = sol),
                    balanceWithFiat(amount = ETH_DEFI, fiat = ETH_DEFI, coin = solUsdc),
                )

            val addresses = repository.loadDeFiAddresses(VAULT_ID, isRefresh = false).first()

            assertEquals(ETH_DEFI, addresses.tokenValue(Chain.Solana, solUsdc.ticker))
            assertEquals(SOL_DEFI, addresses.tokenValue(Chain.Solana, sol.ticker))
        }

    @Test
    fun `a token held neither in the wallet nor in a position adds no account`() = runTest {
        val sol = Coins.Solana.SOL.copy(address = SOL_ADDRESS)
        stubVault(sol)
        coEvery { vaultRepository.get(VAULT_ID) } returns
            Vault(id = VAULT_ID, name = "Test Vault", coins = listOf(sol))

        coEvery {
            balanceRepository.getDeFiCachedTokeBalanceAndPrice(SOL_ADDRESS, any(), VAULT_ID)
        } returns listOf(balanceWithFiat(amount = SOL_DEFI, fiat = SOL_DEFI, coin = sol))

        val addresses = repository.loadDeFiAddresses(VAULT_ID, isRefresh = false).first()

        // An injected account that resolved to nothing would otherwise show an empty row and
        // inflate the chain's asset count.
        assertEquals(
            listOf(sol.ticker),
            addresses.first { it.chain == Chain.Solana }.accounts.map { it.token.ticker },
        )
    }

    @Test
    fun `the wallet price refresh keeps the DeFi-only receipts priced`() = runTest {
        val rune = Coins.ThorChain.RUNE.copy(address = THOR_ADDRESS)
        stubVault(rune)
        coJustRun { tokenPriceRepository.refresh(any()) }
        coEvery { balanceRepository.getCachedTokenBalances(any(), any()) } returns
            listOf(wrapped(amount = CACHED, coin = rune))
        every { balanceRepository.getTokenBalanceAndPrice(THOR_ADDRESS, rune) } returns
            flowOf(balance(amount = NETWORK, coin = rune))

        val job = launch { repository.loadAddressBalances(VAULT_ID).collect() }
        advanceUntilIdle()

        // No vault carries a receipt, so this refresh is the only ungated writer of the row its
        // position is valued from — and the cached DeFi emission reads that row on every cold
        // start.
        coVerify {
            tokenPriceRepository.refresh(
                match { it.any { coin -> coin.id == Coins.ThorChain.sRUJI.id } }
            )
        }
        coVerify {
            tokenPriceRepository.refresh(
                match { it.any { coin -> coin.id == Coins.ThorChain.sTCY.id } }
            )
        }
        job.cancel()
    }

    @Test
    fun `a vault without the receipt's chain does not pay to price it`() = runTest {
        val sol = Coins.Solana.SOL.copy(address = SOL_ADDRESS)
        stubVault(sol)
        coJustRun { tokenPriceRepository.refresh(any()) }
        coEvery { balanceRepository.getCachedTokenBalances(any(), any()) } returns
            listOf(wrapped(amount = CACHED, coin = sol))
        every { balanceRepository.getTokenBalanceAndPrice(SOL_ADDRESS, sol) } returns
            flowOf(balance(amount = NETWORK, coin = sol))

        val job = launch { repository.loadAddressBalances(VAULT_ID).collect() }
        advanceUntilIdle()

        // The receipt hangs off the chain's native token, so this vault can never carry the
        // position. Sending it anyway put a THORChain token in the batch, which commits the
        // refresh to a pools fetch this vault's own coins skip — with completion waiting on it.
        coVerify { tokenPriceRepository.refresh(match { it.any { coin -> coin.id == sol.id } }) }
        coVerify(exactly = 0) {
            tokenPriceRepository.refresh(match { tokens -> tokens.any(Coins::isDefiOnly) })
        }
        job.cancel()
    }

    @Test
    fun `an unmatched cached DeFi account keeps the currency the balances resolved in`() = runTest {
        val eth = Coins.Ethereum.ETH.copy(address = ETH_ADDRESS)
        val ethUsdc = Coins.Ethereum.USDC.copy(address = ETH_ADDRESS)
        coEvery { vaultRepository.get(VAULT_ID) } returns
            Vault(id = VAULT_ID, name = "Test Vault", coins = listOf(eth, ethUsdc))

        // Only the Circle deposit is funded; ETH has no DeFi position and is zero-filled below.
        coEvery {
            balanceRepository.getDeFiCachedTokeBalanceAndPrice(ETH_ADDRESS, any(), VAULT_ID)
        } returns
            listOf(
                defiBalance(
                    Coins.Ethereum.USDC,
                    amount = DEPOSIT,
                    fiat = DEPOSIT_FIAT,
                    currency = EUR,
                )
            )

        val accounts =
            repository
                .loadDeFiAddresses(VAULT_ID, isRefresh = false)
                .toList()
                .last()
                .first { it.chain == Chain.Ethereum }
                .accounts

        // calculateAccountsPartialFiatValue labels a total with the currency of the last value it
        // summed, so a single account stamped USD rendered a EUR portfolio with a dollar sign.
        assertEquals(
            listOf(EUR, EUR),
            accounts.map { it.fiatValue?.currency },
            "a zero-filled account must not relabel the row's total",
        )
    }

    private fun defiBalance(coin: Coin, amount: Long, fiat: Long, currency: String = USD) =
        TokenBalanceAndPrice(
            tokenBalance =
                TokenBalance(
                    tokenValue = TokenValue(BigInteger.valueOf(amount), coin.ticker, coin.decimal),
                    fiatValue = FiatValue(BigDecimal.valueOf(fiat), currency),
                ),
            price = FiatValue(BigDecimal.ONE, currency),
        )

    private fun List<Address>.tokenValue(chain: Chain, ticker: String): Long? =
        firstOrNull { it.chain == chain }
            ?.accounts
            ?.firstOrNull { it.token.ticker == ticker }
            ?.tokenValue
            ?.value
            ?.toLong()

    private fun stubVault(vararg coins: Coin) {
        val vault = vault(coins.toList())
        every { vaultRepository.getAsFlow(VAULT_ID) } returns flowOf(vault)
        coEvery { vaultRepository.get(VAULT_ID) } returns vault
    }

    private fun vault(coins: List<Coin>) = Vault(id = VAULT_ID, name = "Test Vault", coins = coins)

    private fun qbtcVault(pubKeyMldsa: String, coins: List<Coin>) =
        Vault(id = VAULT_ID, name = "Test Vault", pubKeyMLDSA = pubKeyMldsa, coins = coins)

    /**
     * A vault whose ML-DSA key is [pubKeyMldsa] and that holds [coins] on QBTC; a rewrite of a
     * stale row is accepted and balances resolve to a fixed amount at the derived address.
     */
    private fun stubQbtcVault(pubKeyMldsa: String, vararg coins: Coin) {
        coEvery { vaultRepository.get(VAULT_ID) } returns qbtcVault(pubKeyMldsa, coins.toList())
        coJustRun { vaultRepository.addTokenToVault(any(), any()) }
        coJustRun { tokenPriceRepository.refresh(any()) }
        every { balanceRepository.getTokenBalanceAndPrice(any(), any()) } answers
            {
                flowOf(balance(amount = NETWORK, coin = secondArg()))
            }
    }

    /**
     * A vault already holding [coins] on Solana, so discovery does not run; balances resolve to a
     * fixed amount for every coin and a repair swap is accepted.
     */
    private fun stubSolanaVault(vararg coins: Coin) {
        coEvery { vaultRepository.get(VAULT_ID) } returns vault(coins.toList())
        coJustRun { vaultRepository.replaceTokenInVault(any(), any(), any()) }
        coJustRun { tokenPriceRepository.refresh(any()) }
        every { balanceRepository.getTokenBalanceAndPrice(SOL_ADDRESS, any()) } answers
            {
                flowOf(balance(amount = NETWORK, coin = secondArg()))
            }
    }

    /**
     * A vault holding only [sol], whose Solana address the SPL discovery reports [discovered] for.
     * Balances resolve to a fixed amount for every coin so the emissions carry whatever survived.
     */
    private fun stubSplDiscovery(
        sol: Coin,
        discovered: List<Coin>,
        disabledIds: List<String> = emptyList(),
    ) {
        val vault = Vault(id = VAULT_ID, name = "Test Vault", coins = listOf(sol))
        coEvery { vaultRepository.get(VAULT_ID) } returns vault
        coEvery { vaultRepository.getDisabledCoinIds(VAULT_ID) } returns disabledIds
        coJustRun { vaultRepository.addTokenToVault(any(), any()) }
        coEvery { splTokenRepository.getTokens(SOL_ADDRESS, vault) } returns discovered
        coJustRun { tokenPriceRepository.refresh(any()) }
        every { balanceRepository.getTokenBalanceAndPrice(SOL_ADDRESS, any()) } answers
            {
                flowOf(balance(amount = NETWORK, coin = secondArg()))
            }
    }

    /** An SPL token the catalogue does not know, reporting whatever symbol its minter chose. */
    private fun unknownMint(ticker: String, mint: String) =
        Coin(
            chain = Chain.Solana,
            ticker = ticker,
            logo = "",
            address = SOL_ADDRESS,
            decimal = 6,
            hexPublicKey = "",
            priceProviderID = "",
            contractAddress = mint,
            isNativeToken = false,
        )

    private fun wrapped(amount: Long, coin: Coin) =
        TokenBalanceWrapped(
            tokenBalance = tokenBalance(amount, coin),
            address = coin.address,
            coinId = coin.id,
        )

    private fun balance(amount: Long, coin: Coin) =
        TokenBalanceAndPrice(
            tokenBalance = tokenBalance(amount, coin),
            price = FiatValue(BigDecimal.ONE, USD),
        )

    private fun balanceWithFiat(
        amount: Long,
        fiat: Long,
        coin: Coin,
        price: BigDecimal = BigDecimal.ONE,
    ) =
        TokenBalanceAndPrice(
            tokenBalance =
                TokenBalance(
                    tokenValue = TokenValue(BigInteger.valueOf(amount), coin.ticker, coin.decimal),
                    fiatValue = FiatValue(BigDecimal.valueOf(fiat), USD),
                ),
            price = FiatValue(price, USD),
        )

    private fun gatedBalance(
        gate: CompletableDeferred<Unit>,
        amount: Long,
        coin: Coin,
    ): Flow<TokenBalanceAndPrice> = flow {
        gate.await()
        emit(balance(amount, coin))
    }

    private fun tokenBalance(amount: Long, coin: Coin) =
        TokenBalance(
            tokenValue = TokenValue(BigInteger.valueOf(amount), coin.ticker, coin.decimal),
            fiatValue = FiatValue(BigDecimal.valueOf(amount), USD),
        )

    private fun List<Address>.value(chain: Chain): Long? =
        firstOrNull { it.chain == chain }?.accounts?.firstOrNull()?.tokenValue?.value?.toLong()

    private fun List<Address>.solValue(): Long? = value(Chain.Solana)

    private fun List<Address>.solFiat(): Long? =
        firstOrNull { it.chain == Chain.Solana }
            ?.accounts
            ?.firstOrNull()
            ?.fiatValue
            ?.value
            ?.toLong()

    private companion object {
        const val VAULT_ID = "vault-1"
        const val USD = "USD"
        const val EUR = "EUR"
        const val ETH_ADDRESS = "0xeth"
        const val SOL_ADDRESS = "sol-addr"
        const val SOL_PUBLIC_KEY = "sol-pubkey"
        const val COUNTERFEIT_USDC_MINT = "FakeUsdcMint1111111111111111111111"
        const val THOR_ADDRESS = "thor-addr"
        const val THOR_PUBLIC_KEY = "thor-pubkey"
        val MLDSA65_KEY = "ab".repeat(1952)
        val MLDSA44_KEY = "cd".repeat(1312)
        val QBTC_ADDRESS = QbtcHelper.deriveAddress(MLDSA65_KEY)
        const val STAKED = 12_000_000_000L
        const val STAKED_FIAT = 250L
        const val DEPOSIT = 500_000_000L
        const val DEPOSIT_FIAT = 500L
        const val CACHED = 5L
        const val NETWORK = 10L
        const val ETH_NETWORK = 100L
        const val SOL_NETWORK = 200L
        const val ETH_DEFI = 300L
        const val SOL_DEFI = 700L
    }
}
