package com.vultisig.wallet.ui.models.keysign

import com.vultisig.wallet.data.models.Coins
import com.vultisig.wallet.data.models.EstimatedGasFee
import com.vultisig.wallet.data.models.FiatValue
import com.vultisig.wallet.data.models.TokenValue
import com.vultisig.wallet.data.models.Vault
import com.vultisig.wallet.data.models.payload.BlockChainSpecific
import com.vultisig.wallet.data.models.payload.KeysignPayload
import com.vultisig.wallet.data.models.settings.AppCurrency
import com.vultisig.wallet.data.repositories.TokenRepository
import com.vultisig.wallet.data.repositories.VaultRepository
import com.vultisig.wallet.data.usecases.ConvertTokenValueToFiatUseCase
import com.vultisig.wallet.data.usecases.GasFeeToEstimatedFeeUseCase
import com.vultisig.wallet.data.usecases.ParseCosmosMessageUseCase
import com.vultisig.wallet.ui.models.mappers.SendTransactionHistoryDataMapperImpl
import com.vultisig.wallet.ui.models.mappers.TransactionToUiModelMapper
import com.vultisig.wallet.ui.models.transaction.TransactionDetailsUiModel
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import java.math.BigDecimal
import java.math.BigInteger
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import vultisig.keysign.v1.SignSui

/**
 * A co-signer reviewing a Sui `signSui` PTB sees the recipient, amount and gas budget the signed
 * bytes carry, never the initiator's unsigned `toAddress` / `toAmount` display copy or a
 * re-estimated fee.
 */
internal class JoinSendSuiSignedTransferTest {

    private val sui = Coins.Sui.SUI.copy(address = SENDER)

    private val tokenRepository = mockk<TokenRepository>()
    private val vaultRepository = mockk<VaultRepository>()
    private val gasFeeToEstimatedFee = mockk<GasFeeToEstimatedFeeUseCase>()
    private val mapTransactionToUiModel = mockk<TransactionToUiModelMapper>()
    private val feeResolver = mockk<JoinKeysignFeeResolver>()
    private val convertTokenValueToFiat = mockk<ConvertTokenValueToFiatUseCase>()

    private val builder =
        JoinSendUiModelBuilder(
            tokenRepository = tokenRepository,
            vaultRepository = vaultRepository,
            gasFeeToEstimatedFee = gasFeeToEstimatedFee,
            convertTokenValueToFiat = convertTokenValueToFiat,
            mapTransactionToUiModel = mapTransactionToUiModel,
            mapTransactionHistoryData = SendTransactionHistoryDataMapperImpl(),
            addressBookRepository = mockk(relaxed = true),
            chainAccountAddressRepository = mockk(relaxed = true),
            tokenMetadataResolver = mockk(relaxed = true),
            contractAbiRepository = mockk(relaxed = true),
            parseCosmosMessage = ParseCosmosMessageUseCase { error("not a Cosmos payload") },
            feeResolver = feeResolver,
            json = Json,
        )

    @Test
    fun `an address-balance send shows the signed recipient, amount and gas budget`() = runTest {
        // The initiator claims 5 SUI to someone else; the signed PTB pays 1 SUI to RECIPIENT.
        val result = build(SUI_GOLDEN_PTB, toAddress = OTHER_ADDRESS, toAmount = "5000000000")

        result.transaction.dstAddress shouldBe RECIPIENT
        result.transaction.tokenValue.value shouldBe BigInteger("1000000000")
        result.transaction.gasFee.value shouldBe BigInteger("3000000")
        result.review.isUnverifiedSuiSign shouldBe false
    }

    @Test
    fun `an undecodable PTB never trusts initiator display copy`() = runTest {
        val result = build("not-base64!", toAddress = OTHER_ADDRESS, toAmount = "5000000000")

        result.transaction.dstAddress shouldBe ""
        result.transaction.tokenValue.value shouldBe BigInteger.ZERO
        result.transaction.gasFee.value shouldBe ESTIMATED_FEE
        result.review.isUnverifiedSuiSign shouldBe true
        result.review.requiresDappConsent shouldBe true
    }

    private val JoinSendUiModelResult.review
        get() = (result.transactionTypeUiModel as TransactionTypeUiModel.Send).tx

    private suspend fun build(
        unsignedTxMsg: String,
        toAddress: String,
        toAmount: String,
    ): JoinSendUiModelResult {
        coEvery { vaultRepository.get(VAULT_ID) } returns Vault(id = VAULT_ID, name = "Main")
        coEvery { vaultRepository.getAll() } returns emptyList()
        coEvery { tokenRepository.getNativeToken(any()) } returns Coins.Sui.SUI
        coEvery { feeResolver.resolveJoinKeysignNetworkFee(any(), any(), any(), any()) } returns
            TokenValue(ESTIMATED_FEE, Coins.Sui.SUI)
        coEvery { feeResolver.getTransactionFunctionInfo(any(), any()) } returns null
        coEvery { gasFeeToEstimatedFee(any()) } returns
            EstimatedGasFee(
                formattedFiatValue = "$0.01",
                formattedTokenValue = "0.003 SUI",
                tokenValue = TokenValue(ESTIMATED_FEE, Coins.Sui.SUI),
                fiatValue = mockk(relaxed = true),
            )
        coEvery { mapTransactionToUiModel(any()) } returns TransactionDetailsUiModel()
        coEvery { convertTokenValueToFiat(any(), any(), any()) } returns
            FiatValue(BigDecimal.ZERO, AppCurrency.USD.ticker)

        val payload =
            KeysignPayload(
                coin = sui,
                toAddress = toAddress,
                toAmount = BigInteger(toAmount),
                blockChainSpecific =
                    BlockChainSpecific.Sui(
                        referenceGasPrice = BigInteger.ZERO,
                        gasBudget = BigInteger.ZERO,
                        coins = emptyList(),
                    ),
                vaultPublicKeyECDSA = "ecdsa",
                vaultLocalPartyID = "party",
                libType = null,
                wasmExecuteContractPayload = null,
                signSui = SignSui(unsignedTxMsg = unsignedTxMsg),
            )

        return requireNotNull(
            builder.build(
                payload = payload,
                srcVaultName = "Main",
                vaultId = VAULT_ID,
                currency = AppCurrency.USD,
            )
        )
    }

    private companion object {
        const val VAULT_ID = "vault"
        const val SENDER = "0x000000000000000000000000000000000000000000000000000000000000000a"
        const val RECIPIENT = "0x0000000000000000000000000000000000000000000000000000000000000001"
        const val OTHER_ADDRESS =
            "0x00000000000000000000000000000000000000000000000000000000000000ff"
        val ESTIMATED_FEE: BigInteger = BigInteger("7777")

        // Synthetic native SUI address-balance send golden vector (1 SUI to 0x…01, budget 3_000_000).
        const val SUI_GOLDEN_PTB =
            "AAACAgAAypo7AAAAAAAHAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAIDc3VpA1NVSQAAACAAAAAAAAAA" +
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAQIAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAIEY29p" +
                "bgxyZWRlZW1fZnVuZHMBBwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAACA3N1aQNTVUkAAQEAAAEB" +
                "AgAAAQEAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAoAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
                "AAAAAAAAAApkAAAAAAAAAMDGLQAAAAAAAgE0BQAAAAAAAAE1BQAAAAAAAAAAIDWDSorBfKSPsUrI+ZwXyYdH" +
                "6V3QcpSuQaRrOCJGpEmbTmG8AA=="
    }
}
