package com.vultisig.wallet.data.repositories

import com.vultisig.wallet.data.api.ThorChainApi
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Typed view over THORChain's `/thorchain/mimir` flags. Mimir keys are dynamic on-chain governance
 * values used (among other things) to pause or halt specific actions. THORChain treats any positive
 * integer value for these keys as "on"; absent keys are off.
 *
 * Results are cached for a short TTL so several validators in one screen (e.g. the LP preflight
 * checking global + per-asset + chain LP halt) hit the network only once.
 */
interface ThorMimirRepository {
    /**
     * True when add-liquidity is paused either globally (`PAUSELP`) or for the specific [pool]
     * (`PAUSELPDEPOSIT-<CHAIN>-<ASSET[-CONTRACT]>`). [pool] is the canonical THORChain pool
     * identifier (e.g. `ETH.USDT-0xdac17f958d2ee523a2206206994597c13d831ec7`). The full asset id
     * including any ERC20 contract suffix is used, since thornode pauses ERC20 pools by full id.
     */
    suspend fun isLpPaused(pool: String): Boolean

    /**
     * True when LP activity for the given chain (THORChain inbound-chain identifier, e.g. `ETH`,
     * `BTC`, `BSC`) is halted via either `HALT<CHAIN>LP` or `HALT<CHAIN>CHAIN`.
     */
    suspend fun isLpHalted(chainPrefix: String): Boolean

    /**
     * True when thornode refuses an LP withdraw from a [chainPrefix] pool: `IsLPPaused` (`PAUSELP`,
     * `PAUSELP<CHAIN>`) or `IsChainHalted` (`HALTCHAINGLOBAL`, `NODEPAUSECHAINGLOBAL`,
     * `HALT<CHAIN>CHAIN`, `SOLVENCYHALT<CHAIN>CHAIN`), each read against the current block height. A
     * trading halt does not refuse one. Reads mimir fresh, past the cache, and throws when mimir or
     * the height cannot be read.
     */
    suspend fun isLpWithdrawPaused(chainPrefix: String): Boolean

    /**
     * Whether THORChain currently accepts resting limit orders, gated on the `EnableAdvSwapQueue`
     * mimir. Fails closed — any network or parse failure, and any value other than exactly `1`,
     * returns `false`: a `=<` order placed while the queue is disabled can execute as an
     * unprotected market swap, so the only value that unblocks placement is a live, confirmed `1`.
     *
     * [forceRefresh] bypasses (and re-seeds) the shared TTL cache. The sign-time re-check must pass
     * it: signing usually happens well inside the TTL of the placement-time check, so a cached read
     * would just replay that earlier answer and never see a queue that flipped off in between.
     */
    suspend fun isAdvancedSwapQueueEnabled(forceRefresh: Boolean = false): Boolean
}

internal class ThorMimirRepositoryImpl
@Inject
constructor(private val thorChainApi: ThorChainApi, private val timeSource: TimeSource) :
    ThorMimirRepository {

    private val mutex = Mutex()
    private var cached: Map<String, Long>? = null
    private var cachedAt: TimeMark? = null

    override suspend fun isLpPaused(pool: String): Boolean {
        val mimir = mimir()
        if (mimir.isOn(KEY_GLOBAL_LP_PAUSE)) return true
        val key = "$KEY_PER_POOL_LP_DEPOSIT_PAUSE-${pool.toMimirAssetSuffix()}"
        return mimir.isOn(key)
    }

    override suspend fun isAdvancedSwapQueueEnabled(forceRefresh: Boolean): Boolean =
        try {
            mimir(forceRefresh)[KEY_ADVANCED_SWAP_QUEUE.uppercase()] == 1L
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Fail closed: no confirmed `1` (network/parse failure included) keeps placement
            // blocked.
            false
        }

    override suspend fun isLpHalted(chainPrefix: String): Boolean {
        val mimir = mimir()
        val upper = chainPrefix.uppercase()
        return mimir.isOn("HALT${upper}LP") || mimir.isOn("HALT${upper}CHAIN")
    }

    override suspend fun isLpWithdrawPaused(chainPrefix: String): Boolean {
        val mimir = mimir(forceRefresh = true)
        val height = thorChainApi.getLastBlock()
        check(height > 0) { "No THORChain block height" }
        val chain = chainPrefix.uppercase()
        // thornode pauses chains until NodePauseChainGlobal's height and halts from every other
        // key's height on (keeper_halt.go).
        if ((mimir[KEY_NODE_PAUSE] ?: 0L) >= height) return true
        return listOf(
                KEY_GLOBAL_LP_PAUSE,
                "PAUSELP$chain",
                "HALTCHAINGLOBAL",
                "HALT${chain}CHAIN",
                "SOLVENCYHALT${chain}CHAIN",
            )
            .any { (mimir[it] ?: 0L) in 1L..height }
    }

    private suspend fun mimir(forceRefresh: Boolean = false): Map<String, Long> =
        mutex.withLock {
            val current = cached
            if (
                !forceRefresh && current != null && cachedAt?.let { it.elapsedNow() < TTL } == true
            ) {
                current
            } else {
                val fresh = thorChainApi.getMimir().mapKeys { it.key.uppercase() }
                cached = fresh
                cachedAt = timeSource.markNow()
                fresh
            }
        }

    private fun Map<String, Long>.isOn(key: String): Boolean = (this[key.uppercase()] ?: 0L) > 0L

    /**
     * Per-pool LP-deposit pause keys are formatted as `PAUSELPDEPOSIT-<CHAIN>-<ASSET[-CONTRACT]>`:
     * dashes instead of dots, full asset identifier including any ERC20 contract suffix, all
     * uppercase. Convert a canonical pool id (`ETH.USDT-0xdac...`) to that form.
     */
    private fun String.toMimirAssetSuffix(): String = replace('.', '-').uppercase()

    private companion object {
        val TTL = 30.seconds
        const val KEY_GLOBAL_LP_PAUSE = "PAUSELP"
        const val KEY_PER_POOL_LP_DEPOSIT_PAUSE = "PAUSELPDEPOSIT"
        const val KEY_ADVANCED_SWAP_QUEUE = "EnableAdvSwapQueue"
        const val KEY_NODE_PAUSE = "NODEPAUSECHAINGLOBAL"
    }
}
