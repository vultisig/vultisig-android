package com.vultisig.wallet.data.usecases

import kotlin.test.Test
import kotlin.test.assertEquals

class MnemonicTargetWordCountTest {

    @Test
    fun `supported lengths`() {
        assertEquals(listOf(12, 15, 18, 21, 24), SUPPORTED_MNEMONIC_WORD_COUNTS)
    }

    @Test
    fun `target word count rounds up to next supported length`() {
        mapOf(0 to 12, 12 to 12, 13 to 15, 16 to 18, 19 to 21, 22 to 24, 30 to 24).forEach { (n, t)
            ->
            assertEquals(t, mnemonicTargetWordCount(n), "count=$n")
        }
    }
}
