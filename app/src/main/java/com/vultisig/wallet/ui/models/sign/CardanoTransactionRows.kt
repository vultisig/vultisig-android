package com.vultisig.wallet.ui.models.sign

import com.vultisig.wallet.R
import com.vultisig.wallet.data.chains.helpers.CardanoAsset
import com.vultisig.wallet.data.chains.helpers.CardanoRawField
import com.vultisig.wallet.data.chains.helpers.CardanoSignTx
import com.vultisig.wallet.data.chains.helpers.CardanoTxBody
import com.vultisig.wallet.ui.models.keysign.DecodedFunctionParam
import com.vultisig.wallet.ui.models.keysign.sanitizedValue
import com.vultisig.wallet.ui.utils.UiText
import com.vultisig.wallet.ui.utils.asUiText
import java.math.BigDecimal
import java.math.BigInteger

/**
 * The rows for a dApp Cardano transaction: the tx id that gets signed, then each output with its
 * ADA and native assets, the fee, the validity interval, and any mint, certificates, withdrawals
 * and inputs. A body field with no dedicated reading is shown as its raw CBOR, never dropped, and
 * no row cap applies, since every row describes something that gets signed.
 *
 * [vaultCardanoKey] is the vault's Cardano EdDSA key; an output paying back to it is marked as the
 * vault's own. Null leaves every output unmarked.
 */
internal fun cardanoTransactionRows(
    body: CardanoTxBody,
    txHash: String,
    vaultCardanoKey: String?,
): List<DecodedFunctionParam> = buildList {
    add(
        DecodedFunctionParam(
            label = R.string.tx_overview_screen_tx_hash.asUiText(),
            value = txHash.asUiText(),
            copyableValue = txHash,
        )
    )

    body.outputs.orEmpty().forEachIndexed { index, output ->
        val isOwn =
            vaultCardanoKey != null && CardanoSignTx.isPaidToKey(output.addressHex, vaultCardanoKey)
        add(
            DecodedFunctionParam(
                label =
                    (if (isOwn) R.string.verify_cardano_tx_output_own
                        else R.string.verify_cardano_tx_output)
                        .asUiText(index + 1),
                value = output.address.asUiText(),
                copyableValue = output.address,
            )
        )
        add(
            DecodedFunctionParam(
                label = R.string.send_amount.asUiText(),
                value = formatAda(output.lovelace).asUiText(),
            )
        )
        output.assets.forEach { add(assetRow(R.string.typed_data_token.asUiText(), it)) }
        output.extras.forEach { add(rawRow(outputFieldLabel(it.key), it)) }
    }

    body.fee?.let { fee ->
        add(
            DecodedFunctionParam(
                label = R.string.verify_transaction_network_fee.asUiText(),
                value = formatAda(fee).asUiText(),
            )
        )
    }
    body.validFrom?.let { slot ->
        add(
            DecodedFunctionParam(
                label = R.string.verify_cardano_tx_valid_from.asUiText(),
                value = slot.toString().asUiText(),
            )
        )
    }
    body.validUntil?.let { slot ->
        add(
            DecodedFunctionParam(
                label = R.string.verify_cardano_tx_valid_until.asUiText(),
                value = slot.toString().asUiText(),
            )
        )
    }

    body.mint.forEach { asset ->
        val label =
            if (asset.quantity.signum() < 0) R.string.verify_cardano_tx_burn
            else R.string.verify_cardano_tx_mint
        add(assetRow(label.asUiText(), asset.copy(quantity = asset.quantity.abs())))
    }

    body.certificates.forEach { certificate ->
        add(
            DecodedFunctionParam(
                label = R.string.verify_cardano_tx_certificate.asUiText(),
                value = certificate.name.asUiText(),
                copyableValue = certificate.rawHex,
                secondary = certificate.rawHex,
            )
        )
    }

    body.withdrawals.forEach { withdrawal ->
        add(
            DecodedFunctionParam(
                label = R.string.verify_cardano_tx_withdrawal.asUiText(),
                value = formatAda(withdrawal.lovelace).asUiText(),
                copyableValue = withdrawal.rewardAccount,
                secondary = withdrawal.rewardAccount,
            )
        )
    }

    body.inputCount?.let { count ->
        add(
            DecodedFunctionParam(
                label = R.string.verify_cardano_tx_inputs.asUiText(),
                value = count.toString().asUiText(),
            )
        )
    }

    body.otherFields.forEach { add(rawRow(R.string.verify_cardano_tx_field.asUiText(it.key), it)) }
}

/**
 * `<quantity> <name>`, with the asset's CIP-14 fingerprint underneath and as the copied value. The
 * name is only a label (dApp-supplied, so sanitized): two assets of one policy can share it, as
 * `h'FF'` and the text `"ff"` do, while the fingerprint covers the name's raw bytes.
 */
private fun assetRow(label: UiText, asset: CardanoAsset): DecodedFunctionParam {
    val name = sanitizedValue(asset.name).ifEmpty { asset.policyId.take(POLICY_PREVIEW_LENGTH) }
    val fingerprint = asset.fingerprint
    return DecodedFunctionParam(
        label = label,
        value = "${asset.quantity} $name".asUiText(),
        copyableValue = fingerprint,
        secondary = fingerprint,
    )
}

private fun rawRow(label: UiText, field: CardanoRawField): DecodedFunctionParam =
    DecodedFunctionParam(label = label, value = field.rawHex.asUiText(), copyableValue = field.rawHex)

/** Output field 2 is the datum (hash or option) in both output forms; 3 is a script reference. */
private fun outputFieldLabel(key: Long): UiText =
    when (key) {
        OUTPUT_DATUM -> R.string.verify_cardano_tx_datum.asUiText()
        OUTPUT_SCRIPT_REF -> R.string.verify_cardano_tx_script_ref.asUiText()
        else -> R.string.verify_cardano_tx_field.asUiText(key)
    }

private fun formatAda(lovelace: BigInteger): String =
    BigDecimal(lovelace).movePointLeft(ADA_DECIMALS).stripTrailingZeros().toPlainString() + " ADA"

private const val ADA_DECIMALS = 6
private const val POLICY_PREVIEW_LENGTH = 8
private const val OUTPUT_DATUM = 2L
private const val OUTPUT_SCRIPT_REF = 3L
