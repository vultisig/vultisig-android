package com.vultisig.wallet.data.blockchain.cosmos.qbtc

/**
 * The QBTC network this build signs for. Send, vote, staking and claim all read from here, so a
 * network relaunch changes one value instead of several copies that can drift apart.
 */
object QbtcNetworkConfig {
    /**
     * Cosmos chain id, signed into every QBTC transaction and hashed into the claim message. The
     * interop test node reports `network: "qbtc"` (main and the SDK golden vectors use `qbtc-1`).
     */
    const val CHAIN_ID = "qbtc"

    /** QBTC REST (LCD) base URL, pointed straight at the interop test node. */
    const val REST_URL = "http://162.19.103.68:1313"

    /** QBTC Tendermint RPC base URL of the interop test node. */
    const val TENDERMINT_RPC_URL = "http://162.19.103.68:26645"

    /** QBTC claim proof service base URL, pointed straight at the interop test node. */
    const val PROOF_SERVICE_URL = "http://162.19.103.68:8091"
}
