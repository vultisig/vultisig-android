package com.vultisig.wallet.data.blockchain.cosmos.qbtc.claim

import com.vultisig.wallet.data.blockchain.cosmos.qbtc.QbtcNetworkConfig
import javax.inject.Inject

/**
 * Computes the 32-byte QBTC claim digest (lowercase hex) that the vault's Bitcoin key signs: the
 * BIP-137 digest of `qbtc-claim-v1|<chain-id>|<bitcoin address>|<qbtc address>`.
 * Exposed as a use case so the co-signing peer — which lives in the app module and can't see the
 * internal hashing — can recompute the hash from its own vault instead of trusting anything carried
 * in the pairing QR.
 */
interface ComputeQbtcClaimMessageHashUseCase {
    /**
     * @throws IllegalArgumentException for an address other than P2PKH / P2WPKH (testnet and
     *   malformed included).
     */
    operator fun invoke(btcAddress: String, qbtcAddress: String): String
}

internal class ComputeQbtcClaimMessageHashUseCaseImpl @Inject constructor() :
    ComputeQbtcClaimMessageHashUseCase {

    override fun invoke(btcAddress: String, qbtcAddress: String): String =
        QbtcClaimMessage.digest(
                chainId = QbtcNetworkConfig.CHAIN_ID,
                bitcoinAddress = btcAddress,
                qbtcAddress = qbtcAddress,
            )
            .toHexString()
}
