package com.vultisig.wallet.data.usecases

import javax.inject.Inject
import wallet.core.jni.Mnemonic

sealed class MnemonicValidationResult {
    data object Valid : MnemonicValidationResult()

    data class InvalidWordCount(val actual: Int) : MnemonicValidationResult()

    data object InvalidPhrase : MnemonicValidationResult()
}

/** BIP39 mnemonic lengths WalletCore accepts. */
val SUPPORTED_MNEMONIC_WORD_COUNTS = listOf(12, 15, 18, 21, 24)

/** Smallest supported length that fits [wordCount], else the largest (24). */
fun mnemonicTargetWordCount(wordCount: Int): Int =
    SUPPORTED_MNEMONIC_WORD_COUNTS.firstOrNull { it >= wordCount }
        ?: SUPPORTED_MNEMONIC_WORD_COUNTS.last()

fun interface ValidateMnemonicUseCase {
    operator fun invoke(mnemonic: String): MnemonicValidationResult
}

internal class ValidateMnemonicUseCaseImpl @Inject constructor() : ValidateMnemonicUseCase {

    override fun invoke(mnemonic: String): MnemonicValidationResult {
        val normalized = mnemonic.trim().replace(WHITESPACE_REGEX, " ")
        val wordCount = normalized.split(" ").size

        if (wordCount !in SUPPORTED_MNEMONIC_WORD_COUNTS) {
            return MnemonicValidationResult.InvalidWordCount(wordCount)
        }

        return if (Mnemonic.isValid(normalized)) {
            MnemonicValidationResult.Valid
        } else {
            MnemonicValidationResult.InvalidPhrase
        }
    }

    private companion object {
        val WHITESPACE_REGEX = Regex("\\s+")
    }
}
