package com.vultisig.wallet.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.vultisig.wallet.data.db.models.ChainPublicKeyEntity
import com.vultisig.wallet.data.db.models.CoinEntity
import com.vultisig.wallet.data.db.models.DisabledCoinEntity
import com.vultisig.wallet.data.db.models.KeyShareEntity
import com.vultisig.wallet.data.db.models.SignerEntity
import com.vultisig.wallet.data.db.models.VaultEntity
import com.vultisig.wallet.data.db.models.VaultWithKeySharesAndTokens
import com.vultisig.wallet.data.models.VaultId
import kotlinx.coroutines.flow.Flow

@Dao
interface VaultDao {

    @Transaction
    @Query("SELECT * FROM vault WHERE id = :vaultId")
    suspend fun loadById(vaultId: String): VaultWithKeySharesAndTokens?

    @Transaction
    @Query("SELECT * FROM vault WHERE id = :vaultId")
    fun loadByIdAsFlow(vaultId: String): Flow<VaultWithKeySharesAndTokens?>

    @Transaction
    @Query("SELECT * FROM vault WHERE pubKeyEcdsa = :pubKeyEcdsa")
    suspend fun loadByEcdsa(pubKeyEcdsa: String): VaultWithKeySharesAndTokens?

    @Transaction
    @Query("SELECT * FROM vault")
    suspend fun loadAll(): List<VaultWithKeySharesAndTokens>

    @Query("SELECT * FROM vault") suspend fun loadAllVaults(): List<VaultEntity>

    @Query("SELECT * FROM keyShare WHERE vaultId = :vaultId")
    suspend fun loadKeyShares(vaultId: String): List<KeyShareEntity>

    @Transaction
    @Query("SELECT * FROM vault")
    fun loadAllAsFlow(): Flow<List<VaultWithKeySharesAndTokens>>

    @Query("SELECT coinId FROM disabledCoin WHERE vaultId = :vaultId")
    suspend fun loadDisabledCoinIds(vaultId: VaultId): List<String>

    @Query(
        "SELECT EXISTS(SELECT 1 FROM disabledCoin WHERE vaultId = :vaultId " +
            "AND (coinId = :coinId OR coinId = :oldCoinId))"
    )
    suspend fun isRefreshTokenDisabled(
        vaultId: VaultId,
        coinId: String,
        oldCoinId: String?,
    ): Boolean

    /**
     * The keyshares that still need converting when the passcode is set or removed, matched on the
     * marker their ciphertext carries.
     *
     * `GLOB` rather than `LIKE` because it is the case-sensitive one, and the marker is matched
     * case-sensitively everywhere else. Only the rows with work to do are read: these blobs are the
     * largest column in the database, and the encrypted-share check below runs on every cold start.
     */
    @Query("SELECT * FROM keyShare WHERE keyShare GLOB :markerPattern")
    suspend fun loadKeySharesMatching(markerPattern: String): List<KeyShareEntity>

    @Query("SELECT * FROM keyShare WHERE keyShare NOT GLOB :markerPattern")
    suspend fun loadKeySharesNotMatching(markerPattern: String): List<KeyShareEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM keyShare WHERE keyShare GLOB :markerPattern)")
    suspend fun hasKeySharesMatching(markerPattern: String): Boolean

    @Query("SELECT COUNT(*) > 0 FROM vault") suspend fun hasVaults(): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM coin WHERE chain = :chainId)")
    suspend fun hasCoinOnChain(chainId: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM coin WHERE chain = :chainId)")
    fun observeHasCoinOnChain(chainId: String): Flow<Boolean>

    @Query("SELECT COUNT(*) FROM vault WHERE name = :name AND id != :excludeId")
    suspend fun countByNameExcluding(name: String, excludeId: String): Int

    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertVault(vault: VaultEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCoins(coins: List<CoinEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertKeyshares(keyshares: List<KeyShareEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSigners(signers: List<SignerEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertChainPublicKeys(chainPublicKeys: List<ChainPublicKeyEntity>)

    @Transaction
    suspend fun insert(vault: VaultWithKeySharesAndTokens) {
        insertVault(vault.vault)
        insertCoins(vault.coins)
        insertKeyshares(vault.keyShares)
        insertSigners(vault.signers)
        insertChainPublicKeys(vault.chainPublicKeys)
    }

    /**
     * The delete cascades the vault's keyshares, and both statements land together or neither does
     * — so process death part-way cannot leave the device holding neither vault.
     */
    @Transaction
    suspend fun replace(supersededVaultId: String, vault: VaultWithKeySharesAndTokens) {
        delete(supersededVaultId)
        insert(vault)
    }

    @Transaction
    suspend fun enableCoins(coins: List<CoinEntity>) {
        insertCoins(coins)
        coins.forEach { deleteFromDisabledCoin(vaultId = it.vaultId, coinId = it.id) }
    }

    // Atomically swap a stale token for its corrected identity. Delete + enable run in one
    // transaction so a mid-way failure can never leave the vault without the token; and when the
    // corrected id is unchanged, the insert's REPLACE still wins because the delete precedes it.
    @Transaction
    suspend fun replaceToken(vaultId: String, oldTokenId: String, coin: CoinEntity) {
        deleteTokenFromVault(vaultId, oldTokenId)
        enableCoins(listOf(coin))
    }

    @Transaction
    suspend fun saveRefreshedToken(coin: CoinEntity, oldCoinId: String?) {
        // The user can disable the token while the refresh is waiting on the network.
        if (isRefreshTokenDisabled(coin.vaultId, coin.id, oldCoinId)) return
        oldCoinId?.let { deleteTokenFromVault(coin.vaultId, it) }
        insertCoins(listOf(coin))
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDisabledCoin(disabledCoin: DisabledCoinEntity)

    @Upsert suspend fun upsertVault(vault: VaultEntity)

    @Upsert suspend fun upsertCoins(coins: List<CoinEntity>)

    @Upsert suspend fun upsertKeyshares(keyshares: List<KeyShareEntity>)

    @Upsert suspend fun upsertSigners(signers: List<SignerEntity>)

    @Upsert suspend fun upsertChainPublicKeys(chainPublicKeys: List<ChainPublicKeyEntity>)

    @Query("DELETE FROM chainPublicKey WHERE vaultId = :vaultId")
    suspend fun deleteChainPublicKeys(vaultId: String)

    @Transaction
    suspend fun upsert(vault: VaultWithKeySharesAndTokens) {
        upsertVault(vault.vault)
        upsertCoins(vault.coins)
        upsertKeyshares(vault.keyShares)
        // it is upsert, so we need to delete all signers and insert them again
        // otherwise we need to figure who get removed , and remove them
        deleteSigners(vault.vault.id)
        upsertSigners(vault.signers)
        deleteChainPublicKeys(vault.vault.id)
        upsertChainPublicKeys(vault.chainPublicKeys)
    }

    @Query("DELETE FROM coin WHERE vaultId = :vaultId AND id = :tokenId")
    suspend fun deleteTokenFromVault(vaultId: String, tokenId: String)

    @Query("DELETE FROM coin WHERE vaultId = :vaultId AND chain == :chainId")
    suspend fun deleteChainFromVault(vaultId: String, chainId: String)

    @Transaction
    suspend fun disableChainFromVault(vaultId: String, chainId: String) {
        deleteChainFromVault(vaultId, chainId)
        deleteChainFromDisabledCoin(vaultId, chainId)
    }

    @Query("UPDATE vault SET name = :name WHERE id = :vaultId")
    suspend fun setVaultName(vaultId: String, name: String)

    @Query("DELETE FROM signer WHERE vaultId = :vaultId") suspend fun deleteSigners(vaultId: String)

    @Query("DELETE FROM vault WHERE id = :vaultId") suspend fun delete(vaultId: String)

    @Query("DELETE FROM disabledCoin WHERE vaultId = :vaultId AND coinId = :coinId")
    suspend fun deleteFromDisabledCoin(vaultId: VaultId, coinId: String)

    @Query("DELETE FROM disabledCoin WHERE vaultId = :vaultId AND chain = :chain")
    suspend fun deleteChainFromDisabledCoin(vaultId: VaultId, chain: String)

    @Transaction
    suspend fun disableTokenFromVault(vaultId: String, tokenId: String, chain: String) {
        deleteTokenFromVault(vaultId, tokenId)
        insertDisabledCoin(DisabledCoinEntity(vaultId = vaultId, coinId = tokenId, chain = chain))
    }
}
