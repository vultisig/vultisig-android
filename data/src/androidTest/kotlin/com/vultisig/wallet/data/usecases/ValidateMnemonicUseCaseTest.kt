package com.vultisig.wallet.data.usecases

import com.vultisig.wallet.data.WalletCoreNative
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

class ValidateMnemonicUseCaseTest {

    private val validate = ValidateMnemonicUseCaseImpl()

    @BeforeTest fun setUp() = WalletCoreNative.ensureLoaded()

    private fun zeroEntropy(count: Int, last: String) =
        List(count - 1) { "abandon" }.plus(last).joinToString(" ")

    @Test
    fun `zero entropy phrase is valid for every supported length`() {
        mapOf(12 to "about", 15 to "address", 18 to "agent", 21 to "admit", 24 to "art").forEach {
            (n, last) ->
            assertEquals(
                MnemonicValidationResult.Valid,
                validate(zeroEntropy(n, last)),
                "count=$n",
            )
        }
    }

    @Test
    fun `bad checksum is invalid phrase`() {
        assertEquals(
            MnemonicValidationResult.InvalidPhrase,
            validate(List(15) { "abandon" }.joinToString(" ")),
        )
    }

    @Test
    fun `unsupported count is rejected`() {
        assertEquals(
            MnemonicValidationResult.InvalidWordCount(13),
            validate(List(13) { "abandon" }.joinToString(" ")),
        )
    }
}
