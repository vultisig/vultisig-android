package com.vultisig.wallet.data.chains.helpers

import com.vultisig.wallet.data.crypto.Base58Codec
import com.vultisig.wallet.data.models.Coins
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.math.BigInteger
import java.util.Base64
import org.junit.jupiter.api.Test

/**
 * SIP-58 address-balance PTB encoding. The two golden vectors come from the cross-platform SIP-58
 * corpus, built against the `@mysten/sui` 3.1.1 BCS schema and accepted by mainnet
 * `simulateTransaction` (status SUCCESS) at epoch 1332.
 */
class SuiAddressBalancePtbTest {

    @Test
    fun `native SUI address-balance send matches the golden vector byte for byte`() {
        val bytes = SuiAddressBalancePtb.encode(golden(SUI_TYPE, BigInteger("1000000000")))

        Base64.getEncoder().encodeToString(bytes) shouldBe SUI_GOLDEN_BASE64
    }

    @Test
    fun `USDC address-balance send matches the golden vector byte for byte`() {
        val bytes = SuiAddressBalancePtb.encode(golden(USDC_TYPE, BigInteger("1000000")))

        Base64.getEncoder().encodeToString(bytes) shouldBe USDC_GOLDEN_BASE64
    }

    @Test
    fun `parser decodes the native golden vector including FundsWithdrawal and ValidDuring`() {
        val parsed = SuiPtbParser.parse(SUI_GOLDEN_BASE64)

        parsed.sender shouldBe SENDER
        parsed.gasOwner shouldBe SENDER
        parsed.gasPrice shouldBe BigInteger("100")
        parsed.gasBudget shouldBe BigInteger("3000000")
        parsed.inputs shouldBe
            listOf(
                SuiPtbInput.FundsWithdrawal(
                    maxAmount = BigInteger("1000000000"),
                    coinType = "0x${"0".repeat(63)}2::sui::SUI",
                    source = SuiWithdrawSource.Sender,
                ),
                SuiPtbInput.Pure(SuiPureValue("address", RECIPIENT)),
            )
        parsed.commands shouldBe
            listOf(
                SuiCommand.MoveCall(
                    packageId = "0x${"0".repeat(63)}2",
                    module = "coin",
                    function = "redeem_funds",
                    typeArguments = listOf("0x${"0".repeat(63)}2::sui::SUI"),
                    arguments = listOf(SuiArgument.Input(0)),
                ),
                SuiCommand.TransferObjects(
                    objects = listOf(SuiArgument.Result(0)),
                    address = SuiArgument.Input(1),
                ),
            )
        parsed.expiration shouldBe
            SuiTransactionExpiration.EpochWindow(BigInteger("1332"), BigInteger("1333"))
    }

    @Test
    fun `parser decodes the USDC golden vector withdrawal`() {
        val withdrawal = SuiPtbParser.parse(USDC_GOLDEN_BASE64).inputs.first()

        withdrawal shouldBe
            SuiPtbInput.FundsWithdrawal(
                maxAmount = BigInteger("1000000"),
                coinType = USDC_TYPE,
                source = SuiWithdrawSource.Sender,
            )
    }

    @Test
    fun `mixed send merges the redeemed withdrawal into the owned coin and splits the amount`() {
        val transfer =
            golden(SUI_TYPE, BigInteger("1000"))
                .copy(
                    withdrawal = BigInteger("400"),
                    ownedCoins = listOf(objectRef(1)),
                    ownedCoinTotal = BigInteger("600"),
                )

        val parsed = SuiPtbParser.parse(SuiAddressBalancePtb.encodeBase64(transfer))

        parsed.inputs[0] shouldBe SuiPtbInput.Pure(SuiPureValue("address", RECIPIENT))
        parsed.inputs[1] shouldBe
            SuiPtbInput.Object(SuiObjectKind.IMM_OR_OWNED, objectId(1), mutable = null)
        parsed.inputs[2].shouldBeInstanceOf<SuiPtbInput.FundsWithdrawal>().maxAmount shouldBe
            BigInteger("400")
        parsed.inputs[3] shouldBe SuiPtbInput.Pure(SuiPureValue("u64", "1000"))
        parsed.commands.drop(1) shouldBe
            listOf(
                SuiCommand.MergeCoins(SuiArgument.Input(1), listOf(SuiArgument.Result(0))),
                SuiCommand.SplitCoins(SuiArgument.Input(1), listOf(SuiArgument.Input(3))),
                SuiCommand.TransferObjects(
                    listOf(SuiArgument.NestedResult(2, 0)),
                    SuiArgument.Input(0),
                ),
            )
        (parsed.commands.first() as SuiCommand.MoveCall).arguments shouldBe
            listOf(SuiArgument.Input(2))
        parsed.expiration.shouldBeInstanceOf<SuiTransactionExpiration.EpochWindow>()
    }

    @Test
    fun `owned coins worth more than the amount are merged then split`() {
        val transfer =
            golden(SUI_TYPE, BigInteger("1000"))
                .copy(
                    withdrawal = BigInteger.ZERO,
                    ownedCoins = listOf(objectRef(1), objectRef(2)),
                    ownedCoinTotal = BigInteger("1200"),
                )

        val parsed = SuiPtbParser.parse(SuiAddressBalancePtb.encodeBase64(transfer))

        parsed.inputs.first() shouldBe SuiPtbInput.Pure(SuiPureValue("address", RECIPIENT))
        parsed.inputs.last() shouldBe SuiPtbInput.Pure(SuiPureValue("u64", "1000"))
        parsed.commands shouldBe
            listOf(
                SuiCommand.MergeCoins(SuiArgument.Input(1), listOf(SuiArgument.Input(2))),
                SuiCommand.SplitCoins(SuiArgument.Input(1), listOf(SuiArgument.Input(3))),
                SuiCommand.TransferObjects(
                    listOf(SuiArgument.NestedResult(1, 0)),
                    SuiArgument.Input(0),
                ),
            )
    }

    @Test
    fun `a single owned coin is split without a merge`() {
        val transfer =
            golden(SUI_TYPE, BigInteger("1000"))
                .copy(
                    withdrawal = BigInteger.ZERO,
                    ownedCoins = listOf(objectRef(1)),
                    ownedCoinTotal = BigInteger("1000"),
                )

        SuiPtbParser.parse(SuiAddressBalancePtb.encodeBase64(transfer)).commands shouldBe
            listOf(
                SuiCommand.SplitCoins(SuiArgument.Input(1), listOf(SuiArgument.Input(2))),
                SuiCommand.TransferObjects(
                    listOf(SuiArgument.NestedResult(0, 0)),
                    SuiArgument.Input(0),
                ),
            )
    }

    @Test
    fun `verified transfer shapes read back recipient and amount while unproven object splits return null`() {
        val verifiedShapes =
            listOf(
                golden(SUI_TYPE, BigInteger("1000")),
                golden(SUI_TYPE, BigInteger("1000"))
                    .copy(
                        withdrawal = BigInteger("400"),
                        ownedCoins = listOf(objectRef(1), objectRef(2)),
                        ownedCoinTotal = BigInteger("600"),
                    ),
                golden(SUI_TYPE, BigInteger("7000000"))
                    .copy(
                        withdrawal = BigInteger("1000000"),
                        ownedCoins = emptyList(),
                        ownedCoinTotal = BigInteger("6000000"),
                        gasPayment = objectRef(9),
                        spendFromGasCoin = true,
                    ),
            )

        verifiedShapes.forEach { transfer ->
            val read =
                SuiPtbParser.parse(SuiAddressBalancePtb.encodeBase64(transfer))
                    .singleTransferOf(SUI)
            read?.recipient shouldBe RECIPIENT
            read?.amount shouldBe transfer.amount
        }

        // An object-only split of a non-GasCoin input carries no offline proof of Coin<T> type.
        val unprovenObjectSplit =
            golden(SUI_TYPE, BigInteger("1000"))
                .copy(
                    withdrawal = BigInteger.ZERO,
                    ownedCoins = listOf(objectRef(1)),
                    ownedCoinTotal = BigInteger("5000"),
                )
        SuiPtbParser.parse(SuiAddressBalancePtb.encodeBase64(unprovenObjectSplit))
            .singleTransferOf(SUI) shouldBe null
    }

    @Test
    fun `a withdrawal of another coin type is not read as a send of this coin`() {
        SuiPtbParser.parse(USDC_GOLDEN_BASE64).singleTransferOf(SUI) shouldBe null
        SuiPtbParser.parse(USDC_GOLDEN_BASE64)
            .singleTransferOf(SUI.copy(contractAddress = USDC_TYPE, isNativeToken = false))
            ?.amount shouldBe BigInteger("1000000")
    }

    @Test
    fun `a PTB that calls anything besides redeem_funds is not a plain transfer`() {
        // The captured dApp PTB: SplitCoins then TransferObjects, plus nothing else.
        SuiPtbParser.parse(DAPP_SPLIT_TRANSFER_PTB).singleTransferOf(SUI).shouldNotBeNull()

        val withExtraCall =
            SuiPtbParser.parse(SUI_GOLDEN_BASE64).let {
                it.copy(
                    commands =
                        listOf(
                            SuiCommand.MoveCall(
                                packageId = "0xbad",
                                module = "drain",
                                function = "all",
                                typeArguments = emptyList(),
                                arguments = emptyList(),
                            )
                        ) + it.commands
                )
            }
        withExtraCall.singleTransferOf(SUI) shouldBe null
    }

    @Test
    fun `gas from an owned coin with owned inputs needs no ValidDuring`() {
        val transfer =
            golden(USDC_TYPE, BigInteger("1000"))
                .copy(
                    withdrawal = BigInteger("400"),
                    ownedCoins = listOf(objectRef(1)),
                    ownedCoinTotal = BigInteger("600"),
                    gasPayment = objectRef(9),
                )

        SuiPtbParser.parse(SuiAddressBalancePtb.encodeBase64(transfer)).expiration shouldBe
            SuiTransactionExpiration.None
    }

    @Test
    fun `gas from an owned coin with no owned inputs still uses ValidDuring`() {
        val transfer = golden(USDC_TYPE, BigInteger("1000")).copy(gasPayment = objectRef(9))

        SuiPtbParser.parse(SuiAddressBalancePtb.encodeBase64(transfer)).expiration shouldBe
            SuiTransactionExpiration.EpochWindow(BigInteger("1332"), BigInteger("1333"))
    }

    @Test
    fun `nested generic coin types are encoded as struct type tags`() {
        val lpType = "0xabc::lp::LP<0x2::sui::SUI, 0xdef::coin::COIN>"
        val transfer = golden(lpType, BigInteger("1000"))

        SuiPtbParser.parse(SuiAddressBalancePtb.encodeBase64(transfer))
            .inputs
            .first()
            .shouldBeInstanceOf<SuiPtbInput.FundsWithdrawal>()
            .coinType shouldBe
            "${padded("abc")}::lp::LP<${padded("2")}::sui::SUI, ${padded("def")}::coin::COIN>"
    }

    @Test
    fun `a recipient that is not a full 32-byte address is rejected`() {
        shouldThrow<IllegalArgumentException> {
            SuiAddressBalancePtb.encode(golden(SUI_TYPE, BigInteger.TEN).copy(recipient = "0x1"))
        }
    }

    @Test
    fun `an amount that does not fit in u64 is rejected rather than truncated`() {
        val tooLarge = BigInteger.ONE.shiftLeft(64)

        shouldThrow<IllegalArgumentException> {
            SuiAddressBalancePtb.encode(golden(SUI_TYPE, tooLarge))
        }
    }

    @Test
    fun `a withdrawal that does not top owned coins up to the amount is rejected`() {
        shouldThrow<IllegalArgumentException> {
            golden(SUI_TYPE, BigInteger("1000"))
                .copy(
                    withdrawal = BigInteger("500"),
                    ownedCoins = listOf(objectRef(1)),
                    ownedCoinTotal = BigInteger("600"),
                )
        }
    }

    @Test
    fun `parser decodes a Validity expiration with allowed proposers`() {
        val validity =
            "03" + // TransactionExpiration::Validity
                "01" +
                "3405000000000000" + // minEpoch Some(1332)
                "01" +
                "3505000000000000" + // maxEpoch Some(1333)
                "00" +
                "00" + // minTimestamp, maxTimestamp None
                "20" +
                CHAIN_DIGEST_HEX + // chain
                "4e61bc00" + // nonce
                "01" +
                "3405000000000000" +
                "02" +
                "01000000" +
                "02000000" // proposers Some
        val parsed = SuiPtbParser.parse(withExpiration(validity))

        parsed.expiration shouldBe
            SuiTransactionExpiration.EpochWindow(BigInteger("1332"), BigInteger("1333"))
    }

    @Test
    fun `parser decodes an Epoch expiration`() {
        val parsed = SuiPtbParser.parse(withExpiration("01" + "3405000000000000"))

        parsed.expiration shouldBe SuiTransactionExpiration.Epoch(BigInteger("1332"))
    }

    @Test
    fun `parser rejects trailing bytes, non-canonical ULEB128, and invalid AllowedProposers`() {
        val goldenBytes = Base64.getDecoder().decode(SUI_GOLDEN_BASE64)
        shouldThrow<IllegalArgumentException> {
            SuiPtbParser.parse(Base64.getEncoder().encodeToString(goldenBytes + byteArrayOf(0)))
        }
        val nonCanonical = byteArrayOf(0x80.toByte(), 0x00) + goldenBytes.drop(1).toByteArray()
        shouldThrow<IllegalArgumentException> {
            SuiPtbParser.parse(Base64.getEncoder().encodeToString(nonCanonical))
        }
        val emptyProposers =
            "03013405000000000000013505000000000000000020${CHAIN_DIGEST_HEX}4e61bc00" +
                "01340500000000000000"
        shouldThrow<IllegalArgumentException> { SuiPtbParser.parse(withExpiration(emptyProposers)) }
        val unsortedProposers =
            "03013405000000000000013505000000000000000020${CHAIN_DIGEST_HEX}4e61bc00" +
                "013405000000000000020200000001000000"
        shouldThrow<IllegalArgumentException> {
            SuiPtbParser.parse(withExpiration(unsortedProposers))
        }
    }

    @Test
    fun `parser decodes WithdrawFrom SenderAllowance with funder and allowance addresses`() {
        val goldenBytes = Base64.getDecoder().decode(SUI_GOLDEN_BASE64)
        val withdrawFromIndex = 56
        goldenBytes[withdrawFromIndex] shouldBe 0.toByte()
        val funder = ByteArray(32) { 0xaa.toByte() }
        val allowance = ByteArray(32) { 0xbb.toByte() }
        val mutated =
            goldenBytes.copyOfRange(0, withdrawFromIndex) +
                byteArrayOf(2) +
                funder +
                allowance +
                goldenBytes.copyOfRange(withdrawFromIndex + 1, goldenBytes.size)
        val parsed = SuiPtbParser.parse(Base64.getEncoder().encodeToString(mutated))
        parsed.inputs.first() shouldBe
            SuiPtbInput.FundsWithdrawal(
                maxAmount = BigInteger("1000000000"),
                coinType = "0x${"0".repeat(63)}2::sui::SUI",
                source =
                    SuiWithdrawSource.SenderAllowance(
                        funder = "0x" + "aa".repeat(32),
                        allowance = "0x" + "bb".repeat(32),
                    ),
            )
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
            epoch = 1332,
            chainIdentifier = "4btiuiMPvEENsttpZC7CZ53DruC3MAgfznDbASZ7DR6S",
            nonce = 12345678,
        )

    private fun objectRef(seed: Int) =
        SuiOwnedObjectRef(
            objectId = objectId(seed),
            version = seed.toLong(),
            digest = Base58Codec.encode(ByteArray(32) { (seed + it).toByte() }),
        )

    private fun objectId(seed: Int) = "0x" + "%064x".format(seed)

    private fun padded(address: String) = "0x" + address.padStart(64, '0')

    private companion object {
        val SUI = Coins.Sui.SUI

        // SplitCoins(GasCoin, [u64 100]) + TransferObjects — the fixture SuiPtbParserTest captures.
        const val DAPP_SPLIT_TRANSFER_PTB =
            "AAACAAhkAAAAAAAAAAAgW4yMD3sdSyqcPk9QYXKDlKW2x9jp8KGyw9Tl9gcYKTACAgABAQAAAQEDAAAAAAEBAFuM" +
                "jA97HUsqnD5PUGFyg5SltsfY6fChssPU5fYHGCkwARERERERERERERERERERERERERERERERERERERERERER" +
                "AQAAAAAAAAAgBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwdbjIwPex1LKpw+T1BhcoOUpbbH2Onw" +
                "obLD1OX2BxgpMOgDAAAAAAAAwMYtAAAAAAAA"

        const val SENDER = "0x000000000000000000000000000000000000000000000000000000000000000a"
        const val RECIPIENT = "0x0000000000000000000000000000000000000000000000000000000000000001"
        const val SUI_TYPE = "0x2::sui::SUI"
        const val USDC_TYPE =
            "0xdba34672e30cb065b1f93e3ab55318768fd6fef66c15942c9f7cb846e2f900e7::usdc::USDC"
        const val CHAIN_DIGEST_HEX =
            "35834a8ac17ca48fb14ac8f99c17c98747e95dd07294ae41a46b382246a4499b"

        const val SUI_GOLDEN_BASE64 =
            "AAACAgAAypo7AAAAAAAHAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAIDc3VpA1NVSQAAACAAAAAAAAAA" +
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAQIAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAIEY29p" +
                "bgxyZWRlZW1fZnVuZHMBBwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAACA3N1aQNTVUkAAQEAAAEB" +
                "AgAAAQEAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAoAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
                "AAAAAAAAAApkAAAAAAAAAMDGLQAAAAAAAgE0BQAAAAAAAAE1BQAAAAAAAAAAIDWDSorBfKSPsUrI+ZwXyYdH" +
                "6V3QcpSuQaRrOCJGpEmbTmG8AA=="

        const val USDC_GOLDEN_BASE64 =
            "AAACAgBAQg8AAAAAAAAH26NGcuMMsGWx+T46tVMYdo/W/vZsFZQsn3y4RuL5AOcEdXNkYwRVU0RDAAAAIAAAAAAA" +
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAABAgAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAgRj" +
                "b2luDHJlZGVlbV9mdW5kcwEH26NGcuMMsGWx+T46tVMYdo/W/vZsFZQsn3y4RuL5AOcEdXNkYwRVU0RDAAEB" +
                "AAABAQIAAAEBAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAKAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
                "AAAAAAAAAAAAAAAKZAAAAAAAAADAxi0AAAAAAAIBNAUAAAAAAAABNQUAAAAAAAAAACA1g0qKwXykj7FKyPmc" +
                "F8mHR+ld0HKUrkGkazgiRqRJm05hvAA="
    }
}
