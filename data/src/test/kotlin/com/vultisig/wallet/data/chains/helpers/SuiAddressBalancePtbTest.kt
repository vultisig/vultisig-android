package com.vultisig.wallet.data.chains.helpers

import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coin
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.math.BigInteger
import java.util.Base64
import org.junit.jupiter.api.Test

/**
 * Tests WalletCore 4.10.0 SIP-58 protobuf assembly (`SuiAddressBalancePtb.buildSigningInput`) and
 * co-signer BCS decoding (`SuiPtbParser.parse` + `singleTransferOf`) against the mainnet-simulated
 * golden vectors.
 */
class SuiAddressBalancePtbTest {

    @Test
    fun `buildSigningInput maps native address-balance send to PaySui with ValidDuring`() {
        val input = SuiAddressBalancePtb.buildSigningInput(golden(SUI_TYPE, BigInteger("1000000000")))

        input.signer shouldBe SENDER
        input.gasBudget shouldBe 3_000_000L
        input.referenceGasPrice shouldBe 100L
        input.hasValidDuring() shouldBe true
        input.validDuring.minEpoch shouldBe 1332L
        input.validDuring.maxEpoch shouldBe 1333L
        input.validDuring.chain shouldBe CHAIN_ID
        input.validDuring.nonce shouldBe NONCE
        input.paySui.recipientsList shouldBe listOf(RECIPIENT)
        input.paySui.amountsList shouldBe listOf(1_000_000_000L)
        input.paySui.addressBalanceAmount shouldBe 1_000_000_000L
        input.paySui.inputCoinsList shouldBe emptyList()
    }

    @Test
    fun `buildSigningInput maps token address-balance send to Pay with coinType and optional gas`() {
        val gas = SuiOwnedObjectRef(OBJECT_ID, version = 7L, digest = OBJECT_DIGEST)
        val input =
            SuiAddressBalancePtb.buildSigningInput(
                golden(USDC_TYPE, BigInteger("1000000")).copy(gasPayment = gas)
            )

        input.hasValidDuring() shouldBe false
        input.pay.coinType shouldBe USDC_TYPE
        input.pay.addressBalanceAmount shouldBe 1_000_000L
        input.pay.recipientsList shouldBe listOf(RECIPIENT)
        input.pay.amountsList shouldBe listOf(1_000_000L)
        input.pay.gas.objectId shouldBe OBJECT_ID
    }

    @Test
    fun `parser decodes mainnet-verified SUI and USDC golden vectors and proves singleTransferOf`() {
        val suiPtb = SuiPtbParser.parse(SUI_GOLDEN_BASE64)
        suiPtb.sender shouldBe SENDER
        suiPtb.gasBudget shouldBe BigInteger("3000000")
        suiPtb.expiration shouldBe
            SuiTransactionExpiration.EpochWindow(BigInteger("1332"), BigInteger("1333"))
        suiPtb.singleTransferOf(suiCoin) shouldBe
            SuiSignedTransfer(RECIPIENT, BigInteger("1000000000"), "0x${"0".repeat(63)}2::sui::SUI")

        val usdcPtb = SuiPtbParser.parse(USDC_GOLDEN_BASE64)
        usdcPtb.singleTransferOf(usdcCoin) shouldBe
            SuiSignedTransfer(RECIPIENT, BigInteger("1000000"), USDC_TYPE)
        usdcPtb.singleTransferOf(suiCoin) shouldBe null
    }

    @Test
    fun `parser decodes Validity expiration and SenderAllowance and rejects trailing or non-canonical bytes`() {
        val validityHex =
            "03013405000000000000013505000000000000000020${CHAIN_DIGEST_HEX}4e61bc00" +
                "013405000000000000020100000002000000"
        SuiPtbParser.parse(withExpiration(validityHex)).expiration shouldBe
            SuiTransactionExpiration.EpochWindow(BigInteger("1332"), BigInteger("1333"))

        val goldenBytes = Base64.getDecoder().decode(SUI_GOLDEN_BASE64)
        val withdrawFromIndex = 56
        val mutated =
            goldenBytes.copyOfRange(0, withdrawFromIndex) +
                byteArrayOf(2) +
                ByteArray(32) { 0xaa.toByte() } +
                ByteArray(32) { 0xbb.toByte() } +
                goldenBytes.copyOfRange(withdrawFromIndex + 1, goldenBytes.size)
        val allowance = SuiPtbParser.parse(Base64.getEncoder().encodeToString(mutated))
        allowance.inputs.first() shouldBe
            SuiPtbInput.FundsWithdrawal(
                maxAmount = BigInteger("1000000000"),
                coinType = "0x${"0".repeat(63)}2::sui::SUI",
                source =
                    SuiWithdrawSource.SenderAllowance(
                        funder = "0x" + "aa".repeat(32),
                        allowance = "0x" + "bb".repeat(32),
                    ),
            )
        allowance.singleTransferOf(suiCoin) shouldBe null

        shouldThrow<IllegalArgumentException> {
            SuiPtbParser.parse(Base64.getEncoder().encodeToString(goldenBytes + byteArrayOf(0)))
        }
        val nonCanonical = byteArrayOf(0x80.toByte(), 0x00) + goldenBytes.drop(1).toByteArray()
        shouldThrow<IllegalArgumentException> {
            SuiPtbParser.parse(Base64.getEncoder().encodeToString(nonCanonical))
        }
    }

    private fun withExpiration(expirationHex: String): String {
        val validDuringLength = 1 + 9 + 9 + 1 + 1 + 1 + 32 + 4
        val goldenBytes = Base64.getDecoder().decode(SUI_GOLDEN_BASE64)
        val prefix = goldenBytes.copyOfRange(0, goldenBytes.size - validDuringLength)
        return Base64.getEncoder().encodeToString(prefix + expirationHex.hexToByteArray())
    }

    private fun golden(coinType: String, amount: BigInteger) =
        SuiAddressBalanceTransfer(
            sender = SENDER,
            recipient = RECIPIENT,
            coinType = coinType,
            amount = amount,
            withdrawal = amount,
            ownedCoins = emptyList(),
            ownedCoinTotal = BigInteger.ZERO,
            gasPayment = null,
            gasPrice = BigInteger("100"),
            gasBudget = BigInteger("3000000"),
            epoch = 1332L,
            chainIdentifier = CHAIN_ID,
            nonce = NONCE,
        )

    private companion object {
        val SENDER = "0x" + "0".repeat(63) + "a"
        val RECIPIENT = "0x" + "0".repeat(63) + "1"
        val OBJECT_ID = "0x" + "0".repeat(63) + "7"
        const val OBJECT_DIGEST = "4btiuiMPvEENsttpZC7CZ53DruC3MAgfznDbASZ7DR6S"
        const val SUI_TYPE = "0x2::sui::SUI"
        const val USDC_TYPE =
            "0xdba34672e30cb065b1f93e3ab55318768fd6fef66c15942c9f7cb846e2f900e7::usdc::USDC"
        const val CHAIN_ID = "4btiuiMPvEENsttpZC7CZ53DruC3MAgfznDbASZ7DR6S"
        const val CHAIN_DIGEST_HEX =
            "35834a8ac17ca48fb14ac8f99c17c98747e95dd07294ae41a46b382246a4499b"
        const val NONCE = 12345678
        const val SUI_GOLDEN_BASE64 =
            "AAACAgAAypo7AAAAAAAHAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAIDc3VpA1NVSQAAACAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAQIAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAIEY29pbgxyZWRlZW1fZnVuZHMBBwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAACA3N1aQNTVUkAAQEAAAEBAgAAAQEAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAoAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAApkAAAAAAAAAMDGLQAAAAAAAgE0BQAAAAAAAAE1BQAAAAAAAAAAIDWDSorBfKSPsUrI+ZwXyYdH6V3QcpSuQaRrOCJGpEmbTmG8AA=="
        const val USDC_GOLDEN_BASE64 =
            "AAACAgBAQg8AAAAAAAAH26NGcuMMsGWx+T46tVMYdo/W/vZsFZQsn3y4RuL5AOcEdXNkYwRVU0RDAAAAIAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAABAgAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAgRjb2luDHJlZGVlbV9mdW5kcwEH26NGcuMMsGWx+T46tVMYdo/W/vZsFZQsn3y4RuL5AOcEdXNkYwRVU0RDAAEBAAABAQIAAAEBAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAKAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAKZAAAAAAAAADAxi0AAAAAAAIBNAUAAAAAAAABNQUAAAAAAAAAACA1g0qKwXykj7FKyPmcF8mHR+ld0HKUrkGkazgiRqRJm05hvAA="

        val suiCoin =
            Coin(
                chain = Chain.Sui,
                ticker = "SUI",
                logo = "sui",
                address = SENDER,
                decimal = 9,
                hexPublicKey = "",
                priceProviderID = "sui",
                contractAddress = "",
                isNativeToken = true,
            )
        val usdcCoin =
            suiCoin.copy(
                ticker = "USDC",
                decimal = 6,
                contractAddress = USDC_TYPE,
                isNativeToken = false,
            )
    }
}
