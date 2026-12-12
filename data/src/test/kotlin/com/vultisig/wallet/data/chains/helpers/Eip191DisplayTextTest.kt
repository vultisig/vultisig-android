package com.vultisig.wallet.data.chains.helpers

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class Eip191DisplayTextTest {
    private val p = "\u0019Ethereum Signed Message:\n"

    private fun hex(s: String) = "0x" + s.toByteArray().joinToString("") { "%02x".format(it) }

    @Test
    fun `text envelope`() = SigningHelper.eip191DisplayText("${p}5hello") shouldBe "Ethereum Signed Message: hello"

    @Test
    fun `hex envelope`() = SigningHelper.eip191DisplayText(hex("${p}5hello")) shouldBe "Ethereum Signed Message: hello"

    @Test
    fun `message starting with digits`() =
        SigningHelper.eip191DisplayText("${p}3123") shouldBe "Ethereum Signed Message: 123"

    @Test
    fun `non utf8 body shown as hex`() =
        SigningHelper.eip191DisplayText("0x" + p.toByteArray().joinToString("") { "%02x".format(it) } + "32fffe") shouldBe "Ethereum Signed Message: 0xfffe"

    @Test
    fun `empty body keeps the label`() =
        SigningHelper.eip191DisplayText("${p}0") shouldBe "Ethereum Signed Message: "

    @Test
    fun `malformed envelopes are not unwrapped`() {
        SigningHelper.eip191DisplayText("${p}6hello") shouldBe null
        SigningHelper.eip191DisplayText("${p}05hello") shouldBe null
        SigningHelper.eip191DisplayText("hello") shouldBe null
    }
}
