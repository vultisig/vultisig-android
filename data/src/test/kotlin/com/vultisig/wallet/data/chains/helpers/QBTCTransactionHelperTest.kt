package com.vultisig.wallet.data.chains.helpers

import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coin
import com.vultisig.wallet.data.models.SigningLibType
import com.vultisig.wallet.data.models.payload.BlockChainSpecific
import com.vultisig.wallet.data.models.payload.KeysignPayload
import com.vultisig.wallet.data.models.proto.v1.SignAminoProto
import com.vultisig.wallet.data.models.proto.v1.SignDirectProto
import java.math.BigInteger
import java.util.Base64
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import vultisig.keysign.v1.CosmosIbcDenomTrace
import vultisig.keysign.v1.TransactionType

class QBTCTransactionHelperTest {

    private val helper = QBTCTransactionHelper()

    private val testPubKeyHex = "ab".repeat(1952)

    private val nativeCoin =
        Coin(
            chain = Chain.Qbtc,
            ticker = "QBTC",
            logo = "qbtc",
            address = "qbtc1sender1234567890abcdef",
            decimal = 8,
            hexPublicKey = testPubKeyHex,
            priceProviderID = "",
            contractAddress = "",
            isNativeToken = true,
        )

    private val tokenCoin =
        Coin(
            chain = Chain.Qbtc,
            ticker = "USDT",
            logo = "usdt",
            address = "qbtc1sender1234567890abcdef",
            decimal = 6,
            hexPublicKey = testPubKeyHex,
            priceProviderID = "",
            contractAddress =
                "ibc/27394FB092D2ECCD56123C74F36E4C1F926001CEADA9CA97EA622B25F41E5EB2",
            isNativeToken = false,
        )

    private fun cosmosSpecific(
        accountNumber: BigInteger = BigInteger("42"),
        sequence: BigInteger = BigInteger("5"),
        gas: BigInteger = BigInteger("7500"),
        transactionType: TransactionType = TransactionType.TRANSACTION_TYPE_UNSPECIFIED,
        ibcDenomTrace: CosmosIbcDenomTrace? = null,
        gasLimit: BigInteger? = null,
    ) =
        BlockChainSpecific.Cosmos(
            accountNumber = accountNumber,
            sequence = sequence,
            gas = gas,
            ibcDenomTraces = ibcDenomTrace,
            transactionType = transactionType,
            gasLimit = gasLimit,
        )

    private fun payload(
        coin: Coin = nativeCoin,
        toAddress: String = "qbtc1receiver9876543210fedcba",
        toAmount: BigInteger = BigInteger("1000000"),
        memo: String? = null,
        blockChainSpecific: BlockChainSpecific = cosmosSpecific(),
        signDirect: SignDirectProto? = null,
        signAmino: SignAminoProto? = null,
    ) =
        KeysignPayload(
            coin = coin,
            toAddress = toAddress,
            toAmount = toAmount,
            blockChainSpecific = blockChainSpecific,
            memo = memo,
            vaultPublicKeyECDSA = "ecdsa_pub",
            vaultLocalPartyID = "party1",
            libType = SigningLibType.DKLS,
            wasmExecuteContractPayload = null,
            signDirect = signDirect,
            signAmino = signAmino,
        )

    // Opaque, deterministic SignDoc artefacts standing in for what `CosmosStakingSignDataResolver`
    // builds for a QBTC delegate / undelegate / redelegate / claim. The bytes are arbitrary — QBTC
    // forwards them verbatim, it never re-parses them.
    private fun signDirect(
        body: ByteArray = byteArrayOf(1, 2, 3, 4, 5),
        authInfo: ByteArray = byteArrayOf(9, 8, 7),
        chainId: String = "qbtc",
        accountNumber: String = "42",
    ) =
        SignDirectProto(
            bodyBytes = Base64.getEncoder().encodeToString(body),
            authInfoBytes = Base64.getEncoder().encodeToString(authInfo),
            chainId = chainId,
            accountNumber = accountNumber,
        )

    /**
     * vultisig-sdk#2603 `testdata/cross-encoder-golden/qbtc-msgsend.json`: a MsgSend SignDoc with
     * the `/cosmos.crypto.mldsa65.PubKey` type URL and sign mode 1000, pinned by two independent
     * SDK encoders. The SDK vector hashes to `d28c2d04…` under chain id `qbtc-1`; this interop
     * branch signs for the test node's chain id `qbtc`, so the same inputs pin to a different hash.
     */
    @Test
    fun `MsgSend SignDoc matches the SDK cross-encoder golden vector`() {
        val golden =
            payload(
                coin =
                    nativeCoin.copy(
                        address = "qbtc1sender0000000000000000000000000000000",
                        hexPublicKey = "aa".repeat(32),
                    ),
                toAddress = "qbtc1receiver000000000000000000000000000000",
                toAmount = BigInteger("123456"),
                memo = "compileTx golden",
                blockChainSpecific =
                    cosmosSpecific(
                        accountNumber = BigInteger("7"),
                        sequence = BigInteger("3"),
                        gas = BigInteger("2500"),
                        gasLimit = BigInteger("300000"),
                    ),
            )

        assertEquals(
            listOf("7655bd0d35dc1abbdd240142b252b97f92501a63e4ff839b3ac811fe04cc2ce3"),
            helper.getPreSignedImageHash(golden),
        )
    }

    @Test
    fun `getPreSignedImageHash returns single SHA-256 hash`() {
        val hashes = helper.getPreSignedImageHash(payload())
        assertEquals(1, hashes.size)
        assertEquals(64, hashes[0].length)
    }

    @Test
    fun `getPreSignedImageHash is deterministic`() {
        val p = payload()
        assertEquals(helper.getPreSignedImageHash(p), helper.getPreSignedImageHash(p))
    }

    @Test
    fun `different toAddress produces different hash`() {
        assertNotEquals(
            helper.getPreSignedImageHash(payload(toAddress = "qbtc1addr1")),
            helper.getPreSignedImageHash(payload(toAddress = "qbtc1addr2")),
        )
    }

    @Test
    fun `different amount produces different hash`() {
        assertNotEquals(
            helper.getPreSignedImageHash(payload(toAmount = BigInteger("100"))),
            helper.getPreSignedImageHash(payload(toAmount = BigInteger("200"))),
        )
    }

    @Test
    fun `different account number produces different hash`() {
        assertNotEquals(
            helper.getPreSignedImageHash(
                payload(blockChainSpecific = cosmosSpecific(accountNumber = BigInteger("1")))
            ),
            helper.getPreSignedImageHash(
                payload(blockChainSpecific = cosmosSpecific(accountNumber = BigInteger("2")))
            ),
        )
    }

    @Test
    fun `different sequence produces different hash`() {
        assertNotEquals(
            helper.getPreSignedImageHash(
                payload(blockChainSpecific = cosmosSpecific(sequence = BigInteger("0")))
            ),
            helper.getPreSignedImageHash(
                payload(blockChainSpecific = cosmosSpecific(sequence = BigInteger("1")))
            ),
        )
    }

    @Test
    fun `memo changes the hash`() {
        assertNotEquals(
            helper.getPreSignedImageHash(payload(memo = null)),
            helper.getPreSignedImageHash(payload(memo = "test memo")),
        )
    }

    @Test
    fun `non-native token hash differs from native`() {
        assertNotEquals(
            helper.getPreSignedImageHash(payload(coin = nativeCoin)),
            helper.getPreSignedImageHash(payload(coin = tokenCoin)),
        )
    }

    @Test
    fun `IBC transfer produces valid hash`() {
        val p =
            payload(
                memo = "ibc:channel-0:qbtc1receiver:optional_memo",
                blockChainSpecific =
                    cosmosSpecific(
                        transactionType = TransactionType.TRANSACTION_TYPE_IBC_TRANSFER,
                        ibcDenomTrace =
                            CosmosIbcDenomTrace(
                                path = "transfer/channel-0",
                                baseDenom = "qbtc",
                                latestBlock = "1_1234567890000000000",
                            ),
                    ),
            )
        val hashes = helper.getPreSignedImageHash(p)
        assertEquals(1, hashes.size)
        assertEquals(64, hashes[0].length)
    }

    @Test
    fun `IBC transfer hash differs from regular send`() {
        val sendHash = helper.getPreSignedImageHash(payload())
        val ibcHash =
            helper.getPreSignedImageHash(
                payload(
                    memo = "ibc:channel-0:qbtc1receiver:memo",
                    blockChainSpecific =
                        cosmosSpecific(
                            transactionType = TransactionType.TRANSACTION_TYPE_IBC_TRANSFER,
                            ibcDenomTrace =
                                CosmosIbcDenomTrace(
                                    path = "transfer/channel-0",
                                    baseDenom = "qbtc",
                                    latestBlock = "1_1234567890000000000",
                                ),
                        ),
                )
            )
        assertNotEquals(sendHash, ibcHash)
    }

    @Test
    fun `vote produces valid hash`() {
        val hashes =
            helper.getPreSignedImageHash(
                payload(
                    memo = "QBTC_VOTE:YES:42",
                    blockChainSpecific =
                        cosmosSpecific(transactionType = TransactionType.TRANSACTION_TYPE_VOTE),
                )
            )
        assertEquals(1, hashes.size)
        assertEquals(64, hashes[0].length)
    }

    @Test
    fun `vote hash differs from regular send`() {
        assertNotEquals(
            helper.getPreSignedImageHash(payload()),
            helper.getPreSignedImageHash(
                payload(
                    memo = "QBTC_VOTE:YES:1",
                    blockChainSpecific =
                        cosmosSpecific(transactionType = TransactionType.TRANSACTION_TYPE_VOTE),
                )
            ),
        )
    }

    @Test
    fun `different vote options produce different hashes`() {
        fun voteHash(option: String) =
            helper
                .getPreSignedImageHash(
                    payload(
                        memo = "QBTC_VOTE:$option:1",
                        blockChainSpecific =
                            cosmosSpecific(transactionType = TransactionType.TRANSACTION_TYPE_VOTE),
                    )
                )[0]

        val allHashes =
            setOf(voteHash("YES"), voteHash("NO"), voteHash("ABSTAIN"), voteHash("NO_WITH_VETO"))
        assertEquals(4, allHashes.size)
    }

    @Test
    fun `different proposal IDs produce different hashes`() {
        fun voteHash(id: Int) =
            helper
                .getPreSignedImageHash(
                    payload(
                        memo = "QBTC_VOTE:YES:$id",
                        blockChainSpecific =
                            cosmosSpecific(transactionType = TransactionType.TRANSACTION_TYPE_VOTE),
                    )
                )[0]

        assertNotEquals(voteHash(1), voteHash(2))
    }

    @Test
    fun `zero amount produces valid hash`() {
        assertEquals(1, helper.getPreSignedImageHash(payload(toAmount = BigInteger.ZERO)).size)
    }

    @Test
    fun `large amount produces valid hash`() {
        assertEquals(
            1,
            helper.getPreSignedImageHash(payload(toAmount = BigInteger("999999999999999999"))).size,
        )
    }

    @Test
    fun `null and empty memo are equivalent`() {
        assertEquals(
            helper.getPreSignedImageHash(payload(memo = null)),
            helper.getPreSignedImageHash(payload(memo = "")),
        )
    }

    @Test
    fun `large sequence and account number produce valid hash`() {
        assertEquals(
            1,
            helper
                .getPreSignedImageHash(
                    payload(
                        blockChainSpecific =
                            cosmosSpecific(
                                accountNumber = BigInteger("999999999"),
                                sequence = BigInteger("999999999"),
                            )
                    )
                )
                .size,
        )
    }

    @Test
    fun `throws for non-Cosmos blockChainSpecific`() {
        assertThrows<IllegalStateException> {
            helper.getPreSignedImageHash(
                KeysignPayload(
                    coin = nativeCoin,
                    toAddress = "qbtc1receiver",
                    toAmount = BigInteger("100"),
                    blockChainSpecific =
                        BlockChainSpecific.THORChain(
                            accountNumber = BigInteger("1"),
                            sequence = BigInteger("0"),
                            fee = BigInteger("2000000"),
                            isDeposit = false,
                            transactionType = TransactionType.TRANSACTION_TYPE_UNSPECIFIED,
                        ),
                    vaultPublicKeyECDSA = "ecdsa_pub",
                    vaultLocalPartyID = "party1",
                    libType = SigningLibType.DKLS,
                    wasmExecuteContractPayload = null,
                )
            )
        }
    }

    @Test
    fun `hash is valid lowercase hex`() {
        assertTrue(helper.getPreSignedImageHash(payload())[0].matches(Regex("[0-9a-f]+")))
    }

    @Test
    fun `gas limit is 300000 for large MLDSA signatures`() {
        assertEquals(300_000L, QBTCTransactionHelper.GAS_LIMIT)
    }

    private fun hashWithGasLimit(gasLimit: BigInteger?) =
        helper.getPreSignedImageHash(
            payload(blockChainSpecific = cosmosSpecific(gasLimit = gasLimit))
        )

    @Test
    fun `unset relayed gas limit signs the 300000 default`() {
        assertEquals(hashWithGasLimit(BigInteger.valueOf(300_000)), hashWithGasLimit(null))
    }

    @Test
    fun `relayed gas limit replaces the default in the SignDoc`() {
        assertNotEquals(hashWithGasLimit(null), hashWithGasLimit(BigInteger.valueOf(550_000)))
        assertNotEquals(
            hashWithGasLimit(BigInteger.valueOf(550_000)),
            hashWithGasLimit(BigInteger.valueOf(550_001)),
        )
    }

    @Test
    fun `explicit zero relayed gas limit falls back to the default`() {
        assertEquals(hashWithGasLimit(null), hashWithGasLimit(BigInteger.ZERO))
    }

    @Test
    fun `out-of-range relayed gas limit is rejected`() {
        assertThrows<IllegalArgumentException> { hashWithGasLimit(BigInteger.ONE.shiftLeft(64)) }
    }

    @Test
    fun `unspecified transaction type equals default`() {
        assertEquals(
            helper.getPreSignedImageHash(
                payload(
                    blockChainSpecific =
                        cosmosSpecific(
                            transactionType = TransactionType.TRANSACTION_TYPE_UNSPECIFIED
                        )
                )
            ),
            helper.getPreSignedImageHash(payload()),
        )
    }

    @Test
    fun `all three message types produce unique hashes`() {
        val sendHash = helper.getPreSignedImageHash(payload(memo = "test"))[0]
        val ibcHash =
            helper
                .getPreSignedImageHash(
                    payload(
                        memo = "ibc:channel-0:qbtc1receiver:test",
                        blockChainSpecific =
                            cosmosSpecific(
                                transactionType = TransactionType.TRANSACTION_TYPE_IBC_TRANSFER,
                                ibcDenomTrace =
                                    CosmosIbcDenomTrace(
                                        path = "transfer/channel-0",
                                        baseDenom = "qbtc",
                                        latestBlock = "1_1234567890000000000",
                                    ),
                            ),
                    )
                )[0]
        val voteHash =
            helper
                .getPreSignedImageHash(
                    payload(
                        memo = "QBTC_VOTE:YES:1",
                        blockChainSpecific =
                            cosmosSpecific(transactionType = TransactionType.TRANSACTION_TYPE_VOTE),
                    )
                )[0]

        assertEquals(3, setOf(sendHash, ibcHash, voteHash).size)
    }

    // MARK: - signDirect consumption (staking co-sign path)

    @Test
    fun `signDirect drives the presign hash and ignores the MsgSend fields`() {
        val sd = signDirect()
        val base = helper.getPreSignedImageHash(payload(signDirect = sd))
        // With signDirect present the MsgSend path is bypassed, so toAddress / toAmount no longer
        // affect the hash — both co-signing devices must reach the same SignDoc from the relayed
        // bytes alone.
        assertEquals(
            base,
            helper.getPreSignedImageHash(
                payload(signDirect = sd, toAddress = "qbtc1other", toAmount = BigInteger("999"))
            ),
        )
        // ...and the staking hash differs from the default MsgSend-derived hash.
        assertNotEquals(base, helper.getPreSignedImageHash(payload()))
    }

    @Test
    fun `presign hash changes with every signDirect SignDoc input`() {
        val base = helper.getPreSignedImageHash(payload(signDirect = signDirect()))
        assertNotEquals(
            base,
            helper.getPreSignedImageHash(payload(signDirect = signDirect(body = byteArrayOf(9, 9)))),
        )
        assertNotEquals(
            base,
            helper.getPreSignedImageHash(
                payload(signDirect = signDirect(authInfo = byteArrayOf(4, 4)))
            ),
        )
        assertNotEquals(
            base,
            helper.getPreSignedImageHash(payload(signDirect = signDirect(chainId = "qbtc-mainnet"))),
        )
        assertNotEquals(
            base,
            helper.getPreSignedImageHash(payload(signDirect = signDirect(accountNumber = "7"))),
        )
    }

    @Test
    fun `rejects a dApp signAmino payload since ML-DSA has no amino sign mode`() {
        // A dApp amino-JSON staking request (signAmino, no signDirect) must NOT be rebuilt as a
        // MsgSend to the validator — it has to fail loudly. QBTC only signs SIGN_MODE_DIRECT.
        assertThrows<IllegalStateException> {
            helper.getPreSignedImageHash(payload(signAmino = SignAminoProto()))
        }
    }

    @Test
    fun `signDirect takes priority when a payload carries both signDirect and signAmino`() {
        // Defensive: signDirect is the valid QBTC form, so it wins and amino is never reached.
        val sd = signDirect()
        assertEquals(
            helper.getPreSignedImageHash(payload(signDirect = sd)),
            helper.getPreSignedImageHash(payload(signDirect = sd, signAmino = SignAminoProto())),
        )
    }

    @Test
    fun `rejects a signDirect with a negative account number`() {
        // account_number is a uint64; a negative string would mis-encode through encodeVarint.
        assertThrows<IllegalStateException> {
            helper.getPreSignedImageHash(payload(signDirect = signDirect(accountNumber = "-1")))
        }
    }

    @Test
    fun `signDirect encodes an account number above Long MAX_VALUE as uint64`() {
        // QBTC assigns account numbers past Long.MAX_VALUE. Expected SignDoc, built by hand:
        // 0a05 0102030405 | 1203 090807 | 1a04 "qbtc" | 20 d489b693e79cca90ca01
        assertEquals(
            listOf("9d1a80ccf06fb3d44c397562113d2de7dc36ed577da0e0a383695969ce855611"),
            helper.getPreSignedImageHash(
                payload(signDirect = signDirect(accountNumber = "14564967640120263892"))
            ),
        )
    }

    @Test
    fun `send path signs the full uint64 account number`() {
        // Both share the low 7 bits; the old signed varint loop wrote a single byte for any
        // value above Long.MAX_VALUE, so these collided and the chain rejected the signature.
        assertNotEquals(
            helper.getPreSignedImageHash(
                payload(
                    blockChainSpecific =
                        cosmosSpecific(accountNumber = BigInteger("14564967640120263892"))
                )
            ),
            helper.getPreSignedImageHash(
                payload(
                    blockChainSpecific =
                        cosmosSpecific(accountNumber = BigInteger("9223372036854775892"))
                )
            ),
        )
    }

    @Test
    fun `send path rejects an account number beyond uint64`() {
        assertThrows<IllegalArgumentException> {
            helper.getPreSignedImageHash(
                payload(blockChainSpecific = cosmosSpecific(accountNumber = BigInteger.TWO.pow(64)))
            )
        }
    }
}
