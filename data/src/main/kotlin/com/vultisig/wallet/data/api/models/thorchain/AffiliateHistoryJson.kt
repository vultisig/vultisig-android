package com.vultisig.wallet.data.api.models.thorchain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Midgard `/history/affiliate` totals; [Meta.volume] is the fees earned, in RUNE base units. */
@Serializable
data class AffiliateHistoryJson(@SerialName("meta") val meta: Meta) {
    @Serializable data class Meta(@SerialName("volume") val volume: String)
}
