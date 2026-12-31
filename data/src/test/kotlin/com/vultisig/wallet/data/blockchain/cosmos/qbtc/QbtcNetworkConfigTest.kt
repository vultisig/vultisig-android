package com.vultisig.wallet.data.blockchain.cosmos.qbtc

import com.vultisig.wallet.data.api.CustomRpcDefaultEndpoint
import com.vultisig.wallet.data.models.Chain
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class QbtcNetworkConfigTest {

    @Test
    fun `QBTC uses its dedicated hosts`() {
        assertEquals("https://rest.qbtc.net", QbtcNetworkConfig.REST_URL)
        assertEquals("https://proof-service.qbtc.net", QbtcNetworkConfig.PROOF_SERVICE_URL)
    }

    @Test
    fun `the Cosmos API default follows the network config`() {
        assertEquals(
            QbtcNetworkConfig.REST_URL,
            CustomRpcDefaultEndpoint.cosmosUrl(Chain.Qbtc),
        )
    }
}
