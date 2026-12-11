package com.vultisig.wallet.ui.screens.send

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.vultisig.wallet.R
import com.vultisig.wallet.data.models.Coins
import com.vultisig.wallet.data.models.getCoinLogo
import com.vultisig.wallet.data.models.groupedLimit
import com.vultisig.wallet.data.models.isLayer2
import com.vultisig.wallet.data.models.logo
import com.vultisig.wallet.data.models.monoToneLogo
import com.vultisig.wallet.data.models.payload.DAppMetadata
import com.vultisig.wallet.data.securityscanner.SecurityRiskLevel
import com.vultisig.wallet.ui.components.SignRippleDisplayView
import com.vultisig.wallet.ui.components.SignSolanaDisplayView
import com.vultisig.wallet.ui.components.SignSubstrateDisplayView
import com.vultisig.wallet.ui.components.SignSuiDisplayView
import com.vultisig.wallet.ui.components.SignTonDisplayView
import com.vultisig.wallet.ui.components.TokenAndChainLogo
import com.vultisig.wallet.ui.components.UiAlertDialog
import com.vultisig.wallet.ui.components.UiIcon
import com.vultisig.wallet.ui.components.UiSpacer
import com.vultisig.wallet.ui.components.VerifyCardJsonDetails
import com.vultisig.wallet.ui.components.VsCheckField
import com.vultisig.wallet.ui.components.VsOverviewToken
import com.vultisig.wallet.ui.components.buttons.FastSignPairedButtons
import com.vultisig.wallet.ui.components.buttons.VsButton
import com.vultisig.wallet.ui.components.buttons.VsButtonState
import com.vultisig.wallet.ui.components.dapp.DappRequestBanner
import com.vultisig.wallet.ui.components.hero.TransactionHero
import com.vultisig.wallet.ui.components.launchBiometricPrompt
import com.vultisig.wallet.ui.components.securityscanner.SecurityScannerBadget
import com.vultisig.wallet.ui.components.securityscanner.SecurityScannerBottomSheet
import com.vultisig.wallet.ui.components.v2.scaffold.V2Scaffold
import com.vultisig.wallet.ui.models.keysign.sanitizeDisplayString
import com.vultisig.wallet.ui.models.swap.ValuedToken
import com.vultisig.wallet.ui.models.transaction.CosmosTransfersRow
import com.vultisig.wallet.ui.models.transaction.CosmosTransfersUiModel
import com.vultisig.wallet.ui.models.transaction.TransactionDetailsUiModel
import com.vultisig.wallet.ui.models.transaction.TransactionScanStatus
import com.vultisig.wallet.ui.models.transaction.VerifyTransactionUiModel
import com.vultisig.wallet.ui.models.transaction.VerifyTransactionViewModel
import com.vultisig.wallet.ui.models.transaction.rows
import com.vultisig.wallet.ui.screens.swap.VerifyCardDetails
import com.vultisig.wallet.ui.screens.swap.VerifyCardDivider
import com.vultisig.wallet.ui.screens.verify.VerifyAccountCards
import com.vultisig.wallet.ui.screens.verify.VerifyAmountHero
import com.vultisig.wallet.ui.screens.verify.VerifyOverviewSheet
import com.vultisig.wallet.ui.screens.verify.VerifyPresentation
import com.vultisig.wallet.ui.theme.Theme
import com.vultisig.wallet.ui.utils.asString

@Composable
internal fun VerifySendScreen(viewModel: VerifyTransactionViewModel = hiltViewModel()) {
    val state = viewModel.uiState.collectAsState().value
    val context = LocalContext.current
    val promptTitle = stringResource(R.string.biometry_keysign_login_button)

    val errorText = state.errorText
    if (errorText != null) {
        UiAlertDialog(
            title = stringResource(id = R.string.dialog_default_error_title),
            text = errorText.asString(),
            onDismiss = viewModel::dismissError,
        )
    }
    val authorize: () -> Unit =
        remember(context, promptTitle, viewModel) {
            {
                context.launchBiometricPrompt(
                    promptTitle = promptTitle,
                    onAuthorizationSuccess = viewModel::authFastSign,
                )
            }
        }

    LaunchedEffect(Unit) {
        viewModel.fastSignFlow.collect { shouldShowPrompt ->
            if (shouldShowPrompt) {
                authorize()
            }
        }
    }

    VerifySendSheet(
        state = state,
        onDismissRequest = viewModel::back,
        onConsentAddress = viewModel::checkConsentAddress,
        onConsentAmount = viewModel::checkConsentAmount,
        onConsentDappTransaction = viewModel::checkConsentDappTransaction,
        onConsentIssuer = viewModel::checkConsentIssuer,
        onConsentLimit = viewModel::checkConsentLimit,
        onConfirm = viewModel::joinKeySign,
        onFastSignClick = viewModel::fastSign,
        onConfirmScanning = viewModel::onConfirmScanning,
        onDismissScanning = viewModel::dismissScanningWarning,
        onScanMarkClick = viewModel::openScanResult,
    )
}

/**
 * The initiator's review, as a sheet over the send form: the details scroll, the consents and the
 * sign buttons stay put beneath them.
 */
@Composable
internal fun VerifySendSheet(
    state: VerifyTransactionUiModel,
    onDismissRequest: () -> Unit,
    onFastSignClick: () -> Unit,
    onConfirm: () -> Unit,
    onConsentAddress: (Boolean) -> Unit = {},
    onConsentAmount: (Boolean) -> Unit = {},
    onConsentDappTransaction: (Boolean) -> Unit = {},
    onConsentIssuer: (Boolean) -> Unit = {},
    onConsentLimit: (Boolean) -> Unit = {},
    onConfirmScanning: () -> Unit = {},
    onDismissScanning: () -> Unit = {},
    onScanMarkClick: () -> Unit = {},
    initiallyExpandedDetails: Boolean = false,
) {
    VerifyOverviewSheet(
        title = stringResource(state.transaction.overviewTitleRes),
        scanStatus = state.txScanStatus,
        showScanningWarning = state.showScanningWarning,
        onDismissRequest = onDismissRequest,
        onContinueAnyway = onConfirmScanning,
        onDismissWarning = onDismissScanning,
        onScanMarkClick = onScanMarkClick,
        isContinueAnywayEnabled = state.hasAllConsents,
        footer = {
            VerifySendConsents(
                state = state,
                onConsentAddress = onConsentAddress,
                onConsentAmount = onConsentAmount,
                onConsentDappTransaction = onConsentDappTransaction,
                onConsentIssuer = onConsentIssuer,
                onConsentLimit = onConsentLimit,
                modifier = Modifier.fillMaxWidth(),
            )

            UiSpacer(20.dp)

            VerifySendActions(
                state = state,
                isConsentsEnabled = true,
                confirmTitle = stringResource(R.string.keysign_sign_transaction),
                onConfirm = onConfirm,
                onFastSignClick = onFastSignClick,
            )
        },
    ) {
        VerifySendDetails(
            state = state,
            presentation = VerifyPresentation.Sheet,
            initiallyExpandedDetails = initiallyExpandedDetails,
        )
    }
}

/**
 * The review as a full screen: what a co-signer sees on joining, where there is no form to float
 * over. The initiator's sheet is [VerifySendSheet].
 */
@Composable
internal fun VerifySendScreen(
    state: VerifyTransactionUiModel,
    hasToolbar: Boolean = false,
    isConsentsEnabled: Boolean,
    confirmTitle: String,
    onFastSignClick: () -> Unit,
    onConfirm: () -> Unit,
    dappMetadata: DAppMetadata? = null,
    onConsentAddress: (Boolean) -> Unit = {},
    onConsentAmount: (Boolean) -> Unit = {},
    onConsentDappTransaction: (Boolean) -> Unit = {},
    onConsentIssuer: (Boolean) -> Unit = {},
    onConsentLimit: (Boolean) -> Unit = {},
    onBackClick: () -> Unit = {},
    onConfirmScanning: () -> Unit = {},
    onDismissScanning: () -> Unit = {},
    /**
     * Opens the Transaction Details disclosure on first composition. Only the debug-only
     * [com.vultisig.wallet.debug.PreviewActivity] passes `true` so the PR screenshots can capture
     * the expanded rich-row layout without simulating a touch event; production paths keep the
     * default `false` so the user still has to tap the expander.
     */
    initiallyExpandedDetails: Boolean = false,
) {
    if (state.showScanningWarning && state.txScanStatus is TransactionScanStatus.Scanned) {
        SecurityScannerBottomSheet(
            securityScannerModel = state.txScanStatus.result,
            onContinueAnyway = onConfirmScanning,
            onDismissRequest = onDismissScanning,
        )
    }

    V2Scaffold(
        title = stringResource(state.transaction.overviewTitleRes).takeIf { hasToolbar },
        onBackClick = onBackClick.takeIf { hasToolbar },
        bottomBar = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
            ) {
                VerifySendActions(
                    state = state,
                    isConsentsEnabled = isConsentsEnabled,
                    confirmTitle = confirmTitle,
                    onConfirm = onConfirm,
                    onFastSignClick = onFastSignClick,
                )
            }
        },
        content = {
            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            ) {
                VerifySendDetails(
                    state = state,
                    presentation = VerifyPresentation.Screen,
                    dappMetadata = dappMetadata,
                    initiallyExpandedDetails = initiallyExpandedDetails,
                )

                if (isConsentsEnabled) {
                    VerifySendConsents(
                        state = state,
                        onConsentAddress = onConsentAddress,
                        onConsentAmount = onConsentAmount,
                        onConsentDappTransaction = onConsentDappTransaction,
                        onConsentIssuer = onConsentIssuer,
                        onConsentLimit = onConsentLimit,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
    )
}

// Universal Router decodes to the raw `execute` selector; call the review a swap so users see
// intent, not router plumbing.
private val TransactionDetailsUiModel.overviewTitleRes: Int
    get() =
        if (isUniversalRouterSwap) R.string.verify_swap_swap_overview
        else R.string.verify_send_send_overview

@Composable
private fun VerifySendActions(
    state: VerifyTransactionUiModel,
    isConsentsEnabled: Boolean,
    confirmTitle: String,
    onConfirm: () -> Unit,
    onFastSignClick: () -> Unit,
) {
    val buttonState =
        if (isConsentsEnabled && !state.hasAllConsents) VsButtonState.Disabled
        else VsButtonState.Enabled

    if (state.hasFastSign) {
        FastSignPairedButtons(
            onFastSignClick = onFastSignClick,
            onPairedSignClick = onConfirm,
            state = buttonState,
        )
    } else {
        VsButton(
            label = confirmTitle,
            state = buttonState,
            onClick = onConfirm,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun VerifySendConsents(
    state: VerifyTransactionUiModel,
    onConsentAddress: (Boolean) -> Unit,
    onConsentAmount: (Boolean) -> Unit,
    onConsentDappTransaction: (Boolean) -> Unit,
    onConsentIssuer: (Boolean) -> Unit,
    onConsentLimit: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        if (state.transaction.requiresDappConsent) {
            // A dApp XRPL tx, a Substrate dApp call that is not a transfer, or a
            // signDirect body with no readable transfer has no native recipient/amount
            // to attest to, so show a single "reviewed
            // the details" consent instead of the address/amount pair, which would
            // ask the co-signer to confirm values that aren't what's being signed.
            // Checked before isRippleTrustSet: a dApp TrustSet still carries
            // signRipple, and hasAllConsents gates on requiresDappConsent first, so
            // the checkbox it requires must be the one rendered here too.
            VsCheckField(
                title = stringResource(R.string.verify_transaction_consent_dapp_transaction),
                isChecked = state.consentDappTransaction,
                onCheckedChange = onConsentDappTransaction,
            )
        } else if (state.transaction.isRippleTrustSet) {
            VsCheckField(
                title = stringResource(R.string.ripple_trust_line_issuer_check),
                isChecked = state.consentIssuer,
                onCheckedChange = onConsentIssuer,
            )

            VsCheckField(
                title = stringResource(R.string.ripple_trust_line_limit_check),
                isChecked = state.consentLimit,
                onCheckedChange = onConsentLimit,
            )
        } else {
            VsCheckField(
                title = stringResource(R.string.verify_transaction_consent_address),
                isChecked = state.consentAddress,
                onCheckedChange = onConsentAddress,
            )

            VsCheckField(
                title = stringResource(R.string.verify_transaction_consent_amount),
                isChecked = state.consentAmount,
                onCheckedChange = onConsentAmount,
            )
        }
    }
}

/**
 * Everything the transaction is, in the order the reader checks it: the hero, the parties, the
 * decoded payload, the network and the fee. Shared by the sheet and the full screen, which differ
 * only in chrome — see [VerifyPresentation].
 */
@Composable
private fun VerifySendDetails(
    state: VerifyTransactionUiModel,
    presentation: VerifyPresentation,
    dappMetadata: DAppMetadata? = null,
    initiallyExpandedDetails: Boolean = false,
) {
    val tx = state.transaction
    val inSheet = presentation == VerifyPresentation.Sheet

    dappMetadata?.takeUnless { it.isEmpty }?.let { DappRequestBanner(metadata = it) }

    // The sheet carries the scan verdict on the control beside its title instead.
    if (!inSheet) {
        SecurityScannerBadget(state.txScanStatus)
    }

    // Success border ties the card to the scanner badge above when the scan came back
    // benign.
    val isScannedBenign =
        (state.txScanStatus as? TransactionScanStatus.Scanned)?.result?.let { r ->
            r.isSecure &&
                (r.riskLevel == SecurityRiskLevel.NONE || r.riskLevel == SecurityRiskLevel.LOW)
        } == true

    val cardShape = Theme.v2.radius.xl
    val cardModifier =
        if (inSheet) {
            Modifier.fillMaxWidth()
        } else {
            Modifier.background(color = Theme.v2.colors.backgrounds.secondary, shape = cardShape)
                .let {
                    if (isScannedBenign) {
                        it.border(
                            width = 1.dp,
                            color = Theme.v2.colors.alerts.success,
                            shape = cardShape,
                        )
                    } else {
                        it
                    }
                }
                .padding(all = 24.dp)
        }

    // The sheet lists its rows without rules between them; the full screen keeps them. The one
    // rule the sheet does keep is the direct one below, which sets the network fee apart.
    val rowDivider: @Composable () -> Unit = {
        if (!inSheet) {
            VerifyCardDivider(0.dp)
        }
    }

    Column(modifier = cardModifier) {
        if (!inSheet) {
            UiSpacer(12.dp)
        }

        // Universal Router decodes to the raw `execute` selector; show "Swap" so users
        // see intent, not router plumbing.
        val heroTitle =
            if (tx.isUniversalRouterSwap) {
                stringResource(R.string.decoded_function_swap_title)
            } else {
                tx.functionName
            }
        TransactionHero(
            heroContent = tx.heroContent,
            functionName = heroTitle,
            modifier = Modifier.fillMaxWidth(),
            // Verify leads with the verb, so it sits against the card's left edge with
            // the rows below it. Done keeps the centred default, and so does the sheet, whose
            // hero is centred like everything else in it.
            verbAlignment = if (inSheet) Alignment.CenterHorizontally else Alignment.Start,
        ) {
            val rippleDapp = tx.signRipple
            if (rippleDapp != null) {
                // A dApp XRPL transaction has no native send amount (`toAmount` is 0),
                // so a "You're sending 0 XRP" hero would be misleading. Show the
                // operation type instead; the decoded Selling / Buying / Issuer terms
                // render in the summary card below.
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.ripple_dapp_transaction),
                        style = Theme.brockmann.supplementary.captionSmall,
                        color = Theme.v2.colors.text.tertiary,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                    UiSpacer(12.dp)
                    Text(
                        text =
                            rippleDapp.transactionType
                                ?: stringResource(R.string.ripple_dapp_transaction),
                        style = Theme.brockmann.headings.title2,
                        color = Theme.v2.colors.text.primary,
                        textAlign = TextAlign.Center,
                    )
                }
            } else if (tx.signSubstrate != null && tx.signSubstrate.transfer == null) {
                // A Substrate dApp call that is not a Balances transfer moves no
                // reviewable amount, so name the call instead of showing "0 DOT"; the
                // signer payload card below carries the bytes.
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text =
                            stringResource(
                                R.string.substrate_dapp_transaction,
                                tx.token.token.chain.displayName,
                            ),
                        style = Theme.brockmann.supplementary.captionSmall,
                        color = Theme.v2.colors.text.tertiary,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                    UiSpacer(12.dp)
                    Text(
                        text =
                            tx.signSubstrate.callIndex?.let {
                                stringResource(R.string.substrate_call_index, it)
                            }
                                ?: stringResource(
                                    R.string.substrate_dapp_transaction,
                                    tx.token.token.chain.displayName,
                                ),
                        style = Theme.brockmann.headings.title2,
                        color = Theme.v2.colors.text.primary,
                        textAlign = TextAlign.Center,
                    )
                }
            } else if (tx.isUnverifiedCosmosSign) {
                // A signDirect / signAmino request that is not a plain bank send (contract
                // call, vote, multi-message) has no amount read out of the signed content, so
                // name it instead of showing "0 ATOM"; the Direct Sign / Amino Sign card below
                // carries the signed content.
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text =
                            stringResource(
                                if (tx.signAmino.isNullOrBlank()) R.string.amino_direct
                                else R.string.amino_sign
                            ),
                        style = Theme.brockmann.supplementary.captionSmall,
                        color = Theme.v2.colors.text.tertiary,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                    UiSpacer(12.dp)
                    Text(
                        text =
                            stringResource(
                                R.string.cosmos_sign_direct_transaction,
                                tx.token.token.chain.displayName,
                            ),
                        style = Theme.brockmann.headings.title2,
                        color = Theme.v2.colors.text.primary,
                        textAlign = TextAlign.Center,
                    )
                }
            } else if (tx.isUnverifiedSuiSign) {
                // No amount could be read out of the signed PTB, so name the transaction instead
                // of showing "0 SUI"; the Sui card below carries the signed content.
                Text(
                    text =
                        stringResource(
                            R.string.cosmos_sign_direct_transaction,
                            tx.token.token.chain.displayName,
                        ),
                    style = Theme.brockmann.headings.title2,
                    color = Theme.v2.colors.text.primary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else if (tx.isRippleTrustSet) {

                Text(
                    text =
                        tx.rippleTrustSet?.ticker?.let {
                            stringResource(R.string.ripple_trust_line_hero_title, it)
                        } ?: stringResource(R.string.ripple_trust_line_title),
                    style = Theme.brockmann.headings.title2,
                    color = Theme.v2.colors.text.primary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else if (inSheet) {
                VerifyAmountHero(
                    header = stringResource(tx.headerTitleRes ?: R.string.verify_deposit_sending),
                    valuedToken = tx.token,
                )
            } else {
                VsOverviewToken(
                    header = stringResource(tx.headerTitleRes ?: R.string.verify_deposit_sending),
                    valuedToken = tx.token,
                    shape = RoundedCornerShape(0.dp),
                    modifier = Modifier.fillMaxWidth(),
                    withContainer = false,
                )
            }
        }

        UiSpacer(if (inSheet) 20.dp else 12.dp)

        if (!inSheet) {
            VerifyCardDivider(8.dp)
        }

        // The parties. A plain send draws them as the sheet's stacked cards; anything with a
        // decoded payload keeps the row form, where the extra terms have somewhere to go.
        val toDstLabel =
            tx.dstVaultName ?: tx.dstAddressBookTitle ?: tx.dstContractLabel ?: tx.dstLabel
        val isPlainSend =
            tx.signRipple == null &&
                tx.signSubstrate == null &&
                !tx.isRippleTrustSet &&
                !tx.isUnverifiedCosmosSign &&
                !tx.isUnverifiedSuiSign
        if (inSheet && isPlainSend) {
            VerifyAccountCards(
                fromName = tx.srcVaultName,
                fromAddress = tx.srcAddress,
                toName = toDstLabel,
                toAddress = tx.dstAddress.takeIf { it.isNotBlank() },
            )

            UiSpacer(8.dp)
        } else {
            VerifyCardDetails(
                title = stringResource(R.string.verify_transaction_from_title),
                subtitle = tx.srcVaultName ?: tx.srcAddress,
                bracketValue = tx.srcVaultName?.let { tx.srcAddress },
            )
        }

        // For a dApp XRPL tx the native `To` comes from the wire `toAddress`, which is
        // not the value being signed — the real recipient (if any) lives in the raw
        // JSON `Destination` and is rendered by SignRippleDisplayView below. Showing
        // the
        // wire address here would let a relay display a trusted label/vault while the
        // signed JSON sends elsewhere, so suppress the native To row for signRipple.
        // A Substrate dApp call has a To row only when the call bytes decode to a
        // Balances transfer, in which case `dstAddress` is that decoded recipient.
        if (tx.isRippleTrustSet) {
            // Values come from the token id and the signed amount, never from the
            // relayed wire fields.
            val trustSet = tx.rippleTrustSet
            rowDivider()
            if (trustSet != null) {
                VerifyCardDetails(
                    title = stringResource(R.string.ripple_field_issuer),
                    subtitle = trustSet.issuer,
                )

                rowDivider()
                VerifyCardDetails(
                    title = stringResource(R.string.ripple_trust_line_currency),
                    subtitle = trustSet.ticker,
                )

                rowDivider()
                VerifyCardDetails(
                    title = stringResource(R.string.ripple_trust_line_limit),
                    subtitle = "${trustSet.groupedLimit} ${trustSet.ticker}",
                )
            } else {
                VerifyCardDetails(
                    title = stringResource(R.string.ripple_trust_line_unreviewable),
                    subtitle = stringResource(R.string.ripple_trust_line_unreviewable_value),
                    showAllContent = true,
                    subtitleColor = Theme.v2.colors.alerts.error,
                )
            }
        } else if (
            !tx.requiresDappConsent && !(inSheet && isPlainSend) && tx.dstAddress.isNotBlank()
        ) {
            rowDivider()

            VerifyCardDetails(
                title = stringResource(R.string.verify_transaction_to_title),
                subtitle = toDstLabel ?: tx.dstAddress,
                bracketValue = toDstLabel?.let { tx.dstAddress },
            )
        }

        tx.cosmosTransfers?.let { CosmosTransfersRows(transfers = it, rowDivider = rowDivider) }

        // A memo that merely echoes the destination tag is signed as tag-only, so it is
        // not shown as a separate Memo row (it appears in the Destination Tag row
        // below).
        if (!tx.memo.isNullOrBlank() && tx.memo != tx.destinationTag) {
            rowDivider()

            VerifyCardDetails(
                title = stringResource(R.string.verify_transaction_memo_title),
                subtitle = tx.memo,
            )
        }

        if (!tx.destinationTag.isNullOrBlank()) {
            rowDivider()

            VerifyCardDetails(
                title = stringResource(R.string.send_form_destination_tag),
                subtitle = tx.destinationTag,
            )
        }

        if (tx.emptiesSenderAccount) {
            rowDivider()

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            ) {
                UiIcon(
                    drawableResId = R.drawable.ic_triangle_alert,
                    tint = Theme.v2.colors.alerts.warning,
                    size = 16.dp,
                )
                Text(
                    text =
                        stringResource(
                            R.string.verify_transaction_allow_death_warning,
                            tx.token.token.ticker,
                        ),
                    style = Theme.brockmann.body.s.medium,
                    color = Theme.v2.colors.alerts.warning,
                )
            }
        }
        tx.signAmino
            ?.takeIf { it.isNotBlank() }
            ?.let {
                rowDivider()

                VerifyCardJsonDetails(title = stringResource(R.string.amino_sign), subtitle = it)
            }

        tx.signDirect
            ?.takeIf { it.isNotBlank() }
            ?.let {
                rowDivider()

                VerifyCardJsonDetails(title = stringResource(R.string.amino_direct), subtitle = it)
            }
        tx.signSolana
            .takeIf { it.isNotEmpty() }
            ?.let {
                rowDivider()

                SignSolanaDisplayView(
                    rawTransactions = it,
                    initiallyExpanded = initiallyExpandedDetails,
                )
            }

        tx.signSui
            ?.takeIf { it.isNotBlank() }
            ?.let {
                rowDivider()

                SignSuiDisplayView(
                    sender = tx.srcAddress,
                    unsignedTxMsg = it,
                    initiallyExpanded = initiallyExpandedDetails,
                )
            }

        tx.signRipple?.let {
            rowDivider()

            // Expanded by default: the decoded terms are the primary content for a
            // dApp XRPL tx (the hero shows no amount), mirroring the extension summary.
            SignRippleDisplayView(tx = it, initiallyExpanded = true)
        }

        tx.signSubstrate?.let {
            rowDivider()

            SignSubstrateDisplayView(tx = it, initiallyExpanded = true)
        }

        tx.tonMessages
            .takeIf { it.isNotEmpty() }
            ?.let { tonMessages ->
                rowDivider()

                SignTonDisplayView(
                    messages = tonMessages,
                    initiallyExpanded = initiallyExpandedDetails,
                )
            }

        if (tx.isUnlimitedApproval) {
            rowDivider()
            val approvalToken = tx.token.token
            val approvalTicker =
                tx.approvalTokenTicker ?: sanitizeDisplayString(approvalToken.ticker)
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            ) {
                TokenAndChainLogo(
                    tokenLogo = getCoinLogo(approvalToken.logo),
                    tokenTicker = approvalTicker,
                    chainLogo =
                        approvalToken.chain.monoToneLogo.takeIf {
                            !approvalToken.isNativeToken || approvalToken.chain.isLayer2
                        },
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.erc20_approval_title),
                        style = Theme.brockmann.body.m.medium,
                        color = Theme.v2.colors.text.primary,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        UiIcon(
                            drawableResId = R.drawable.ic_triangle_alert,
                            tint = Theme.v2.colors.alerts.warning,
                            size = 16.dp,
                        )
                        Text(
                            text =
                                stringResource(
                                    R.string.erc20_approval_unlimited_amount,
                                    approvalTicker,
                                ),
                            style = Theme.brockmann.body.s.medium,
                            color = Theme.v2.colors.alerts.warning,
                        )
                    }
                }
            }
            tx.approvalSpender?.let { spender ->
                rowDivider()
                VerifyCardDetails(
                    title = stringResource(R.string.erc20_approval_spender),
                    subtitle = spender,
                )
            }
        }

        if (tx.functionSignature != null || tx.functionInputs != null) {
            rowDivider()
            TransactionDetailsSection(
                functionSignature = tx.functionSignature,
                functionInputs = tx.functionInputs,
                decodedFunctionParams = tx.decodedFunctionParams,
                initiallyExpanded = initiallyExpandedDetails,
            )
        }

        rowDivider()

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
        ) {
            Text(
                text = stringResource(R.string.verify_deposit_network),
                style = Theme.brockmann.supplementary.footnote,
                color = Theme.v2.colors.text.tertiary,
                maxLines = 1,
            )

            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val chain = state.transaction.token.token.chain

                Image(
                    painter = painterResource(chain.logo),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )

                Text(
                    text = chain.displayName,
                    style = Theme.brockmann.body.s.medium,
                    color = Theme.v2.colors.text.primary,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
            }
        }

        VerifyCardDivider(0.dp)

        UiSpacer(12.dp)

        EstimatedNetworkFee(
            tokenGas = tx.networkFeeTokenValue,
            fiatGas = tx.networkFeeFiatValue,
            isLoading = state.isLoadingFees,
        )
    }
}

@Preview
@Composable
private fun PreviewVerifySendScreenUnlimitedApproval() {
    val uniswapV3Router = "0xE592427A0AEce92De3Edee1F18E0157C05861564"
    VerifySendScreen(
        state =
            VerifyTransactionUiModel(
                transaction =
                    TransactionDetailsUiModel(
                        token = ValuedToken(Coins.Ethereum.USDC, value = "0", fiatValue = "0"),
                        srcAddress = "0x1111111111111111111111111111111111111111",
                        // USDC token contract on Ethereum
                        dstAddress = Coins.Ethereum.USDC.contractAddress,
                        functionName = "Approve",
                        functionSignature = "approve(address,uint256)",
                        functionInputs =
                            "[\"$uniswapV3Router\"," +
                                "\"115792089237316195423570985008687907853269984665640564039457584007913129639935\"]",
                        isUnlimitedApproval = true,
                        approvalSpender = uniswapV3Router,
                        approvalTokenTicker = "USDC",
                    )
            ),
        isConsentsEnabled = true,
        confirmTitle = stringResource(R.string.keysign_sign_transaction),
        onConsentAddress = {},
        onConsentAmount = {},
        onFastSignClick = {},
        onConfirm = {},
    )
}

@Preview
@Composable
private fun PreviewVerifySendScreenAllowDeath() {
    VerifySendScreen(
        state =
            VerifyTransactionUiModel(
                transaction =
                    TransactionDetailsUiModel(
                        token =
                            ValuedToken(Coins.Bittensor.TAO, value = "1.25", fiatValue = "$412"),
                        srcAddress = "5Ej64CJQSZFsPK4byPVCZhNWiYeRXnELwYw4KYQBq6yfvaQ3",
                        dstAddress = "5DtJMgqtYZg6NyCM1KDkmgZ6nW7pKgL1fneDHQtwPjBrQuXG",
                        emptiesSenderAccount = true,
                        networkFeeTokenValue = "0.0002 TAO",
                        networkFeeFiatValue = "$0.07",
                    )
            ),
        isConsentsEnabled = true,
        confirmTitle = stringResource(R.string.keysign_sign_transaction),
        onConsentAddress = {},
        onConsentAmount = {},
        onFastSignClick = {},
        onConfirm = {},
    )
}

@Preview
@Composable
private fun PreviewVerifySendScreenWithDappBanner() {
    VerifySendScreen(
        state =
            VerifyTransactionUiModel(
                transaction =
                    TransactionDetailsUiModel(
                        srcAddress = "0x1111111111111111111111111111111111111111",
                        dstAddress = "0xa0b86991c6218b36c1d19d4a2e9eb0ce3606eb48",
                    )
            ),
        dappMetadata =
            DAppMetadata(
                name = "Uniswap",
                url = "https://app.uniswap.org/swap",
                iconUrl = "https://app.uniswap.org/favicon.ico",
            ),
        isConsentsEnabled = false,
        confirmTitle = stringResource(R.string.keysign_sign_transaction),
        onFastSignClick = {},
        onConfirm = {},
    )
}

@Preview
@Composable
private fun PreviewVerifySendScreen() {
    VerifySendScreen(
        state =
            VerifyTransactionUiModel(
                transaction =
                    TransactionDetailsUiModel(
                        srcAddress = "0x1234567890",
                        dstAddress = "0x1234567890",
                        memo = "some memo",
                        signAmino =
                            """
                            {
                               "type": "osmosis/smartaccount/add-authenticator",
                               "value": {
                                   "authenticator_type": "AllOf",
                                   "data": "W3sidHlwZSI6IlNpZ25hdHVyZVZlcmlmaWNhdGlvbiIsImNvbmZpZyI6IkF3ZTJjZEZtM1hqM0VVWEg0WTBpWDhGVTNGMElKNnV3R3F3TktsenVLSmFwIn0seyJ0eXBlIjoiQ29zbXdhc21BdXRoZW50aWNhdG9yVjEiLCJjb25maWciOiJleUpqYjI1MGNtRmpkQ0k2SUNKdmMyMXZNVEI0Y1hZNGNteHdhMlpzZVhkdE9USnJOWGRrYlhCc2VuazNhMmgwWVhOc09XTXlZekE0Y0hOdGRteDFOVFF6YXpjeU5ITjVPVFJyTnpRaUxDQWljR0Z5WVcxeklqb2dJbVY1U25OaFZ6RndaRU5KTmtscVZYZE5SRUYzVFVSQmQwMUVRV2xNUTBwNVdsaE9iR1JHT1hkYVdFcHdZakpSYVU5cFNtdFpXR3RwVEVOS01HRlhNV3hZTW5od1lsZHNNRWxxY0RkSmJWWjFXa05KTmtscVJUTk9hbU40VG5wUk0wMUVXWGROUkVGM1RVUkJkMDFFUVdsbVdEQTlJbjA9In0seyJ0eXBlIjoiQW55T2YiLCJjb25maWciOiJXM3NpZEhsd1pTSTZJazFsYzNOaFoyVkdhV3gwWlhJaUxDSmpiMjVtYVdjaU9pSmxlVXBCWkVoc2QxcFRTVFpKYVRsMll6SXhkbU15YkhwTWJrSjJZako0ZEZsWE5XaGFNbFo1VEc1WmVGbHRWakJaVkVWMVZGaE9ibFV6WkdoalJWWTBXVmRPTUZGWE1YWmtWelV3VTFjMGFXWlJQVDBpZlN4N0luUjVjR1VpT2lKTlpYTnpZV2RsUm1sc2RHVnlJaXdpWTI5dVptbG5Jam9pWlhsS1FXUkliSGRhVTBrMlNXazVkbU15TVhaak1teDZURzVDZG1JeWVIUlpWelZvV2pKV2VVeHVXWGhaYlZZd1dWUkZkVlJZVG01Vk0wSnpZVmhTVTJJelZqQmFWazR6V1ZoQ1JtVkhSbXBrUlVaMFlqTldkV1JGYkhWSmJqQTlJbjBzZXlKMGVYQmxJam9pVFdWemMyRm5aVVpwYkhSbGNpSXNJbU52Ym1acFp5STZJbVY1U2tGa1NHeDNXbE5KTmtscE9YWmpNakYyWXpKc2VreHVRblppTW5oMFdWYzFhRm95Vm5sTWJsbDRXVzFXTUZsVVJYVlVXRTV1VlROa2FHTkZWalJaVjA0d1VWY3hkbVJYTlRCVU0xWXdTVzR3UFNKOUxIc2lkSGx3WlNJNklrMWxjM05oWjJWR2FXeDBaWElpTENKamIyNW1hV2NpT2lKbGVVcEJaRWhzZDFwVFNUWkphVGwyWXpJeGRtTXliSHBNYmtKMllqSjRkRmxYTldoYU1sWjVURzVaZUZsdFZqQlpWRVYxVkZoT2JsVXpRbk5oV0ZKVFlqTldNRnBXVGpOWldFSkdaVWRHYW1SRlJuUmlNMVoxWkVVNU1XUkRTamtpZlN4N0luUjVjR1VpT2lKTlpYTnpZV2RsUm1sc2RHVnlJaXdpWTI5dVptbG5Jam9pWlhsS1FXUkliSGRhVTBrMlNXazVkbU15TVhaak1teDZURzFPZG1KdFRteGlibEo1V1ZoU2JGcEhlSEJqV0Zad1drZHNNR1ZUTlRKTlYwcHNaRWRGZUV4ck1YcGFNV1J3WkVkb2EyTnRSak5WUnpsNllWaFNjR0l5TkdsbVVUMDlJbjBzZXlKMGVYQmxJam9pVFdWemMyRm5aVVpwYkhSbGNpSXNJbU52Ym1acFp5STZJbVY1U2tGa1NHeDNXbE5KTmtscE9YWmpNakYyWXpKc2VreHVXbWhpU0U1c1pFaENlVnBYV1hWa2FrWnBXbGhTYUUxVE5VNWpNbVJVV2xoU1YxbFhlSEJhUjBZd1lqTktWRnBZVWxGamJWWnRXbGhLYkdKdFRteEpiakE5SW4xZCJ9XQ==",
                                   "sender": "osmo1qqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqxf3l5h"
                               }
                            }
                            """
                                .trimIndent(),
                    )
            ),
        isConsentsEnabled = true,
        confirmTitle = stringResource(R.string.keysign_sign_transaction),
        onConsentAddress = {},
        onConsentAmount = {},
        onFastSignClick = {},
        onConfirm = {},
    )
}

@Preview
@Composable
private fun JoinKeysignSendVerifyPreview() {
    VerifySendScreen(
        state =
            VerifyTransactionUiModel(
                transaction =
                    TransactionDetailsUiModel(
                        srcAddress = "0x1111111111111111111111111111111111111111",
                        dstAddress = "0xa0b86991c6218b36c1d19d4a2e9eb0ce3606eb48",
                    )
            ),
        isConsentsEnabled = false,
        hasToolbar = true,
        confirmTitle = stringResource(R.string.verify_swap_sign_button),
        onBackClick = {},
        onFastSignClick = {},
        onConfirm = {},
    )
}

/**
 * What a Cosmos sign request moves, read from its signed messages: every recipient, one total per
 * coin and any transfer memo. Warns first when part of the request isn't summarized, so the signed
 * content below has to be checked.
 */
@Composable
private fun CosmosTransfersRows(
    transfers: CosmosTransfersUiModel,
    rowDivider: @Composable () -> Unit,
) {
    transfers.rows().forEach { row ->
        rowDivider()

        when (row) {
            CosmosTransfersRow.PartialWarning ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                ) {
                    UiIcon(
                        drawableResId = R.drawable.ic_triangle_alert,
                        tint = Theme.v2.colors.alerts.warning,
                        size = 16.dp,
                    )
                    Text(
                        text = stringResource(R.string.cosmos_transaction_not_fully_summarized),
                        style = Theme.brockmann.body.s.medium,
                        color = Theme.v2.colors.alerts.warning,
                    )
                }
            is CosmosTransfersRow.Recipients ->
                VerifyCardDetails(
                    title = stringResource(R.string.verify_transaction_to_title),
                    subtitle = row.recipients.joinToString(separator = "\n"),
                    showAllContent = true,
                )
            is CosmosTransfersRow.Amounts ->
                VerifyCardDetails(
                    title = stringResource(R.string.verify_transaction_amount_title),
                    subtitle =
                        row.amounts
                            .map {
                                if (it.isKnownDenom) it.text
                                else
                                    stringResource(R.string.cosmos_amount_unverified_denom, it.text)
                            }
                            .joinToString(separator = "\n"),
                    showAllContent = true,
                )
            is CosmosTransfersRow.Memos ->
                VerifyCardDetails(
                    title = stringResource(R.string.verify_transaction_memo_title),
                    subtitle = row.memos.joinToString(separator = "\n"),
                    showAllContent = true,
                )
        }
    }
}
