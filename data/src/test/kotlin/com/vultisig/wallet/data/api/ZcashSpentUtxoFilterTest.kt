package com.vultisig.wallet.data.api

import com.vultisig.wallet.data.blockchain.utxo.SpendableUtxos
import com.vultisig.wallet.data.blockchain.utxo.UtxoInFlightTx
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.payload.UtxoInfo
import com.vultisig.wallet.data.repositories.UtxoInFlightRepository
import com.vultisig.wallet.data.testutils.MockHttpClient
import com.vultisig.wallet.data.utils.NetworkException
import com.vultisig.wallet.data.utils.UTXOStatusResponseSerializerImpl
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import kotlin.time.TestTimeSource
import kotlin.time.TimeSource
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test

/**
 * Blockchair's Zcash address view lists outputs that are already spent; [BlockChairApi.getAllUtxos]
 * drops every row the node's `gettxout` reports spent and rebuilds the address totals from the
 * rest.
 */
class ZcashSpentUtxoFilterTest {

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    private class Recorded {
        val nodeBatchSizes = mutableListOf<Int>()
    }

    /**
     * Serves one Blockchair page of [values] (outpoint `tx<value>:0`) and answers `gettxout` with
     * `null` for outpoints in [spent]. [nodeStatus] other than OK makes the node fail.
     */
    private fun api(
        values: List<Long>,
        reportedBalance: Long = values.sum(),
        spent: Set<String> = emptySet(),
        nodeStatus: HttpStatusCode = HttpStatusCode.OK,
        inFlight: List<UtxoInFlightTx> = emptyList(),
    ): Pair<BlockChairApi, Recorded> {
        val recorded = Recorded()
        val engine = MockEngine { request ->
            if (request.method == HttpMethod.Get) {
                return@MockEngine respond(
                    blockchairPage(values, reportedBalance),
                    HttpStatusCode.OK,
                    MockHttpClient.JSON_HEADERS,
                )
            }
            val calls = json.parseToJsonElement(String(request.body.toByteArray())).jsonArray
            recorded.nodeBatchSizes += calls.size
            if (nodeStatus != HttpStatusCode.OK) {
                return@MockEngine respond("""{"error":"down"}""", nodeStatus)
            }
            val replies =
                calls.joinToString(",") { call ->
                    val id = call.jsonObject.getValue("id").jsonPrimitive.int
                    val txid = call.jsonObject.getValue("params").jsonArray[0].jsonPrimitive.content
                    val result = if (txid in spent) "null" else """{"value":1.0}"""
                    """{"jsonrpc":"1.0","result":$result,"id":$id}"""
                }
            respond("[$replies]", HttpStatusCode.OK, MockHttpClient.JSON_HEADERS)
        }
        val client =
            HttpClient(engine) { install(ContentNegotiation) { json(json, ContentType.Any) } }
        val api =
            BlockChairApiImp(
                json = json,
                httpClient = client,
                utxoStatusResponseSerializer = UTXOStatusResponseSerializerImpl(json),
                zcashApi = ZcashApiImpl(client, TestTimeSource()),
                utxoInFlightRepository = FixedInFlight(inFlight),
                timeSource = TimeSource.Monotonic,
            )
        return api to recorded
    }

    private fun blockchairPage(values: List<Long>, reportedBalance: Long): String {
        val rows =
            values.joinToString(",") {
                """{"transaction_hash":"tx$it","index":0,"value":$it,"block_id":3000000}"""
            }
        return """
            {"data":{"t1addr":{
              "address":{"balance":$reportedBalance,"unspent_output_count":${values.size}},
              "utxo":[$rows]}},
             "context":{"state":3100000}}
            """
            .trimIndent()
    }

    @Test
    fun `a spent row is dropped from the rows and the balance`() = runTest {
        val (api, _) = api(values = listOf(500L, 70L), spent = setOf("tx70"))

        val info = api.getAllUtxos(Chain.Zcash, "t1addr")

        info.utxos.map { it.transactionHash } shouldBe listOf("tx500")
        info.address.balance shouldBe 500L
        info.address.unspentOutputCount shouldBe 1
    }

    @Test
    fun `all rows spent reads zero rows and zero balance`() = runTest {
        val (api, _) = api(values = listOf(500L, 70L), spent = setOf("tx500", "tx70"))

        val info = api.getAllUtxos(Chain.Zcash, "t1addr")

        info.utxos shouldBe emptyList()
        info.address.balance shouldBe 0L
        info.address.unspentOutputCount shouldBe 0
    }

    @Test
    fun `empty rows pass through unchanged without asking the node`() = runTest {
        val (api, recorded) = api(values = emptyList(), reportedBalance = 900L)

        val info = api.getAllUtxos(Chain.Zcash, "t1addr")

        info.address.balance shouldBe 900L
        info.utxos shouldBe emptyList()
        recorded.nodeBatchSizes shouldBe emptyList()
    }

    @Test
    fun `a node failure throws instead of returning the raw rows`() = runTest {
        val (api, _) =
            api(values = listOf(500L, 70L), nodeStatus = HttpStatusCode.InternalServerError)

        shouldThrow<NetworkException> { api.getAllUtxos(Chain.Zcash, "t1addr") }
    }

    @Test
    fun `bitcoin rows are not checked against the zcash node`() = runTest {
        val (api, recorded) = api(values = listOf(500L, 70L), spent = setOf("tx70"))

        val info = api.getAllUtxos(Chain.Bitcoin, "t1addr")

        info.utxos.size shouldBe 2
        recorded.nodeBatchSizes shouldBe emptyList()
    }

    @Test
    fun `rows an in-flight send spent stay for the ledger to replay its change`() = runTest {
        val send =
            UtxoInFlightTx(
                txHash = "txsend",
                broadcastAt = 1L,
                spent = listOf(UtxoInfo(hash = "TX500", amount = 500L, index = 0u)),
                created = listOf(UtxoInfo(hash = "txsend", amount = 400L, index = 1u)),
            )
        val (api, recorded) =
            api(values = listOf(500L, 70L), spent = setOf("tx500"), inFlight = listOf(send))

        val info = api.getAllUtxos(Chain.Zcash, "t1addr")

        recorded.nodeBatchSizes shouldBe listOf(1)
        info.utxos.map { it.transactionHash } shouldBe listOf("tx500", "tx70")
        SpendableUtxos.balance(
            rows = info.utxos,
            dustThreshold = 0L,
            ownUnconfirmedTxHashes = emptySet(),
            inFlight = listOf(send),
        ) shouldBe 470.toBigInteger()
    }

    @Test
    fun `250 rows are checked in batches of 100, 100 and 50`() = runTest {
        val (api, recorded) = api(values = List(250) { it + 1L }, spent = setOf("tx250"))

        val info = api.getAllUtxos(Chain.Zcash, "t1addr")

        recorded.nodeBatchSizes shouldBe listOf(100, 100, 50)
        info.utxos.size shouldBe 249
    }
}

private class FixedInFlight(private val txs: List<UtxoInFlightTx>) : UtxoInFlightRepository {
    override suspend fun record(
        chain: Chain,
        address: String,
        txHash: String,
        spent: List<UtxoInfo>,
        created: List<UtxoInfo>,
    ) = error("not used")

    override suspend fun getInFlight(chain: Chain, address: String) = txs
}

/** No in-flight sends, for callers whose tests never reach the Zcash filter. */
internal val NoInFlight: UtxoInFlightRepository = FixedInFlight(emptyList())

/** For callers whose tests never reach the Zcash node. */
internal object UnusedZcashApi : ZcashApi {
    override suspend fun getConsensusBranchIdHex(): String? = error("not used")

    override suspend fun getUnspentOutpoints(
        outpoints: List<Pair<String, Int>>
    ): Set<Pair<String, Int>> = error("not used")
}
