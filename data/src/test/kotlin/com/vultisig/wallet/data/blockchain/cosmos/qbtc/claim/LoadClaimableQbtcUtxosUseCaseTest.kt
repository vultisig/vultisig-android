package com.vultisig.wallet.data.blockchain.cosmos.qbtc.claim

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LoadClaimableQbtcUtxosUseCaseTest {

    private val p2wpkh = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"

    // With the fake's defaults (threshold 144, chain processed up to 1_000, Bitcoin tip 1_005) a
    // UTXO at height 856 is exactly claimable: 856 + 144 = 1_000.
    private fun utxo(
        txid: String = "aa",
        blockHeight: Long? = 856,
        confirmations: Long? = blockHeight?.let { 1_005 - it + 1 },
        amount: Long = 100_000,
    ) =
        ClaimableUtxo(
            txid = txid.repeat(32),
            vout = 0,
            amount = amount,
            confirmations = confirmations,
            blockHeight = blockHeight,
        )

    @Test
    fun `unsupported btc address blocks before any network call`() = runTest {
        val chain = FakeChainService()
        val utxos = FakeUtxosService(listOf(utxo()))
        val result = useCase(chain, utxos).invoke("tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx")

        assertTrue(
            (result as QbtcClaimLoadResult.Blocked).reason
                is QbtcClaimBlockedReason.UnsupportedBtcAddress
        )
        assertEquals(0, chain.disabledCalls)
        assertEquals(0, utxos.fetchCalls)
    }

    /** P2TR parses fine but its Hash160 can't be recovered from the signing key, so it is blocked. */
    @Test
    fun `non-claimable btc address type blocks before any network call`() = runTest {
        val chain = FakeChainService()
        val utxos = FakeUtxosService(listOf(utxo()))
        val result =
            useCase(chain, utxos)
                .invoke("bc1p5d7rjq7g6rdk2yhzks9smlaqtedr4dekq08ge8ztwac72sfr9rusxg3297")

        assertTrue(
            (result as QbtcClaimLoadResult.Blocked).reason
                is QbtcClaimBlockedReason.UnsupportedBtcAddress
        )
        assertEquals(0, chain.disabledCalls)
        assertEquals(0, utxos.fetchCalls)
    }

    @Test
    fun `kill switch closed blocks the claim`() = runTest {
        val result =
            useCase(FakeChainService(disabled = true), FakeUtxosService(listOf(utxo())))
                .invoke(p2wpkh)
        assertEquals(
            QbtcClaimBlockedReason.KillSwitchClosed,
            (result as QbtcClaimLoadResult.Blocked).reason,
        )
    }

    @Test
    fun `kill switch error fails closed`() = runTest {
        val result =
            useCase(
                    FakeChainService(disabledError = RuntimeException("net")),
                    FakeUtxosService(listOf(utxo())),
                )
                .invoke(p2wpkh)
        assertEquals(
            QbtcClaimBlockedReason.KillSwitchClosed,
            (result as QbtcClaimLoadResult.Blocked).reason,
        )
    }

    @Test
    fun `empty candidate set blocks as no utxos`() = runTest {
        val result = useCase(FakeChainService(), FakeUtxosService(emptyList())).invoke(p2wpkh)
        assertEquals(QbtcClaimBlockedReason.NoUtxos, (result as QbtcClaimLoadResult.Blocked).reason)
    }

    @Test
    fun `fetch failure blocks as fetch failed`() = runTest {
        val result =
            useCase(
                    FakeChainService(),
                    FakeUtxosService(error = RuntimeException("blockchair down")),
                )
                .invoke(p2wpkh)
        assertTrue(
            (result as QbtcClaimLoadResult.Blocked).reason is QbtcClaimBlockedReason.UtxoFetchFailed
        )
    }

    @Test
    fun `claimable once the processed height reaches block height plus threshold`() = runTest {
        val ready = utxo(blockHeight = 856)
        val chain =
            FakeChainService(
                statuses = mapOf(ready.txid to QbtcUtxoStatus.Claimable(40_000, blockHeight = 856))
            )
        val result = useCase(chain, FakeUtxosService(listOf(ready))).invoke(p2wpkh)
        // The chain's remaining entitlement replaces the Blockchair amount.
        assertEquals(
            listOf(ready.copy(amount = 40_000)),
            (result as QbtcClaimLoadResult.Available).utxos,
        )
    }

    @Test
    fun `one block short of the threshold is maturing with one block remaining`() = runTest {
        val pending = utxo(blockHeight = 857)
        val result = useCase(FakeChainService(), FakeUtxosService(listOf(pending))).invoke(p2wpkh)
        assertEquals(
            listOf(MaturingQbtcUtxo(pending, blocksRemaining = 1)),
            (result as QbtcClaimLoadResult.Maturing).utxos,
        )
    }

    @Test
    fun `maturity is measured against the processed height, not the bitcoin tip`() = runTest {
        // Blockchair's tip (1_005) already clears 860 + 144, but the chain has only processed
        // up to 1_000, so the claim would be rejected for 4 more blocks.
        val pending = utxo(blockHeight = 860)
        val result = useCase(FakeChainService(), FakeUtxosService(listOf(pending))).invoke(p2wpkh)
        assertEquals(4L, (result as QbtcClaimLoadResult.Maturing).utxos.single().blocksRemaining)
    }

    @Test
    fun `maturing result carries the chain threshold and the entitled amount`() = runTest {
        val pending = utxo(blockHeight = 950)
        val chain =
            FakeChainService(
                statuses =
                    mapOf(pending.txid to QbtcUtxoStatus.Claimable(70_000, blockHeight = 950))
            )
        val result = useCase(chain, FakeUtxosService(listOf(pending))).invoke(p2wpkh)
        val maturing = result as QbtcClaimLoadResult.Maturing
        assertEquals(144L, maturing.minConfirmations)
        assertEquals(
            listOf(MaturingQbtcUtxo(pending.copy(amount = 70_000), blocksRemaining = 94)),
            maturing.utxos,
        )
    }

    @Test
    fun `not entitled utxos are hidden even while maturing`() = runTest {
        // entitled_amount == 0 never becomes claimable, so it must not sit in the maturing list.
        val notEntitled = utxo(blockHeight = 990)
        val chain = FakeChainService(statuses = mapOf(notEntitled.txid to QbtcUtxoStatus.Claimed))
        val result = useCase(chain, FakeUtxosService(listOf(notEntitled))).invoke(p2wpkh)
        assertEquals(QbtcClaimBlockedReason.NoUtxos, (result as QbtcClaimLoadResult.Blocked).reason)
    }

    @Test
    fun `not indexed utxo is maturing until the chain should have processed it`() = runTest {
        val recent = utxo(blockHeight = 1_004)
        val chain = FakeChainService(statuses = mapOf(recent.txid to QbtcUtxoStatus.NotIndexed))
        val result = useCase(chain, FakeUtxosService(listOf(recent))).invoke(p2wpkh)
        // The wait already includes the indexing lag: 1_004 + 144 − 1_000.
        assertEquals(
            listOf(MaturingQbtcUtxo(recent, blocksRemaining = 148)),
            (result as QbtcClaimLoadResult.Maturing).utxos,
        )
    }

    @Test
    fun `not indexed utxo past the threshold is dropped as spent`() = runTest {
        val spent = utxo(blockHeight = 800)
        val chain = FakeChainService(statuses = mapOf(spent.txid to QbtcUtxoStatus.NotIndexed))
        val result = useCase(chain, FakeUtxosService(listOf(spent))).invoke(p2wpkh)
        assertEquals(QbtcClaimBlockedReason.NoUtxos, (result as QbtcClaimLoadResult.Blocked).reason)
    }

    @Test
    fun `genesis snapshot utxo skips the confirmation gate`() = runTest {
        // The chain reports block_height 0 for snapshot UTXOs and never gates them.
        val genesis = utxo(blockHeight = 999)
        val chain =
            FakeChainService(
                statuses =
                    mapOf(genesis.txid to QbtcUtxoStatus.Claimable(100_000, blockHeight = 0))
            )
        val result = useCase(chain, FakeUtxosService(listOf(genesis))).invoke(p2wpkh)
        assertEquals(listOf(genesis), (result as QbtcClaimLoadResult.Available).utxos)
    }

    @Test
    fun `a non-positive threshold skips the confirmation gate`() = runTest {
        val recent = utxo(blockHeight = 1_000)
        val result =
            useCase(FakeChainService(minConfirmations = 0), FakeUtxosService(listOf(recent)))
                .invoke(p2wpkh)
        assertEquals(listOf(recent), (result as QbtcClaimLoadResult.Available).utxos)
    }

    @Test
    fun `a non-positive threshold keeps an unindexed UTXO visible until its block is processed`() =
        runTest {
            // Processed up to 1_000, UTXO at 1_004: the chain hasn't applied its block, so it is
            // not spent, just 4 blocks away from being indexed.
            val ahead = utxo(blockHeight = 1_004)
            val chain =
                FakeChainService(
                    minConfirmations = 0,
                    statuses = mapOf(ahead.txid to QbtcUtxoStatus.NotIndexed),
                )
            val result = useCase(chain, FakeUtxosService(listOf(ahead))).invoke(p2wpkh)

            assertEquals(
                listOf(MaturingQbtcUtxo(ahead, blocksRemaining = 4)),
                (result as QbtcClaimLoadResult.Maturing).utxos,
            )
        }

    @Test
    fun `threshold comes from the chain param`() = runTest {
        // Governance lowered MinUtxoConfirmationBlocks to 10: 990 + 10 = 1_000 is claimable.
        val ready = utxo(blockHeight = 990)
        val result =
            useCase(FakeChainService(minConfirmations = 10), FakeUtxosService(listOf(ready)))
                .invoke(p2wpkh)
        assertEquals(listOf(ready), (result as QbtcClaimLoadResult.Available).utxos)
    }

    @Test
    fun `threshold query failure falls back to the default`() = runTest {
        val pending = utxo(blockHeight = 857)
        val result =
            useCase(
                    FakeChainService(minConfirmationsError = RuntimeException("net")),
                    FakeUtxosService(listOf(pending)),
                )
                .invoke(p2wpkh)
        assertEquals(
            QbtcClaimConfig.DEFAULT_MIN_UTXO_CONFIRMATION_BLOCKS,
            (result as QbtcClaimLoadResult.Maturing).minConfirmations,
        )
    }

    @Test
    fun `processed height query failure estimates it from the bitcoin tip`() = runTest {
        // Tip 1_005 (856 + 150 − 1) minus the 5-block lag gives 1_000: 856 is claimable, 857 isn't.
        val ready = utxo(txid = "aa", blockHeight = 856, confirmations = 150)
        val pending = utxo(txid = "bb", blockHeight = 857, confirmations = 149)
        val chain = FakeChainService(lastProcessedError = RuntimeException("net"))

        val result = useCase(chain, FakeUtxosService(listOf(ready, pending))).invoke(p2wpkh)
        assertEquals(listOf(ready), (result as QbtcClaimLoadResult.Available).utxos)

        val onlyPending = useCase(chain, FakeUtxosService(listOf(pending))).invoke(p2wpkh)
        assertEquals(
            1L,
            (onlyPending as QbtcClaimLoadResult.Maturing).utxos.single().blocksRemaining,
        )
    }

    @Test
    fun `unconfirmed utxo waits the full threshold and is never queried on chain`() = runTest {
        val mempool = utxo(blockHeight = null)
        val chain = FakeChainService()
        val result = useCase(chain, FakeUtxosService(listOf(mempool))).invoke(p2wpkh)
        assertEquals(
            listOf(MaturingQbtcUtxo(mempool, blocksRemaining = 144)),
            (result as QbtcClaimLoadResult.Maturing).utxos,
        )
        assertEquals(emptyList<ClaimableUtxo>(), chain.queried)
    }

    @Test
    fun `transient status failure fails open on the blockchair height`() = runTest {
        val ready = utxo(txid = "aa", blockHeight = 800)
        val pending = utxo(txid = "bb", blockHeight = 950)
        val chain = FakeChainService(statuses = mapOf(ready.txid to null, pending.txid to null))
        val result = useCase(chain, FakeUtxosService(listOf(ready, pending))).invoke(p2wpkh)
        assertEquals(listOf(ready), (result as QbtcClaimLoadResult.Available).utxos)
    }

    @Test
    fun `claimable utxos take priority over maturing ones`() = runTest {
        val pending = utxo(txid = "dd", blockHeight = 990)
        val ready = utxo(txid = "cc", blockHeight = 700)
        val result =
            useCase(FakeChainService(), FakeUtxosService(listOf(pending, ready))).invoke(p2wpkh)
        assertEquals(listOf(ready), (result as QbtcClaimLoadResult.Available).utxos)
    }

    @Test
    fun `status query error blocks as fetch failed`() = runTest {
        val result =
            useCase(
                    FakeChainService(statusesError = RuntimeException("boom")),
                    FakeUtxosService(listOf(utxo())),
                )
                .invoke(p2wpkh)
        assertTrue(
            (result as QbtcClaimLoadResult.Blocked).reason is QbtcClaimBlockedReason.UtxoFetchFailed
        )
    }

    private fun useCase(chain: FakeChainService, utxos: FakeUtxosService) =
        LoadClaimableQbtcUtxosUseCaseImpl(chain, utxos)

    /**
     * By default every queried UTXO is entitled to its Blockchair amount at its Blockchair height;
     * [statuses] overrides that per txid (a `null` value is a transient failure).
     */
    private class FakeChainService(
        private val disabled: Boolean = false,
        private val disabledError: Throwable? = null,
        private val minConfirmations: Long = 144,
        private val minConfirmationsError: Throwable? = null,
        private val lastProcessed: Long = 1_000,
        private val lastProcessedError: Throwable? = null,
        private val statuses: Map<String, QbtcUtxoStatus?> = emptyMap(),
        private val statusesError: Throwable? = null,
    ) : QbtcClaimChainService {
        var disabledCalls = 0
        var queried: List<ClaimableUtxo>? = null

        override suspend fun isClaimWithProofDisabled(): Boolean {
            disabledCalls++
            disabledError?.let { throw it }
            return disabled
        }

        override suspend fun getMinUtxoConfirmationBlocks(): Long {
            minConfirmationsError?.let { throw it }
            return minConfirmations
        }

        override suspend fun getLastProcessedBlock(): Long {
            lastProcessedError?.let { throw it }
            return lastProcessed
        }

        override suspend fun getUtxoStatuses(utxos: List<ClaimableUtxo>): List<QbtcUtxoStatus?> {
            queried = utxos
            statusesError?.let { throw it }
            return utxos.map { utxo ->
                if (utxo.txid in statuses) statuses[utxo.txid]
                else QbtcUtxoStatus.Claimable(utxo.amount, utxo.blockHeight ?: 0)
            }
        }
    }

    private class FakeUtxosService(
        private val candidates: List<ClaimableUtxo> = emptyList(),
        private val error: Throwable? = null,
    ) : QbtcClaimableUtxosService {
        var fetchCalls = 0

        override suspend fun fetchClaimableCandidates(btcAddress: String): List<ClaimableUtxo> {
            fetchCalls++
            error?.let { throw it }
            return candidates
        }
    }
}
