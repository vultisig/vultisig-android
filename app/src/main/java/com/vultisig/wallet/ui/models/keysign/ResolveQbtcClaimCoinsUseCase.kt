package com.vultisig.wallet.ui.models.keysign

import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coin
import com.vultisig.wallet.data.models.Vault
import com.vultisig.wallet.data.repositories.ChainAccountAddressRepository
import com.vultisig.wallet.data.repositories.TokenRepository
import javax.inject.Inject
import kotlinx.coroutines.CancellationException

/** The Bitcoin and QBTC accounts a QBTC claim is derived from. */
internal data class QbtcClaimCoins(val btc: Coin, val qbtc: Coin)

/**
 * Resolves the Bitcoin and QBTC accounts a QBTC claim needs. Both addresses go into the signed
 * claim text, so each is always derived from the vault's own keys, never read from a stored coin: a
 * QBTC coin saved before the address moved to SHA256(pubkey)[:20] would otherwise sign a claim
 * for an address the chain doesn't derive. An enabled coin still supplies the other fields;
 * otherwise the native-token template does. Neither chain has to be enabled, so both the
 * initiator and the co-signer can recompute the claim digest whatever chains the user has added.
 * Mirrors vultisig-windows#5236 `getClaimAddresses`.
 *
 * @throws MissingQbtcClaimAccountException when an account can't be derived (the vault lacks the
 *   key material for that chain).
 */
internal class ResolveQbtcClaimCoinsUseCase
@Inject
constructor(
    private val tokenRepository: TokenRepository,
    private val chainAccountAddressRepository: ChainAccountAddressRepository,
) {
    suspend operator fun invoke(vault: Vault): QbtcClaimCoins =
        QbtcClaimCoins(btc = resolve(vault, Chain.Bitcoin), qbtc = resolve(vault, Chain.Qbtc))

    private suspend fun resolve(vault: Vault, chain: Chain): Coin {
        // Repository/template errors propagate as themselves — only a failure to derive the address
        // (the vault lacks the key material for this chain) is the genuine "missing account" case.
        val coin =
            vault.coins.firstOrNull { it.chain == chain && it.isNativeToken }
                ?: tokenRepository.getNativeToken(chain.id)
        val (address, derivedPublicKey) =
            try {
                chainAccountAddressRepository.getAddress(coin, vault)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw MissingQbtcClaimAccountException(chain, e)
            }
        return coin.copy(address = address, hexPublicKey = derivedPublicKey)
    }
}
