package com.vultisig.wallet.data.chains.helpers

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.math.BigInteger
import org.junit.jupiter.api.Test
import vultisig.keysign.v1.CustomMessagePayload

/**
 * `cardano_signTx` signs blake2b-256 of the transaction body as sent, which is the tx id. The
 * fixtures are mainnet transactions, so the expected digest is the id the chain gave them.
 */
class CardanoSignTxTest {

    private fun fixture(name: String): String =
        "0x" +
            checkNotNull(javaClass.getResourceAsStream("/cardano/$name")) {
                    "Missing test resource $name"
                }
                .bufferedReader()
                .use { it.readText().trim() }

    private val nativeAssetsTx = fixture("tx_4303cc80_native_assets.hex")
    private val plutusWitnessTx = fixture("tx_0eb7d98c_plutus_witness.hex")

    private fun payload(message: String, chain: String? = "Cardano") =
        CustomMessagePayload(method = CardanoSignTx.METHOD, message = message, chain = chain)

    @Test
    fun `digest of a transaction is its tx id`() {
        SigningHelper.getKeysignMessages(payload(nativeAssetsTx)) shouldBe
            listOf(NATIVE_ASSETS_TX_ID)
    }

    @Test
    fun `a witness set holding indefinite-length Plutus data still signs`() {
        SigningHelper.getKeysignMessages(payload(plutusWitnessTx)) shouldBe
            listOf(PLUTUS_WITNESS_TX_ID)
        CardanoSignTx.isWellFormed(payload(plutusWitnessTx)) shouldBe true

        // The SwapKit envelope parser walks the witness set, so it refuses this transaction.
        shouldThrow<CardanoCborException> {
            SwapKitCardanoSigner(vaultHexPublicKey = "")
                .digest(plutusWitnessTx.removePrefix("0x").hexToByteArray())
        }
    }

    @Test
    fun `method match is case-insensitive`() {
        SigningHelper.getKeysignMessages(
            CustomMessagePayload(
                method = "Cardano_SignTx",
                message = nativeAssetsTx,
                chain = "cardano",
            )
        ) shouldBe listOf(NATIVE_ASSETS_TX_ID)
    }

    @Test
    fun `refuses to sign for a chain other than Cardano`() {
        shouldThrow<IllegalArgumentException> {
            SigningHelper.getKeysignMessages(payload(nativeAssetsTx, chain = "Solana"))
        }
        shouldThrow<IllegalArgumentException> {
            SigningHelper.getKeysignMessages(payload(nativeAssetsTx, chain = null))
        }
        CardanoSignTx.isWellFormed(payload(nativeAssetsTx, chain = "Solana")) shouldBe false
    }

    @Test
    fun `refuses a message that is not a transaction`() {
        listOf(
                "",
                "0x",
                nativeAssetsTx.removePrefix("0x"),
                "0x84a0",
                "0xa0",
                "0x84zz",
                "0x" + "ab".repeat(32),
                nativeAssetsTx.take(2 + 2 * 300),
            )
            .forEach { message -> CardanoSignTx.isWellFormed(payload(message)) shouldBe false }
    }

    @Test
    fun `refuses a body that repeats a field`() {
        CardanoSignTx.isWellFormed(payload(tx(body()))) shouldBe true
        // The same body with a second fee entry.
        val repeated = "a4" + body().removePrefix("a3") + "02" + "01"
        CardanoSignTx.isWellFormed(payload(tx(repeated))) shouldBe false
    }

    @Test
    fun `refuses a transaction whose envelope ends after the body`() {
        val bodyHex = CardanoSignTx.body(nativeAssetsTx).toHexString()
        CardanoSignTx.isWellFormed(payload(nativeAssetsTx)) shouldBe true

        // The native-assets fixture without its witness set, is_valid and auxiliary data.
        CardanoSignTx.isWellFormed(payload("0x84$bodyHex")) shouldBe false
        // Each later item missing, a non-boolean is_valid, an extra byte.
        CardanoSignTx.isWellFormed(payload(tx(body()).removeSuffix("f6"))) shouldBe false
        CardanoSignTx.isWellFormed(payload("0x84" + body() + "a0" + "01" + "f6")) shouldBe false
        CardanoSignTx.isWellFormed(payload(tx(body()) + "00")) shouldBe false
        // The pre-Alonzo array(3) and an indefinite array, with or without is_valid.
        CardanoSignTx.isWellFormed(payload("0x83" + body() + "a0" + "f6")) shouldBe true
        CardanoSignTx.isWellFormed(payload("0x9f" + body() + "a0" + "f5" + "f6" + "ff")) shouldBe
            true
        CardanoSignTx.isWellFormed(payload("0x9f" + body() + "a0" + "f6" + "ff")) shouldBe true
        CardanoSignTx.isWellFormed(payload("0x9f" + body() + "a0" + "f6" + "f6" + "ff")) shouldBe
            false
    }

    @Test
    fun `an explicit empty outputs array is a transaction, a missing one is not`() {
        val noOutputs = "a3" + "00" + "81" + INPUT + "01" + "80" + "02" + "1a00029810"
        CardanoSignTx.isWellFormed(payload(tx(noOutputs))) shouldBe true
        CardanoSignTx.decode(noOutputs.hexToByteArray()).outputs shouldBe emptyList()

        val missingOutputs = "a2" + "00" + "81" + INPUT + "02" + "1a00029810"
        CardanoSignTx.isWellFormed(payload(tx(missingOutputs))) shouldBe false
    }

    @Test
    fun `each input has to be a 32-byte transaction id and an index`() {
        CardanoSignTx.isWellFormed(payload(tx(body(inputs = "81f6")))) shouldBe false
        CardanoSignTx.isWellFormed(payload(tx(body(inputs = "8182" + "4111" + "00")))) shouldBe
            false
        CardanoSignTx.isWellFormed(payload(tx(body(inputs = "818158" + "20" + "11".repeat(32))))) shouldBe
            false
        // Tagged (Conway set) and bare input arrays both read.
        CardanoSignTx.isWellFormed(payload(tx(body(inputs = "d90102" + "81" + INPUT)))) shouldBe true
        CardanoSignTx.decode(body(inputs = "d90102" + "82" + INPUT + INPUT).hexToByteArray())
            .inputCount shouldBe 2
    }

    @Test
    fun `a set tag is only accepted where the field is a set`() {
        // fee: 258(170_000)
        val taggedFee = "a3" + "00" + "81" + INPUT + "01" + "81" + OUTPUT + "02" + "d90102" + "1a00029810"
        CardanoSignTx.isWellFormed(payload(tx(taggedFee))) shouldBe false
    }

    @Test
    fun `refuses outputs without a payment address`() {
        // Empty, a reward account, and a base address one byte short.
        listOf("40", "581d" + "e1" + "22".repeat(28), "5838" + "01" + "33".repeat(55)).forEach {
            address ->
            val output = "82" + address + "1a000f4240"
            CardanoSignTx.isWellFormed(payload(tx(body(output = output)))) shouldBe false
        }
        // A base address and a Byron one read.
        val base = "5839" + "01" + "33".repeat(56)
        CardanoSignTx.isWellFormed(payload(tx(body(output = "82" + base + "1a000f4240")))) shouldBe
            true
        val byron = "5821" + "82" + "d818" + "5819" + "44".repeat(25) + "00".repeat(3)
        CardanoSignTx.isWellFormed(payload(tx(body(output = "82" + byron + "1a000f4240")))) shouldBe
            true
    }

    @Test
    fun `refuses negative or zero asset quantities in an output`() {
        val policy = "581c" + "11".repeat(28)
        fun output(quantity: String) =
            "82" + "581d" + ADDRESS + "82" + "1a000f4240" + "a1" + policy + "a1" + "4141" + quantity
        CardanoSignTx.isWellFormed(payload(tx(body(output = output("01"))))) shouldBe true
        CardanoSignTx.isWellFormed(payload(tx(body(output = output("20"))))) shouldBe false
        CardanoSignTx.isWellFormed(payload(tx(body(output = output("00"))))) shouldBe false
    }

    @Test
    fun `asset fingerprints tell raw names apart and match CIP-14`() {
        CardanoSignTx.assetFingerprint(
            "7eae28af2208be856f7a119668ae52a49b73725e326dc16579dcc373",
            "",
        ) shouldBe "asset1rjklcrnsdzqp65wjgrg55sy9723kw09mlgvlc3"
        CardanoSignTx.assetFingerprint(
            "7eae28af2208be856f7a119668ae52a49b73725e326dc16579dcc373",
            "504154415445",
        ) shouldBe "asset13n25uv0yaf5kus35fm2k86cqy60z58d9xmde92"

        // h'FF' and the text "ff" share a readable name but not a fingerprint.
        val policy = "11".repeat(28)
        val binary = CardanoAsset(policy, nameHex = "ff", name = "ff", quantity = BigInteger.ONE)
        val text = CardanoAsset(policy, nameHex = "6666", name = "ff", quantity = BigInteger.ONE)
        (binary.fingerprint == text.fingerprint) shouldBe false
    }

    @Test
    fun `the keysign flow refuses a body co-signers would refuse`() {
        shouldThrow<IllegalArgumentException> {
            SigningHelper.getKeysignMessages(payload("0x84a0a0f5f6"))
        }
        shouldThrow<IllegalArgumentException> {
            SigningHelper.getKeysignMessages(payload(tx(body(inputs = "81f6"))))
        }
    }

    @Test
    fun `an indefinite string chunk has to be definite`() {
        // (_ h'00', h'01')
        CardanoCbor.itemLength("5f41004101ff".hexToByteArray(), 0, allowIndefinite = true) shouldBe
            6
        // (_ (_ h'00'))
        shouldThrow<CardanoCborException> {
            CardanoCbor.itemLength("5f5f4100ffff".hexToByteArray(), 0, allowIndefinite = true)
        }
    }

    @Test
    fun `hash-only Cardano message still signs the bytes as given`() {
        val hash = "0x" + "ab".repeat(32)
        SigningHelper.getKeysignMessages(
            CustomMessagePayload(method = "sign_message", message = hash, chain = "Cardano")
        ) shouldBe listOf("ab".repeat(32))
    }

    @Test
    fun `decodes outputs, native assets, fee and validity`() {
        val body = CardanoSignTx.decode(CardanoSignTx.body(nativeAssetsTx))
        val flow = "2d9db8a89f074aa045eab177f23a3395f62ced8b53499a9e4ad46c80"

        val outputs = checkNotNull(body.outputs)
        outputs.map { it.address } shouldBe
            listOf(
                "addr1w8p79rpkcdz8x9d6tft0x0dx5mwuzac2sa4gm8cvkw5hcnqst2ctf",
                SENDER,
                SENDER,
            )
        outputs.map { it.lovelace } shouldBe
            listOf(4_000_000L, 2_000_000L, 6_401_283_662L).map(BigInteger::valueOf)
        outputs.map { it.assets } shouldBe
            listOf(
                listOf(CardanoAsset(flow, FLOW_HEX, "FLOW", BigInteger.valueOf(4_651_667_692L))),
                listOf(CardanoAsset(flow, FLOW_HEX, "FLOW", BigInteger.valueOf(8_760_090_905L))),
                emptyList(),
            )
        body.fee shouldBe BigInteger.valueOf(196_433)
        body.validUntil shouldBe BigInteger.valueOf(205_071_346)
        body.validFrom shouldBe null
        body.otherFields shouldBe emptyList()
    }

    @Test
    fun `keeps body fields it has no reading for`() {
        val body = CardanoSignTx.decode(CardanoSignTx.body(plutusWitnessTx))
        // Script data hash (11), collateral (13), required signers (14), reference inputs (18).
        body.otherFields.map { it.key } shouldBe listOf(11L, 13L, 14L, 18L)
    }

    @Test
    fun `reads mint, certificates and withdrawals`() {
        val policy = "11".repeat(28)
        val rewardAccount = "e1" + "22".repeat(28)
        val body =
            "a4" +
                // 4: [[2, [0, h'33…'], h'44…']]  stake_delegation
                "04" +
                "81" +
                "8302" +
                "8200581c" +
                "33".repeat(28) +
                "581c" +
                "44".repeat(28) +
                // 5: {reward_account: 5_000_000}
                "05" +
                "a1" +
                "581d" +
                rewardAccount +
                "1a004c4b40" +
                // 9: {policy: {"A": 10, "B": -3}}
                "09" +
                "a1" +
                "581c" +
                policy +
                "a2" +
                "4141" +
                "0a" +
                "4142" +
                "22" +
                // 2: 170_000
                "02" +
                "1a00029810"

        val decoded = CardanoSignTx.decode(body.hexToByteArray())

        decoded.certificates.map { it.name } shouldBe listOf("stake_delegation")
        decoded.withdrawals shouldBe
            listOf(
                CardanoWithdrawal(
                    rewardAccount = CardanoSignTx.formatAddress(rewardAccount.hexToByteArray()),
                    lovelace = BigInteger.valueOf(5_000_000),
                )
            )
        decoded.withdrawals.single().rewardAccount.startsWith("stake1") shouldBe true
        decoded.mint shouldBe
            listOf(
                CardanoAsset(policy, "41", "A", BigInteger.TEN),
                CardanoAsset(policy, "42", "B", BigInteger.valueOf(-3)),
            )
        decoded.fee shouldBe BigInteger.valueOf(170_000)
    }

    @Test
    fun `reads indefinite-length arrays and maps in the body`() {
        // {_ 1: [_ [h'61…', 1_000_000]], 2: 1}
        val address = "61" + "55".repeat(28)
        val body = "bf" + "01" + "9f" + "82581d" + address + "1a000f4240" + "ff" + "0201" + "ff"

        val decoded = CardanoSignTx.decode(body.hexToByteArray())

        checkNotNull(decoded.outputs).single().lovelace shouldBe BigInteger.valueOf(1_000_000)
        decoded.fee shouldBe BigInteger.ONE
    }

    @Test
    fun `marks an output paying to the vault key`() {
        val key = "aa".repeat(32)
        val keyHash = CardanoCbor.blake2b224(key.hexToByteArray()).toHexString()

        CardanoSignTx.isPaidToKey("61$keyHash", key) shouldBe true
        CardanoSignTx.isPaidToKey("01$keyHash" + "bb".repeat(28), key) shouldBe true
        // Testnet, script payment credential, and someone else's key.
        CardanoSignTx.isPaidToKey("60$keyHash", key) shouldBe false
        CardanoSignTx.isPaidToKey("71$keyHash", key) shouldBe false
        CardanoSignTx.isPaidToKey("61" + "cc".repeat(28), key) shouldBe false
    }

    /** `{0: [input], 1: [output], 2: 170_000}` */
    private fun body(inputs: String = "81$INPUT", output: String = OUTPUT): String =
        "a3" + "00" + inputs + "01" + "81" + output + "02" + "1a00029810"

    /** `[body, {}, true, null]` as a `0x` message. */
    private fun tx(body: String): String = "0x84" + body + "a0" + "f5" + "f6"

    private companion object {
        /** `[h'11…', 0]` */
        val INPUT = "825820" + "11".repeat(32) + "00"
        /** A mainnet enterprise address. */
        val ADDRESS = "61" + "55".repeat(28)
        /** `[address, 1_000_000]` */
        val OUTPUT = "82" + "581d" + ADDRESS + "1a000f4240"
        const val FLOW_HEX = "464c4f57"
        const val NATIVE_ASSETS_TX_ID =
            "4303cc8055daffa4a5930603845e3790c459ce2a7590e8d97b54cbd6033d8b46"
        const val PLUTUS_WITNESS_TX_ID =
            "0eb7d98c50b36e4e79ca17967503fcc946d46075d230586c88a6eb8e3421899d"
        const val SENDER =
            "addr1q93k6rgprz5fxwkpvl2vgjq4pwejth400f8aldz2m3lj7khrnd05p259l0qjrf396am6wahv5895ey35y62fexta3q5q3cc3k8"
    }
}
