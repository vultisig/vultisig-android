package com.vultisig.wallet.data.api.chains

import com.vultisig.wallet.data.testutils.MockHttpClient
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpStatusCode
import java.math.BigInteger
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test

class SuiApiAddressBalanceContextTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun api(body: String) =
        SuiApiImpl(MockHttpClient.respondingWith(HttpStatusCode.OK, body), json)

    // Shape captured from https://graphql.mainnet.sui.io/graphql on 2026-12-05 (address 0x1),
    // with the address balances raised from "0" so the two aliases are told apart.
    @Test
    fun `reads SUI and token address balances with the epoch and chain identifier`() = runTest {
        val context =
            api(
                    """{"data":{"chainIdentifier":"4btiuiMPvEENsttpZC7CZ53DruC3MAgfznDbASZ7DR6S",""" +
                        """"epoch":{"epochId":1332,"referenceGasPrice":"100"},""" +
                        """"address":{"sui":{"addressBalance":"7"},"token":{"addressBalance":"9"}}}}"""
                )
                .getAddressBalanceContext("0x1", "0x2::usdc::USDC")

        context shouldBe
            SuiAddressBalanceContext(
                suiAddressBalance = BigInteger("7"),
                tokenAddressBalance = BigInteger("9"),
                epoch = 1332,
                referenceGasPrice = BigInteger("100"),
                chainIdentifier = "4btiuiMPvEENsttpZC7CZ53DruC3MAgfznDbASZ7DR6S",
            )
    }

    @Test
    fun `a missing address balance is a failed read, never zero`() = runTest {
        val error =
            shouldThrow<SuiRpcException> {
                api(
                        """{"data":{"chainIdentifier":"4btiuiMPvEENsttpZC7CZ53DruC3MAgfznDbASZ7DR6S",""" +
                            """"epoch":{"epochId":1332,"referenceGasPrice":"100"},""" +
                            """"address":{"sui":{"addressBalance":"7"},"token":null}}}"""
                    )
                    .getAddressBalanceContext("0x1", "0x2::usdc::USDC")
            }

        error.errorMessage shouldContain "token address balance"
    }

    @Test
    fun `a negative address balance is rejected`() = runTest {
        shouldThrow<SuiRpcException> {
            api(
                    """{"data":{"chainIdentifier":"4btiuiMPvEENsttpZC7CZ53DruC3MAgfznDbASZ7DR6S",""" +
                        """"epoch":{"epochId":1332,"referenceGasPrice":"100"},""" +
                        """"address":{"sui":{"addressBalance":"-1"},"token":{"addressBalance":"0"}}}}"""
                )
                .getAddressBalanceContext("0x1", "0x2::sui::SUI")
        }
    }
}
