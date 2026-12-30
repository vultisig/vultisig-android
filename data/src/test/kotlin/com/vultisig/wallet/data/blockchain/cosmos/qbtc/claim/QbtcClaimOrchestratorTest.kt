package com.vultisig.wallet.data.blockchain.cosmos.qbtc.claim

import com.vultisig.wallet.data.blockchain.cosmos.qbtc.QbtcNetworkConfig
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coin
import com.vultisig.wallet.data.models.Vault
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class QbtcClaimOrchestratorTest {

    private val btcAddress = "bc1qatknmeca5p0fy5decdj5704hf7prt47e0e7e9n" // P2WPKH
    private val qbtcAddress = "qbtc1abc"

    private val vault = Vault(id = "v1", name = "Test")
    private val btcCoin =
        Coin.EMPTY.copy(chain = Chain.Bitcoin, address = btcAddress)
    private val qbtcCoin = Coin.EMPTY.copy(chain = Chain.Qbtc, address = qbtcAddress)

    private val utxos =
        listOf(
            ClaimableUtxo(txid = "aa".repeat(32), vout = 0, amount = 60_000),
            ClaimableUtxo(txid = "bb".repeat(32), vout = 1, amount = 40_000),
        )

    private val input = QbtcClaimRunInput(vault, btcCoin, qbtcCoin, utxos)

    private val expectedDigestHex =
        QbtcClaimMessage.digest(QbtcNetworkConfig.CHAIN_ID, btcAddress, qbtcAddress).toHexString()

    private val signature = QbtcClaimBtcRoundResult("01".repeat(32), "02".repeat(32), "01")

    private fun claimText(destination: String) =
        QbtcClaimMessage.text(QbtcNetworkConfig.CHAIN_ID, btcAddress, destination)

    private fun matchingProofResponse(txHash: String? = "ab".repeat(32)) =
        ClaimProofResponse(
            txHash = txHash,
            messageText = claimText(qbtcAddress),
            bitcoinAddress = btcAddress,
            claimerAddress = qbtcAddress,
        )

    @Test
    fun `happy path produces a done result with uppercased tx hash and summed total`() = runTest {
        val runner = FakeRoundRunner(signature)
        val proof = FakeProofService(matchingProofResponse())
        val pusher = FakePusher()
        val orchestrator = QbtcClaimOrchestrator(proof, runner, pusher)

        orchestrator.run(input)

        val phase = orchestrator.phase.value
        assertTrue(phase is QbtcClaimPhase.Done, "expected Done but was $phase")
        phase as QbtcClaimPhase.Done
        assertEquals(("ab".repeat(32)).uppercase(), phase.result.txHashHex)
        assertEquals(100_000L, phase.result.totalSatsClaimed)

        // BTC round signed the locally-computed claim digest.
        assertEquals(expectedDigestHex, runner.lastInput?.messageHashHex)
        // Proof requested with broadcast, the claimed address, and a P2WPKH compact signature.
        val request = requireNotNull(proof.lastRequest)
        assertEquals(true, request.broadcast)
        assertEquals(btcAddress, request.bitcoinAddress)
        assertEquals(qbtcAddress, request.claimerAddress)
        val compact = java.util.Base64.getDecoder().decode(request.signature)
        assertEquals(65, compact.size)
        assertEquals(39 + 1, compact[0].toInt())
        // Peer notified with the uppercased hash + total.
        assertEquals(("ab".repeat(32)).uppercase(), pusher.lastTxHash)
        assertEquals(100_000L, pusher.lastTotal)
    }

    @Test
    fun `an unclaimable Bitcoin address fails before any network call`() = runTest {
        val runner = FakeRoundRunner(signature)
        val proof = FakeProofService(matchingProofResponse())
        val orchestrator = QbtcClaimOrchestrator(proof, runner)

        orchestrator.run(
            input.copy(
                btcCoin =
                    btcCoin.copy(
                        address = "bc1p5d7rjq7g6rdk2yhzks9smlaqtedr4dekq08ge8ztwac72sfr9rusxg3297"
                    )
            )
        )

        assertEquals(QbtcClaimPhase.Failed(QbtcClaimError.GENERIC), orchestrator.phase.value)
        assertEquals(0, runner.callCount)
        assertEquals(0, proof.callCount)
    }

    @Test
    fun `a tx_hash-only broadcast answer is accepted`() = runTest {
        val orchestrator =
            QbtcClaimOrchestrator(
                FakeProofService(ClaimProofResponse(txHash = "ab".repeat(32))),
                FakeRoundRunner(signature),
            )

        orchestrator.run(input)

        assertTrue(orchestrator.phase.value is QbtcClaimPhase.Done)
    }

    @Test
    fun `an echo of a different claim fails with a mismatch`() = runTest {
        val tampered =
            listOf(
                matchingProofResponse().copy(messageText = claimText("evil")),
                matchingProofResponse().copy(bitcoinAddress = "1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2"),
                matchingProofResponse().copy(claimerAddress = "qbtc1attacker"),
                matchingProofResponse().copy(receiverAddress = "qbtc1attacker"),
                matchingProofResponse().copy(referrerAddress = "qbtc1referrer"),
            )

        tampered.forEach { response ->
            val orchestrator =
                QbtcClaimOrchestrator(FakeProofService(response), FakeRoundRunner(signature))

            orchestrator.run(input)

            assertEquals(
                QbtcClaimPhase.Failed(QbtcClaimError.PROOF_MISMATCH),
                orchestrator.phase.value,
                "for $response",
            )
        }
    }

    @Test
    fun `a malformed tx hash fails as broadcast unavailable`() = runTest {
        val orchestrator =
            QbtcClaimOrchestrator(
                FakeProofService(matchingProofResponse(txHash = "too-short")),
                FakeRoundRunner(signature),
            )

        orchestrator.run(input)

        assertEquals(
            QbtcClaimPhase.Failed(QbtcClaimError.BROADCAST_UNAVAILABLE),
            orchestrator.phase.value,
        )
    }

    @Test
    fun `missing tx hash fails as broadcast unavailable`() = runTest {
        val runner = FakeRoundRunner(signature)
        val proof = FakeProofService(matchingProofResponse(txHash = null))
        val orchestrator = QbtcClaimOrchestrator(proof, runner)

        orchestrator.run(input)

        assertEquals(
            QbtcClaimPhase.Failed(QbtcClaimError.BROADCAST_UNAVAILABLE),
            orchestrator.phase.value,
        )
    }

    @Test
    fun `a failing btc round surfaces a generic failure`() = runTest {
        val runner = FakeRoundRunner(error = IllegalStateException("relay down"))
        val proof = FakeProofService(matchingProofResponse())
        val orchestrator = QbtcClaimOrchestrator(proof, runner)

        orchestrator.run(input)

        assertEquals(QbtcClaimPhase.Failed(QbtcClaimError.GENERIC), orchestrator.phase.value)
        assertEquals(0, proof.callCount)
    }

    @Test
    fun `reset returns to idle`() = runTest {
        val orchestrator =
            QbtcClaimOrchestrator(
                FakeProofService(matchingProofResponse()),
                FakeRoundRunner(signature),
            )
        orchestrator.run(input)
        orchestrator.reset()
        assertEquals(QbtcClaimPhase.Idle, orchestrator.phase.value)
    }

    private class FakeRoundRunner(
        private val result: QbtcClaimBtcRoundResult? = null,
        private val error: Throwable? = null,
    ) : QbtcClaimBtcRoundRunner {
        var callCount = 0
        var lastInput: QbtcClaimBtcRoundInput? = null

        override suspend fun run(input: QbtcClaimBtcRoundInput): QbtcClaimBtcRoundResult {
            callCount++
            lastInput = input
            error?.let { throw it }
            return requireNotNull(result)
        }
    }

    private class FakeProofService(private val response: ClaimProofResponse) : QbtcProofService {
        var callCount = 0
        var lastRequest: ClaimProofRequest? = null

        override suspend fun isHealthy(): Boolean = true

        override suspend fun generateProof(request: ClaimProofRequest): ClaimProofResponse {
            callCount++
            lastRequest = request
            return response
        }
    }

    private class FakePusher : QbtcClaimPeerResultPusher {
        var lastTxHash: String? = null
        var lastTotal: Long? = null

        override suspend fun push(txHashHex: String, totalSats: Long) {
            lastTxHash = txHashHex
            lastTotal = totalSats
        }
    }
}
