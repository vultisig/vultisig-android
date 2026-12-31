package com.vultisig.wallet.data.blockchain.cosmos.qbtc

/**
 * The QBTC network this build signs for. Send, vote, staking and claim all read from here, so a
 * network relaunch changes one value instead of several copies that can drift apart.
 */
object QbtcNetworkConfig {
    /** Cosmos chain id, signed into every QBTC transaction and hashed into the claim message. */
    const val CHAIN_ID = "qbtc-1"

    /** QBTC REST (LCD) base URL, pointed straight at the interop test node. */
    const val REST_URL = "http://162.19.103.68:1317"

    /** QBTC Tendermint RPC base URL of the interop test node. */
    const val TENDERMINT_RPC_URL = "http://162.19.103.68:26657"

    /** QBTC claim proof service base URL, behind the Vultisig proxy. */
    const val PROOF_SERVICE_URL = "https://api.vultisig.com/qbtc-proof"
}
