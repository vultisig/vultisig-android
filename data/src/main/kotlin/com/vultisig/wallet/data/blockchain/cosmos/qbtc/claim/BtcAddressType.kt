package com.vultisig.wallet.data.blockchain.cosmos.qbtc.claim

/**
 * Bitcoin address type, detected from the address string. Only [P2PKH] and [P2WPKH] can be claimed:
 * the chain recovers the claimed address's Hash160 from the signing key, which only those two
 * commit to directly (btcq-org/qbtc#210).
 *
 * Mirrors `vultisig-sdk/.../claim/detectBtcAddressType.ts`.
 */
internal enum class BtcAddressType(val isClaimable: Boolean) {
    P2PKH(isClaimable = true),
    P2WPKH(isClaimable = true),
    P2SH_P2WPKH(isClaimable = false),
    P2WSH(isClaimable = false),
    P2TR(isClaimable = false);

    companion object {
        /**
         * Detects the address type from its prefix and length. Throws
         * [UnsupportedBtcAddressException] for formats the claim can't handle (testnet, unknown, or
         * malformed lengths).
         */
        fun detect(address: String): BtcAddressType {
            fun unsupported(): Nothing =
                throw UnsupportedBtcAddressException("Unsupported Bitcoin address format: $address")
            return when {
                address.startsWith("tb1") ->
                    throw UnsupportedBtcAddressException(
                        "Testnet Bitcoin addresses are not supported: $address"
                    )
                address.startsWith("1") -> P2PKH
                address.startsWith("3") -> P2SH_P2WPKH
                address.startsWith("bc1p") -> if (address.length == 62) P2TR else unsupported()
                address.startsWith("bc1q") ->
                    when (address.length) {
                        42 -> P2WPKH
                        62 -> P2WSH
                        else -> unsupported()
                    }
                else -> unsupported()
            }
        }
    }
}

internal class UnsupportedBtcAddressException(message: String) : IllegalArgumentException(message)
