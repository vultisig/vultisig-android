package com.vultisig.wallet.data.blockchain.cosmos.qbtc

/**
 * The QBTC network this build signs for. Send, vote, staking and claim all read from here, so a
 * network relaunch changes one value instead of several copies that can drift apart.
 */
object QbtcNetworkConfig {
    /** Cosmos chain id, signed into every QBTC transaction and hashed into the claim message. */
    const val CHAIN_ID = "qbtc-1"

    /** QBTC REST (LCD) base URL. Callers append the path, so it has no trailing slash. */
    const val REST_URL = "https://rest.qbtc.net"

    /** QBTC claim proof service base URL. Callers append the path, so it has no trailing slash. */
    const val PROOF_SERVICE_URL = "https://proof-service.qbtc.net"
}
