package com.vultisig.wallet.data.repositories

import com.vultisig.wallet.data.api.BittensorApi
import com.vultisig.wallet.data.api.BlockChairApi
import com.vultisig.wallet.data.api.CardanoApi
import com.vultisig.wallet.data.api.CosmosApiFactory
import com.vultisig.wallet.data.api.DashApi
import com.vultisig.wallet.data.api.EvmApiFactory
import com.vultisig.wallet.data.api.MayaChainApi
import com.vultisig.wallet.data.api.NearApi
import com.vultisig.wallet.data.api.PolkadotApi
import com.vultisig.wallet.data.api.RippleApi
import com.vultisig.wallet.data.api.SolanaApi
import com.vultisig.wallet.data.api.ThorChainApi
import com.vultisig.wallet.data.api.TronApi
import com.vultisig.wallet.data.api.ZcashApi
import com.vultisig.wallet.data.api.chains.SuiApi
import com.vultisig.wallet.data.api.chains.ton.TonApi
import com.vultisig.wallet.data.api.chains.ton.tonUserFriendlyAddress
import com.vultisig.wallet.data.blockchain.FeeService
import com.vultisig.wallet.data.blockchain.FeeServiceComposite
import com.vultisig.wallet.data.blockchain.TronFee
import com.vultisig.wallet.data.blockchain.ethereum.EthereumFeeService.Companion.DEFAULT_ARBITRUM_TRANSFER
import com.vultisig.wallet.data.blockchain.ethereum.EthereumFeeService.Companion.DEFAULT_COIN_TRANSFER_LIMIT
import com.vultisig.wallet.data.blockchain.ethereum.EthereumFeeService.Companion.DEFAULT_SWAP_LIMIT
import com.vultisig.wallet.data.blockchain.ethereum.EthereumFeeService.Companion.DEFAULT_TOKEN_TRANSFER_LIMIT_WITH_MARGIN
import com.vultisig.wallet.data.blockchain.model.Eip1559
import com.vultisig.wallet.data.blockchain.model.GasFees
import com.vultisig.wallet.data.blockchain.model.Swap
import com.vultisig.wallet.data.blockchain.model.Transfer
import com.vultisig.wallet.data.blockchain.model.TronFees
import com.vultisig.wallet.data.blockchain.model.VaultData
import com.vultisig.wallet.data.blockchain.near.NearAccountId
import com.vultisig.wallet.data.blockchain.near.NearFees
import com.vultisig.wallet.data.blockchain.near.NearRefusal
import com.vultisig.wallet.data.blockchain.near.NearRefusalException
import com.vultisig.wallet.data.blockchain.near.requireNear
import com.vultisig.wallet.data.blockchain.sui.SuiAddressBalanceSendPreparer
import com.vultisig.wallet.data.blockchain.sui.SuiFeeService.Companion.SUI_DEFAULT_GAS_BUDGET
import com.vultisig.wallet.data.blockchain.utxo.SpendableUtxos
import com.vultisig.wallet.data.chains.helpers.CardanoHelper
import com.vultisig.wallet.data.chains.helpers.CosmosHelper
import com.vultisig.wallet.data.chains.helpers.NearHelper
import com.vultisig.wallet.data.chains.helpers.SOLANA_PRIORITY_FEE_LIMIT
import com.vultisig.wallet.data.chains.helpers.SOLANA_PRIORITY_FEE_PRICE
import com.vultisig.wallet.data.chains.helpers.TronHelper.Companion.TRON_DEFAULT_ESTIMATION_FEE
import com.vultisig.wallet.data.crypto.SuiHelper
import com.vultisig.wallet.data.crypto.ton.TonAddressFlags
import com.vultisig.wallet.data.crypto.ton.TonBounceability
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coin
import com.vultisig.wallet.data.models.TokenStandard
import com.vultisig.wallet.data.models.TokenValue
import com.vultisig.wallet.data.models.getDustThreshold
import com.vultisig.wallet.data.models.payload.BlockChainSpecific
import com.vultisig.wallet.data.models.payload.UtxoInfo
import com.vultisig.wallet.data.utils.NetworkException
import com.vultisig.wallet.data.utils.Numeric.max
import com.vultisig.wallet.data.utils.increaseByPercent
import java.math.BigInteger
import javax.inject.Inject
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import timber.log.Timber
import vultisig.keysign.v1.CosmosIbcDenomTrace
import vultisig.keysign.v1.TransactionType

data class BlockChainSpecificAndUtxo(
    val blockChainSpecific: BlockChainSpecific,
    val utxos: List<UtxoInfo> = emptyList(),
    /**
     * What this plan priced on top of `gasLimit × maxFeePerGas` — the OP-stack L1 data fee op-geth
     * bills against the sender's balance before executing the transaction. Reported separately
     * because [blockChainSpecific] carries only the gas bond, so an amount re-fitted to the signed
     * fee would otherwise leave this term unreserved and be refused for insufficient funds.
     */
    val l1Amount: BigInteger = BigInteger.ZERO,
    /**
     * Base64 Sui `TransactionData` bytes for a send that spends SIP-58 address balance, signed
     * verbatim as `SignSui`; null when the send is built by WalletCore Pay/PaySui from coin
     * objects.
     */
    val suiSignData: String? = null,
    /** Transfer amount encoded inside [suiSignData], so native MAX stages the exact signed amount. */
    val suiSignedAmount: BigInteger? = null,
)

interface BlockChainSpecificRepository {

    suspend fun getSpecific(
        chain: Chain,
        address: String,
        token: Coin,
        gasFee: TokenValue,
        isSwap: Boolean,
        isMaxAmountEnabled: Boolean,
        isDeposit: Boolean,
        gasLimit: BigInteger? = null,
        dstAddress: String? = null,
        tokenAmountValue: BigInteger? = null,
        memo: String? = null,
        transactionType: TransactionType = TransactionType.TRANSACTION_TYPE_UNSPECIFIED,
        isThorchainRouterDeposit: Boolean = false,
    ): BlockChainSpecificAndUtxo
}

internal class BlockChainSpecificRepositoryImpl
@Inject
constructor(
    private val thorChainApi: ThorChainApi,
    private val mayaChainApi: MayaChainApi,
    private val evmApiFactory: EvmApiFactory,
    private val solanaApi: SolanaApi,
    private val cosmosApiFactory: CosmosApiFactory,
    private val blockChairApi: BlockChairApi,
    private val dashApi: DashApi,
    private val zcashApi: ZcashApi,
    private val polkadotApi: PolkadotApi,
    private val bittensorApi: BittensorApi,
    private val nearApi: NearApi,
    private val suiApi: SuiApi,
    private val tonApi: TonApi,
    private val rippleApi: RippleApi,
    private val tronApi: TronApi,
    private val cardanoApi: CardanoApi,
    private val feeServiceComposite: FeeServiceComposite,
    @TronFee private val tronFeeService: FeeService,
    private val transactionHistoryRepository: TransactionHistoryRepository,
    private val utxoInFlightRepository: UtxoInFlightRepository,
    private val clock: Clock,
) : BlockChainSpecificRepository {

    override suspend fun getSpecific(
        chain: Chain,
        address: String,
        token: Coin,
        gasFee: TokenValue,
        isSwap: Boolean,
        isMaxAmountEnabled: Boolean,
        isDeposit: Boolean,
        gasLimit: BigInteger?,
        dstAddress: String?,
        tokenAmountValue: BigInteger?,
        memo: String?,
        transactionType: TransactionType,
        isThorchainRouterDeposit: Boolean,
    ): BlockChainSpecificAndUtxo =
        when (chain.standard) {
            TokenStandard.THORCHAIN -> {
                val account =
                    if (chain == Chain.MayaChain) {
                        mayaChainApi.getAccountNumber(address)
                    } else {
                        thorChainApi.getAccountNumber(address)
                    }

                BlockChainSpecificAndUtxo(
                    if (chain == Chain.MayaChain) {
                        BlockChainSpecific.MayaChain(
                            accountNumber = BigInteger(account.accountNumber ?: "0"),
                            sequence = BigInteger(account.sequence ?: "0"),
                            isDeposit = isDeposit,
                        )
                    } else {
                        BlockChainSpecific.THORChain(
                            accountNumber = BigInteger(account.accountNumber ?: "0"),
                            sequence = BigInteger(account.sequence ?: "0"),
                            fee = gasFee.value,
                            isDeposit = isDeposit,
                            transactionType = transactionType,
                        )
                    }
                )
            }

            TokenStandard.EVM -> {
                val evmApi = evmApiFactory.createEvmApi(chain)
                val recipientAddress = dstAddress ?: address

                val fees =
                    if (isSwap) {
                        feeServiceComposite.calculateDefaultFees(
                            Swap(
                                coin = token,
                                vault = VaultData("", ""),
                                amount = tokenAmountValue ?: BigInteger.ZERO,
                                to = recipientAddress,
                                callData = "",
                                approvalData = null,
                            )
                        )
                    } else {
                        feeServiceComposite.calculateFees(
                            Transfer(
                                coin = token,
                                vault = VaultData("", ""),
                                amount = tokenAmountValue ?: BigInteger.ZERO,
                                to = recipientAddress,
                                memo = memo,
                            )
                        )
                    }

                val (maxFeePerGas, priorityFeeWei) =
                    when (fees) {
                        is Eip1559 -> fees.maxFeePerGas to fees.maxPriorityFeePerGas
                        is GasFees -> fees.price to BigInteger.ZERO
                        else ->
                            error("Unsupported fee type ${fees::class.simpleName} for chain=$chain")
                    }

                val gasLimitFee =
                    if (chain == Chain.ZkSync) {
                        // zks_estimateFee prices by calldata size, so the signed gas limit has to
                        // come from the same estimate that produced the previewed fee.
                        check(fees is Eip1559) {
                            "Expected Eip1559 fee for $chain, got ${fees::class.simpleName}"
                        }
                        fees.limit
                    } else {
                        val defaultGasLimit =
                            when {
                                isSwap -> DEFAULT_SWAP_LIMIT
                                chain == Chain.Arbitrum -> DEFAULT_ARBITRUM_TRANSFER
                                token.isNativeToken -> DEFAULT_COIN_TRANSFER_LIMIT
                                // ERC-20 floor mirrors EthereumFeeService.getDefaultLimit so the
                                // signed gasLimit equals the displayed fee bond (issue #4857).
                                else -> DEFAULT_TOKEN_TRANSFER_LIMIT_WITH_MARGIN
                            }

                        // ERC-20 router deposits need depositWithExpiry headroom, but
                        // eth_estimateGas reverts when the router hasn't been approved yet —
                        // so we hardcode the limit and skip the estimate RPC.
                        val routerDepositGasLimit =
                            if (
                                isThorchainRouterDeposit &&
                                    !token.isNativeToken &&
                                    isThorchainRouterChain(chain)
                            )
                                THORCHAIN_ROUTER_DEPOSIT_GAS_LIMIT
                            else null

                        val estimateGasLimit =
                            when {
                                routerDepositGasLimit != null -> routerDepositGasLimit
                                token.isNativeToken ->
                                    try {
                                        evmApi.estimateGasForEthTransaction(
                                            senderAddress = token.address,
                                            recipientAddress = recipientAddress,
                                            value = tokenAmountValue ?: BigInteger.ZERO,
                                            memo = memo,
                                        )
                                    } catch (e: NetworkException) {
                                        Timber.d(
                                            e,
                                            "native EVM gas estimate failed; using default limit",
                                        )
                                        defaultGasLimit
                                    }
                                else ->
                                    evmApi
                                        .estimateGasForERC20Transfer(
                                            senderAddress = token.address,
                                            recipientAddress = recipientAddress,
                                            contractAddress = token.contractAddress,
                                            value = tokenAmountValue ?: BigInteger.ZERO,
                                        )
                                        .increaseByPercent(
                                            50
                                        ) // keep it consistent with how we calculate default gas
                            // limit in EthereumFeeService
                            }

                        // Router deposits use their hardcoded headroom verbatim — the raised ERC-20
                        // default floor must not bump it up via max(). Everything else floors the
                        // on-chain estimate at the chain default.
                        gasLimit ?: routerDepositGasLimit ?: max(defaultGasLimit, estimateGasLimit)
                    }

                val nonce = evmApi.getNonce(address)

                BlockChainSpecificAndUtxo(
                    BlockChainSpecific.Ethereum(
                        maxFeePerGasWei = maxFeePerGas,
                        priorityFeeWei = priorityFeeWei,
                        nonce = nonce,
                        gasLimit = gasLimitFee,
                    ),
                    l1Amount = fees.l1Amount,
                )
            }

            TokenStandard.UTXO if chain == Chain.Cardano -> {
                val utxos = cardanoApi.getUTXOs(token)
                val ttl = cardanoApi.calculateDynamicTTL()
                val flatFee = gasFee.value.toLong()
                // An ADA Max with token-bearing inputs signs `toAmount` (already net of the change
                // output's min-ADA) instead of sweeping. Clearing the flag on the wire keeps every
                // co-signer on that body: the desktop/extension signer replaces `toAmount` with
                // `sum(utxos) - byteFee` whenever the flag is set, and an Android co-signer
                // without this fix would sweep the tokens to the recipient.
                val sendMaxAmount =
                    isMaxAmountEnabled &&
                        !(token.isNativeToken && CardanoHelper.carriesNativeAssets(utxos))
                // The initiator derives the size-based fee once and transmits it as byteFee;
                // every co-signer then forces this exact value so the MPC sighash matches
                // regardless of WalletCore version. Falls back to the flat fee when the
                // transaction details aren't known yet (e.g. before an amount is entered) or
                // when planning fails.
                val byteFee =
                    if (dstAddress != null && tokenAmountValue != null) {
                        try {
                            CardanoHelper.estimateFee(
                                coin = token,
                                toAmount = tokenAmountValue,
                                toAddress = dstAddress,
                                sendMaxAmount = sendMaxAmount,
                                ttl = ttl.toLong(),
                                utxos = utxos,
                                memo = memo,
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Timber.e(e, "Cardano fee derivation failed, using flat fee")
                            flatFee
                        }
                    } else {
                        flatFee
                    }
                BlockChainSpecificAndUtxo(
                    blockChainSpecific =
                        BlockChainSpecific.Cardano(
                            byteFee = byteFee,
                            sendMaxAmount = sendMaxAmount,
                            ttl = ttl,
                        ),
                    utxos = utxos,
                )
            }

            TokenStandard.UTXO if chain == Chain.Dash -> {
                val dashUtxos =
                    try {
                        dashApi.getAddressUtxos(address)
                    } catch (e: Exception) {
                        Timber.e(e, "Dash RPC failed, falling back to Blockchair")
                        null
                    }

                BlockChainSpecificAndUtxo(
                    blockChainSpecific =
                        BlockChainSpecific.UTXO(
                            byteFee = gasFee.value,
                            sendMaxAmount = isMaxAmountEnabled,
                        ),
                    utxos =
                        dashUtxos?.excludingDust(chain)?.let {
                            SpendableUtxos.reconcile(
                                candidates = it,
                                dustThreshold = chain.getDustThreshold.toLong(),
                                inFlight = utxoInFlightRepository.getInFlight(chain, address),
                            )
                        } ?: spendableUtxos(chain, address),
                )
            }

            TokenStandard.UTXO -> {
                val utxos = spendableUtxos(chain, address)

                BlockChainSpecificAndUtxo(
                    blockChainSpecific =
                        BlockChainSpecific.UTXO(
                            byteFee = gasFee.value,
                            sendMaxAmount = isMaxAmountEnabled,
                            // Resolve the live consensus branch id for ZEC at build time so it
                            // travels with the payload to the signing helpers; null (constant
                            // fallback) for the other UTXO chains and when the RPC is down.
                            zcashBranchId =
                                if (chain == Chain.Zcash) zcashApi.getConsensusBranchIdHex()
                                else null,
                        ),
                    utxos = utxos,
                )
            }

            TokenStandard.SOL ->
                coroutineScope {
                    val blockHash = async { solanaApi.getRecentBlockHash() }
                    val fromAddressPubKey = async {
                        solanaApi
                            .getTokenAssociatedAccountByOwner(token.address, token.contractAddress)
                            .takeIf { !token.isNativeToken }
                    }
                    val toAddressPubKey = async {
                        dstAddress?.let {
                            solanaApi
                                .getTokenAssociatedAccountByOwner(dstAddress, token.contractAddress)
                                .takeIf { !token.isNativeToken }
                        }
                    }
                    val recentBlockHashResult = blockHash.await()
                    val fromAddressPubKeyResult = fromAddressPubKey.await()
                    val toAddressPubKeyResult = toAddressPubKey.await()
                    Timber.d("solana blockhash: $recentBlockHashResult")
                    // priorityFee is a per-compute-unit price (microlamports/CU); priorityLimit is
                    // the CU limit. SolanaHelper charges price * limit / 1e6 as the priority fee.
                    // Swaps sign the aggregator's prebuilt tx, which carries its own compute
                    // budget,
                    // so these fields are ignored for swaps — skip the RPC and use the fallback.
                    val priorityFeePrice =
                        if (isSwap) {
                            SOLANA_PRIORITY_FEE_PRICE.toBigInteger()
                        } else {
                            val priorityAccounts = buildList {
                                add(token.address)
                                fromAddressPubKeyResult?.first?.let { add(it) }
                                toAddressPubKeyResult?.first?.let { add(it) }
                            }
                            solanaApi.getMedianPriorityFee(priorityAccounts)
                        }
                    BlockChainSpecificAndUtxo(
                        BlockChainSpecific.Solana(
                            recentBlockHash = recentBlockHashResult,
                            priorityFee = priorityFeePrice,
                            fromAddressPubKey = fromAddressPubKeyResult?.first,
                            toAddressPubKey = toAddressPubKeyResult?.first,
                            programId = fromAddressPubKeyResult?.second == true,
                            priorityLimit = SOLANA_PRIORITY_FEE_LIMIT.toBigInteger(),
                        )
                    )
                }

            TokenStandard.COSMOS -> {
                val api = cosmosApiFactory.createCosmosApi(chain)
                val account = api.getAccountNumber(address)

                val denomTrace =
                    when (chain) {
                        Chain.Terra if token.contractAddress.startsWith("ibc/") -> {
                            val denomTrace = api.getIbcDenomTraces(token.contractAddress)
                            val timeout =
                                (clock.now() + 10.minutes)
                                    .toEpochMilliseconds()
                                    .milliseconds
                                    .inWholeNanoseconds

                            CosmosIbcDenomTrace(
                                path = denomTrace.path,
                                baseDenom = denomTrace.baseDenom,
                                latestBlock = "${api.getLatestBlock()}_$timeout",
                            )
                        }
                        Chain.Terra -> {
                            val timeout =
                                (clock.now() + 10.minutes)
                                    .toEpochMilliseconds()
                                    .milliseconds
                                    .inWholeNanoseconds
                            CosmosIbcDenomTrace(
                                path = "",
                                baseDenom = "",
                                latestBlock = "${api.getLatestBlock()}_$timeout",
                            )
                        }

                        Chain.GaiaChain,
                        Chain.Osmosis -> {
                            if (transactionType == TransactionType.TRANSACTION_TYPE_IBC_TRANSFER) {
                                val timeout =
                                    (clock.now() + 10.minutes)
                                        .toEpochMilliseconds()
                                        .milliseconds
                                        .inWholeNanoseconds
                                CosmosIbcDenomTrace(
                                    path = "",
                                    baseDenom = "",
                                    latestBlock = "${api.getLatestBlock()}_$timeout",
                                )
                            } else null
                        }

                        else -> null
                    }

                BlockChainSpecificAndUtxo(
                    BlockChainSpecific.Cosmos(
                        accountNumber = BigInteger(account.accountNumber ?: "0"),
                        sequence = BigInteger(account.sequence ?: "0"),
                        gas = gasFee.value,
                        ibcDenomTraces = denomTrace,
                        transactionType = transactionType,
                        gasLimit =
                            if (
                                chain == Chain.Qbtc &&
                                    token.isNativeToken &&
                                    !isSwap &&
                                    !isDeposit &&
                                    transactionType == TransactionType.TRANSACTION_TYPE_UNSPECIFIED
                            ) {
                                CosmosHelper.getChainGasLimit(chain).toBigInteger()
                            } else null,
                    )
                )
            }

            TokenStandard.SUBSTRATE -> {
                when (chain) {
                    Chain.Polkadot ->
                        coroutineScope {
                            val runtimeVersionDeferred = async { polkadotApi.getRuntimeVersion() }
                            val nonceDeferred = async { polkadotApi.getNonce(address) }
                            val genesisHashDeferred = async { polkadotApi.getGenesisBlockHash() }

                            // The mortal era's checkpoint block hash MUST be the hash of the block
                            // referenced by currentBlockNumber. Fetching the head number and head
                            // hash independently against the load-balanced RPC can resolve to
                            // different heights, breaking that invariant and producing a "bad
                            // signature" rejection. Pin the hash to the same block number instead.
                            val blockNumber = polkadotApi.getBlockHeader()
                            val blockHash = polkadotApi.getBlockHashForNumber(blockNumber)

                            val (specVersion, transactionVersion) = runtimeVersionDeferred.await()

                            BlockChainSpecificAndUtxo(
                                BlockChainSpecific.Polkadot(
                                    recentBlockHash = blockHash,
                                    nonce = nonceDeferred.await(),
                                    currentBlockNumber = blockNumber,
                                    specVersion = specVersion.toLong().toUInt(),
                                    transactionVersion = transactionVersion.toLong().toUInt(),
                                    genesisHash = genesisHashDeferred.await(),
                                    gas = gasFee.value.toString().toULong(),
                                )
                            )
                        }
                    Chain.Bittensor ->
                        coroutineScope {
                            val runtimeVersionDeferred = async { bittensorApi.getRuntimeVersion() }
                            val nonceDeferred = async { bittensorApi.getNonce(address) }
                            val genesisHashDeferred = async { bittensorApi.getGenesisBlockHash() }

                            // The mortal era's checkpoint block hash MUST be the hash of the block
                            // referenced by currentBlockNumber. Fetching the head number and head
                            // hash independently against the load-balanced RPC can resolve to
                            // different heights, breaking that invariant and producing a "bad
                            // signature" rejection. Pin the hash to the same block number instead.
                            val blockNumber = bittensorApi.getBlockHeader()
                            val blockHash = bittensorApi.getBlockHashForNumber(blockNumber)

                            val (specVersion, transactionVersion) = runtimeVersionDeferred.await()

                            BlockChainSpecificAndUtxo(
                                BlockChainSpecific.Polkadot(
                                    recentBlockHash = blockHash,
                                    nonce = nonceDeferred.await(),
                                    currentBlockNumber = blockNumber,
                                    specVersion = specVersion.toLong().toUInt(),
                                    transactionVersion = transactionVersion.toLong().toUInt(),
                                    genesisHash = genesisHashDeferred.await(),
                                    gas = gasFee.value.toString().toULong(),
                                )
                            )
                        }
                    else -> error("Unsupported SUBSTRATE chain: $chain")
                }
            }

            TokenStandard.SUI ->
                coroutineScope {
                    val coinsDeferred = async { suiApi.getAllCoins(address) }
                    val transfer =
                        Transfer(
                            coin = token,
                            vault = VaultData("", ""),
                            amount = tokenAmountValue ?: BigInteger.ZERO,
                            to = dstAddress ?: address,
                        )

                    suspend fun paddedDefaultSuiFees(): GasFees {
                        val price = suiApi.getReferenceGasPrice()
                        val padded = SUI_DEFAULT_GAS_BUDGET.increaseByPercent(15)
                        return GasFees(price = price, limit = padded, amount = padded)
                    }

                    val suiFeesDeferred = async {
                        try {
                            when (val fees = feeServiceComposite.calculateFees(transfer)) {
                                is GasFees -> fees
                                else -> {
                                    Timber.w(
                                        "Unexpected fee type %s for SUI; using padded default gas budget",
                                        fees::class.simpleName,
                                    )
                                    paddedDefaultSuiFees()
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Timber.w(
                                e,
                                "SUI fee estimation failed; using padded default gas budget",
                            )
                            paddedDefaultSuiFees()
                        }
                    }

                    val suiFees = suiFeesDeferred.await()
                    // Embed only the coin objects the send needs, not every owned object — an
                    // unbounded set bloats the pairing QR / TSS relay payload and fails to relay on
                    // wallets whose balance is scattered across many objects.
                    //
                    // Select against whichever budget is larger: the refined suiFees.limit that
                    // becomes the transaction's gas ceiling, or SUI_DEFAULT_GAS_BUDGET that the fee
                    // dry-run priced against. A native PaySui pays gas out of its own input set, so
                    // Sui requires those objects to cover amount + gasBudget — selecting against a
                    // smaller budget than the one signed with would reject a fully funded send.
                    // Taking the max keeps the embedded set identical to the simulated one whenever
                    // the refined budget lands under the default (the common case, so the broadcast
                    // transaction carries no unpriced inputs), and only widens it by the objects
                    // the higher ceiling genuinely needs.
                    val payloadSelectionBudget = maxOf(SUI_DEFAULT_GAS_BUDGET, suiFees.limit)
                    val loadedCoins = coinsDeferred.await()
                    val amount = tokenAmountValue ?: BigInteger.ZERO
                    if (amount > BigInteger.ZERO) {
                        val shortfall =
                            SuiHelper.coinShortfall(
                                coins = loadedCoins,
                                isNativeToken = token.isNativeToken,
                                contractAddress = token.contractAddress,
                                amount = amount,
                                gasBudget = payloadSelectionBudget,
                                ticker = token.ticker,
                            )
                        if (shortfall != null) {
                            val recipient = dstAddress?.takeIf { it.isNotBlank() } ?: throw shortfall
                            val send =
                                SuiAddressBalanceSendPreparer(suiApi)
                                    .prepare(
                                        coin = token,
                                        recipient = recipient,
                                        amount = amount,
                                        coins = loadedCoins,
                                        isMax = isMaxAmountEnabled,
                                    ) ?: throw shortfall
                            return@coroutineScope BlockChainSpecificAndUtxo(
                                BlockChainSpecific.Sui(
                                    referenceGasPrice = send.referenceGasPrice,
                                    gasBudget = send.gasBudget,
                                    coins = emptyList(),
                                ),
                                suiSignData = send.transactionBytes,
                                suiSignedAmount = send.amount,
                            )
                        }
                    }
                    // Fee fallback must not publish a positive send these objects cannot pay.
                    if (amount > BigInteger.ZERO) {
                        SuiHelper.requireSpendableCoins(
                            coins = loadedCoins,
                            isNativeToken = token.isNativeToken,
                            contractAddress = token.contractAddress,
                            amount = amount,
                            gasBudget = suiFees.limit,
                            ticker = token.ticker,
                        )
                    }
                    BlockChainSpecificAndUtxo(
                        BlockChainSpecific.Sui(
                            referenceGasPrice = suiFees.price,
                            gasBudget = suiFees.limit,
                            coins =
                                SuiHelper.selectPayloadCoins(
                                    loadedCoins,
                                    isNativeToken = token.isNativeToken,
                                    contractAddress = token.contractAddress,
                                    amount = amount,
                                    gasBudget = payloadSelectionBudget,
                                ),
                        ),
                        utxos = emptyList(),
                    )
                }

            TokenStandard.NEAR -> {
                requireNear(token.isNativeToken, NearRefusal.TOKENS_UNSUPPORTED)
                // The upfront gas depends on the receiver: a 64-hex implicit receiver reserves
                // account-creation gas whether or not it exists. For a swap this is the deposit
                // address.
                val recipient = dstAddress.orEmpty()
                requireNear(
                    NearAccountId.isValid(recipient),
                    NearRefusal.INVALID_RECIPIENT,
                    recipient,
                )
                requireNear(
                    NearAccountId.isImplicit(address),
                    NearRefusal.SENDER_NOT_IMPLICIT,
                    address,
                )
                coroutineScope {
                    val accessKeyDeferred = async {
                        nearApi.getAccessKey(address, token.hexPublicKey)
                    }
                    val blockDeferred = async { nearApi.getFinalBlock() }
                    val feesDeferred = async { nearApi.getFeeConfig() }

                    val accessKey =
                        accessKeyDeferred.await()
                            ?: throw NearRefusalException(NearRefusal.UNKNOWN_ACCESS_KEY, address)
                    requireNear(accessKey.isFullAccess, NearRefusal.FUNCTION_CALL_KEY, address)
                    val block = blockDeferred.await()

                    BlockChainSpecificAndUtxo(
                        BlockChainSpecific.Near(
                            nonce = NearHelper.transactionNonce(accessKey.nonce),
                            blockHash = block.hash,
                            gasFee =
                                NearFees.gasReservation(
                                    config = feesDeferred.await(),
                                    gasPrice = block.gasPrice,
                                    senderIsReceiver = address == recipient,
                                    receiverIsImplicit = NearAccountId.isImplicit(recipient),
                                ),
                        )
                    )
                }
            }

            TokenStandard.TON -> {
                coroutineScope {
                    val sequenceNumberDeferred = async { tonApi.getSeqno(address) }
                    val isBounceable = async {
                        // A swap deposit address is a router / escrow contract, and the swap path
                        // hands us no dstAddress to read a flag off (SwapTransactionBuilder calls
                        // getSpecificAndUtxo without one; TON SwapKit then signs through the plain
                        // TonHelper transfer path). A message such a contract rejects — an expired
                        // quote, a paused pool — has to bounce back instead of being absorbed.
                        if (isSwap) return@async true

                        if (dstAddress == null) return@async false

                        // An undeployed wallet cannot accept a bounceable message; it would return
                        // the funds and the transfer would simply fail.
                        val isUninitialized =
                            tonApi.getWalletState(dstAddress) == TON_WALLET_STATE_UNINITIALIZED
                        if (isUninitialized) return@async false

                        // Raw `0:hex` destinations declare no bounceability, so they default to
                        // bounceable — the safe side for a contract. Only an explicit `UQ…` opts
                        // out.
                        TonAddressFlags.bounceabilityOf(dstAddress) !=
                            TonBounceability.NON_BOUNCEABLE
                    }
                    val (destinationActive, jettonsAddress) =
                        if (!token.isNativeToken) {
                            val destinationIsActiveDeferred = async {
                                if (dstAddress == null) {
                                    false
                                } else {
                                    tonApi.getWalletState(dstAddress) !=
                                        TON_WALLET_STATE_UNINITIALIZED
                                }
                            }

                            val jettonsAddressDeferred = async {
                                tonApi
                                    .getJettonWallet(address, token.contractAddress)
                                    .getJettonsAddress(
                                        token.contractAddress,
                                        ::tonUserFriendlyAddress,
                                    )
                            }

                            destinationIsActiveDeferred.await() to jettonsAddressDeferred.await()
                        } else {
                            false to ""
                        }
                    BlockChainSpecificAndUtxo(
                        blockChainSpecific =
                            BlockChainSpecific.Ton(
                                sequenceNumber =
                                    sequenceNumberDeferred.await().toString().toULong(),
                                expireAt = (clock.now().epochSeconds + 600L).toULong(),
                                bounceable = isBounceable.await(),
                                isDeposit = isDeposit,
                                sendMaxAmount = isMaxAmountEnabled,
                                isActiveDestination = destinationActive,
                                jettonAddress = jettonsAddress ?: "",
                            )
                    )
                }
            }

            TokenStandard.RIPPLE -> {
                val accountInfo = rippleApi.fetchAccountsInfo(address)
                BlockChainSpecificAndUtxo(
                    blockChainSpecific =
                        BlockChainSpecific.Ripple(
                            sequence = accountInfo?.result?.accountData?.sequence?.toULong() ?: 0UL,
                            lastLedgerSequence =
                                accountInfo?.result?.ledgerCurrentIndex?.toULong()?.plus(60UL)
                                    ?: 0UL,
                            gas = gasFee.value.toLong().toULong(),
                            transactionType = transactionType,
                            // The destination tag is injected from the send form's dedicated field
                            // (see DefaultSendStrategy); it is not derived from the memo.
                        )
                )
            }

            TokenStandard.TRC20 -> {
                val specific = tronApi.getSpecific()
                val now = clock.now()
                val expiration = now + 1.hours
                val rawData = specific.blockHeader.rawData

                val estimation =
                    if (token.isNativeToken) {
                        // A plain TRX transfer never writes fee_limit (see
                        // TronHelper.buildCoinTransfer); the staking and dApp contract calls that
                        // do are capped by this flat ceiling rather than by a simulation, so there
                        // is no estimate here to reconcile with the displayed fee.
                        TRON_DEFAULT_ESTIMATION_FEE.toBigInteger()
                    } else {
                        val fees =
                            if (dstAddress != null && tokenAmountValue != null) {
                                // The signed ceiling comes out of the same TronFeeService
                                // computation that produces the fee shown to the user and gates
                                // the balance check, so both simulate the transaction being sent
                                // and read energy_penalty the same way. It is still its own
                                // simulation: this specific is rebuilt at Continue, and the
                                // ceiling should track the chain as it stands then, not at the
                                // keystroke that priced the form. Deliberately not routed through
                                // FeeServiceComposite: it swallows a failure into
                                // calculateDefaultFees, and a reverted simulation has to fail the
                                // send rather than reach the wire behind a fabricated fee_limit.
                                tronFeeService.calculateFees(
                                    Transfer(
                                        coin = token,
                                        vault = VaultData("", ""),
                                        amount = tokenAmountValue,
                                        to = dstAddress,
                                        memo = memo,
                                    )
                                )
                            } else {
                                // Without a destination and an amount there is no transaction to
                                // simulate — a swap deposit whose builder supplies neither, or a
                                // send form whose specific nothing signs. Probing the sender's own
                                // balance or a zero transfer prices a different transaction (a
                                // zero amount skips the recipient's zero-to-nonzero storage write
                                // and under-states a first-time recipient by ~15,000 energy), so
                                // take the flat token ceiling the displayed swap fee already
                                // reports, as iOS's TronService does when it has no recipient.
                                tronFeeService.calculateDefaultFees(
                                    Transfer(
                                        coin = token,
                                        vault = VaultData("", ""),
                                        amount = BigInteger.ZERO,
                                        to = dstAddress ?: address,
                                        memo = memo,
                                    )
                                )
                            }
                        require(fees is TronFees) {
                            "Unsupported fee type ${fees::class.simpleName} for chain=$chain"
                        }
                        fees.feeLimit
                    }

                BlockChainSpecificAndUtxo(
                    blockChainSpecific =
                        BlockChainSpecific.Tron(
                            timestamp = now.toEpochMilliseconds().toULong(),
                            expiration = expiration.toEpochMilliseconds().toULong(),
                            blockHeaderTimestamp = rawData.timeStamp,
                            blockHeaderNumber = rawData.number,
                            blockHeaderVersion = rawData.version,
                            blockHeaderTxTrieRoot = rawData.txTrieRoot,
                            blockHeaderParentHash = rawData.parentHash,
                            blockHeaderWitnessAddress = rawData.witnessAddress,
                            gasFeeEstimation = estimation.toString().toULong(),
                        )
                )
            }
        }

    /**
     * Dash's own RPC index only. Blockchair-sourced sets go through [SpendableUtxos], whose dust
     * boundary is inclusive; this one is left as it was so Dash UTXO sourcing stays untouched. The
     * in-flight ledger is still replayed over it at the call site: that index is built from
     * connected blocks, so it keeps offering an input a pending send consumed until that send
     * confirms.
     */
    private fun List<UtxoInfo>.excludingDust(chain: Chain): List<UtxoInfo> {
        val dustThreshold = chain.getDustThreshold.toLong()
        return filter { it.amount > dustThreshold }.sortedBy(UtxoInfo::amount)
    }

    /**
     * The same predicate [BalanceRepository] sums for the displayed balance, so coin selection
     * can't pick an input that looks present in Blockchair's list but isn't usable yet — and,
     * conversely, can fund every amount the screen said was there (#5867).
     */
    private suspend fun spendableUtxos(chain: Chain, address: String): List<UtxoInfo> =
        SpendableUtxos.select(
            rows = blockChairApi.getAllUtxos(chain = chain, address = address).utxos,
            dustThreshold = chain.getDustThreshold.toLong(),
            ownUnconfirmedTxHashes =
                transactionHistoryRepository.getUnconfirmedTxHashes(chain, address),
            inFlight = utxoInFlightRepository.getInFlight(chain, address),
        )

    private fun isThorchainRouterChain(chain: Chain): Boolean =
        chain == Chain.Ethereum ||
            chain == Chain.Base ||
            chain == Chain.Avalanche ||
            chain == Chain.BscChain ||
            chain == Chain.Arbitrum ||
            chain == Chain.Optimism

    companion object {
        private const val TON_WALLET_STATE_UNINITIALIZED = "uninit"

        private val THORCHAIN_ROUTER_DEPOSIT_GAS_LIMIT = BigInteger.valueOf(200_000)
    }
}
