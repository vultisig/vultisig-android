package com.vultisig.wallet.data.repositories

import com.vultisig.wallet.data.db.dao.VaultDao
import com.vultisig.wallet.data.db.models.ChainPublicKeyEntity
import com.vultisig.wallet.data.db.models.CoinEntity
import com.vultisig.wallet.data.db.models.KeyShareEntity
import com.vultisig.wallet.data.db.models.SignerEntity
import com.vultisig.wallet.data.db.models.VaultEntity
import com.vultisig.wallet.data.db.models.VaultWithKeySharesAndTokens
import com.vultisig.wallet.data.crypto.QbtcHelper
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.ChainPublicKey
import com.vultisig.wallet.data.models.Coin
import com.vultisig.wallet.data.models.KeyShare
import com.vultisig.wallet.data.models.Vault
import com.vultisig.wallet.data.models.VaultId
import com.vultisig.wallet.data.models.isMldsa65PublicKey
import com.vultisig.wallet.data.passcode.KeyShareCipher
import com.vultisig.wallet.data.passcode.KeyShareIdentity
import com.vultisig.wallet.data.passcode.PasscodeDataKeySource
import com.vultisig.wallet.data.passcode.identity
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import timber.log.Timber

interface VaultRepository {

    fun getEnabledTokens(vaultId: VaultId): Flow<List<Coin>>

    fun getEnabledChains(vaultId: VaultId): Flow<Set<Chain>>

    suspend fun getDisabledCoinIds(vaultId: VaultId): List<String>

    /**
     * Suspends until stored keyshares can be decrypted — until the passcode has been entered, or at
     * once when none is set.
     *
     * Callers that hold on to the vault they read must await this first. A read taken while the app
     * is locked comes back without its keyshares by design, and nothing re-reads it on unlock, so a
     * screen that loaded behind the lock screen keeps a vault it cannot sign or export with for as
     * long as it lives. Callers that only need public keys and addresses — background sync,
     * notifications — should not wait, and do not.
     *
     * Does not throw: a credential store that cannot be read resolves to an unreadable state and
     * returns, so this is safe to await from the bare `launch` those callers already run in.
     */
    suspend fun awaitKeySharesReadable()

    suspend fun get(vaultId: VaultId): Vault?

    fun getAsFlow(vaultId: VaultId): Flow<Vault?>

    suspend fun getByEcdsa(pubKeyEcdsa: String): Vault?

    suspend fun getAll(): List<Vault>

    fun getAllAsFlow(): Flow<List<Vault>>

    suspend fun hasVaults(): Boolean

    suspend fun hasAnyCoinOnChain(chain: Chain): Boolean

    fun observeHasAnyCoinOnChain(chain: Chain): Flow<Boolean>

    suspend fun isNameTaken(name: String, excludeId: VaultId): Boolean

    suspend fun add(vault: Vault)

    suspend fun upsert(vault: Vault)

    /**
     * Stores [vault] and removes [supersededVaultId] as one atomic step. Only for a vault whose
     * keyshares this device can no longer open; `SupersedeUnopenableVaultUseCase` holds every guard
     * on when that is allowed.
     */
    suspend fun replace(supersededVaultId: VaultId, vault: Vault)

    suspend fun setVaultName(vaultId: VaultId, name: String)

    suspend fun delete(vaultId: VaultId)

    suspend fun disableTokenFromVault(vaultId: VaultId, token: Coin)

    suspend fun deleteTokenFromVault(vaultId: VaultId, token: Coin)

    suspend fun deleteChainFromVault(vaultId: VaultId, chain: Chain)

    suspend fun addTokenToVault(vaultId: VaultId, token: Coin)

    suspend fun replaceTokenInVault(vaultId: VaultId, oldToken: Coin, newToken: Coin)
}

internal class VaultRepositoryImpl
@Inject
constructor(
    private val vaultDao: VaultDao,
    private val tokenRepository: TokenRepository,
    private val keyShareCipher: KeyShareCipher,
    private val passcodeDataKeySource: PasscodeDataKeySource,
) : VaultRepository {

    override fun getEnabledTokens(vaultId: String): Flow<List<Coin>> =
        getAsFlow(vaultId).map { it?.coins.orEmpty() }

    override fun getEnabledChains(vaultId: String): Flow<Set<Chain>> =
        getEnabledTokens(vaultId).map { tokens ->
            tokens.asSequence().filter { it.isNativeToken }.map { it.chain }.toSet()
        }

    override suspend fun getDisabledCoinIds(vaultId: VaultId) =
        vaultDao.loadDisabledCoinIds(vaultId)

    override suspend fun awaitKeySharesReadable() = passcodeDataKeySource.awaitUnlocked()

    override suspend fun get(vaultId: String): Vault? = vaultDao.loadById(vaultId)?.toVault()

    override fun getAllAsFlow(): Flow<List<Vault>> {
        return vaultDao.loadAllAsFlow().map { it.map { dbVault -> dbVault.toVault() } }
    }

    override fun getAsFlow(vaultId: String): Flow<Vault?> =
        vaultDao.loadByIdAsFlow(vaultId).map { it?.toVault() }

    override suspend fun getByEcdsa(pubKeyEcdsa: String): Vault? =
        vaultDao.loadByEcdsa(pubKeyEcdsa)?.toVault()

    override suspend fun getAll(): List<Vault> = vaultDao.loadAll().map { it.toVault() }

    override suspend fun hasVaults(): Boolean = vaultDao.hasVaults()

    override suspend fun hasAnyCoinOnChain(chain: Chain): Boolean =
        vaultDao.hasCoinOnChain(chain.id)

    override fun observeHasAnyCoinOnChain(chain: Chain): Flow<Boolean> =
        vaultDao.observeHasCoinOnChain(chain.id)

    override suspend fun isNameTaken(name: String, excludeId: VaultId): Boolean =
        vaultDao.countByNameExcluding(name, excludeId) > 0

    override suspend fun add(vault: Vault) {
        vaultDao.insert(vault.toVaultDb())
    }

    override suspend fun upsert(vault: Vault) {
        vaultDao.upsert(vault.toVaultDb())
    }

    override suspend fun replace(supersededVaultId: VaultId, vault: Vault) {
        // Mapped out here because a suspend @Transaction body may only reach the DAO, and this
        // reads
        // the data key.
        vaultDao.replace(supersededVaultId, vault.toVaultDb())
    }

    override suspend fun setVaultName(vaultId: String, name: String) {
        vaultDao.setVaultName(vaultId, name)
    }

    override suspend fun delete(vaultId: String) {
        vaultDao.delete(vaultId)
    }

    // delete token from coins table
    override suspend fun deleteTokenFromVault(vaultId: String, token: Coin) {
        vaultDao.deleteTokenFromVault(vaultId, token.id)
    }

    // delete token from coins table and add it to disabled coins table
    override suspend fun disableTokenFromVault(vaultId: String, token: Coin) {
        vaultDao.disableTokenFromVault(vaultId, token.id, token.chain.id)
    }

    override suspend fun deleteChainFromVault(vaultId: String, chain: Chain) {
        vaultDao.disableChainFromVault(vaultId, chain.id)
    }

    override suspend fun addTokenToVault(vaultId: String, token: Coin) {
        vaultDao.enableCoins(listOf(token.toCoinEntity(vaultId)))
    }

    override suspend fun replaceTokenInVault(vaultId: String, oldToken: Coin, newToken: Coin) {
        vaultDao.replaceToken(vaultId, oldToken.id, newToken.toCoinEntity(vaultId))
    }

    /**
     * Decrypts stored keyshares, dropping *all* of them when any cannot be opened while the app is
     * locked.
     *
     * A locked read is expected and harmless: background work (notifications, balance sync) still
     * reads vaults and only needs public keys and addresses. Returning the vault without its shares
     * keeps that work alive. Callers that go on to write the vault back must await
     * [VaultRepository.awaitKeySharesReadable] first, or they write back what the lock dropped.
     *
     * All-or-nothing, because a table holding both plaintext and encrypted rows is a state the app
     * supports — a `protectAll` interrupted by process death leaves exactly that mix. Keeping the
     * rows that happened to be readable would return a vault with *some* shares, which no caller
     * can use and every caller mistakes for a complete one: export writes a .vult that restores
     * cleanly and can never sign, and a reshare merges the survivors and writes the truncated set
     * back over the real one. Empty is the shape callers already check for.
     *
     * A failure with the data key in hand is a different thing entirely — a damaged row, or one
     * written for another vault — and silently returning nothing there would hide a real defect.
     * That fails loudly instead.
     */
    private fun List<KeyShareEntity>.toKeyShares(vaultId: VaultId): List<KeyShare> {
        val dataKey = passcodeDataKeySource.dataKeyOrNull()
        val shares = mapNotNull { entity ->
            keyShareCipher.decrypt(entity.keyShare, dataKey, entity.identity())?.let {
                KeyShare(entity.pubKey, it)
            }
        }
        if (shares.size != size) {
            check(dataKey == null) {
                "Failed to decrypt ${size - shares.size} keyshare(s) for vault $vaultId"
            }
            Timber.w(
                "Dropped all %d keyshare(s) for vault %s: %d could not be read while locked",
                size,
                vaultId,
                size - shares.size,
            )
            return emptyList()
        }
        return shares
    }

    /**
     * Encrypts [keyShare] for storage while the data key is in hand, and stores it in the clear
     * while it is not.
     *
     * A keygen ceremony cannot be replayed, so a share that arrives while the app is locked is
     * written as-is rather than refused — losing it costs the user a vault the rest of the group
     * already considers created. The next successful unlock sweeps every plaintext row back under
     * the data key; the states that can never unlock leave it in the clear.
     */
    private fun protect(keyShare: String, identity: KeyShareIdentity, dataKey: ByteArray?): String {
        // Only the cipher writes this marker, so a share arriving with one came from a backup file.
        // Stored verbatim it would leave ciphertext no key opens, which every later launch reads as
        // credentials gone — on a device that may never have had a passcode.
        check(!keyShareCipher.isEncrypted(keyShare)) {
            "Refusing to store a keyshare that claims to be encrypted"
        }
        return if (dataKey != null) keyShareCipher.encrypt(keyShare, dataKey, identity)
        else keyShare
    }

    private suspend fun VaultWithKeySharesAndTokens.toVault(): Vault {
        val vault = this
        val mapped = Vault(
            id = vault.vault.id,
            name = vault.vault.name,
            pubKeyECDSA = vault.vault.pubKeyEcdsa,
            pubKeyEDDSA = vault.vault.pubKeyEddsa,
            pubKeyMLDSA = vault.vault.pubKeyMldsa,
            hexChainCode = vault.vault.hexChainCode,
            localPartyID = vault.vault.localPartyID,
            signers = vault.signers.sortedBy { it.index }.map { it.title },
            resharePrefix = vault.vault.resharePrefix,
            keyshares = vault.keyShares.toKeyShares(vault.vault.id),
            coins =
                vault.coins.mapNotNull { coinEntity ->
                    val chain =
                        try {
                            Chain.fromRaw(coinEntity.chain)
                        } catch (e: NoSuchElementException) {
                            Timber.e(
                                e,
                                "Failed to map coin %s on chain %s, skipping",
                                coinEntity.id,
                                coinEntity.chain,
                            )
                            return@mapNotNull null
                        }

                    // A row written before the logo or name column existed carries a blank
                    // there; the curated catalogue fills it in on read.
                    val curated =
                        if (coinEntity.logo.isBlank() || coinEntity.name.isBlank()) {
                            try {
                                tokenRepository.getToken(coinEntity.id)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Timber.w(e, "Failed to resolve coin %s", coinEntity.id)
                                null
                            }
                        } else {
                            null
                        }
                    val logo = coinEntity.logo.takeIf { it.isNotBlank() } ?: curated?.logo ?: ""
                    val name = coinEntity.name.takeIf { it.isNotBlank() } ?: curated?.name ?: ""

                    Coin(
                        chain = chain,
                        ticker = coinEntity.ticker,
                        name = name,
                        logo = logo,
                        address = coinEntity.address,
                        decimal = coinEntity.decimals,
                        hexPublicKey = coinEntity.hexPublicKey,
                        priceProviderID = coinEntity.priceProviderID,
                        contractAddress = coinEntity.contractAddress,
                        isNativeToken =
                            when (chain) {
                                Chain.MayaChain -> coinEntity.ticker == "CACAO"
                                else -> coinEntity.contractAddress.isBlank()
                            },
                    )
                },
            chainPublicKeys =
                vault.chainPublicKeys.map {
                    ChainPublicKey(chain = it.chain, publicKey = it.publicKey, isEddsa = it.isEddsa)
                },
            libType = vault.vault.libType,
        )
        return mapped.withRepairedQbtcCoins()
    }

    /**
     * Rewrites each QBTC row of this vault whose address or key is not what its ML-DSA-65 key
     * derives to, and returns the vault with the corrected rows.
     *
     * The QBTC address rule changed from RIPEMD160(SHA256(pubkey)) to SHA256(pubkey)[:20], and a
     * QBTC row is only written at keygen, re-key and import. A vault stored under the old rule
     * would otherwise keep reading balances at, and building sends, stakes and votes from, an
     * address the chain does not know for its key. Repairing here, on read, means every reader of
     * the vault sees the corrected row whichever path it takes. The row's id carries no address,
     * so re-inserting it REPLACEs the stored row, as the re-key path does. A vault without an
     * ML-DSA-65 key has nothing to derive from and keeps its row until it re-keys. A vault without
     * a stale row performs no write, so a flow observing the table settles after one re-emission.
     */
    private suspend fun Vault.withRepairedQbtcCoins(): Vault {
        if (!isMldsa65PublicKey(pubKeyMLDSA) || coins.none { it.chain == Chain.Qbtc }) return this
        val address = QbtcHelper.deriveAddress(pubKeyMLDSA)
        val corrected =
            coins
                .filter {
                    it.chain == Chain.Qbtc &&
                        (it.address != address || it.hexPublicKey != pubKeyMLDSA)
                }
                .map { it.copy(address = address, hexPublicKey = pubKeyMLDSA) }
        if (corrected.isEmpty()) return this
        vaultDao.insertCoins(corrected.map { it.toCoinEntity(id) })
        val correctedById = corrected.associateBy { it.id }
        return copy(coins = coins.map { correctedById[it.id] ?: it })
    }

    private fun Vault.toVaultDb(): VaultWithKeySharesAndTokens {
        val vault = this
        val vaultId = vault.id
        // One snapshot for the whole vault: reading the key per share would let a lock landing
        // mid-loop write some rows encrypted and the rest in the clear.
        val dataKey = passcodeDataKeySource.dataKeyOrNull()
        return VaultWithKeySharesAndTokens(
            vault =
                VaultEntity(
                    id = vaultId,
                    name = vault.name,
                    pubKeyEcdsa = vault.pubKeyECDSA,
                    pubKeyEddsa = vault.pubKeyEDDSA,
                    pubKeyMldsa = vault.pubKeyMLDSA,
                    hexChainCode = vault.hexChainCode,
                    localPartyID = vault.localPartyID,
                    resharePrefix = vault.resharePrefix,
                    libType = vault.libType,
                ),
            keyShares =
                vault.keyshares.map {
                    val identity = KeyShareIdentity(vaultId = vaultId, pubKey = it.pubKey)
                    KeyShareEntity(
                        vaultId = vaultId,
                        pubKey = it.pubKey,
                        keyShare = protect(it.keyShare, identity, dataKey),
                    )
                },
            signers =
                vault.signers.mapIndexed { index, signer ->
                    SignerEntity(index = index, vaultId = vaultId, title = signer)
                },
            coins = vault.coins.map { it.toCoinEntity(vaultId) },
            chainPublicKeys =
                vault.chainPublicKeys.map {
                    ChainPublicKeyEntity(
                        vaultId = vaultId,
                        chain = it.chain,
                        publicKey = it.publicKey,
                        isEddsa = it.isEddsa,
                    )
                },
        )
    }

    private fun Coin.toCoinEntity(vaultId: String): CoinEntity =
        CoinEntity(
            vaultId = vaultId,
            // Coin.id is the single source of truth (contract-qualified for secured assets) —
            // reconstructing it manually here previously diverged from it silently.
            id = this.id,
            chain = this.chain.raw,
            ticker = this.ticker,
            address = this.address,
            decimals = this.decimal,
            hexPublicKey = this.hexPublicKey,
            priceProviderID = this.priceProviderID,
            contractAddress = this.contractAddress,
            logo = this.logo,
            name = this.name,
        )
}
