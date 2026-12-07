package com.vultisig.wallet.ui.models.send

import RippleBroadcastSuccessResponseJson
import com.vultisig.wallet.R
import com.vultisig.wallet.data.api.NearApi
import com.vultisig.wallet.data.api.RippleAccountInfoResponseAccountDataJson
import com.vultisig.wallet.data.api.RippleAccountInfoResponseJson
import com.vultisig.wallet.data.api.RippleAccountInfoResponseResultJson
import com.vultisig.wallet.data.api.RippleApi
import com.vultisig.wallet.data.api.RippleServerStateResponseJson
import com.vultisig.wallet.data.api.RippleTrustLineJson
import com.vultisig.wallet.data.models.Account
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coin
import com.vultisig.wallet.data.models.TokenValue
import com.vultisig.wallet.data.models.payload.BlockChainSpecific
import com.vultisig.wallet.data.models.payload.CardanoTokenAsset
import com.vultisig.wallet.data.models.payload.UtxoInfo
import com.vultisig.wallet.data.repositories.BlockChainSpecificAndUtxo
import com.vultisig.wallet.ui.utils.UiText
import io.mockk.mockk
import java.math.BigInteger
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/** Stub [RippleApi] that only answers `fetchAccountsInfo`, the sole call the tests need. */
private class FakeRippleApi(
    private val accountInfo: RippleAccountInfoResponseJson? = null,
    private val fetchAccountsInfoError: Exception? = null,
) : RippleApi {
    override suspend fun broadcastTransaction(tx: String): String? = null

    override suspend fun getBalance(coin: Coin): BigInteger = BigInteger.ZERO

    override suspend fun getTokenBalance(coin: Coin): BigInteger = BigInteger.ZERO

    override suspend fun fetchAccountLines(walletAddress: String): List<RippleTrustLineJson> =
        emptyList()

    override suspend fun fetchAccountsInfo(walletAddress: String): RippleAccountInfoResponseJson? {
        fetchAccountsInfoError?.let { throw it }
        return accountInfo
    }

    override suspend fun fetchServerState(): RippleServerStateResponseJson =
        error("not used by these tests")

    override suspend fun getTsStatus(txHash: String): RippleBroadcastSuccessResponseJson? = null

    override suspend fun isExpiredPastLastLedger(
        txHash: String,
        lastLedgerSequence: Long,
    ): Boolean = false
}

internal class ChainValidationServiceTest {

    private val service =
        ChainValidationService(
            rippleApi = FakeRippleApi(),
            bittensorApi = FakeBittensorApi(),
            nearApi = mockk<NearApi>(),
        )

    @Test
    fun `validateSlippage - null returns required error`() {
        assertEquals(
            R.string.slippage_required_error,
            (service.validateSlippage(null) as UiText.StringResource).resId,
        )
    }

    @Test
    fun `validateSlippage - blank returns required error`() {
        assertEquals(
            R.string.slippage_required_error,
            (service.validateSlippage("  ") as UiText.StringResource).resId,
        )
    }

    @Test
    fun `validateSlippage - valid value returns null`() {
        assertNull(service.validateSlippage("1.0"))
    }

    @Test
    fun `validateSlippage - value above 100 returns invalid error`() {
        assertEquals(
            R.string.slippage_invalid_error,
            (service.validateSlippage("101") as UiText.StringResource).resId,
        )
    }

    @Test
    fun `validateSlippage - negative value returns invalid error`() {
        assertEquals(
            R.string.slippage_invalid_error,
            (service.validateSlippage("-1") as UiText.StringResource).resId,
        )
    }

    @Test
    fun `validateSlippage - non-numeric returns format error`() {
        assertEquals(
            R.string.slippage_format_error,
            (service.validateSlippage("abc") as UiText.StringResource).resId,
        )
    }

    @Test
    fun `formatSlippage - converts 1 percent to decimal`() {
        assertEquals("0.01", service.formatSlippage("1.0"))
    }

    @Test
    fun `formatSlippage - invalid input returns default`() {
        assertEquals("0.01", service.formatSlippage("invalid"))
    }

    private val dotCoin =
        Coin(
            chain = Chain.Polkadot,
            ticker = "DOT",
            logo = "",
            address = "",
            decimal = 10,
            hexPublicKey = "",
            priceProviderID = "",
            contractAddress = "",
            isNativeToken = true,
        )

    @Test
    fun `checkIsReapable - null account returns null`() {
        val gasFee = TokenValue(BigInteger.ONE, "DOT", 10)
        assertNull(service.checkIsReapable(null, dotCoin, "1.0", gasFee))
    }

    @Test
    fun `checkIsReapable - polkadot sufficient balance returns null`() {
        // 20 DOT balance, sending 5 DOT, 0.1 DOT fee → 14.9 DOT remaining > 0.01 DOT threshold
        val balance = BigInteger.valueOf(200_000_000_000L) // 20 DOT (10 decimals)
        val account = Account(dotCoin, TokenValue(balance, "DOT", 10), null, null)
        val gasFee = TokenValue(BigInteger.valueOf(1_000_000_000L), "DOT", 10) // 0.1 DOT
        assertNull(service.checkIsReapable(account, dotCoin, "5.0", gasFee))
    }

    @Test
    fun `checkIsReapable - polkadot balance below existential deposit returns warning`() {
        // 1.01 DOT balance, sending 1.0 DOT, 0.005 DOT fee → 0.005 DOT remaining < 0.01 DOT
        // (Asset Hub) threshold
        val balance = BigInteger.valueOf(10_100_000_000L) // 1.01 DOT
        val account = Account(dotCoin, TokenValue(balance, "DOT", 10), null, null)
        val gasFee = TokenValue(BigInteger.valueOf(50_000_000L), "DOT", 10) // 0.005 DOT
        val result = service.checkIsReapable(account, dotCoin, "1.0", gasFee)
        assertEquals(
            R.string.send_form_polka_reaping_warning,
            (result as UiText.StringResource).resId,
        )
    }

    // checkIsReapable Bittensor tests

    private val taoCoin =
        Coin(
            chain = Chain.Bittensor,
            ticker = "TAO",
            logo = "",
            address = "",
            decimal = 9,
            hexPublicKey = "",
            priceProviderID = "",
            contractAddress = "",
            isNativeToken = true,
        )

    @Test
    fun `checkIsReapable - bittensor balance below existential deposit returns warning`() {
        // 1 TAO balance, sending 0.9998 TAO with a 0.0002 TAO fee → 0 rao left, under the 500 rao
        // deposit. TAO is signed as transfer_keep_alive, so the runtime would refuse this send.
        val balance = BigInteger.valueOf(1_000_000_000L) // 1 TAO (9 decimals)
        val account = Account(taoCoin, TokenValue(balance, "TAO", 9), null, null)
        val gasFee = TokenValue(BigInteger.valueOf(200_000L), "TAO", 9)
        val result = service.checkIsReapable(account, taoCoin, "0.9998", gasFee)
        assertEquals(
            R.string.send_form_bittensor_reaping_warning,
            (result as UiText.StringResource).resId,
        )
    }

    @Test
    fun `checkIsReapable - bittensor max send leaving exactly the existential deposit does not warn`() {
        // What GetAvailableTokenBalanceUseCase hands MAX: balance - fee - 500 rao. The remainder is
        // the deposit itself, so the send is fine and the warning must stay off.
        val balance = BigInteger.valueOf(1_000_000_000L) // 1 TAO
        val account = Account(taoCoin, TokenValue(balance, "TAO", 9), null, null)
        val gasFee = TokenValue(BigInteger.valueOf(200_000L), "TAO", 9)
        assertNull(service.checkIsReapable(account, taoCoin, "0.9997995", gasFee))
    }

    @Test
    fun `checkIsReapable - non-reaping chain returns null`() {
        val ethCoin = dotCoin.copy(chain = Chain.Ethereum, ticker = "ETH", decimal = 18)
        val account = Account(ethCoin, TokenValue(BigInteger.ONE, "ETH", 18), null, null)
        val gasFee = TokenValue(BigInteger.ONE, "ETH", 18)
        assertNull(service.checkIsReapable(account, ethCoin, "0.001", gasFee))
    }

    @Test
    fun `formatSlippage - non-integer percentage truncates to 2 decimal places`() {
        // "1.555" → setScale(2, DOWN) → "1.55" → divide by 100 → "0.0155"
        assertEquals("0.0155", service.formatSlippage("1.555"))
    }

    @Test
    fun `formatSlippage - half percent converts correctly`() {
        assertEquals("0.005", service.formatSlippage("0.5"))
    }

    // validateCardanoUTXORequirements tests

    @Test
    fun `validateCardanoUTXORequirements - amount below dust threshold throws`() {
        val exception =
            assertThrows(InvalidTransactionDataException::class.java) {
                service.validateCardanoUTXORequirements(
                    sendAmount = BigInteger.valueOf(1_000_000), // 1 ADA < 1.4 ADA dust
                    totalBalance = BigInteger.valueOf(10_000_000),
                    estimatedFee = BigInteger.valueOf(200_000),
                )
            }
        assertEquals(
            R.string.minimum_send_amount_is_ada,
            (exception.text as UiText.FormattedText).resId,
        )
    }

    @Test
    fun `validateCardanoUTXORequirements - insufficient balance throws`() {
        val exception =
            assertThrows(InvalidTransactionDataException::class.java) {
                service.validateCardanoUTXORequirements(
                    sendAmount = BigInteger.valueOf(5_000_000), // 5 ADA
                    totalBalance = BigInteger.valueOf(4_000_000), // 4 ADA (less than send + fee)
                    estimatedFee = BigInteger.valueOf(200_000),
                )
            }
        assertEquals(
            R.string.insufficient_balance_try_send,
            (exception.text as UiText.FormattedText).resId,
        )
    }

    @Test
    fun `validateCardanoUTXORequirements - change below minUTXO throws`() {
        // Send 8.5 ADA from 10 ADA with 0.2 ADA fee → 1.3 ADA remaining < 1.4 ADA dust
        val exception =
            assertThrows(InvalidTransactionDataException::class.java) {
                service.validateCardanoUTXORequirements(
                    sendAmount = BigInteger.valueOf(8_500_000), // 8.5 ADA
                    totalBalance = BigInteger.valueOf(10_000_000), // 10 ADA
                    estimatedFee = BigInteger.valueOf(200_000), // 0.2 ADA
                )
            }
        assertEquals(
            R.string.this_amount_would_leave_too_little_change,
            (exception.text as UiText.FormattedText).resId,
        )
    }

    @Test
    fun `validateCardanoUTXORequirements - valid amount does not throw`() {
        // Send 3 ADA from 10 ADA with 0.2 ADA fee → 6.8 ADA remaining > 1.4 ADA
        service.validateCardanoUTXORequirements(
            sendAmount = BigInteger.valueOf(3_000_000), // 3 ADA
            totalBalance = BigInteger.valueOf(10_000_000), // 10 ADA
            estimatedFee = BigInteger.valueOf(200_000), // 0.2 ADA
        )
        // no exception means success
    }

    @Test
    fun `validateCardanoUTXORequirements - exact zero change does not throw`() {
        // Send exactly total - fee so remaining is 0 (not > 0 && < dust)
        service.validateCardanoUTXORequirements(
            sendAmount = BigInteger.valueOf(9_800_000), // 9.8 ADA
            totalBalance = BigInteger.valueOf(10_000_000), // 10 ADA
            estimatedFee = BigInteger.valueOf(200_000), // 0.2 ADA
        )
    }

    // 10 ADA over two inputs, one of them carrying a native token
    private val tokenBearingUtxos =
        listOf(
            UtxoInfo(hash = "aa", amount = 8_000_000, index = 0u),
            UtxoInfo(
                hash = "bb",
                amount = 2_000_000,
                index = 1u,
                cardanoTokens =
                    listOf(
                        CardanoTokenAsset(
                            policyId = "279c909f348e533da5808898f87f9a14bb2c3dfbbacccd631d927a3f",
                            assetNameHex = "534e454b",
                            amount = BigInteger.valueOf(100),
                        )
                    ),
            ),
        )

    private val changeMinAda = BigInteger.valueOf(1_500_000)

    @Test
    fun `validateCardanoUTXORequirements - token inputs with zero change throws`() {
        // 10 ADA - 9.75 ADA - 0.25 ADA fee → no change output, so the token would go along
        val exception =
            assertThrows(InvalidTransactionDataException::class.java) {
                service.validateCardanoUTXORequirements(
                    sendAmount = BigInteger.valueOf(9_750_000),
                    totalBalance = BigInteger.valueOf(10_000_000),
                    estimatedFee = BigInteger.valueOf(250_000),
                    changeMinAda = changeMinAda,
                    utxos = tokenBearingUtxos,
                    signedFee = BigInteger.valueOf(250_000),
                )
            }
        assertEquals(
            R.string.this_amount_would_leave_too_little_change,
            (exception.text as UiText.FormattedText).resId,
        )
    }

    @Test
    fun `validateCardanoUTXORequirements - token inputs with change below min-ADA throws`() {
        // 10 ADA - 8.3 ADA - 0.25 ADA fee → 1.45 ADA change: above the 1.4 ADA dust floor, but
        // below the 1.5 ADA the token's change output needs
        val exception =
            assertThrows(InvalidTransactionDataException::class.java) {
                service.validateCardanoUTXORequirements(
                    sendAmount = BigInteger.valueOf(8_300_000),
                    totalBalance = BigInteger.valueOf(10_000_000),
                    estimatedFee = BigInteger.valueOf(250_000),
                    changeMinAda = changeMinAda,
                    utxos = tokenBearingUtxos,
                    signedFee = BigInteger.valueOf(250_000),
                )
            }
        assertEquals(
            R.string.this_amount_would_leave_too_little_change,
            (exception.text as UiText.FormattedText).resId,
        )
    }

    @Test
    fun `validateCardanoUTXORequirements - token inputs with change equal to min-ADA passes`() {
        // 10 ADA - 8.25 ADA - 0.25 ADA fee → exactly 1.5 ADA change
        service.validateCardanoUTXORequirements(
            sendAmount = BigInteger.valueOf(8_250_000),
            totalBalance = BigInteger.valueOf(10_000_000),
            estimatedFee = BigInteger.valueOf(250_000),
            changeMinAda = changeMinAda,
            utxos = tokenBearingUtxos,
            signedFee = BigInteger.valueOf(250_000),
        )
    }

    @Test
    fun `validateCardanoUTXORequirements - change uses the signed fee, not the estimate`() {
        // With the flat 0.18 ADA estimate the change would be 1.52 ADA; the signed 0.25 ADA fee
        // leaves 1.45 ADA, below the token's change min-ADA
        assertThrows(InvalidTransactionDataException::class.java) {
            service.validateCardanoUTXORequirements(
                sendAmount = BigInteger.valueOf(8_300_000),
                totalBalance = BigInteger.valueOf(10_000_000),
                estimatedFee = BigInteger.valueOf(180_000),
                changeMinAda = changeMinAda,
                utxos = tokenBearingUtxos,
                signedFee = BigInteger.valueOf(250_000),
            )
        }
    }

    // checkIsReapable Ripple tests

    private val xrpCoin =
        Coin(
            chain = Chain.Ripple,
            ticker = "XRP",
            logo = "",
            address = "",
            decimal = 6,
            hexPublicKey = "",
            priceProviderID = "",
            contractAddress = "",
            isNativeToken = true,
        )

    @Test
    fun `checkIsReapable - xrp sufficient balance returns null`() {
        // 20 XRP balance, sending 5 XRP, 0.1 XRP fee → 14.9 XRP remaining > 1 XRP threshold
        val balance = BigInteger.valueOf(20_000_000L) // 20 XRP (6 decimals)
        val account = Account(xrpCoin, TokenValue(balance, "XRP", 6), null, null)
        val gasFee = TokenValue(BigInteger.valueOf(100_000L), "XRP", 6) // 0.1 XRP
        assertNull(service.checkIsReapable(account, xrpCoin, "5.0", gasFee))
    }

    @Test
    fun `checkIsReapable - xrp MAX send with owner reserves does not warn`() {
        // getBalance already nets out the owner-aware reserve (base + OwnerCount * increment), so
        // the account tokenValue here is the reserve-net spendable balance. A MAX send drains it to
        // ~0 remainder. The reaping warning must NOT fire — subtracting a second static 1 XRP would
        // double-count the reserve (issue #5208).
        val reserveNetBalance = BigInteger.valueOf(10_000_000L) // 10 XRP spendable (reserve netted)
        val account = Account(xrpCoin, TokenValue(reserveNetBalance, "XRP", 6), null, null)
        val gasFee = TokenValue(BigInteger.valueOf(100_000L), "XRP", 6) // 0.1 XRP
        // MAX amount = spendable - fee = 9.9 XRP → remainder 0
        assertNull(service.checkIsReapable(account, xrpCoin, "9.9", gasFee))
    }

    @Test
    fun `checkIsReapable - xrp remainder within one XRP band does not warn`() {
        // Remainder lands inside the [reserve, reserve + 1 XRP] band that the old static check
        // flagged. Since the reserve is already netted out of the balance, this is still a valid
        // send and must not warn.
        val reserveNetBalance = BigInteger.valueOf(11_000_000L) // 11 XRP spendable
        val account = Account(xrpCoin, TokenValue(reserveNetBalance, "XRP", 6), null, null)
        val gasFee = TokenValue(BigInteger.valueOf(500_000L), "XRP", 6) // 0.5 XRP
        // 11 - 10 - 0.5 = 0.5 XRP remainder (< old 1 XRP threshold)
        assertNull(service.checkIsReapable(account, xrpCoin, "10.0", gasFee))
    }

    // validateRippleDestinationReserve tests

    private fun rippleApiWithAccount(exists: Boolean): FakeRippleApi =
        FakeRippleApi(
            accountInfo =
                if (exists) {
                    RippleAccountInfoResponseJson(
                        result =
                            RippleAccountInfoResponseResultJson(
                                accountData = RippleAccountInfoResponseAccountDataJson()
                            )
                    )
                } else {
                    null
                }
        )

    @Test
    fun `validateRippleDestinationReserve - funded destination does not throw regardless of amount`() =
        runTest {
            val fundedService =
                ChainValidationService(
                    rippleApiWithAccount(exists = true),
                    FakeBittensorApi(),
                    mockk<NearApi>(),
                )
            fundedService.validateRippleDestinationReserve(
                selectedToken = xrpCoin,
                dstAddress = "rDestination",
                tokenAmountInt = BigInteger.ONE, // far below the reserve, but destination exists
            )
            // no exception means success
        }

    @Test
    fun `validateRippleDestinationReserve - unfunded destination below reserve throws`() = runTest {
        val unfundedService =
            ChainValidationService(
                rippleApiWithAccount(exists = false),
                FakeBittensorApi(),
                mockk<NearApi>(),
            )
        try {
            unfundedService.validateRippleDestinationReserve(
                selectedToken = xrpCoin,
                dstAddress = "rNewAddress",
                tokenAmountInt = BigInteger.valueOf(999_999L), // 1 drop short of 1 XRP
            )
            fail("Expected InvalidTransactionDataException to be thrown")
        } catch (e: InvalidTransactionDataException) {
            assertEquals(
                R.string.send_error_xrp_destination_not_activated,
                (e.text as UiText.FormattedText).resId,
            )
        } catch (e: Throwable) {
            if (
                e is UnsatisfiedLinkError ||
                    e is ExceptionInInitializerError ||
                    e is NoClassDefFoundError
            ) {
                assumeTrue(false, "WalletCore JNI not available: ${e.message}")
            } else throw e
        }
    }

    @Test
    fun `validateRippleDestinationReserve - unfunded destination at reserve does not throw`() =
        runTest {
            val unfundedService =
                ChainValidationService(
                    rippleApiWithAccount(exists = false),
                    FakeBittensorApi(),
                    mockk<NearApi>(),
                )
            unfundedService.validateRippleDestinationReserve(
                selectedToken = xrpCoin,
                dstAddress = "rNewAddress",
                tokenAmountInt = BigInteger.valueOf(1_000_000L), // exactly 1 XRP reserve
            )
            // no exception means success
        }

    @Test
    fun `validateRippleDestinationReserve - non-native token does not throw`() = runTest {
        val unfundedService =
            ChainValidationService(
                rippleApiWithAccount(exists = false),
                FakeBittensorApi(),
                mockk<NearApi>(),
            )
        val nonNativeXrpToken = xrpCoin.copy(ticker = "USD", isNativeToken = false)
        unfundedService.validateRippleDestinationReserve(
            selectedToken = nonNativeXrpToken,
            dstAddress = "rNewAddress",
            tokenAmountInt = BigInteger.ONE,
        )
        // no exception means success — only native XRP payments fund account activation
    }

    @Test
    fun `validateRippleDestinationReserve - non-Ripple chain does not throw`() = runTest {
        val unfundedService =
            ChainValidationService(
                rippleApiWithAccount(exists = false),
                FakeBittensorApi(),
                mockk<NearApi>(),
            )
        val ethCoin = dotCoin.copy(chain = Chain.Ethereum, ticker = "ETH", decimal = 18)
        unfundedService.validateRippleDestinationReserve(
            selectedToken = ethCoin,
            dstAddress = "0xdest",
            tokenAmountInt = BigInteger.ONE,
        )
        // no exception means success
    }

    @Test
    fun `validateRippleDestinationReserve - lookup failure fails closed with a connection error`() =
        runTest {
            val brokenService =
                ChainValidationService(
                    FakeRippleApi(
                        fetchAccountsInfoError = IllegalStateException("RPC unreachable")
                    ),
                    FakeBittensorApi(),
                    mockk<NearApi>(),
                )
            try {
                brokenService.validateRippleDestinationReserve(
                    selectedToken = xrpCoin,
                    dstAddress = "rNewAddress",
                    tokenAmountInt = BigInteger.ONE,
                )
                fail("Expected InvalidTransactionDataException to be thrown")
            } catch (e: InvalidTransactionDataException) {
                assertEquals(
                    R.string.network_connection_lost,
                    (e.text as UiText.StringResource).resId,
                )
            }
        }

    // validateBittensorDestinationExistentialDeposit tests

    @Test
    fun `validateBittensorDestinationExistentialDeposit - amount at the deposit skips the lookup`() =
        runTest {
            val api = FakeBittensorApi()
            val bittensorService = ChainValidationService(FakeRippleApi(), api, mockk<NearApi>())

            bittensorService.validateBittensorDestinationExistentialDeposit(
                selectedToken = taoCoin,
                dstAddress = "5NewAddress",
                tokenAmountInt = BigInteger.valueOf(500L), // exactly the existential deposit
            )

            // Any amount at or above the deposit funds a new account, so the send path must not
            // pay for an RPC round-trip to find that out.
            assertEquals(0, api.balanceLookups)
        }

    @Test
    fun `validateBittensorDestinationExistentialDeposit - dust to an unfunded destination throws`() =
        runTest {
            val bittensorService =
                ChainValidationService(
                    FakeRippleApi(),
                    FakeBittensorApi(balance = BigInteger.ZERO),
                    mockk<NearApi>(),
                )
            try {
                bittensorService.validateBittensorDestinationExistentialDeposit(
                    selectedToken = taoCoin,
                    dstAddress = "5NewAddress",
                    tokenAmountInt = BigInteger.valueOf(499L), // 1 rao short of the deposit
                )
                fail("Expected InvalidTransactionDataException to be thrown")
            } catch (e: InvalidTransactionDataException) {
                val text = e.text as UiText.FormattedText
                assertEquals(
                    R.string.send_error_tao_destination_below_existential_deposit,
                    text.resId,
                )
                // Plain decimal, never 5E-7: the deposit is rendered from the constant.
                assertEquals(listOf<Any>("0.0000005", "TAO"), text.formatArgs)
            }
        }

    @Test
    fun `validateBittensorDestinationExistentialDeposit - dust to a funded destination is allowed`() =
        runTest {
            // The destination already holds more than the deposit, so topping it up by a single rao
            // creates nothing and the runtime accepts it.
            val bittensorService =
                ChainValidationService(
                    FakeRippleApi(),
                    FakeBittensorApi(balance = BigInteger.valueOf(1_000L)),
                    mockk<NearApi>(),
                )

            bittensorService.validateBittensorDestinationExistentialDeposit(
                selectedToken = taoCoin,
                dstAddress = "5FundedAddress",
                tokenAmountInt = BigInteger.ONE,
            )
            // no exception means success
        }

    @Test
    fun `validateBittensorDestinationExistentialDeposit - lookup failure fails closed`() = runTest {
        val bittensorService =
            ChainValidationService(
                FakeRippleApi(),
                FakeBittensorApi(balanceError = IllegalStateException("RPC unreachable")),
                mockk<NearApi>(),
            )
        try {
            bittensorService.validateBittensorDestinationExistentialDeposit(
                selectedToken = taoCoin,
                dstAddress = "5NewAddress",
                tokenAmountInt = BigInteger.ONE,
            )
            fail("Expected InvalidTransactionDataException to be thrown")
        } catch (e: InvalidTransactionDataException) {
            assertEquals(R.string.network_connection_lost, (e.text as UiText.StringResource).resId)
        }
    }

    @Test
    fun `validateBittensorDestinationExistentialDeposit - non-Bittensor chain skips the lookup`() =
        runTest {
            val api = FakeBittensorApi()
            val bittensorService = ChainValidationService(FakeRippleApi(), api, mockk<NearApi>())

            bittensorService.validateBittensorDestinationExistentialDeposit(
                selectedToken = dotCoin,
                dstAddress = "1DotAddress",
                tokenAmountInt = BigInteger.ONE,
            )

            assertEquals(0, api.balanceLookups)
        }

    // validateBtcLikeAmount tests

    @Test
    fun `validateBtcLikeAmount - null plan with above-dust amount throws insufficient utxos error`() {
        val exception =
            assertThrows(InvalidTransactionDataException::class.java) {
                service.validateBtcLikeAmount(
                    tokenAmountInt = BigInteger.valueOf(10_000L),
                    chain = Chain.Bitcoin,
                    plan = null,
                )
            }
        assertEquals(
            R.string.insufficient_utxos_error,
            (exception.text as UiText.StringResource).resId,
        )
    }

    @Test
    fun `validateBtcLikeAmount - amount below Bitcoin dust throws FormattedText with minimum send amount message`() {
        try {
            service.validateBtcLikeAmount(
                tokenAmountInt = BigInteger.valueOf(100L),
                chain = Chain.Bitcoin,
                plan = null,
            )
            fail("Expected InvalidTransactionDataException to be thrown")
        } catch (e: InvalidTransactionDataException) {
            assertEquals(
                R.string.send_form_minimum_send_amount_is_requires_this,
                (e.text as UiText.FormattedText).resId,
            )
        } catch (e: Throwable) {
            if (
                e is UnsatisfiedLinkError ||
                    e is ExceptionInInitializerError ||
                    e is NoClassDefFoundError
            ) {
                assumeTrue(false, "WalletCore JNI not available: ${e.message}")
            } else throw e
        }
    }

    /**
     * Below the dust threshold every BTC-like chain throws the same FormattedText. The threshold
     * and the chain symbol are resolved through WalletCore, so the path is skipped when the native
     * library is unavailable in a JVM run, mirroring the Bitcoin case above.
     */
    private fun assertBelowDustThrowsMinAmountMessage(chain: Chain) {
        try {
            service.validateBtcLikeAmount(
                tokenAmountInt = BigInteger.valueOf(100L),
                chain = chain,
                plan = null,
            )
            fail("Expected InvalidTransactionDataException to be thrown")
        } catch (e: InvalidTransactionDataException) {
            assertEquals(
                R.string.send_form_minimum_send_amount_is_requires_this,
                (e.text as UiText.FormattedText).resId,
            )
        } catch (e: Throwable) {
            if (
                e is UnsatisfiedLinkError ||
                    e is ExceptionInInitializerError ||
                    e is NoClassDefFoundError
            ) {
                assumeTrue(false, "WalletCore JNI not available: ${e.message}")
            } else throw e
        }
    }

    @Test
    fun `validateBtcLikeAmount - amount below Dogecoin dust throws minimum send amount message`() {
        assertBelowDustThrowsMinAmountMessage(Chain.Dogecoin)
    }

    @Test
    fun `validateBtcLikeAmount - amount below Litecoin dust throws minimum send amount message`() {
        assertBelowDustThrowsMinAmountMessage(Chain.Litecoin)
    }

    @Test
    fun `validateBtcLikeAmount - amount below Dash dust throws minimum send amount message`() {
        assertBelowDustThrowsMinAmountMessage(Chain.Dash)
    }

    @Test
    fun `validateBtcLikeAmount - amount below Zcash dust throws minimum send amount message`() {
        assertBelowDustThrowsMinAmountMessage(Chain.Zcash)
    }

    // selectUtxosIfNeeded tests (non-UTXO pass-through and null plan)

    @Test
    fun `selectUtxosIfNeeded - non-UTXO chain returns specific unchanged`() {
        val specific =
            BlockChainSpecificAndUtxo(
                blockChainSpecific =
                    BlockChainSpecific.Ethereum(
                        maxFeePerGasWei = BigInteger.ONE,
                        priorityFeeWei = BigInteger.ONE,
                        nonce = BigInteger.ZERO,
                        gasLimit = BigInteger.valueOf(21000),
                    )
            )
        val result = service.selectUtxosIfNeeded(Chain.Ethereum, specific, null)
        assertEquals(specific, result)
    }

    @Test
    fun `selectUtxosIfNeeded - UTXO chain with null plan returns specific unchanged`() {
        val specific =
            BlockChainSpecificAndUtxo(
                blockChainSpecific =
                    BlockChainSpecific.UTXO(byteFee = BigInteger.TEN, sendMaxAmount = false)
            )
        val result = service.selectUtxosIfNeeded(Chain.Bitcoin, specific, null)
        assertEquals(specific, result)
    }
}
