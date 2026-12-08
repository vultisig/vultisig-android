package com.vultisig.wallet.data.repositories

import com.vultisig.wallet.data.db.dao.TransactionHistoryDao
import com.vultisig.wallet.data.db.models.TransactionHistoryEntity
import com.vultisig.wallet.data.db.models.TransactionStatus
import com.vultisig.wallet.data.db.models.involvesChain
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.CommonTransactionHistoryData
import com.vultisig.wallet.data.models.SendTransactionHistoryData
import com.vultisig.wallet.data.models.SwapTransactionHistoryData
import com.vultisig.wallet.data.models.TransactionHistoryData
import com.vultisig.wallet.data.models.UnknownTransactionHistoryData
import com.vultisig.wallet.data.models.buildTransactionHistoryId
import com.vultisig.wallet.data.models.toEntity
import com.vultisig.wallet.data.usecases.txstatus.TransactionResult
import java.math.BigInteger
import javax.inject.Inject
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import timber.log.Timber

interface TransactionHistoryRepository {
    suspend fun recordTransaction(
        vaultId: String,
        txHash: String,
        txData: TransactionHistoryData,
        genericData: CommonTransactionHistoryData,
    )

    /**
     * Each row [updateTransactionStatus] moves to Confirmed, emitted once per row.
     *
     * Confirmation is the first point a balance re-read is reliable on account-based chains: until
     * the block is mined the node still answers with the pre-transaction balance. Not replayed — a
     * screen that starts collecting later reads balances on its own first load.
     */
    val confirmedTransactions: SharedFlow<ConfirmedTransaction>

    suspend fun updateTransactionStatus(chain: String, txHash: String, result: TransactionResult)

    suspend fun getTransaction(chain: String, txHash: String): TransactionHistoryEntity?

    /**
     * Stores the network fee [txHash] actually paid, replacing the pre-sign estimate the row shows. A no-op
     * for a missing row or one whose payload carries no network fee.
     */
    suspend fun recordPaidNetworkFee(chain: String, txHash: String, feeWei: BigInteger)

    fun observeTransactions(
        vaultId: String,
        type: TransactionHistoryType,
        chain: String? = null,
    ): Flow<List<TransactionHistoryEntity>>

    suspend fun getPendingTransactions(vaultId: String): List<TransactionHistoryEntity>

    suspend fun getAllPendingTransactions(): List<TransactionHistoryEntity>

    /**
     * Hashes of the transactions this wallet broadcast from [address] on [chain] that have not
     * reached a terminal state — the parents whose unconfirmed change
     * [com.vultisig.wallet.data.blockchain.utxo.SpendableUtxos] may admit.
     *
     * Scoped by sending address rather than vault id because on a UTXO chain the two name the same
     * wallet — the address is derived from the vault's key — and the balance and coin-selection
     * readers only hold the address. A pending transaction only vouches for the outputs of the
     * wallet that signed it: another vault's zero-conf payment into this one is still someone
     * else's, even when both vaults live on this device, and a row recorded without a sending
     * address (legacy swaps) vouches for nothing.
     */
    suspend fun getUnconfirmedTxHashes(chain: Chain, address: String): Set<String>

    /** Merge backfill data with existing rows without wiping local metadata. */
    suspend fun upsertFromBackfill(entity: TransactionHistoryEntity)

    /** Explicit CONFIRMED -> FAILED demotion for chain reorganizations. */
    suspend fun demoteForReorg(chain: String, txHash: String, reason: String)

    /** Bump retry counter on a transient-status row (drives exponential backoff). */
    suspend fun incrementRetryCount(chain: String, txHash: String)
}

/**
 * A transaction that just confirmed. [chain] and [address] name the sending account, whose balance
 * the confirmation changed; either is null when the row doesn't record it (unknown chain id, legacy
 * swap without a sending address).
 */
data class ConfirmedTransaction(val vaultId: String, val chain: Chain?, val address: String?)

enum class TransactionHistoryType {
    OVERVIEW,
    SWAPS,
    SEND,
}

class TransactionHistoryRepositoryImpl @Inject constructor(private val dao: TransactionHistoryDao) :
    TransactionHistoryRepository {

    private val _confirmedTransactions =
        MutableSharedFlow<ConfirmedTransaction>(
            extraBufferCapacity = CONFIRMED_BUFFER,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    override val confirmedTransactions: SharedFlow<ConfirmedTransaction> =
        _confirmedTransactions.asSharedFlow()

    override suspend fun recordTransaction(
        vaultId: String,
        txHash: String,
        txData: TransactionHistoryData,
        genericData: CommonTransactionHistoryData,
    ) = dao.insert(transaction = txData.toEntity(genericData))

    override suspend fun updateTransactionStatus(
        chain: String,
        txHash: String,
        result: TransactionResult,
    ) {
        val id = buildTransactionHistoryId(chain, txHash)
        val now = System.currentTimeMillis()
        when (result) {
            TransactionResult.Confirmed -> {
                // The DAO skips terminal rows, so a repeat Confirmed write reports nothing.
                val updated = dao.updateToConfirmed(id = id, confirmedAt = now, lastCheckedAt = now)
                if (updated > 0) {
                    dao.getById(id)?.let { row ->
                        _confirmedTransactions.tryEmit(
                            ConfirmedTransaction(
                                vaultId = row.vaultId,
                                chain = Chain.fromRawOrNull(row.chain),
                                address = row.payload.fromAddressOrNull?.ifEmpty { null },
                            )
                        )
                    }
                }
            }
            is TransactionResult.Failed ->
                dao.updateToFailed(id = id, failureReason = result.reason, lastCheckedAt = now)
            is TransactionResult.Refunded ->
                dao.updateToRefunded(id = id, reason = result.reason, lastCheckedAt = now)
            TransactionResult.Pending ->
                dao.updateStatus(id = id, status = TransactionStatus.PENDING, lastCheckedAt = now)
            // NotFound is transient (indexer lag); TimedOut means the foreground poller gave up
            // but the tx may still confirm — both keep the row pollable for the background poller.
            TransactionResult.NotFound,
            TransactionResult.TimedOut ->
                dao.updateStatus(id = id, status = TransactionStatus.NotFound, lastCheckedAt = now)
        }
    }

    override suspend fun getTransaction(chain: String, txHash: String): TransactionHistoryEntity? =
        dao.getById(buildTransactionHistoryId(chain, txHash))

    override suspend fun recordPaidNetworkFee(
        chain: String,
        txHash: String,
        feeWei: BigInteger,
    ) {
        val fee = feeWei.toString()
        dao.transformPayload(buildTransactionHistoryId(chain, txHash)) { payload ->
            when (payload) {
                is SendTransactionHistoryData -> payload.copy(paidNetworkFeeWei = fee)
                is SwapTransactionHistoryData -> payload.copy(paidNetworkFeeWei = fee)
                is UnknownTransactionHistoryData -> null
            }
        }
    }

    override fun observeTransactions(
        vaultId: String,
        type: TransactionHistoryType,
        chain: String?,
    ): Flow<List<TransactionHistoryEntity>> {
        // Treat blank as unscoped so a round-tripped "" doesn't silently filter to zero rows.
        val effectiveChain = chain?.takeIf { it.isNotBlank() }
        return when (type) {
            TransactionHistoryType.OVERVIEW ->
                dao.observeAllByVault(vaultId).scopedTo(effectiveChain)
            TransactionHistoryType.SEND -> dao.observeSendByVault(vaultId, effectiveChain)
            TransactionHistoryType.SWAPS -> dao.observeSwapByVault(vaultId).scopedTo(effectiveChain)
        }
    }

    override suspend fun getPendingTransactions(vaultId: String): List<TransactionHistoryEntity> =
        dao.getPendingTransactions(vaultId)

    override suspend fun getAllPendingTransactions(): List<TransactionHistoryEntity> =
        dao.getAllPendingTransactions()

    override suspend fun getUnconfirmedTxHashes(chain: Chain, address: String): Set<String> =
        dao.getPendingTransactionsByChain(chain.raw)
            .filter { it.payload.fromAddressOrNull == address }
            .mapTo(HashSet()) { it.txHash }

    override suspend fun upsertFromBackfill(entity: TransactionHistoryEntity) =
        dao.upsertFromBackfill(entity)

    override suspend fun demoteForReorg(chain: String, txHash: String, reason: String) {
        val id = buildTransactionHistoryId(chain, txHash)
        val now = System.currentTimeMillis()
        dao.demoteForReorg(id = id, reason = reason, lastCheckedAt = now)
        Timber.w("Reorg demotion: CONFIRMED -> FAILED for tx %s on %s — %s", txHash, chain, reason)
    }

    override suspend fun incrementRetryCount(chain: String, txHash: String) {
        val id = buildTransactionHistoryId(chain, txHash)
        val now = System.currentTimeMillis()
        dao.incrementRetryCount(id = id, lastCheckedAt = now)
    }

    private companion object {
        // tryEmit must never hold up a status writer. Collectors only re-read balances, and one
        // that falls this far behind is already reloading for the rows it did receive.
        const val CONFIRMED_BUFFER = 16
    }
}

/** The sending address a history record carries, when its payload type records one. */
internal val TransactionHistoryData.fromAddressOrNull: String?
    get() =
        when (this) {
            is SendTransactionHistoryData -> fromAddress
            is SwapTransactionHistoryData -> fromAddress.takeIf { it.isNotEmpty() }
            is UnknownTransactionHistoryData -> null
        }

/** Narrows to the rows that belong in [chain]'s history; null keeps the vault-wide list. */
private fun Flow<List<TransactionHistoryEntity>>.scopedTo(
    chain: String?
): Flow<List<TransactionHistoryEntity>> =
    if (chain == null) this else map { rows -> rows.filter { it.involvesChain(chain) } }
