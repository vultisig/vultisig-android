package com.vultisig.wallet.data.blockchain.sui

import com.vultisig.wallet.data.api.chains.SuiApi
import com.vultisig.wallet.data.api.chains.SuiDryRunResponse
import com.vultisig.wallet.data.blockchain.FeeService
import com.vultisig.wallet.data.blockchain.model.BlockchainTransaction
import com.vultisig.wallet.data.blockchain.model.Fee
import com.vultisig.wallet.data.blockchain.model.GasFees
import com.vultisig.wallet.data.blockchain.model.Swap
import com.vultisig.wallet.data.blockchain.model.Transfer
import com.vultisig.wallet.data.crypto.SuiHelper
import com.vultisig.wallet.data.models.payload.BlockChainSpecific
import com.vultisig.wallet.data.models.payload.KeysignPayload
import com.vultisig.wallet.data.utils.increaseByPercent
import java.math.BigInteger
import javax.inject.Inject
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import vultisig.keysign.v1.SuiCoin

/**
 * Service responsible for estimating and preparing gas payment details for Sui blockchain
 * transactions.
 *
 * In Sui, every transaction requires gas fees to compensate validators for computation and storage
 * costs. Gas fees are paid in SUI tokens and depend on:
 * - **Computation cost**: The amount of CPU cycles or execution units required by the transaction.
 * - **Storage cost**: The cost of writing or modifying objects on-chain.
 * - **Reference gas price**: An epoch-level network parameter that determines SUI token price per
 *   gas unit.
 *
 * This service calculates the required gas fees by simulating the transaction and combining
 * computation and storage costs, ensuring a safe gas budget with a small margin.
 *
 * Implementation details:
 * - Uses the RPC `dry-run` / `dev-inspect` endpoint to retrieve computation units and storage
 *   effects.
 * - Queries the current reference gas price from the node.
 * - Computes total gas fee as: `totalGas = computationUnits * referenceGasPrice + storageUnits *
 *   storagePricePerUnit`
 * - Applies a configurable safety margin (default +15%) to avoid transaction failure due to
 *   underestimation.
 * - Ensures the final gas budget is not below the network minimum.
 *
 * Notes:
 * - Gas fee estimates are approximate; always allow a safety margin.
 * - Small transactions may still require a minimum network gas budget.
 * - Reference documentation: [Sui Gas Concepts](https://docs.sui.io/concepts/tokenomics/gas-in-sui)
 */
class SuiFeeService @Inject constructor(private val suiApi: SuiApi) : FeeService {
    override suspend fun calculateFees(transaction: BlockchainTransaction): Fee = coroutineScope {
        // Sui dry-run requires a fully built Transfer extrinsic. A Swap carries opaque callData,
        // so fall back to the constant budget — good enough for UI, and Sui has no live swap
        // provider today.
        if (transaction is Swap) {
            return@coroutineScope calculateDefaultFees(transaction)
        }
        require(transaction is Transfer) {
            "Invalid Transaction type: ${transaction::class.simpleName}"
        }
        val fromAddress = transaction.coin.address

        val referenceGasPriceDeferred = async { suiApi.getReferenceGasPrice() }
        val allCoinsDeferred = async { suiApi.getAllCoins(fromAddress) }

        addressBalanceFeesOrNull(transaction, allCoinsDeferred.await())?.let {
            return@coroutineScope it
        }

        val keySignPayload =
            buildKeySignPayload(transaction, referenceGasPriceDeferred, allCoinsDeferred)

        val txSerialized = SuiHelper.getZeroSignedTransaction(keySignPayload)

        // Simulate Tx, and get safe gas budget, avoid subtracting storageRebate for safety
        val finalSafeGasBudget = safeGasBudget(suiApi.dryRunTransaction(txSerialized))

        // fetch current gas price
        val gasPrice = referenceGasPriceDeferred.await()

        GasFees(price = gasPrice, limit = finalSafeGasBudget, amount = finalSafeGasBudget)
    }

    /**
     * Fees for a send whose owned `Coin` objects cannot cover it at the default budget, priced on
     * the SIP-58 address-balance transaction that will actually be signed; null when owned objects
     * cover it and the Pay/PaySui estimate applies. Throws when even the address balance falls
     * short.
     */
    private suspend fun addressBalanceFeesOrNull(
        transaction: Transfer,
        coins: List<SuiCoin>,
    ): GasFees? {
        if (transaction.amount <= BigInteger.ZERO) return null
        val coin = transaction.coin
        val shortfall =
            SuiHelper.coinShortfall(
                coins = coins,
                isNativeToken = coin.isNativeToken,
                contractAddress = coin.contractAddress,
                amount = transaction.amount,
                gasBudget = SUI_DEFAULT_GAS_BUDGET,
                ticker = coin.ticker,
            ) ?: return null
        val send =
            SuiAddressBalanceSendPreparer(suiApi)
                .prepare(
                    coin = coin,
                    recipient = transaction.to.ifBlank { coin.address },
                    amount = transaction.amount,
                    coins = coins,
                    isMax = transaction.isMax,
                ) ?: throw shortfall
        return GasFees(
            price = send.referenceGasPrice,
            limit = send.gasBudget,
            amount = send.gasBudget,
        )
    }

    private suspend fun buildKeySignPayload(
        transaction: Transfer,
        referenceGasPriceDeferred: Deferred<BigInteger>,
        allCoinsDeferred: Deferred<List<SuiCoin>>,
    ): KeysignPayload {
        val coin = transaction.coin
        val toAddress = transaction.to
        val toAmount = transaction.amount

        return KeysignPayload(
            coin = coin,
            toAddress = toAddress,
            toAmount = toAmount,
            blockChainSpecific =
                BlockChainSpecific.Sui(
                    referenceGasPrice = referenceGasPriceDeferred.await(),
                    // Simulate over a covering subset (default budget) so the dry-run transaction
                    // is
                    // itself small enough to build on wallets with a scattered balance.
                    coins =
                        SuiHelper.selectPayloadCoins(
                            allCoinsDeferred.await(),
                            isNativeToken = coin.isNativeToken,
                            contractAddress = coin.contractAddress,
                            amount = toAmount,
                            gasBudget = SUI_DEFAULT_GAS_BUDGET,
                        ),
                    gasBudget = SUI_DEFAULT_GAS_BUDGET,
                ),
            vaultPublicKeyECDSA = "",
            vaultLocalPartyID = "",
            libType = null,
            wasmExecuteContractPayload = null,
        )
    }

    override suspend fun calculateDefaultFees(transaction: BlockchainTransaction): Fee {
        val gasPrice = suiApi.getReferenceGasPrice()

        val estimatedFees = SUI_DEFAULT_GAS_BUDGET.increaseByPercent(15)

        return GasFees(price = gasPrice, limit = estimatedFees, amount = estimatedFees)
    }

    internal companion object {
        // Min gas budget accepeted by the network
        val MIN_NETWORK_GAS_BUDGET = 2000.toBigInteger()

        val SUI_DEFAULT_GAS_BUDGET = "3000000".toBigInteger()

        private const val DRY_RUN_GAS_MARGIN_PERCENT = 15

        /**
         * Computation plus storage cost from a dry run, +15%, floored at the network minimum.
         * Storage rebate is not subtracted, for safety.
         */
        fun safeGasBudget(dryRun: SuiDryRunResponse): BigInteger {
            val gasUsed = dryRun.effects.gasUsed
            val gasBudget =
                gasUsed.computationCost.toBigInteger() + gasUsed.storageCost.toBigInteger()
            // Small transactions can price under the minimum the network accepts.
            return gasBudget.increaseByPercent(DRY_RUN_GAS_MARGIN_PERCENT).max(MIN_NETWORK_GAS_BUDGET)
        }
    }
}
