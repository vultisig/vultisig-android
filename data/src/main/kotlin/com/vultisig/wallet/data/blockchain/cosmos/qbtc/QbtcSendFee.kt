package com.vultisig.wallet.data.blockchain.cosmos.qbtc

import java.math.BigInteger
import java.math.RoundingMode

internal object QbtcSendFee {
    val fallback = BigInteger.valueOf(7_500L)
    private val maxFee = fallback * BigInteger.TEN
    private val pricePattern = Regex("([0-9]+(?:\\.[0-9]+)?)qbtc", RegexOption.IGNORE_CASE)

    fun amount(minimumGasPrice: String?, gasLimit: Long): BigInteger {
        val price =
            minimumGasPrice?.split(',')?.firstNotNullOfOrNull {
                pricePattern.matchEntire(it.trim())?.groupValues?.get(1)?.toBigDecimalOrNull()
            } ?: return fallback

        val fee = (price * gasLimit.toBigDecimal()).setScale(0, RoundingMode.CEILING).toBigInteger()
        return fee.takeIf { it > BigInteger.ZERO && it <= maxFee } ?: fallback
    }
}
