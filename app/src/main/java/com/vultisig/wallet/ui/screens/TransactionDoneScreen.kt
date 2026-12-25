package com.vultisig.wallet.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vultisig.wallet.R
import com.vultisig.wallet.data.models.payload.DAppMetadata
import com.vultisig.wallet.ui.components.CopyIcon
import com.vultisig.wallet.ui.components.SignMessageCard
import com.vultisig.wallet.ui.components.SwapProviderLabel
import com.vultisig.wallet.ui.components.UiHorizontalDivider
import com.vultisig.wallet.ui.components.UiIcon
import com.vultisig.wallet.ui.components.UiSpacer
import com.vultisig.wallet.ui.components.VsOverviewToken
import com.vultisig.wallet.ui.components.banners.Banner
import com.vultisig.wallet.ui.components.banners.BannerVariant
import com.vultisig.wallet.ui.components.buttons.VsButton
import com.vultisig.wallet.ui.components.dapp.DappRequestBanner
import com.vultisig.wallet.ui.components.hero.HeroContent
import com.vultisig.wallet.ui.components.hero.TransactionHero
import com.vultisig.wallet.ui.components.library.form.FormCard
import com.vultisig.wallet.ui.components.library.form.FormDetails
import com.vultisig.wallet.ui.components.topbar.VsTopAppBar
import com.vultisig.wallet.ui.components.v2.scaffold.V2Scaffold
import com.vultisig.wallet.ui.models.deposit.DepositTransactionUiModel
import com.vultisig.wallet.ui.models.keysign.TransactionTypeUiModel
import com.vultisig.wallet.ui.models.sign.SignMessageTransactionUiModel
import com.vultisig.wallet.ui.models.swap.SwapTransactionUiModel
import com.vultisig.wallet.ui.models.transaction.TransactionDetailsUiModel
import com.vultisig.wallet.ui.theme.Theme

@Composable
internal fun TransactionDoneView(
    transactionHash: String,
    approveTransactionHash: String,
    transactionLink: String,
    approveTransactionLink: String,
    onComplete: () -> Unit,
    onBack: () -> Unit,
    onUriClick: (String) -> Unit,
    transactionTypeUiModel: TransactionTypeUiModel?,
    showToolbar: Boolean,
    dappMetadata: DAppMetadata? = null,
) {
    BackHandler(onBack = onBack)

    // #4974: on the completed-transaction screen the signature is already on chain, so the
    // pre-signing "Unverified function" warning hero is wrong. Drop it to the plain function-name
    // title and surface the caution as the Figma caution box (amber banner) pinned at the bottom.
    val isUnverifiedFunction =
        (transactionTypeUiModel as? TransactionTypeUiModel.Send)?.tx?.heroContent ==
            HeroContent.Unverified

    val limitCancelPair =
        (transactionTypeUiModel as? TransactionTypeUiModel.Deposit)
            ?.depositTransactionUiModel
            ?.limitCancelPair

    V2Scaffold(
        applyDefaultPaddings = true,
        applyScaffoldPaddings = true,
        topBar = {
            if (showToolbar) {
                VsTopAppBar(title = stringResource(R.string.transaction_done_overview))
            }
        },
        content = {
            if (transactionTypeUiModel is TransactionTypeUiModel.SignMessage) {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // The send and swap done screens draw the banner inside their own scaffold; a
                    // signed message has no such scaffold, so it leads the detail here.
                    dappMetadata
                        ?.takeUnless { it.isEmpty }
                        ?.let { DappRequestBanner(metadata = it) }
                    CustomMessageDetail(transactionTypeUiModel.model, transactionHash)
                }
            } else {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    // A cancel is the one completed transaction whose success is NOT the user's
                    // answer: THORChain accepts a cancel that matches no order, so the honest
                    // headline is that the request was sent, and the order stays open until the
                    // chain says otherwise. Keyed off the memo so a co-signer reads the same thing.
                    limitCancelPair?.let { pair ->
                        LimitOrderCancelDoneHeader(pair = pair, modifier = Modifier.fillMaxWidth())
                    }

                    FormCard {
                        Column(
                            modifier = Modifier.padding(all = 12.dp).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            if (transactionTypeUiModel is TransactionTypeUiModel.Send) {
                                val transaction = transactionTypeUiModel.tx
                                TransactionHero(
                                    heroContent =
                                        transaction.heroContent.takeUnless {
                                            it == HeroContent.Unverified
                                        },
                                    functionName = transaction.functionName,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    VsOverviewToken(
                                        header =
                                            stringResource(R.string.tx_overview_screen_tx_send),
                                        valuedToken = transaction.token,
                                        shape = Theme.v2.radius.xl,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }

                            if (approveTransactionHash.isNotEmpty()) {
                                TxLinkAndHash(
                                    transactionLink = approveTransactionLink,
                                    onUriClick = onUriClick,
                                    transactionHash = approveTransactionHash,
                                    isApproved = true,
                                )
                                UiHorizontalDivider()
                            }
                            TxLinkAndHash(
                                transactionLink = transactionLink,
                                transactionHash = transactionHash,
                                onUriClick = onUriClick,
                            )

                            when (transactionTypeUiModel) {
                                is TransactionTypeUiModel.Deposit ->
                                    DepositTransactionDetail(
                                        transactionTypeUiModel.depositTransactionUiModel
                                    )

                                is TransactionTypeUiModel.Send ->
                                    TransactionDetail(transaction = transactionTypeUiModel.tx)

                                is TransactionTypeUiModel.Swap ->
                                    SwapTransactionDetail(
                                        transactionTypeUiModel.swapTransactionUiModel
                                    )

                                else -> Unit
                            }
                        }
                    }
                }
            }
        },
        bottomBar = {
            Column {
                if (isUnverifiedFunction) {
                    Banner(
                        text = stringResource(R.string.dapp_unverified_function_done_caution),
                        variant = BannerVariant.Warning,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    )
                }
                VsButton(
                    label = stringResource(R.string.transaction_done_complete),
                    onClick = onComplete,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp),
                )
            }
        },
    )
}

@Composable
private fun TxLinkAndHash(
    transactionLink: String,
    onUriClick: (String) -> Unit,
    transactionHash: String,
    isApproved: Boolean = false,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text =
                stringResource(
                    if (isApproved) R.string.transaction_done_form_approve
                    else R.string.transaction_done_form_title
                ),
            color = Theme.v2.colors.text.primary,
            style = Theme.brockmann.headings.subtitle,
        )

        CopyIcon(textToCopy = transactionLink.ifEmpty { transactionHash })

        if (transactionLink.isNotEmpty()) {
            UiIcon(
                drawableResId = R.drawable.ic_link,
                size = 20.dp,
                onClick = { onUriClick(transactionLink) },
            )
        }
    }
    Text(
        text = transactionHash,
        color = Theme.v2.colors.text.primary,
        style = Theme.brockmann.body.s.medium,
    )
}

@Composable
private fun DepositTransactionDetail(depositTransaction: DepositTransactionUiModel?) {
    if (depositTransaction != null) {
        AddressField(
            title = stringResource(R.string.verify_transaction_from_title),
            address = depositTransaction.srcAddress,
        )

        OtherField(
            title = stringResource(R.string.deposit_screen_amount_title),
            value = depositTransaction.token.value,
        )

        AddressField(
            title = stringResource(R.string.verify_deposit_memo_title),
            address = depositTransaction.memo,
        )

        if (depositTransaction.dstAddress.isNotBlank()) {
            AddressField(
                // A cancel's destination is THORChain's inbound vault, not a node — and the Verify
                // screen it follows already calls it "To", so the two would otherwise disagree
                // about the same address.
                title =
                    stringResource(
                        if (depositTransaction.limitCancelPair != null) {
                            R.string.verify_transaction_to_title
                        } else {
                            R.string.verify_deposit_node_address_title
                        }
                    ),
                address = depositTransaction.dstAddress,
            )
        }

        OtherField(
            title = stringResource(R.string.verify_deposit_gas_title),
            value = depositTransaction.networkFeeTokenValue,
        )
    }
}

@Composable
private fun SwapTransactionDetail(swapTransaction: SwapTransactionUiModel) {
    UiHorizontalDivider()

    OtherField(
        title = stringResource(R.string.swap_form_from_title),
        value = "${swapTransaction.src.value} ${swapTransaction.src.token.ticker}",
    )

    OtherField(
        title = stringResource(R.string.swap_form_dst_token_title),
        value = "${swapTransaction.dst.value} ${swapTransaction.dst.token.ticker}",
    )

    if (swapTransaction.provider.isNotEmpty()) {
        OtherField(title = stringResource(R.string.swap_screen_provider_title)) {
            SwapProviderLabel(
                provider = swapTransaction.providerLabel.ifBlank { swapTransaction.provider }
            )
        }
    }

    // Mirror the verify screen (#5358): hide the Swap Fee row for a SwapKit UTXO deposit whose cost
    // is already the Network Fee, and show "included in quoted rate" (with the percent in the title
    // when known) for 1inch, which bakes the affiliate fee into the quoted amount. Rendering
    // providerFee.fiatValue unconditionally would re-introduce the double-counted fee this PR
    // removes on verify.
    if (!swapTransaction.swapFeeHidden) {
        OtherField(
            title =
                swapTransaction.swapFeePercent?.let {
                    stringResource(R.string.swap_form_estimated_fees_with_percent_title, it)
                } ?: stringResource(R.string.swap_form_estimated_fees_title),
            value =
                if (swapTransaction.swapFeeIncludedInRate)
                    stringResource(R.string.swap_form_estimated_fees_included_in_rate)
                else swapTransaction.providerFee.fiatValue,
        )
    }

    OtherField(
        title = stringResource(R.string.verify_transaction_network_fee),
        value = swapTransaction.networkFeeFormatted,
    )

    OtherField(
        title = stringResource(R.string.verify_swap_screen_total_fees),
        value = swapTransaction.totalFee,
    )
}

@Composable
private fun TransactionDetail(transaction: TransactionDetailsUiModel?) {
    if (transaction != null) {

        if (transaction.dstAddress.isNotBlank()) {
            UiHorizontalDivider()
            AddressField(
                title = stringResource(R.string.verify_transaction_to_title),
                address = transaction.dstAddress,
            )
        }

        if (!transaction.memo.isNullOrEmpty()) {
            OtherField(
                title = stringResource(R.string.verify_transaction_memo_title),
                value = transaction.memo,
            )
        }

        // OtherField draws its own bottom divider — don't add another or it doubles up (and
        // orphans when memo is null).
        if (transaction.functionSignature != null) {
            OtherField(
                title = stringResource(R.string.verify_transaction_function_signature_title),
                value = transaction.functionSignature,
            )
        }
        if (transaction.functionInputs != null) {
            OtherField(
                title = stringResource(R.string.verify_transaction_function_inputs_title),
                value = transaction.functionInputs,
            )
        }

        // Native amount + fiat — suppressed for EVM contract calls because the function name
        // above is the action and the native value is typically zero.
        if (transaction.functionName == null) {
            OtherField(
                title = stringResource(R.string.verify_transaction_amount_title),
                value = transaction.token.value,
            )

            OtherField(
                title = stringResource(R.string.verify_transaction_value),
                value = transaction.token.fiatValue,
            )
        }

        FormDetails(
            modifier = Modifier.padding(vertical = 12.dp).fillMaxWidth(),
            title =
                buildAnnotatedString {
                    withStyle(
                        style =
                            SpanStyle(
                                color = Theme.v2.colors.text.tertiary,
                                fontSize = 14.sp,
                                fontFamily = Theme.brockmann.body.s.medium.fontFamily,
                                fontWeight = Theme.brockmann.body.s.medium.fontWeight,
                            )
                    ) {
                        append(stringResource(R.string.verify_transaction_network_fee))
                    }
                },
            value =
                buildAnnotatedString {
                    withStyle(
                        style =
                            SpanStyle(
                                color = Theme.v2.colors.text.primary,
                                fontSize = 14.sp,
                                fontFamily = Theme.brockmann.body.s.medium.fontFamily,
                                fontWeight = Theme.brockmann.body.s.medium.fontWeight,
                            )
                    ) {
                        append(transaction.networkFeeTokenValue)
                    }
                    withStyle(
                        style =
                            SpanStyle(
                                color = Theme.v2.colors.text.tertiary,
                                fontSize = 14.sp,
                                fontFamily = Theme.brockmann.body.s.medium.fontFamily,
                                fontWeight = Theme.brockmann.body.s.medium.fontWeight,
                            )
                    ) {
                        append(" (~${transaction.networkFeeFiatValue})")
                    }
                },
        )
    }
}

@Composable
private fun AddressField(title: String, address: String, divider: Boolean = true) {
    Column {
        Text(
            text = title,
            color = Theme.v2.colors.text.tertiary,
            style = Theme.brockmann.headings.subtitle,
        )

        UiSpacer(size = 16.dp)

        Text(
            text = address,
            style = Theme.brockmann.body.s.medium,
            color = Theme.v2.colors.text.primary,
        )

        if (divider) {
            UiSpacer(size = 12.dp)

            UiHorizontalDivider()
        }
    }
}

@Composable
private fun OtherField(title: String, value: String, divider: Boolean = true) {
    OtherField(title = title, divider = divider) {
        Text(
            text = value,
            textAlign = TextAlign.End,
            color = Theme.v2.colors.text.primary,
            style = Theme.brockmann.body.s.medium,
        )
    }
}

@Composable
private fun OtherField(title: String, divider: Boolean = true, value: @Composable () -> Unit) {
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(vertical = 12.dp),
        ) {
            Text(
                text = title,
                color = Theme.v2.colors.text.tertiary,
                style = Theme.brockmann.body.s.medium,
            )

            UiSpacer(weight = 1f)
            UiSpacer(size = 8.dp)

            value()
        }

        if (divider) {
            UiHorizontalDivider()
        }
    }
}

@Composable
private fun CustomMessageDetail(signMessage: SignMessageTransactionUiModel?, signature: String) {
    if (signMessage == null) return

    SignMessageCard(
        title = stringResource(R.string.verify_sign_message_signing_method),
        value = signMessage.method,
    )

    signMessage.envelopeText?.let {
        SignMessageCard(
            title = stringResource(R.string.verify_sign_message_decoded_message),
            value = it,
        )
    }

    SignMessageCard(
        title = stringResource(R.string.verify_sign_message_message_sign),
        value = signMessage.displayMessage,
    )

    SignMessageCard(
        title = stringResource(R.string.verify_sign_message_message_field_signature),
        value = signature,
        valueColor = Theme.v2.colors.primary.accent4,
    )
}

@Preview
@Composable
private fun TransactionDoneViewPreview() {
    TransactionDoneView(
        showToolbar = true,
        transactionHash = "0x1234567890",
        approveTransactionHash = "0x1234567890",
        transactionLink = "",
        approveTransactionLink = "",
        onComplete = {},
        onUriClick = {},
        onBack = {},
        transactionTypeUiModel =
            TransactionTypeUiModel.Send(
                TransactionDetailsUiModel(
                    srcAddress = "0x1234567890",
                    dstAddress = "0x1234567890",
                    memo = "some memo",
                )
            ),
    )
}

/**
 * The completed-cancel headline, mirroring the desktop/iOS wording.
 *
 * "sent", never "complete": a cancel that addresses the wrong ratio bucket is accepted by the
 * chain, costs a fee, and closes nothing. Saying the order is cancelled here would be the exact
 * false success this feature exists to prevent — only THORChain's own account of the closure, read
 * by the tracker, promotes the order to Cancelled.
 */
@Composable
private fun LimitOrderCancelDoneHeader(pair: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text =
                buildAnnotatedString {
                    withStyle(SpanStyle(color = Theme.v2.colors.text.primary)) {
                        append(stringResource(R.string.limit_order_cancel_done_title))
                        append(" ")
                    }
                    withStyle(SpanStyle(color = Theme.v2.colors.primary.accent4)) {
                        append(stringResource(R.string.limit_order_cancel_done_title_highlight))
                    }
                },
            style = Theme.brockmann.headings.title2,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.limit_order_cancel_done_detail),
            style = Theme.brockmann.supplementary.footnote,
            color = Theme.v2.colors.text.tertiary,
            textAlign = TextAlign.Center,
        )
        FormCard {
            Column(
                modifier = Modifier.padding(all = 16.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.verify_limit_order_cancel_title),
                    style = Theme.brockmann.headings.subtitle,
                    color = Theme.v2.colors.text.primary,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = pair,
                    style = Theme.brockmann.supplementary.footnote,
                    color = Theme.v2.colors.text.tertiary,
                )
            }
        }
    }
}
