package com.vultisig.wallet.ui.models.sign

import com.vultisig.wallet.R
import com.vultisig.wallet.data.chains.helpers.CardanoSignTx
import com.vultisig.wallet.data.repositories.VaultRepository
import com.vultisig.wallet.ui.utils.UiText
import com.vultisig.wallet.ui.utils.asUiText
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test

class CustomMessageDecoderCardanoTest {

    private val vaultRepository: VaultRepository =
        mockk<VaultRepository>().also { repo -> coEvery { repo.get(any()) } returns null }

    private val decoder =
        CustomMessageDecoder(
            fourByteRepository = mockk(),
            vaultRepository = vaultRepository,
            tokenMetadataResolver = mockk(),
            json = Json,
        )

    private suspend fun decode(message: String = TX, chain: String? = "Cardano") =
        decoder.decode(
            method = "cardano_signTx",
            message = message,
            chain = chain,
            vaultId = "vault",
        )

    @Test
    fun `reads a multi-output transaction with native assets into rows`() = runTest {
        val rows = decode().shouldBeInstanceOf<DecodedCustomMessage.CardanoTransaction>().rows

        rows shouldHaveSize 13
        val readable = rows.map { it.label to it.value }
        readable.take(4) shouldBe
            listOf(
                R.string.tx_overview_screen_tx_hash.asUiText() to TX_ID.asUiText(),
                R.string.verify_cardano_tx_output.asUiText(1) to SCRIPT_ADDRESS.asUiText(),
                R.string.send_amount.asUiText() to "4 ADA".asUiText(),
                R.string.typed_data_token.asUiText() to "4651667692 FLOW".asUiText(),
            )
        rows[4].label shouldBe R.string.verify_cardano_tx_datum.asUiText()
        (rows[4].value as UiText.DynamicString).text shouldStartWith "8201d818"
        readable.subList(5, 12) shouldBe
            listOf(
                R.string.verify_cardano_tx_output.asUiText(2) to SENDER.asUiText(),
                R.string.send_amount.asUiText() to "2 ADA".asUiText(),
                R.string.typed_data_token.asUiText() to "8760090905 FLOW".asUiText(),
                R.string.verify_cardano_tx_output.asUiText(3) to SENDER.asUiText(),
                R.string.send_amount.asUiText() to "6401.283662 ADA".asUiText(),
                R.string.verify_transaction_network_fee.asUiText() to "0.196433 ADA".asUiText(),
                R.string.verify_cardano_tx_valid_until.asUiText() to "205071346".asUiText(),
            )
        rows[12].label shouldBe R.string.verify_cardano_tx_inputs.asUiText()
        // The asset is identified by its policy and raw name, not by the readable label.
        val flowFingerprint = CardanoSignTx.assetFingerprint(FLOW_POLICY, FLOW_NAME_HEX)
        flowFingerprint shouldStartWith "asset1"
        rows[3].secondary shouldBe flowFingerprint
        rows[3].copyableValue shouldBe flowFingerprint
    }

    @Test
    fun `keeps the rows when the vault lookup fails`() = runTest {
        val failingRepository =
            mockk<VaultRepository>().also { repo ->
                coEvery { repo.get(any()) } throws IllegalStateException("database closed")
            }
        val decoder =
            CustomMessageDecoder(
                fourByteRepository = mockk(),
                vaultRepository = failingRepository,
                tokenMetadataResolver = mockk(),
                json = Json,
            )

        val decoded =
            decoder.decode(method = "cardano_signTx", message = TX, chain = "Cardano", vaultId = "v")

        decoded.shouldBeInstanceOf<DecodedCustomMessage.CardanoTransaction>().rows shouldHaveSize 13
    }

    @Test
    fun `a Cardano transaction is signable only once its rows are read`() = runTest {
        val pending = SignMessageTransactionUiModel(method = "cardano_signTx", message = TX)
        pending.canSign shouldBe false
        pending.copy(decoded = DecodedCustomMessage.Hash).canSign shouldBe false
        pending.copy(decoded = decode()).canSign shouldBe true

        // A hash-only Cardano message and any other method sign as shown.
        SignMessageTransactionUiModel(method = "sign_message", message = "0x" + "ab".repeat(32))
            .canSign shouldBe true
        SignMessageTransactionUiModel(method = "personal_sign", message = "hello").canSign shouldBe
            true
    }

    @Test
    fun `gives no reading off Cardano or for a payload that is not a transaction`() = runTest {
        decode(chain = "Solana") shouldBe null
        decode(chain = null) shouldBe null
        decode(message = "0x" + "ab".repeat(32)) shouldBe null
        decode(message = "hello") shouldBe null
    }

    private companion object {
        const val TX_ID = "4303cc8055daffa4a5930603845e3790c459ce2a7590e8d97b54cbd6033d8b46"
        const val SCRIPT_ADDRESS = "addr1w8p79rpkcdz8x9d6tft0x0dx5mwuzac2sa4gm8cvkw5hcnqst2ctf"
        const val SENDER =
            "addr1q93k6rgprz5fxwkpvl2vgjq4pwejth400f8aldz2m3lj7khrnd05p259l0qjrf396am6wahv5895ey35y62fexta3q5q3cc3k8"
        const val FLOW_POLICY = "2d9db8a89f074aa045eab177f23a3395f62ced8b53499a9e4ad46c80"
        const val FLOW_NAME_HEX = "464c4f57"

        /** Mainnet transaction 4303cc80…: three outputs, two carrying FLOW. */
        const val TX =
            "0x" +
            "84a400d90102868258202440bf7bf2498fd8958f137105e263b22eb36ca35ee3a1d5b9bd7193d1b6cb88028258" +
            "2029f8fcb093b31fbc7a70eb595d5c65eb7b4d9b39ee6aa2b3eef83e360b558315038258203d6daf54eb89098f" +
            "794295d5c628df9cc0c96f99149242e6942952f6b17ece450182582074245bcbb2afed788deb3729e2b28664f5" +
            "d739c4735cb7c6576f9ba6dacf0f1f02825820ce432f342e354b96569bbdcfe66c024265738677bcf5e5922d61" +
            "660609fcae0703825820f354731ef5518b1d084504564c8ecdd7b0fac81f8acb8e3a47e93bc56ac565cd010183" +
            "a300581d71c3e28c36c3447315ba5a56f33da6a6ddc1770a876a8d9f0cb3a97c4c01821a003d0900a1581c2d9d" +
            "b8a89f074aa045eab177f23a3395f62ced8b53499a9e4ad46c80a144464c4f571b000000011542d0ec028201d8" +
            "18590134d8799fd8799f581c636d0d0118a8933ac167d4c448150bb325deaf7a4fdfb44adc7f2f5affd8799fd8" +
            "799f581c636d0d0118a8933ac167d4c448150bb325deaf7a4fdfb44adc7f2f5affd8799fd8799fd8799f581ce3" +
            "9b5f40aa85fbc121a625d777a776eca1cb4c923426949c997d8828ffffffffd87980d8799fd8799f581c636d0d" +
            "0118a8933ac167d4c448150bb325deaf7a4fdfb44adc7f2f5affd8799fd8799fd8799f581ce39b5f40aa85fbc1" +
            "21a625d777a776eca1cb4c923426949c997d8828ffffffffd87980d8799f581cf5808c2c990d86da54bfc97d89" +
            "cee6efa20cd8461616359478d96b4c5820b623827076d8b01e7529a77d9f0a9c2fb863dc9aa36416a4ebb12f9d" +
            "0a6e7f15ffd8799fd87980d8799f1b000000011542d0ecff1a6aebf2e6d87980ff1a001e8480d87a80ff825839" +
            "01636d0d0118a8933ac167d4c448150bb325deaf7a4fdfb44adc7f2f5ae39b5f40aa85fbc121a625d777a776ec" +
            "a1cb4c923426949c997d8828821a001e8480a1581c2d9db8a89f074aa045eab177f23a3395f62ced8b53499a9e" +
            "4ad46c80a144464c4f571b000000020a24611982583901636d0d0118a8933ac167d4c448150bb325deaf7a4fdf" +
            "b44adc7f2f5ae39b5f40aa85fbc121a625d777a776eca1cb4c923426949c997d88281b000000017d8bd64e021a" +
            "0002ff51031a0c3923f2a100d901028182582062e8297eae4d6a606981e93afec220dda426b38d38c3f504efe7" +
            "ea44288a619458407a3961665a6ff209c4521b93f026d205c7ed3b31e0474e02a32519e6e840945681c93cd128" +
            "3825410e93e17bb631ec5959f113244a3a17cbe49494a45c6d3b0bf5f6"
    }
}
