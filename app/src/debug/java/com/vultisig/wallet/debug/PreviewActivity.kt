package com.vultisig.wallet.debug

import android.graphics.BitmapFactory
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.vultisig.wallet.R
import com.vultisig.wallet.data.api.errors.CosmosBroadcastException
import com.vultisig.wallet.data.chains.helpers.CardanoSignTx
import com.vultisig.wallet.data.blockchain.cosmos.qbtc.claim.QbtcClaimBlockedReason
import com.vultisig.wallet.data.blockchain.cosmos.qbtc.claim.QbtcClaimError
import com.vultisig.wallet.data.blockchain.cosmos.staking.CosmosStakePositionRow
import com.vultisig.wallet.data.blockchain.solana.kamino.KaminoCurator
import com.vultisig.wallet.data.blockchain.solana.kamino.KaminoRiskTier
import com.vultisig.wallet.data.blockchain.solana.kamino.KaminoVaultRegistry
import com.vultisig.wallet.data.blockchain.solana.staking.SolanaStakeState
import com.vultisig.wallet.data.models.Account
import com.vultisig.wallet.data.models.Address
import com.vultisig.wallet.data.models.Chain
import com.vultisig.wallet.data.models.Coin
import com.vultisig.wallet.data.models.Coins
import com.vultisig.wallet.data.models.CryptoConnectionType
import com.vultisig.wallet.data.models.HomeBalanceDisplay
import com.vultisig.wallet.data.models.getCoinLogo
import com.vultisig.wallet.data.models.getProviderLogo
import com.vultisig.wallet.data.models.logo
import com.vultisig.wallet.data.models.payload.BlockChainSpecific
import com.vultisig.wallet.data.models.payload.DAppMetadata
import com.vultisig.wallet.data.models.settings.AppCurrency
import com.vultisig.wallet.data.passcode.AutoLockTimeout
import com.vultisig.wallet.data.repositories.HomeDisplayRepository
import com.vultisig.wallet.data.securityscanner.SecurityRiskLevel
import com.vultisig.wallet.data.securityscanner.SecurityScannerResult
import com.vultisig.wallet.data.usecases.GenerateQrBitmap
import com.vultisig.wallet.data.usecases.MakeQrCodeBitmapShareFormat
import com.vultisig.wallet.data.usecases.QrShareField
import com.vultisig.wallet.data.usecases.QrShareInfo
import com.vultisig.wallet.data.usecases.VaultAndBalance
import com.vultisig.wallet.ui.components.BiometricUnlockAvailability
import com.vultisig.wallet.ui.components.SignMessageCard
import com.vultisig.wallet.ui.components.SignTonDisplayView
import com.vultisig.wallet.ui.components.UiIcon
import com.vultisig.wallet.ui.components.buttons.FastSignPairedButtons
import com.vultisig.wallet.ui.components.buttons.VsButton
import com.vultisig.wallet.ui.components.buttons.VsButtonVariant
import com.vultisig.wallet.ui.components.errors.ErrorState
import com.vultisig.wallet.ui.components.errors.ErrorView
import com.vultisig.wallet.ui.components.errors.ErrorViewButtonUiModel
import com.vultisig.wallet.ui.components.hero.HeroCoinAmount
import com.vultisig.wallet.ui.components.hero.HeroContent
import com.vultisig.wallet.ui.components.securityscanner.SecurityScannerBottomSheetContent
import com.vultisig.wallet.ui.components.securityscanner.SecurityScannerBottomSheetStyle
import com.vultisig.wallet.ui.components.v2.fastselection.SelectPopupUiModel
import com.vultisig.wallet.ui.components.v2.fastselection.components.ChainSelectorPickerItem
import com.vultisig.wallet.ui.components.v2.fastselection.components.SelectPopup
import com.vultisig.wallet.ui.components.v2.snackbar.rememberVsSnackbarState
import com.vultisig.wallet.ui.models.auth.BackupPasswordState
import com.vultisig.wallet.ui.models.cosmosstaking.CosmosStakingPositionsUiState
import com.vultisig.wallet.ui.models.cosmosstaking.CosmosStakingVerifyUiState
import com.vultisig.wallet.ui.models.cosmosstaking.CosmosStakingVerifyValidatorRow
import com.vultisig.wallet.ui.models.defi.LpTabUiModel
import com.vultisig.wallet.ui.models.defi.PendingLpDepositUiModel
import com.vultisig.wallet.ui.models.defi.ThorchainDefiPositionsUiModel
import com.vultisig.wallet.ui.models.deposit.DepositFormUiModel
import com.vultisig.wallet.ui.models.deposit.DepositTransactionUiModel
import com.vultisig.wallet.ui.models.deposit.VerifyDepositUiModel
import com.vultisig.wallet.ui.models.folder.CreateFolderUiModel
import com.vultisig.wallet.ui.models.governance.GovernanceUiState
import com.vultisig.wallet.ui.models.governance.ProposalStatus
import com.vultisig.wallet.ui.models.governance.ProposalUi
import com.vultisig.wallet.ui.models.governance.TallyUi
import com.vultisig.wallet.ui.models.governance.VoteOption
import com.vultisig.wallet.ui.models.keygen.ImportSeedphraseUiModel
import com.vultisig.wallet.ui.models.keygen.VaultBackupState
import com.vultisig.wallet.ui.models.keygen.VerifyPinState
import com.vultisig.wallet.ui.models.keysign.DecodedFunctionParam
import com.vultisig.wallet.ui.models.keysign.KeysignState
import com.vultisig.wallet.ui.models.keysign.TonMessageOperation
import com.vultisig.wallet.ui.models.keysign.TonMessageUiModel
import com.vultisig.wallet.ui.models.keysign.TransactionStatus
import com.vultisig.wallet.ui.models.keysign.TransactionTypeUiModel
import com.vultisig.wallet.ui.models.limitorder.LimitOrderCancelPresentation
import com.vultisig.wallet.ui.models.limitorder.LimitOrderHistoryStatus
import com.vultisig.wallet.ui.models.limitorder.LimitOrderHistoryUiModel
import com.vultisig.wallet.ui.models.passcode.AutoLockSettingUiModel
import com.vultisig.wallet.ui.models.passcode.PasscodeLockError
import com.vultisig.wallet.ui.models.passcode.PasscodeLockUiModel
import com.vultisig.wallet.ui.models.passcode.PasscodeSettingsUiModel
import com.vultisig.wallet.ui.models.peer.NetworkOption
import com.vultisig.wallet.ui.models.peer.PeerDiscoveryUiModel
import com.vultisig.wallet.ui.models.qbtc.QbtcClaimMaturingUtxoUiModel
import com.vultisig.wallet.ui.models.qbtc.QbtcClaimUiState
import com.vultisig.wallet.ui.models.qbtc.QbtcClaimUtxoUiModel
import com.vultisig.wallet.ui.models.send.AmountFraction
import com.vultisig.wallet.ui.models.send.GasSettingsUiModel
import com.vultisig.wallet.ui.models.send.SendFormUiModel
import com.vultisig.wallet.ui.models.send.SendSections
import com.vultisig.wallet.ui.models.send.SendSrc
import com.vultisig.wallet.ui.models.send.TokenBalanceUiModel
import com.vultisig.wallet.ui.models.sign.DecodedCustomMessage
import com.vultisig.wallet.ui.models.sign.SignMessageTransactionUiModel
import com.vultisig.wallet.ui.models.sign.cardanoTransactionRows
import com.vultisig.wallet.ui.models.sign.VerifySignMessageUiModel
import com.vultisig.wallet.ui.models.solanastaking.KaminoAmountUiState
import com.vultisig.wallet.ui.models.solanastaking.SolanaStakePositionRow
import com.vultisig.wallet.ui.models.solanastaking.SolanaStakingPositionsUiState
import com.vultisig.wallet.ui.models.swap.LimitExpiryOption
import com.vultisig.wallet.ui.models.swap.LimitFormSection
import com.vultisig.wallet.ui.models.swap.LimitOrderUiModel
import com.vultisig.wallet.ui.models.swap.LimitPricePreset
import com.vultisig.wallet.ui.models.swap.LimitPriceUnit
import com.vultisig.wallet.ui.models.swap.SwapFormUiModel
import com.vultisig.wallet.ui.models.swap.SwapTransactionUiModel
import com.vultisig.wallet.ui.models.swap.ValuedToken
import com.vultisig.wallet.ui.models.swap.VerifySwapUiModel
import com.vultisig.wallet.ui.models.swap.VultTierGateUiModel
import com.vultisig.wallet.ui.models.token.ChartPointUiModel
import com.vultisig.wallet.ui.models.token.ChartUiModel
import com.vultisig.wallet.ui.models.token.MarketStatsUiModel
import com.vultisig.wallet.ui.models.token.PriceExtremesUiModel
import com.vultisig.wallet.ui.models.token.TokenDetailUiModel
import com.vultisig.wallet.ui.models.token.TokenInfoUiModel
import com.vultisig.wallet.ui.models.token.TokenSelectionUiModel
import com.vultisig.wallet.ui.models.token.TokenUiModel
import com.vultisig.wallet.ui.models.transaction.CosmosAmountUiModel
import com.vultisig.wallet.ui.models.transaction.CosmosTransfersUiModel
import com.vultisig.wallet.ui.models.transaction.TransactionDetailsUiModel
import com.vultisig.wallet.ui.models.transaction.TransactionFailureExplanation
import com.vultisig.wallet.ui.models.transaction.TransactionHistoryGroupUiModel
import com.vultisig.wallet.ui.models.transaction.TransactionHistoryItemUiModel
import com.vultisig.wallet.ui.models.transaction.TransactionHistoryTab
import com.vultisig.wallet.ui.models.transaction.TransactionHistoryUiState
import com.vultisig.wallet.ui.models.transaction.TransactionScanStatus
import com.vultisig.wallet.ui.models.transaction.TransactionStatusUiModel
import com.vultisig.wallet.ui.models.transaction.VerifyTransactionUiModel
import com.vultisig.wallet.ui.models.v3.ReviewVaultDevicesUiState
import com.vultisig.wallet.ui.models.vault.AccountUiModel
import com.vultisig.wallet.ui.models.vault.ChainSelectionUiModel
import com.vultisig.wallet.ui.models.vault.ChainTokenUiModel
import com.vultisig.wallet.ui.models.vault.ChainTokensUiModel
import com.vultisig.wallet.ui.models.vault.ChainUiModel
import com.vultisig.wallet.ui.models.vault.DeviceMeta
import com.vultisig.wallet.ui.models.vault.VaultAccountsUiModel
import com.vultisig.wallet.ui.models.vault.VaultDetailUiModel
import com.vultisig.wallet.ui.models.vault.toNetworkUiModel
import com.vultisig.wallet.ui.screens.BackupPasswordScreen
import com.vultisig.wallet.ui.screens.ChainSelectionScreen
import com.vultisig.wallet.ui.screens.TokenDetailScreen
import com.vultisig.wallet.ui.screens.TokenSelectionScreen
import com.vultisig.wallet.ui.screens.TransactionDoneView
import com.vultisig.wallet.ui.screens.VaultDetailScreen
import com.vultisig.wallet.ui.screens.cosmosstaking.CosmosStakingPositionsContent
import com.vultisig.wallet.ui.screens.cosmosstaking.CosmosStakingVerifyContent
import com.vultisig.wallet.ui.screens.cosmosstaking.StakingPositionSkeleton
import com.vultisig.wallet.ui.screens.deposit.BondFormContent
import com.vultisig.wallet.ui.screens.deposit.VerifyDepositScreen
import com.vultisig.wallet.ui.screens.folder.CreateFolderScreen
import com.vultisig.wallet.ui.screens.folder.generateFakeVault
import com.vultisig.wallet.ui.screens.home.VaultAccountsScreen
import com.vultisig.wallet.ui.screens.keygen.FastVaultVerificationScreen
import com.vultisig.wallet.ui.screens.keygen.ImportSeedphraseContent
import com.vultisig.wallet.ui.screens.keygen.SelectVaultTypeScreenPreview
import com.vultisig.wallet.ui.screens.keysign.KeysignErrorScreen
import com.vultisig.wallet.ui.screens.keysign.KeysignView
import com.vultisig.wallet.ui.screens.passcode.AutoLockSettingScreen
import com.vultisig.wallet.ui.screens.passcode.PasscodeLockScreen
import com.vultisig.wallet.ui.screens.passcode.PasscodeSettingsScreen
import com.vultisig.wallet.ui.screens.peer.PeerDiscoveryScreen
import com.vultisig.wallet.ui.screens.qbtc.QbtcClaimScreen
import com.vultisig.wallet.ui.screens.qbtc.QuantumSecurityIntroScreenContent
import com.vultisig.wallet.ui.screens.referral.ContentRow
import com.vultisig.wallet.ui.screens.referral.EmptyReferralBanner
import com.vultisig.wallet.ui.screens.select.AssetUiModel
import com.vultisig.wallet.ui.screens.select.SelectAssetScreen
import com.vultisig.wallet.ui.screens.select.SelectAssetUiModel
import com.vultisig.wallet.ui.screens.send.GasSettingsScreen
import com.vultisig.wallet.ui.screens.send.SendFormScreen
import com.vultisig.wallet.ui.screens.send.VerifySendScreen
import com.vultisig.wallet.ui.screens.send.VerifySendSheet
import com.vultisig.wallet.ui.screens.settings.DiscountTiersScreenPreview
import com.vultisig.wallet.ui.screens.settings.HomeDisplaySettingScreen
import com.vultisig.wallet.ui.screens.settings.TierType
import com.vultisig.wallet.ui.screens.settings.bottomsheets.FeatureGateBottomSheet
import com.vultisig.wallet.ui.screens.settings.bottomsheets.sharelink.TierDiscountBottomSheetContent
import com.vultisig.wallet.ui.screens.sign.VerifySignMessageScreen
import com.vultisig.wallet.ui.screens.swap.SwapScreen
import com.vultisig.wallet.ui.screens.swap.VerifySwapScreen
import com.vultisig.wallet.ui.screens.swap.VerifySwapSheet
import com.vultisig.wallet.ui.screens.swap.components.LimitSwapForm
import com.vultisig.wallet.ui.screens.swap.components.SwapAdvancedSettingsLockedSheet
import com.vultisig.wallet.ui.screens.swap.preview.AdvancedExternalRecipientPreview
import com.vultisig.wallet.ui.screens.swap.preview.AdvancedGasLimitPreview
import com.vultisig.wallet.ui.screens.swap.preview.AdvancedMenuConfiguredPreview
import com.vultisig.wallet.ui.screens.swap.preview.AdvancedMenuPreview
import com.vultisig.wallet.ui.screens.swap.preview.AdvancedSelectRoutePreview
import com.vultisig.wallet.ui.screens.swap.preview.AdvancedSlippagePreview
import com.vultisig.wallet.ui.screens.swap.preview.SwapFormFiatInputPreview
import com.vultisig.wallet.ui.screens.swap.preview.SwapFormProviderPreview
import com.vultisig.wallet.ui.screens.swap.preview.SwapFormQuoteLoadingPreview
import com.vultisig.wallet.ui.screens.swap.preview.SwapToolbarPreview
import com.vultisig.wallet.ui.screens.transaction.SendTxOverviewScreen
import com.vultisig.wallet.ui.screens.transaction.SwapTransactionOverviewScreen
import com.vultisig.wallet.ui.screens.transaction.TransactionDetailBottomSheet
import com.vultisig.wallet.ui.screens.transaction.TransactionHistoryEmptyState
import com.vultisig.wallet.ui.screens.transaction.TransactionHistoryScreen
import com.vultisig.wallet.ui.screens.transaction.UiTransactionInfo
import com.vultisig.wallet.ui.screens.transaction.UiTransactionInfoType
import com.vultisig.wallet.ui.screens.transaction.toUiTransactionInfo
import com.vultisig.wallet.ui.screens.v2.chaintokens.ChainTokensScreen
import com.vultisig.wallet.ui.screens.v2.defi.DeFiTab
import com.vultisig.wallet.ui.screens.v2.defi.HeaderDeFiWidget
import com.vultisig.wallet.ui.screens.v2.defi.PositionsSelectionDialog
import com.vultisig.wallet.ui.screens.v2.defi.maya.RemoveLpScreenContent
import com.vultisig.wallet.ui.screens.v2.defi.model.DeFiNavActions
import com.vultisig.wallet.ui.screens.v2.defi.solana.KAMINO_EARN_PICKER_POSITIONS
import com.vultisig.wallet.ui.screens.v2.defi.solana.KaminoAmountContent
import com.vultisig.wallet.ui.screens.v2.defi.solana.KaminoEarnRow
import com.vultisig.wallet.ui.screens.v2.defi.solana.KaminoEarnUiModel
import com.vultisig.wallet.ui.screens.v2.defi.solana.SolanaStakingPositionsContent
import com.vultisig.wallet.ui.screens.v2.defi.thorchain.ThorchainDefiPositionScreenContent
import com.vultisig.wallet.ui.screens.v2.home.components.AccountList
import com.vultisig.wallet.ui.screens.v2.home.components.AssetAction
import com.vultisig.wallet.ui.screens.v2.home.components.AssetActionButton
import com.vultisig.wallet.ui.screens.v2.home.components.BottomNavigatorOverlay
import com.vultisig.wallet.ui.screens.v2.home.components.CameraButton
import com.vultisig.wallet.ui.screens.v2.home.pager.HomepagePager
import com.vultisig.wallet.ui.screens.v2.home.pager.banner.HomeBannerType
import com.vultisig.wallet.ui.screens.v3.onboarding.ReviewVaultDevicesScreen
import com.vultisig.wallet.ui.theme.OnBoardingComposeTheme
import com.vultisig.wallet.ui.theme.Theme
import com.vultisig.wallet.ui.utils.UiText
import com.vultisig.wallet.ui.widgets.market.CryptoTickerWidgetReceiver
import com.vultisig.wallet.ui.widgets.market.MarketWidgetEntryPoint
import com.vultisig.wallet.ui.widgets.market.MarketWidgetRefreshWorker
import com.vultisig.wallet.ui.widgets.market.TopCryptosWidgetReceiver
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.math.BigDecimal
import java.math.BigInteger
import kotlin.math.sin
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@EntryPoint
@InstallIn(SingletonComponent::class)
interface HomeDisplayPreviewEntryPoint {
    fun homeDisplayRepository(): HomeDisplayRepository
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ShareQrPreviewEntryPoint {
    fun generateQrBitmap(): GenerateQrBitmap

    fun makeQrCodeBitmapShareFormat(): MakeQrCodeBitmapShareFormat
}

class PreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val screen = intent.getStringExtra("screen") ?: "swap_confirm"
        if (screen == "backup_password") enableEdgeToEdge()
        // `adb shell am start -n com.vultisig.wallet/.debug.PreviewActivity --es pin_widget
        // ticker|top`
        // asks the launcher to place a market widget, for checking real home-screen rendering.
        intent.getStringExtra("pin_widget")?.let { kind ->
            if (kind == "refresh") {
                MarketWidgetRefreshWorker.refreshNow(this, replaceQueued = true)
                finish()
                return
            }
            if (kind.startsWith("currency:")) {
                // Same path as CurrencyUnitSettingViewModel.changeCurrencyUnit.
                val currency = AppCurrency.fromTicker(kind.removePrefix("currency:"))
                lifecycleScope.launch {
                    if (currency != null) {
                        MarketWidgetEntryPoint.resolve(this@PreviewActivity)
                            .appCurrencyRepository()
                            .setCurrency(currency)
                        MarketWidgetRefreshWorker.refreshNow(
                            this@PreviewActivity,
                            replaceQueued = true,
                        )
                    }
                    finish()
                }
                return
            }
            val receiver =
                when (kind) {
                    "ticker" -> CryptoTickerWidgetReceiver::class.java
                    else -> TopCryptosWidgetReceiver::class.java
                }
            android.appwidget.AppWidgetManager.getInstance(this)
                .requestPinAppWidget(android.content.ComponentName(this, receiver), null, null)
            finish()
            return
        }
        setContent {
            OnBoardingComposeTheme {
                when (screen) {
                    "market_widgets" -> MarketWidgetsPreview()
                    "backup_password" -> BackupPasswordPreview()
                    "auto_lock_setting" ->
                        AutoLockSettingScreen(
                            state = AutoLockSettingUiModel(selected = AutoLockTimeout.FiveMinutes),
                            onBackClick = {},
                            onTimeoutClick = {},
                        )
                    "passcode_settings" ->
                        PasscodeSettingsScreen(
                            state =
                                PasscodeSettingsUiModel(
                                    isPasscodeEnabled = true,
                                    autoLockTimeout = AutoLockTimeout.Never,
                                    isBiometricUnlockEnabled = true,
                                ),
                            biometricAvailability = BiometricUnlockAvailability.Available,
                            onBackClick = {},
                            onPasscodeEnabledChange = {},
                            onChangePasscodeClick = {},
                            onAutoLockClick = {},
                            onBiometricUnlockChange = {},
                        )
                    "passcode_lock" ->
                        PasscodeLockScreen(
                            state = PasscodeLockUiModel(),
                            textFieldState = TextFieldState(),
                        )
                    "passcode_lock_filled" ->
                        PasscodeLockScreen(
                            state = PasscodeLockUiModel(),
                            textFieldState = TextFieldState("12"),
                        )
                    "passcode_lock_biometrics" ->
                        PasscodeLockScreen(
                            state = PasscodeLockUiModel(isBiometricUnlockEnabled = true),
                            textFieldState = TextFieldState(),
                            isBiometricUnlockAvailable = true,
                        )
                    "passcode_lock_error" ->
                        PasscodeLockScreen(
                            state =
                                PasscodeLockUiModel(
                                    error = PasscodeLockError.Wrong(remainingAttempts = 2)
                                ),
                            textFieldState = TextFieldState(),
                        )
                    "remove_thor_lp" ->
                        RemoveLpScreenContent(
                            state =
                                DepositFormUiModel(
                                    removeLpPercent = 0.92f,
                                    removeLpCacaoDisplay = "1.84",
                                    removeLpTokenSymbol = "RUNE",
                                    removeLpAssetDisplay = "0.07149251",
                                    removeLpAssetSymbol = "VVV",
                                    availableLpUnits = "1000",
                                    removeLpUnitsDivisor = BigInteger("1000"),
                                    balance = UiText.DynamicString("2.083 RUNE"),
                                )
                        )
                    "thor_lp_pending" ->
                        ThorchainDefiPositionScreenContent(
                            state =
                                ThorchainDefiPositionsUiModel(
                                    totalAmountPrice = "$1,204.55",
                                    isTotalAmountLoading = false,
                                    selectedTab = R.string.defi_tab_lp,
                                    lpDialogLoaded = true,
                                    selectedPositions = emptyList(),
                                    lp =
                                        LpTabUiModel(
                                            pendingDeposits =
                                                listOf(
                                                    PendingLpDepositUiModel(
                                                        poolId = "BASE.VVV",
                                                        icon = R.drawable.base,
                                                        chainLogo = R.drawable.base,
                                                        awaitedTicker = "VVV",
                                                        depositedAmount = "2 RUNE",
                                                        pairedAddress = "0x14F6…89B6",
                                                        refundsIn = UiText.DynamicString("21h 14m"),
                                                    )
                                                )
                                        ),
                                ),
                            onClickBondToNode = {},
                            onClickUnbond = {},
                            onClickBond = {},
                        )
                    "limit_swap_form" -> LimitSwapFormPreview()
                    "limit_swap_form_assets" ->
                        LimitSwapFormPreview(expandedSection = LimitFormSection.Asset)
                    "limit_order_confirm" -> LimitOrderConfirmPreview()
                    "limit_order_fees_before" -> LimitOrderFeesPreview(carriesRouteFees = false)
                    "limit_order_fees_after" -> LimitOrderFeesPreview(carriesRouteFees = true)
                    "join_limit_order_confirm_before" ->
                        JoinLimitOrderConfirmPreview(recognizesLimitOrder = false)
                    "join_limit_order_confirm_after" ->
                        JoinLimitOrderConfirmPreview(recognizesLimitOrder = true)
                    "limit_order_done" -> LimitOrderDonePreview()
                    "solana_defi_earn" -> SolanaDeFiPreview(tab = DeFiTab.EARN)
                    "solana_defi_earn_empty" ->
                        SolanaDeFiPreview(tab = DeFiTab.EARN, hasEnabledVaults = false)
                    "solana_defi_staked" -> SolanaDeFiPreview(tab = DeFiTab.STAKED)
                    "solana_defi_picker" -> SolanaDeFiPickerPreview()
                    "kamino_deposit_form" -> KaminoAmountPreview(isWithdraw = false)
                    "kamino_withdraw_form" -> KaminoAmountPreview(isWithdraw = true)
                    "swap_confirm" -> SwapConfirmPreview()
                    "swap_overview_sheet" -> SwapOverviewSheetPreview()
                    "swap_overview_sheet_payout" -> SwapPayoutOverviewSheetPreview()
                    "swap_overview_sheet_external_recipient" ->
                        SwapPayoutOverviewSheetPreview(
                            externalRecipient = "cosmos1z8mzakma7vnaajysmtkwt4wgjqr2m84tzvyfkz"
                        )
                    "send_overview_sheet" -> SendOverviewSheetPreview()
                    "send_overview_sheet_zec" ->
                        SendOverviewSheetPreview(
                            token = Coins.Zcash.ZEC,
                            value = "0.42",
                            srcAddress = "t1QJUBegwn5JV8iXw2kR3bqYarPm3na37YF",
                            dstAddress = "t1PDkaBubLUuN7Ac9Fq2Z7tAkHLeJnNWw7h",
                            networkFee = "0.0001 ZEC",
                        )
                    "send_overview_sheet_ada" ->
                        SendOverviewSheetPreview(
                            token = Coins.Cardano.ADA,
                            value = "120",
                            srcAddress =
                                "addr1qxy8m4k2tqfh0z3w5a9c7n6v4sjr2e8lpg3kd5f7h9j0m2n4p6r8t0v2x4z6b8d0f2h4j6l8n0p2r4t6v8x0z2b4d6f8h0j2l4",
                            dstAddress =
                                "addr1q9dz8w7v6u5t4s3r2q1p0o9n8m7l6k5j4h3g2f1e0d9c8b7a6z5y4x3w2v1u0t9s8r7q6p5o4n3m2l1k0j9h8g7f6e5d4c3b2a",
                            networkFee = "0.17 ADA",
                        )
                    "swap_confirm_chain" -> SwapChainIndicatorPreview()
                    "swap_confirm_disabled" -> SwapConfirmPreview(allConsents = false)
                    "swap_confirm_external_recipient" ->
                        SwapConfirmPreview(
                            externalRecipient = "0x9876543210FeDcBa9876543210FeDcBa98765432"
                        )
                    "asset_action_button" -> AssetActionButtonPreview()
                    "token_detail_sheet_loading" -> TokenDetailSheetLoadingPreview()
                    "token_detail_sheet_full" -> TokenDetailSheetFullPreview()
                    "token_detail_sheet_actions" -> TokenDetailSheetFullPreview(allActions = true)
                    "camera_button" -> CameraButton(onClick = {})
                    "banner" -> BannerPreview()
                    "send_tx_done" -> SendTxDonePreview()
                    "send_tx_done_decoded" -> SendTxDoneDecodedPreview()
                    "send_tx_done_projected" -> SendTxDoneProjectedPreview()
                    "send_tx_done_unresolved" -> SendTxDoneUnresolvedPreview()
                    "send_tx_done_title" -> SendTxDoneTitleOnlyPreview()
                    "verify_decoded_deposit_before" -> VerifyDecodedDepositPreview(hero = null)
                    "verify_decoded_deposit_after" ->
                        VerifyDecodedDepositPreview(hero = decodedStakeHero(), memo = "tcy+")
                    "verify_decoded_deposit_projected" ->
                        VerifyDecodedDepositPreview(
                            hero = decodedUnstakeProjection(resolved = true)
                        )
                    "verify_decoded_deposit_unresolved" ->
                        VerifyDecodedDepositPreview(
                            hero = decodedUnstakeProjection(resolved = false)
                        )
                    "join_amino_send_before" ->
                        JoinAminoSendPreview(dstAddress = AMINO_RECIPIENT_A, value = "1")
                    "join_amino_send_after" ->
                        JoinAminoSendPreview(dstAddress = AMINO_RECIPIENT_B, value = "1000")
                    "join_amino_multi_before" ->
                        JoinAminoSendPreview(dstAddress = "", value = "1001", multi = true)
                    "join_amino_multi_transfers" ->
                        JoinAminoSendPreview(
                            dstAddress = "",
                            value = "0",
                            multi = true,
                            unverified = true,
                            transfers =
                                CosmosTransfersUiModel(
                                    recipients = listOf(AMINO_RECIPIENT_A, AMINO_RECIPIENT_B),
                                    amounts =
                                        listOf(
                                            CosmosAmountUiModel("1001 ATOM", isKnownDenom = true)
                                        ),
                                    memos = emptyList(),
                                    isPartial = false,
                                ),
                        )
                    "join_amino_partial_before" ->
                        JoinAminoSendPreview(
                            dstAddress = "",
                            value = "0",
                            partial = true,
                            unverified = true,
                        )
                    "join_amino_partial_after" ->
                        JoinAminoSendPreview(
                            dstAddress = "",
                            value = "0",
                            partial = true,
                            unverified = true,
                            transfers =
                                CosmosTransfersUiModel(
                                    recipients = listOf(AMINO_RECIPIENT_A, AMINO_CONTRACT),
                                    amounts =
                                        listOf(CosmosAmountUiModel("3 ATOM", isKnownDenom = true)),
                                    memos = emptyList(),
                                    isPartial = true,
                                ),
                        )
                    "join_amino_multi_after" ->
                        JoinAminoSendPreview(
                            dstAddress = "",
                            value = "0",
                            multi = true,
                            unverified = true,
                        )
                    "verify_decoded_send_before" -> VerifyDecodedSendHeroPreview(hero = null)
                    "verify_decoded_send_after" ->
                        VerifyDecodedSendHeroPreview(hero = decodedBondHero())
                    "sign_message_hash_before" -> SignMessageDecodedPreview(decoded = null)
                    "sign_message_hash_after" ->
                        SignMessageDecodedPreview(decoded = DecodedCustomMessage.Hash)
                    "sign_message_text" ->
                        SignMessageDecodedPreview(
                            decoded = DecodedCustomMessage.Text("Sign in to Uniswap")
                        )
                    "sign_message_call" ->
                        SignMessageDecodedPreview(
                            message = SIGN_MESSAGE_CALLDATA,
                            decoded =
                                DecodedCustomMessage.ContractCall(
                                    function = "transfer(address,uint256)",
                                    arguments =
                                        "[{\"name\":\"to\",\"value\":\"0x9876…5432\"}," +
                                            "{\"name\":\"amount\",\"value\":\"125000000\"}]",
                                ),
                        )
                    "sign_message_typed_data" ->
                        SignMessageDecodedPreview(
                            method = "eth_signTypedData_v4",
                            message = SIGN_MESSAGE_PERMIT_SINGLE,
                            decoded = DecodedCustomMessage.TypedData(permitSingleRows()),
                        )
                    "cardano_sign_tx_before" ->
                        SignMessageDecodedPreview(
                            message = "0x$CARDANO_SIGN_TX_ID",
                            decoded = DecodedCustomMessage.Hash,
                        )
                    "cardano_sign_tx_after" ->
                        SignMessageDecodedPreview(
                            method = CardanoSignTx.METHOD,
                            message = CARDANO_SIGN_TX,
                            decoded = cardanoSignTxDecoded(),
                        )
                    "deposit_mint_done" -> DepositMintDonePreview()
                    "transaction_history_empty" -> TransactionHistoryEmptyState()
                    "limit_orders_tab" -> LimitOrdersTabPreview()
                    "swaps_tab" -> SwapsTabPreview()
                    "limit_order_cancel_verify" -> LimitOrderCancelVerifyPreview()
                    "withdraw_usdc_circle" -> WithdrawUsdcCirclePreview()
                    "send_form_amount_loading" -> SendFormAmountLoadingPreview()
                    "send_form_address" -> SendFormAddressPreview()
                    "limit_order_cancel_done" -> LimitOrderCancelDonePreview()
                    "limit_orders_tab_empty" -> LimitOrdersTabPreview(orders = emptyList())
                    "empty_referral" -> EmptyReferralBanner(onClickedCreateReferral = {})
                    "fast_vault_verification" -> FastVaultVerificationPreview()
                    "bond_form_thor" -> BondFormThorPreview()
                    "bond_form_maya" -> BondFormMayaPreview()
                    "discount_tiers" -> DiscountTiersScreenPreview()
                    "tier_bottom_sheet" -> TierBottomSheetFullPreview()
                    "choose_vault" -> SelectVaultTypeScreenPreview()
                    "content_row" -> ContentRowPreview()
                    "solana_display" -> SolanaDisplayPreview()
                    "solana_batch_verify" -> SolanaBatchVerifySendPreview(transactionCount = 2)
                    "solana_batch_verify_before" ->
                        SolanaBatchVerifySendPreview(transactionCount = 1)
                    "solana_batch_verify_expanded" ->
                        SolanaBatchVerifySendPreview(transactionCount = 2, expanded = true)
                    "solana_batch_verify_before_expanded" ->
                        SolanaBatchVerifySendPreview(transactionCount = 1, expanded = true)
                    "ton_display_single" -> TonDisplayPreview(messageCount = 1)
                    "ton_display_multi" -> TonDisplayPreview(messageCount = 4)
                    "verify_ton_jetton_before" -> VerifyTonJettonPreview(decoded = false)
                    "verify_ton_jetton_after" -> VerifyTonJettonPreview(decoded = true)
                    "verify_ton_jetton_unheld" ->
                        VerifyTonJettonPreview(decoded = true, heldInVault = false)
                    "swap_error_before" -> SwapErrorBeforePreview()
                    "swap_error" -> SwapErrorPreview()
                    "swap_quote_loading" -> SwapFormQuoteLoadingPreview()
                    "provider_swap_form" -> SwapFormProviderPreview()
                    "swap_form_fiat_input" -> SwapFormFiatInputPreview()
                    "swap_form_fiat_input_long" -> SwapFormFiatInputPreview(longTicker = true)
                    "provider_tx_done" -> SwapProviderTxDonePreview()
                    "provider_detail_sheet" -> SwapProviderDetailSheetPreview()
                    "provider_verify" -> SwapProviderVerifyPreview()
                    "swap_toolbar" -> SwapToolbarPreview()
                    "swap_advanced_locked" -> SwapAdvancedLockedPreview()
                    "custom_rpc_gate" -> CustomRpcGatePreview()
                    "swap_advanced_menu" -> AdvancedMenuPreview()
                    "swap_advanced_menu_configured" -> AdvancedMenuConfiguredPreview()
                    "swap_advanced_slippage" -> AdvancedSlippagePreview()
                    "swap_advanced_gas_limit" -> AdvancedGasLimitPreview()
                    "swap_advanced_select_route" -> AdvancedSelectRoutePreview()
                    "swap_advanced_external_recipient" -> AdvancedExternalRecipientPreview()
                    "select_asset_secured_before" -> SelectAssetSecuredPreview(showSecured = false)
                    "select_asset_secured_after" -> SelectAssetSecuredPreview(showSecured = true)
                    "token_selection_secured" -> TokenSelectionSecuredPreview()
                    "import_seedphrase" -> ImportSeedphrasePreview()
                    "defi_account_list" -> DeFiAccountListPreview()
                    "solana_staking_positions" -> SolanaStakingPositionsLoadedPreview()
                    "solana_staking_positions_empty" -> SolanaStakingPositionsEmptyPreview()
                    "solana_delegate" -> SolanaDelegatePreview()
                    "share_qr_keysign" -> ShareQrKeysignPreview()
                    "share_qr_keysign_swap" -> ShareQrKeysignSwapPreview()
                    "share_qr_keygen" -> ShareQrKeygenPreview()
                    "blockaid_hero_send" -> BlockaidHeroVerifySendPreview()
                    "blockaid_hero_swap" -> BlockaidHeroVerifySwapPreview()
                    "blockaid_hero_unverified" -> BlockaidHeroVerifyUnverifiedPreview()
                    "blockaid_hero_scanning" -> BlockaidHeroVerifyScanningPreview()
                    "blockaid_hero_not_scanned" -> BlockaidHeroVerifyNotScannedPreview()
                    "blockaid_hero_done_send" -> BlockaidHeroDoneSendPreview()
                    "blockaid_hero_done_swap" -> BlockaidHeroDoneSwapPreview()
                    "blockaid_hero_done_unverified" -> BlockaidHeroDoneUnverifiedPreview()
                    "blockaid_popup_high" -> BlockaidPopupHighRiskPreview()
                    "blockaid_popup_medium" -> BlockaidPopupMediumRiskPreview()
                    "select_chain_popup" -> SelectChainPopupPreview()
                    "dapp_banner_verify_full" -> DappBannerVerifyPreview(DappBannerVariant.FULL)
                    "dapp_banner_verify_name_only" ->
                        DappBannerVerifyPreview(DappBannerVariant.NAME_ONLY)
                    "dapp_banner_verify_host_only" ->
                        DappBannerVerifyPreview(DappBannerVariant.HOST_ONLY)
                    "dapp_banner_send_done" -> DappBannerSendDonePreview()
                    "dapp_banner_sign_message_verify" -> DappBannerSignMessageVerifyPreview()
                    "dapp_banner_sign_message_done" -> DappBannerSignMessageDonePreview()
                    "decoded_function_verify_collapsed" ->
                        VerifyDecodedSendPreview(expanded = false)
                    "decoded_function_verify_expanded_before" ->
                        VerifyDecodedSendPreview(expanded = true, useRichRows = false)
                    "decoded_function_verify_expanded_after" ->
                        VerifyDecodedSendPreview(expanded = true, useRichRows = true)
                    "universal_router_verify_collapsed" ->
                        VerifyUniversalRouterPreview(expanded = false)
                    "universal_router_verify_before" ->
                        VerifyUniversalRouterPreview(expanded = true, useUrRows = false)
                    "universal_router_verify_after" ->
                        VerifyUniversalRouterPreview(expanded = true, useUrRows = true)
                    "qbtc_claim" -> QbtcClaimSelectingPreview()
                    "qbtc_claim_pairing" -> QbtcClaimPairingPreview()
                    "qbtc_claim_done" -> QbtcClaimDonePreview()
                    "qbtc_claim_error" -> QbtcClaimErrorPreview()
                    "qbtc_claim_blocked" -> QbtcClaimBlockedPreview()
                    "qbtc_claim_maturing" -> QbtcClaimMaturingPreview()
                    "quantum_security_intro" -> QuantumSecurityIntroScreenContent()
                    "keysign_signing_lunc" -> KeysignSigningLuncPreview()
                    "keysign_signing_many_inputs" -> KeysignSigningManyInputsPreview()
                    "circle_usdc_widget" -> CircleUsdcWidgetPreview()
                    "btc_detail_claim" -> BtcDetailClaimPreview()
                    "qbtc_detail_claim" -> QbtcDetailClaimPreview()
                    "eth_detail_tokens" -> EthDetailTokensPreview()
                    "governance" -> GovernancePreview()
                    "keysign_devices_plus_before" -> KeysignDevicesCountPreview(allowsMore = true)
                    "keysign_devices_plus_after" -> KeysignDevicesCountPreview(allowsMore = false)
                    "keygen_peer_discovery" -> KeygenPeerDiscoveryPreview()
                    "staking_verify_before" -> CosmosStakingVerifyCtaPreview(newButtons = false)
                    "staking_verify_after" -> CosmosStakingVerifyCtaPreview(newButtons = true)
                    "staking_verify_qbtc" ->
                        CosmosStakingVerifyCtaPreview(newButtons = true, qbtc = true)
                    "cosmos_staking_positions_empty" -> CosmosStakingPositionsEmptyPreview()
                    "cosmos_staking_positions_delegation" ->
                        CosmosStakingPositionsWithDelegationPreview()
                    "cosmos_staking_positions_loaded" ->
                        CosmosStakingPositionsContentLoadedPreview()
                    "cosmos_staking_positions_loading" ->
                        CosmosStakingPositionsContentLoadingPreview()
                    "cosmos_staking_position_skeleton" -> StakingPositionSkeletonPreview()
                    "sign_message_before" -> VerifySignMessageCtaPreview(newButtons = false)
                    "sign_message_after" -> VerifySignMessageCtaPreview(newButtons = true)
                    "review_vault_devices" -> ReviewVaultDevicesPreview()
                    "vault_detail_no_mldsa" -> VaultDetailPreview(withMldsa = false)
                    "vault_detail_mldsa" -> VaultDetailPreview(withMldsa = true)
                    "error_screen_after" -> ErrorScreenAfterPreview()
                    "qbtc_unknown_address_before" -> QbtcUnknownAddressBeforePreview()
                    "qbtc_unknown_address_after" -> QbtcUnknownAddressAfterPreview()
                    "chain_selection" -> ChainSelectionClipPreview()
                    "verify_send_empty_memo" -> VerifySendEmptyMemoPreview()
                    "verify_send_allow_death" -> VerifySendAllowDeathPreview()
                    "overview_scan_mark_safe" -> OverviewScanMarkPreview(risk = null)
                    "overview_scan_mark_medium" ->
                        OverviewScanMarkPreview(risk = SecurityRiskLevel.MEDIUM)
                    "overview_scan_mark_high" ->
                        OverviewScanMarkPreview(risk = SecurityRiskLevel.HIGH)
                    "unbond_verify_before" -> UnbondVerifyPreview(after = false)
                    "unbond_verify_after" -> UnbondVerifyPreview(after = true)
                    "edit_folder" -> EditFolderPreview()
                    "gas_settings_bsc_before" -> GasSettingsBscPreview(isLegacyGas = false)
                    "gas_settings_bsc_after" -> GasSettingsBscPreview(isLegacyGas = true)
                    "sui_token_selection_before" -> SuiTokenSelectionPreview(discovered = false)
                    "sui_token_selection_after" -> SuiTokenSelectionPreview(discovered = true)
                    "home_topbar" -> HomeTopBarPreview()
                    "home_swipe" ->
                        HomeSwipePreview(
                            displayOverride =
                                when (intent.getStringExtra("display")) {
                                    "combined" -> HomeBalanceDisplay.Combined
                                    "separate" -> HomeBalanceDisplay.Separate
                                    else -> null
                                },
                            hintOverride =
                                if (intent.hasExtra("hint")) intent.getBooleanExtra("hint", true)
                                else null,
                        )
                    "home_display_setting" -> HomeDisplaySettingPreview()
                    else -> SwapConfirmPreview()
                }
            }
        }
    }
}

// Redesigned shared error screen (#4996): neutral title + subtitle, red-cross critical hero, and
// the
// "Show exact error" disclosure that opens the raw-trace sheet. Rendered as the "Transaction
// failed"
// critical case with a real stack trace so the disclosure row is visible.
/**
 * "Select chains" bottom sheet (#5084) rendered with the full chain list so the grid overflows and
 * scrolls. Used to verify the last row's label (alphabetically Zcash) is no longer clipped behind
 * the system navigation bar. Scroll to the bottom before capturing.
 */
@Composable
private fun ChainSelectionClipPreview() {
    val chains = remember {
        Coins.coins.values
            .mapNotNull { it.firstOrNull() }
            .sortedBy { it.chain.raw }
            .map { ChainUiModel(isEnabled = it.chain == Chain.Bitcoin, coin = it) }
    }
    ChainSelectionScreen(
        title = "Select chains",
        state = ChainSelectionUiModel(chains = chains),
        searchTextFieldState = remember { TextFieldState() },
        onEnableAccount = {},
        onDisableAccount = {},
        onCommitChanges = {},
        onBackClick = {},
    )
}

/**
 * Sui "Select tokens" list (#5443). `discovered = false` is the catalog-only list Sui offered
 * before held-token discovery; `true` adds the coin types the address actually holds. Discovered
 * coins carry their icon as a URL rather than a bundled drawable, so they fall back to a letter
 * tile.
 */
@Composable
private fun SuiTokenSelectionPreview(discovered: Boolean) {
    val held =
        listOf(
            suiToken("HASUI", "0xbde4ba4c2e274a60ce15c1cfff9e5c42e41654ac8b6d906a57efa4bd3c29f47d"),
            suiToken("BUCK", "0xce7ff77a83ea0cb6fd39bd8748e2ec89a3f41e8efdc3f4eb123e0ca37b184db2"),
            suiToken("SCA", "0x7016aae72cfc67f2fadf55769c0a7dd54291a583b63051a5ed71081cce836ac6"),
        )
    val tokens =
        Coins.Sui.all.filterNot { it.isNativeToken } + if (discovered) held else emptyList()
    TokenSelectionScreen(
        searchTextFieldState = remember { TextFieldState() },
        state =
            TokenSelectionUiModel(
                tokens = tokens.map { TokenUiModel(isEnabled = false, coin = it) }
            ),
        hasCustomToken = true,
    )
}

private fun suiToken(ticker: String, packageAddress: String) =
    Coin(
        chain = Chain.Sui,
        ticker = ticker,
        logo = "",
        address = "",
        decimal = 9,
        hexPublicKey = "",
        priceProviderID = "",
        contractAddress = "$packageAddress::${ticker.lowercase()}::$ticker",
        isNativeToken = false,
    )

@Composable
private fun ErrorScreenAfterPreview() {
    ErrorView(
        title = stringResource(R.string.signing_error_transaction_failed_title),
        description = stringResource(R.string.signing_error_transaction_failed_description),
        errorState = ErrorState.CRITICAL,
        rawError =
            "javax.crypto.AEADBadTagException: error:1e000065:Cipher functions:" +
                "OPENSSL_internal:BAD_DECRYPT\n" +
                "  at java.lang.reflect.Constructor.newInstance0(Native Method)\n" +
                "  at com.android.org.conscrypt.OpenSSLAeadCipher.engineDoFinal" +
                "(OpenSSLAeadCipher.java:283)",
        buttonUiModel =
            ErrorViewButtonUiModel(text = stringResource(R.string.try_again), onClick = {}),
        onBack = {},
    )
}

/**
 * Reproduces the pre-#5043-fix keysign error screen for a QBTC/Cosmos `code=9` ("unknown address")
 * broadcast rejection: the generic broadcast-rejected copy interpolates the node's raw_log
 * verbatim, including its undecodable fee-payer address bytes.
 */
@Composable
private fun QbtcUnknownAddressBeforePreview() {
    KeysignErrorScreen(
        errorMessage =
            UiText.DynamicString(
                "broadcast_failure: fee payer address: ��� does not exist: " + "unknown address"
            ),
        tryAgain = {},
        onBack = {},
    )
}

/**
 * The fixed keysign error screen for the same `code=9` rejection: [CosmosBroadcastException.from]
 * now tags it with [CosmosBroadcastException.UNKNOWN_ADDRESS_MARKER], so the screen shows a
 * friendly "fund the wallet" message instead of the raw node text.
 */
@Composable
private fun QbtcUnknownAddressAfterPreview() {
    val message =
        CosmosBroadcastException.from(
                code = 9,
                codespace = "sdk",
                rawLog = "fee payer address: ��� does not exist: unknown address",
                txHash = null,
            )
            .message
            .orEmpty()
    KeysignErrorScreen(errorMessage = UiText.DynamicString(message), tryAgain = {}, onBack = {})
}

@Composable
private fun SwapAdvancedLockedPreview() {
    Box(modifier = Modifier.fillMaxSize().background(Theme.v2.colors.backgrounds.primary)) {
        SwapAdvancedSettingsLockedSheet(
            gate =
                VultTierGateUiModel(
                    balanceText = "6.65648001 VULT",
                    thresholdText = "3,000 VULT",
                    isBelowThreshold = true,
                ),
            onGetVult = {},
            onDismiss = {},
        )
    }
}

/**
 * Edit Folder bottom sheet (#folder-row-centering). The active-vault rows are built without a
 * balance, which is exactly the case that exposed the vertical-centering bug in [VaultCeil]: the
 * empty subtitle line pushed the vault name above the row's center. The "Available" row keeps its
 * balance ("US$3.14") so both the fixed and unfixed states are visible in one screen.
 */
@Composable
private fun EditFolderPreview() {
    val secureSigners = listOf("iPhone-A1B", "iPhone-C2D")
    val fastSigners = listOf("Server-206", "iPhone-C2D")

    fun vaultAndBalance(name: String, signers: List<String>, balance: String?) =
        VaultAndBalance(
            vault = generateFakeVault().copy(name = name, signers = signers),
            balance = balance,
            balanceFiatValue = null,
        )

    val activeVaults =
        listOf(
            vaultAndBalance("Secure Vault #1", secureSigners, balance = null),
            vaultAndBalance("Ahmad-Ehsan", secureSigners, balance = null),
            vaultAndBalance("sss", secureSigners, balance = null),
            vaultAndBalance("Fast-DKLS", fastSigners, balance = null),
        )
    val availableVaults =
        listOf(vaultAndBalance("Fast-QBTC-Claim", fastSigners, balance = "US$3.14"))

    Box(modifier = Modifier.fillMaxSize().background(Theme.v2.colors.backgrounds.primary)) {
        CreateFolderScreen(
            state =
                CreateFolderUiModel(
                    currentName = "test",
                    vaults = activeVaults,
                    availableVaults = availableVaults,
                ),
            textFieldState = remember { TextFieldState("test") },
            onAddVaultClick = {},
            onCheckVault = { _, _ -> },
            isEditMode = true,
            onMoveVaults = { _, _ -> },
            tryCheck = { checked, _ -> checked },
            onDeleteFolderClick = {},
        )
    }
}

/**
 * Advanced Gas Settings for BSC (issue #5397). Before the fix, BSC rendered the same Base
 * fee/Priority fee split as any EIP-1559 chain, with the base fee sourced from BSC's meaningless
 * near-zero EIP-1559 base fee (BEP-226) — saving without editing signed a gasPrice of 0. After, BSC
 * gets a single "Gas price" field sourced from eth_gasPrice and no priority-fee input.
 */
@Composable
private fun GasSettingsBscPreview(isLegacyGas: Boolean) {
    Box(modifier = Modifier.fillMaxSize().background(Theme.v2.colors.backgrounds.primary)) {
        GasSettingsScreen(
            isLegacyGas = isLegacyGas,
            state =
                GasSettingsUiModel(
                    chainSpecific =
                        BlockChainSpecific.Ethereum(
                            maxFeePerGasWei = java.math.BigInteger.ZERO,
                            priorityFeeWei = java.math.BigInteger.ZERO,
                            nonce = java.math.BigInteger.ZERO,
                            gasLimit = java.math.BigInteger.valueOf(21_000L),
                        )
                ),
            gasLimitState = remember { TextFieldState("21000") },
            baseFeeState = remember { TextFieldState(if (isLegacyGas) "3" else "0") },
            priorityFeeState = remember { TextFieldState("1") },
            byteFeeState = remember { TextFieldState() },
            onCloseClick = {},
            onSaveClick = {},
        )
    }
}

@Composable
private fun CustomRpcGatePreview() {
    Box(modifier = Modifier.fillMaxSize().background(Theme.v2.colors.backgrounds.primary)) {
        FeatureGateBottomSheet(
            featureIcon = R.drawable.settings_globe,
            featureTitle = stringResource(R.string.custom_rpc_title),
            featureDescription = stringResource(R.string.custom_rpc_gate_description),
            requiredTier = TierType.SILVER,
            balanceText = "2,340 VULT",
            thresholdText = "3,000 VULT",
            isBelowThreshold = true,
            onGetVult = {},
            onDismiss = {},
        )
    }
}

@Composable
private fun AssetActionButtonPreview() {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(24.dp)) {
        AssetActionButton(action = AssetAction.SWAP, isSelected = true)
        AssetActionButton(action = AssetAction.SEND, isSelected = false)
        AssetActionButton(action = AssetAction.RECEIVE, isSelected = false)
        AssetActionButton(action = AssetAction.BUY, isSelected = false)
    }
}

@Composable
private fun BannerPreview() {
    HomepagePager(
        banners = HomeBannerType.entries,
        onBannerClick = {},
        onBannerDismiss = {},
        modifier = Modifier.padding(16.dp),
    )
}

@Composable
private fun GovernancePreview() {
    val tally =
        TallyUi(
            yesFraction = 0.72f,
            noFraction = 0.18f,
            abstainFraction = 0.06f,
            vetoFraction = 0.04f,
            yesPercent = "72%",
            noPercent = "18%",
            abstainPercent = "6%",
            vetoPercent = "4%",
            hasVotes = true,
            leadingOption = VoteOption.YES,
            leadingPercent = "72%",
        )
    val governanceState =
        GovernanceUiState(
            active =
                listOf(
                    ProposalUi(
                        id = "12",
                        title = "Increase the block reward to incentivise validators",
                        summary = "Raise the per-block reward from 1.0 to 1.5 QBTC over 30 days.",
                        status = ProposalStatus.Active,
                        timeLabel = UiText.DynamicString("Ends in 2d"),
                        isVotable = true,
                        votingEndTime = null,
                        tally = tally,
                        yourVote = VoteOption.YES,
                    ),
                    ProposalUi(
                        id = "8",
                        title = "Fund public RPC infrastructure",
                        summary = "Allocate treasury to maintain public QBTC RPC nodes.",
                        status = ProposalStatus.Active,
                        timeLabel = UiText.DynamicString("Ends in 5h"),
                        isVotable = true,
                        votingEndTime = null,
                        tally = tally,
                        yourVote = null,
                    ),
                ),
            passed =
                listOf(
                    ProposalUi(
                        id = "1",
                        title = "Claim UTXO to reserve",
                        summary = "Claim more UTXO to reserve",
                        status = ProposalStatus.Passed,
                        timeLabel = UiText.DynamicString("Ended 22 Jun 2026"),
                        isVotable = false,
                        votingEndTime = null,
                        tally = tally,
                        yourVote = null,
                    )
                ),
        )
    CosmosStakingPositionsContent(
        chainId = "QBTC",
        state =
            CosmosStakingPositionsUiState(
                ticker = "QBTC",
                selectedPositions = listOf("QBTC"),
                totalAmountPrice = "$0.00",
                totalStakedFiat = "$0.00",
            ),
        isRefreshing = false,
        onRefresh = {},
        onManagePositions = {},
        onClaim = {},
        onDelegateToNewValidator = {},
        onUnstake = {},
        onMove = {},
        onStakeMore = {},
        onPositionSelectionChange = { _, _ -> },
        onPositionSelectionDone = {},
        onDismissDialog = {},
        governanceState = governanceState,
        isGovernanceTab = true,
        onStakedTabClick = {},
        onGovernanceTabClick = {},
        onVoteProposal = {},
    )
}

// Review-your-vault-devices onboarding screen (#4958). Rendered with a 3-device
// vault so the list is the primary, height-adaptive content even on short screens.
@Composable
private fun ReviewVaultDevicesPreview() {
    ReviewVaultDevicesScreen(
        uiState =
            ReviewVaultDevicesUiState(
                localPartyId = "iPhone",
                devices = listOf("iPhone", "Extension", "MacBook"),
            ),
        onEvent = {},
    )
}

/**
 * Vault details screen for a 2-of-2 vault. [withMldsa] = false renders the Keys section as it looks
 * today (only ECDSA and EdDSA rows); true adds the post-quantum "MLDSA key" row that shows for
 * vaults holding an MLDSA public key (#5038).
 */
@Composable
private fun VaultDetailPreview(withMldsa: Boolean) {
    VaultDetailScreen(
        state =
            VaultDetailUiModel(
                name = "Main Vault",
                vaultPart = "1",
                vaultSize = "2",
                pubKeyECDSA = "0274d5e2f5c5b2c3a1b8e9d0f1a2b3c4d5e6f7a8b9c0d1e2f3a4b5c6d7e8f9a0b1",
                pubKeyEDDSA = "9f8e7d6c5b4a39281706f5e4d3c2b1a09f8e7d6c5b4a39281706f5e4d3c2b1a0",
                pubKeyMLDSA =
                    if (withMldsa)
                        "a3f1c0b29d8e76543210fedcba9876540123456789abcdef" +
                            "fedcba98765432100123456789abcdefa3f1c0b29d8e7654" +
                            "3210fedcba9876540123456789abcdef"
                    else "",
                libType = "DKLS",
                deviceList =
                    listOf(
                        DeviceMeta(name = "iPhone", isThisDevice = true),
                        DeviceMeta(name = "MacBook", isThisDevice = false),
                    ),
            ),
        snackBarState = rememberVsSnackbarState(),
        graphicsLayer = rememberGraphicsLayer(),
        onShareClick = {},
        onBackClick = {},
    )
}

/**
 * Keysign peer-discovery for a 2-of-3 vault. [allowsMore] = true reproduces the old "Devices
 * (1/2+)" (before #4769); false shows the corrected plain "Devices (1/2)" — keysign only ever needs
 * exactly the threshold, so the "+" was misleading.
 */
@Composable
private fun KeysignDevicesCountPreview(allowsMore: Boolean) {
    PeerDiscoveryScreen(
        state =
            PeerDiscoveryUiModel(
                localPartyId = "iPhone-A1B",
                network = NetworkOption.Local,
                devices = emptyList(),
                selectedDevices = emptyList(),
                minimumDevices = 2,
                minimumDevicesDisplayed = 2,
                allowsMoreDevices = allowsMore,
                enableNotification = true,
            ),
        onResendNotification = {},
        onBackClick = {},
        onHelpClick = {},
        onShareQrClick = {},
        onSwitchModeClick = {},
        onDeviceClick = {},
        onNextClick = {},
        onDismissQrHelpModal = {},
        showHelp = false,
    )
}

/**
 * Keygen peer-discovery for a 4-of-4 ("4+") vault — the redesigned Scan QR screen (#4968): framed
 * QR card, animated "Waiting for devices to connect…" header, vertical device cards with the "N of
 * ∞" badge, and the Continue (m-of-n) CTA. QR bitmap is null in the preview, so the framed card
 * renders empty.
 */
@Composable
private fun KeygenPeerDiscoveryPreview() {
    PeerDiscoveryScreen(
        state =
            PeerDiscoveryUiModel(
                localPartyId = "iPhone-A1B",
                network = NetworkOption.Internet,
                devices = listOf("MacBook-C2D", "iPhone-E3F", "MacBook-G4H"),
                selectedDevices = listOf("MacBook-C2D", "iPhone-E3F", "MacBook-G4H"),
                minimumDevices = 4,
                minimumDevicesDisplayed = 4,
                deviceCount = 4,
                allowsMoreDevices = true,
                enableNotification = false,
            ),
        onResendNotification = {},
        onBackClick = {},
        onHelpClick = {},
        onShareQrClick = {},
        onSwitchModeClick = {},
        onDeviceClick = {},
        onNextClick = {},
        onDismissQrHelpModal = {},
    )
}

@Composable
private fun CircleUsdcWidgetPreview() {
    Box(
        modifier =
            Modifier.fillMaxSize().background(Theme.v2.colors.backgrounds.primary).padding(16.dp)
    ) {
        HeaderDeFiWidget(
            title = "USDC deposited",
            iconRes = R.drawable.usdc,
            buttonFirstActionText = "Withdraw",
            buttonSecondActionText = "Deposit",
            onClickFirstAction = {},
            onClickSecondAction = {},
            totalAmount = "1500 USDC",
            totalPrice = "$1,500.34",
        )
    }
}

@Composable
private fun SwapConfirmPreview(allConsents: Boolean = true, externalRecipient: String? = null) {
    val ethCoin = Coins.Ethereum.ETH
    val btcCoin = Coins.Bitcoin.BTC

    val tx =
        SwapTransactionUiModel(
            src = ValuedToken(token = ethCoin, value = "1.5", fiatValue = "$3,847.50"),
            dst = ValuedToken(token = btcCoin, value = "0.0589", fiatValue = "$3,820.00"),
            networkFee = ValuedToken(token = ethCoin, value = "0.0024", fiatValue = "$6.15"),
            providerFee = ValuedToken(token = ethCoin, value = "0.0045", fiatValue = "$11.52"),
            totalFee = "$17.67",
            networkFeeFormatted = "0.0024 ETH ($6.15)",
            providerFeeFormatted = "0.0045 ETH ($11.52)",
            hasConsentAllowance = false,
            externalRecipient = externalRecipient,
        )

    VerifySwapScreen(
        state =
            VerifySwapUiModel(
                tx = tx,
                consentAmount = allConsents,
                consentReceiveAmount = allConsents,
                consentAllowance = false,
                hasFastSign = true,
                txScanStatus =
                    TransactionScanStatus.Scanned(
                        SecurityScannerResult(
                            provider = "1Inch",
                            isSecure = true,
                            riskLevel = SecurityRiskLevel.NONE,
                            warnings = emptyList(),
                            description = "Transaction is safe",
                            recommendations = "",
                        )
                    ),
                vaultName = "Main Vault",
            ),
        hasToolbar = true,
        confirmTitle = "Sign",
        onFastSignClick = {},
        onConfirm = {},
        onBackClick = {},
    )
}

/** The initiator's swap review: the sheet over the form that produced it. */
@Composable
private fun SwapOverviewSheetPreview() {
    val ethCoin = Coins.Ethereum.ETH
    val btcCoin = Coins.Bitcoin.BTC
    Box(modifier = Modifier.fillMaxSize()) {
        SwapScreen(state = SwapFormUiModel(), srcAmountTextFieldState = TextFieldState("1.5"))
        VerifySwapSheet(
            state =
                VerifySwapUiModel(
                    tx =
                        SwapTransactionUiModel(
                            src =
                                ValuedToken(
                                    token = ethCoin,
                                    value = "1.5",
                                    fiatValue = "$3,847.50",
                                ),
                            dst =
                                ValuedToken(
                                    token = btcCoin,
                                    value = "0.0589",
                                    fiatValue = "$3,820.00",
                                ),
                            networkFee =
                                ValuedToken(token = ethCoin, value = "0.0024", fiatValue = "$6.15"),
                            providerFee =
                                ValuedToken(
                                    token = ethCoin,
                                    value = "0.0045",
                                    fiatValue = "$11.52",
                                ),
                            totalFee = "$17.67",
                            networkFeeFormatted = "0.0024 ETH ($6.15)",
                            providerFeeFormatted = "0.0045 ETH ($11.52)",
                            hasConsentAllowance = false,
                        ),
                    consentAmount = true,
                    consentReceiveAmount = true,
                    hasFastSign = true,
                    vaultName = "Main Vault",
                ),
            onDismissRequest = {},
            onFastSignClick = {},
            onConfirm = {},
        )
    }
}

/**
 * The RUNE → ATOM swap review from #6212, with the payout address under the vault row: the vault's
 * own `cosmos1…` address by default, or the warning-styled [externalRecipient] when one is set.
 */
@Composable
private fun SwapPayoutOverviewSheetPreview(externalRecipient: String? = null) {
    val rune = Coins.ThorChain.RUNE.copy(address = "thor1q8zsl7rr6ndkr0n4qmxtp2vxpq7dpcsn8v79tu")
    val atom = Coins.GaiaChain.ATOM.copy(address = "cosmos1q8zsl7rr6ndkr0n4qmxtp2vxpq7dpcsnq9mxfy")
    Box(modifier = Modifier.fillMaxSize()) {
        SwapScreen(state = SwapFormUiModel(), srcAmountTextFieldState = TextFieldState("1.7"))
        VerifySwapSheet(
            state =
                VerifySwapUiModel(
                    tx =
                        SwapTransactionUiModel(
                            src = ValuedToken(token = rune, value = "1.7", fiatValue = "$2.04"),
                            dst =
                                ValuedToken(token = atom, value = "0.469347", fiatValue = "$1.97"),
                            networkFee =
                                ValuedToken(token = rune, value = "0.02", fiatValue = "$0.02"),
                            providerFee =
                                ValuedToken(token = rune, value = "0.01", fiatValue = "$0.01"),
                            totalFee = "$0.03",
                            networkFeeFormatted = "0.02 RUNE ($0.02)",
                            providerFeeFormatted = "0.01 RUNE ($0.01)",
                            provider = "THORChain",
                            externalRecipient = externalRecipient,
                            payoutAddress = externalRecipient ?: atom.address,
                            hasConsentAllowance = false,
                        ),
                    consentAmount = true,
                    consentReceiveAmount = true,
                    hasFastSign = true,
                    vaultName = "fastandroid",
                ),
            onDismissRequest = {},
            onFastSignClick = {},
            onConfirm = {},
        )
    }
}

/** The initiator's send review: the sheet over the form that produced it. */
@Composable
private fun SendOverviewSheetPreview(
    token: Coin = Coins.Dash.DASH,
    value: String = "2.5",
    srcAddress: String = "XdN9i1nCqzUcXn1n2pQqCkrwiKRv5vJv4z",
    dstAddress: String = "XuYfMXLt4k5NQqVZ7eGo9PSYtQbtiNd1Rg",
    networkFee: String = "0.00000226 DASH",
) {
    Box(modifier = Modifier.fillMaxSize()) {
        SendFormAddressPreview()
        VerifySendSheet(
            state =
                VerifyTransactionUiModel(
                    transaction =
                        TransactionDetailsUiModel(
                            token = ValuedToken(token = token, value = value, fiatValue = "$63.78"),
                            srcAddress = srcAddress,
                            srcVaultName = "Main Vault",
                            dstAddress = dstAddress,
                            networkFeeTokenValue = networkFee,
                            networkFeeFiatValue = "$0.01",
                        ),
                    consentAddress = true,
                    consentAmount = true,
                    hasFastSign = true,
                ),
            onDismissRequest = {},
            onFastSignClick = {},
            onConfirm = {},
        )
    }
}

@Composable
private fun LimitOrderConfirmPreview() {
    val ethCoin = Coins.Ethereum.ETH
    val btcCoin = Coins.Bitcoin.BTC

    val tx =
        SwapTransactionUiModel(
            src = ValuedToken(token = ethCoin, value = "1.5", fiatValue = "$3,847.50"),
            dst = ValuedToken(token = btcCoin, value = "0.0589", fiatValue = "$3,820.00"),
            networkFee = ValuedToken(token = ethCoin, value = "0.0024", fiatValue = "$6.15"),
            providerFee = ValuedToken(token = ethCoin, value = "0.0045", fiatValue = "$11.52"),
            totalFee = "$17.67",
            networkFeeFormatted = "0.0024 ETH ($6.15)",
            providerFeeFormatted = "0.0045 ETH ($11.52)",
            hasConsentAllowance = false,
            isLimitOrder = true,
            limitTargetPriceLabel = "1 BTC = $65,800.13",
            limitExpiryLabel = UiText.StringResource(R.string.limit_swap_expiry_24h),
        )

    VerifySwapScreen(
        state =
            VerifySwapUiModel(
                tx = tx,
                consentAmount = true,
                consentReceiveAmount = true,
                consentAllowance = false,
                hasFastSign = true,
                txScanStatus =
                    TransactionScanStatus.Scanned(
                        SecurityScannerResult(
                            provider = "Blockaid",
                            isSecure = true,
                            riskLevel = SecurityRiskLevel.NONE,
                            warnings = emptyList(),
                            description = "Transaction is safe",
                            recommendations = "",
                        )
                    ),
                vaultName = "Main Vault",
            ),
        hasToolbar = true,
        confirmTitle = "Sign",
        onFastSignClick = {},
        onConfirm = {},
        onBackClick = {},
    )
}

/**
 * The *placing* device's confirmation for the same limit order. [carriesRouteFees] false reproduces
 * the fee rows before the route's breakdown was carried: the swap fee is the source-chain gas fee
 * read as a destination-token amount, there is no outbound fee, and the total counts the network
 * fee twice over.
 */
@Composable
private fun LimitOrderFeesPreview(carriesRouteFees: Boolean) {
    val btcCoin = Coins.Bitcoin.BTC
    val ethCoin = Coins.Ethereum.ETH

    val tx =
        SwapTransactionUiModel(
            src = ValuedToken(token = btcCoin, value = "0.00010981", fiatValue = "$7.08"),
            dst = ValuedToken(token = ethCoin, value = "0.003849", fiatValue = "$7.08"),
            networkFee = ValuedToken(token = btcCoin, value = "0.00000705", fiatValue = "$0.45"),
            providerFee =
                ValuedToken(
                    token = ethCoin,
                    value = if (carriesRouteFees) "0.0000002" else "0.00000705",
                    fiatValue = if (carriesRouteFees) "$0.04" else "$0.01",
                ),
            outboundFee = "$0.25".takeIf { carriesRouteFees },
            totalFee = if (carriesRouteFees) "$0.74" else "$0.47",
            networkFeeFormatted = "0.00000705 BTC",
            provider = "THORChain",
            providerLabel = "THORChain",
            isLimitOrder = true,
            limitTargetPriceLabel = "1 ETH = $1,838.58",
            limitExpiryLabel = UiText.StringResource(R.string.limit_swap_expiry_12h),
        )

    VerifySwapScreen(
        state =
            VerifySwapUiModel(
                tx = tx,
                consentAmount = true,
                consentReceiveAmount = true,
                vaultName = "AE_QBTC_IOS",
            ),
        hasToolbar = true,
        confirmTitle = "Sign transaction",
        onFastSignClick = {},
        onConfirm = {},
        onBackClick = {},
    )
}

/**
 * The same limit order as seen on the *joining* device (#4154): no consent checkboxes, no fast sign
 * — just the overview it signs. [recognizesLimitOrder] false reproduces the cosigner reading the
 * order as an ordinary swap, before the target price and lifetime were recovered from the memo.
 */
@Composable
private fun JoinLimitOrderConfirmPreview(recognizesLimitOrder: Boolean) {
    val btcCoin = Coins.Bitcoin.BTC
    val ethCoin = Coins.Ethereum.ETH

    val tx =
        SwapTransactionUiModel(
            src = ValuedToken(token = btcCoin, value = "0.00010981", fiatValue = "$7.36"),
            dst = ValuedToken(token = ethCoin, value = "0.003849", fiatValue = "$7.36"),
            networkFee = ValuedToken(token = btcCoin, value = "0.00001125", fiatValue = "$0.73"),
            providerFee = ValuedToken(token = ethCoin, value = "0.0000002", fiatValue = "$0.04"),
            outboundFee = "$0.25",
            totalFee = "$1.01",
            networkFeeFormatted = "0.00001125 BTC",
            provider = "THORChain",
            providerLabel = "THORChain",
            isLimitOrder = recognizesLimitOrder,
            limitTargetPriceLabel = "1 ETH = $1,838.58".takeIf { recognizesLimitOrder },
            limitExpiryLabel =
                UiText.StringResource(R.string.limit_swap_expiry_12h).takeIf {
                    recognizesLimitOrder
                },
        )

    VerifySwapScreen(
        state = VerifySwapUiModel(tx = tx, vaultName = "AE_QBTC_SAM"),
        hasToolbar = true,
        confirmTitle = "Sign transaction",
        isConsentsEnabled = false,
        onFastSignClick = {},
        onConfirm = {},
        onBackClick = {},
    )
}

/**
 * Transaction-complete screen for a placed limit order: same swap overview as a market swap, plus
 * the "Limit Orders" notice pointing at the Transaction History tab that tracks resting orders.
 */
@Composable
private fun LimitOrderDonePreview() {
    val btcCoin = Coins.Bitcoin.BTC
    val ethCoin = Coins.Ethereum.ETH

    SwapTransactionOverviewScreen(
        transactionHash = "2d154c8a1f0b47c9e6d3a29f5b7c8e1d4a6f9b2c3e5d7a8f9b1c2d3e4f5a99c7c",
        approveTransactionHash = "",
        transactionLink = "",
        approveTransactionLink = "",
        transactionStatus = TransactionStatus.Broadcasted,
        onComplete = {},
        progressLink = "https://track.ninerealms.com",
        transactionTypeUiModel =
            SwapTransactionUiModel(
                src = ValuedToken(token = btcCoin, value = "0.000062", fiatValue = "$4.05"),
                dst = ValuedToken(token = ethCoin, value = "0.00205334", fiatValue = "$4.03"),
                networkFee =
                    ValuedToken(token = btcCoin, value = "0.00000765", fiatValue = "$0.50"),
                providerFee =
                    ValuedToken(token = btcCoin, value = "0.0000003", fiatValue = "$0.02"),
                networkFeeFormatted = "0.00000765 BTC",
                totalFee = "$0.51",
                srcVaultName = "Fast-DKLS",
                dstVaultName = "Fast-DKLS",
                isLimitOrder = true,
                limitTargetPriceLabel = "1 ETH = $1,952.78",
                limitExpiryLabel = UiText.StringResource(R.string.limit_swap_expiry_24h),
            ),
        isTransactionDetailVisible = true,
        onTransactionDetailVisibleChange = {},
    )
}

/**
 * Swap overview with a native From asset (BTC) and a token To asset (USDC on Ethereum). Before the
 * fix the From row omits the "on <chain>" indicator that the To row shows; after the fix both rows
 * render it, so the two sides communicate their chain consistently.
 */
@Composable
private fun SwapChainIndicatorPreview() {
    val btcCoin = Coins.Bitcoin.BTC
    val usdcCoin = Coins.Ethereum.USDC
    val ethCoin = Coins.Ethereum.ETH

    val tx =
        SwapTransactionUiModel(
            src = ValuedToken(token = btcCoin, value = "0.05", fiatValue = "$3,820.00"),
            dst = ValuedToken(token = usdcCoin, value = "3,810.42", fiatValue = "$3,810.42"),
            networkFee = ValuedToken(token = ethCoin, value = "0.0024", fiatValue = "$6.15"),
            providerFee = ValuedToken(token = ethCoin, value = "0.0045", fiatValue = "$11.52"),
            totalFee = "$17.67",
            networkFeeFormatted = "0.0024 ETH ($6.15)",
            providerFeeFormatted = "0.0045 ETH ($11.52)",
            hasConsentAllowance = false,
        )

    VerifySwapScreen(
        state =
            VerifySwapUiModel(
                tx = tx,
                consentAmount = true,
                consentReceiveAmount = true,
                consentAllowance = false,
                hasFastSign = true,
                txScanStatus = TransactionScanStatus.NotStarted,
                vaultName = "Main Vault",
            ),
        hasToolbar = true,
        confirmTitle = "Sign",
        onFastSignClick = {},
        onConfirm = {},
        onBackClick = {},
    )
}

@Composable
private fun FastVaultVerificationPreview() {
    FastVaultVerificationScreen(
        state =
            VaultBackupState(
                verifyPinState = VerifyPinState.Idle,
                sentEmailTo = "user@example.com",
            ),
        codeFieldState = TextFieldState(),
        onBackClick = {},
        onCodeChanged = {},
        onPasteClick = {},
        onChangeEmailClick = {},
        onRetryClick = {},
    )
}

@Composable
private fun BondFormThorPreview() {
    BondFormContent(
        state = DepositFormUiModel(depositChain = Chain.ThorChain),
        nodeAddressFieldState = TextFieldState("thor1mtqtupwgjwn397w3dx9fqmqgzr"),
        providerFieldState = TextFieldState(),
        operatorFeeFieldState = TextFieldState("2000"),
        tokenAmountFieldState = TextFieldState("500"),
        lpUnitsFieldState = TextFieldState(),
    )
}

@Composable
private fun BondFormMayaPreview() {
    BondFormContent(
        state =
            DepositFormUiModel(
                depositChain = Chain.MayaChain,
                bondableAssets = listOf("RUNE", "CACAO"),
                selectedBondAsset = "RUNE",
            ),
        nodeAddressFieldState = TextFieldState("mayaxyxf1515615s"),
        providerFieldState = TextFieldState(),
        operatorFeeFieldState = TextFieldState(),
        tokenAmountFieldState = TextFieldState(),
        lpUnitsFieldState = TextFieldState("0"),
    )
}

// Two unsigned System Program transfers; valid wire format so WalletCore decodes real instructions.
private val SOLANA_BATCH_PREVIEW_TXS =
    listOf(
        "AQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAABAAEDfowIh2C/3h3dzzLBfyCbgkLuUqrxMfrNiNDqLG0LBvIr5RSn91UOtIIAsZJK" +
            "26JaVZJJXZnPHQdXahEOnHb/fAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAxJrndgN4" +
            "IFTxep3s6kO0ROug7bEsbx0xxuDkqEvwUusBAgIAAQwCAAAAgLLmDgAAAAA=",
        "AQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAABAAEDfowIh2C/3h3dzzLBfyCbgkLuUqrxMfrNiNDqLG0LBvJhSg5NXp2oPpX2ZykH" +
            "RRz279NzOiYl6BcT8F6LrGfVoQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAxJrndgN4" +
            "IFTxep3s6kO0ROug7bEsbx0xxuDkqEvwUusBAgIAAQwCAAAAAOH1BQAAAAA=",
    )

@Composable
private fun SolanaBatchVerifySendPreview(transactionCount: Int, expanded: Boolean = false) {
    VerifySendScreen(
        state =
            VerifyTransactionUiModel(
                transaction =
                    TransactionDetailsUiModel(
                        token =
                            ValuedToken(token = Coins.Solana.SOL, value = "0", fiatValue = "$0.00"),
                        srcAddress = "9WzDXwBbmkg8ZTbNMqUxvQRAyrZzDsGYdLVL9zYtAWWM",
                        srcVaultName = "Main Vault",
                        dstAddress = "3xM8c79mk7fvcz5ENZgMbChPJGWZAjFqwdDzZp4R2gHR",
                        networkFeeFiatValue = "$0.01",
                        networkFeeTokenValue = "0.000005 SOL",
                        signSolana = SOLANA_BATCH_PREVIEW_TXS.take(transactionCount),
                    )
            ),
        isConsentsEnabled = false,
        confirmTitle = "Sign",
        onFastSignClick = {},
        onConfirm = {},
        onConsentAddress = {},
        onConsentAmount = {},
        onBackClick = {},
        onConfirmScanning = {},
        onDismissScanning = {},
        hasToolbar = true,
        initiallyExpandedDetails = expanded,
    )
}

@Composable
private fun SolanaDisplayPreview() {
    Column(
        modifier =
            Modifier.padding(24.dp)
                .fillMaxSize()
                .background(
                    color = Theme.v2.colors.variables.bordersLight,
                    shape = Theme.v2.radius.md,
                )
                .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Transaction Instructions Summary",
            style = Theme.brockmann.button.medium.regular,
            color = Theme.v2.colors.text.primary,
            fontSize = 13.sp,
        )
        SolanaInstructionMock(
            index = 1,
            type = "Transfer",
            programName = "System Program",
            programId = "11111111111111111111111111111111",
            accounts = 3,
            dataLength = 12,
        )
        SolanaInstructionMock(
            index = 2,
            type = "Transfer Checked",
            programName = "Jupiter Aggregator v6 Program - Swap Router",
            programId = "JUP6LkbZbjS1jKKwapdHNy74zcZ3tLUZoi5QNyVTaV4xbmPcG9R7kwEf3p2HMYQ4u5",
            accounts = 5,
            dataLength = 32,
        )
        SolanaInstructionMock(
            index = 3,
            type = "Create Associated Token Account",
            programName = "Raydium Liquidity Pool V4 Automated Market Maker",
            programId = "675kPX9MHTjS2zt1qfr1NYHuzeLXfQM9H24wFSUt1Mp8xbmPcG9R7kwEf3p2HMYQ4u5",
            accounts = 7,
            dataLength = 0,
        )
    }
}

@Composable
private fun SolanaInstructionMock(
    index: Int,
    type: String,
    programName: String,
    programId: String,
    accounts: Int,
    dataLength: Int,
) {
    Column(
        modifier =
            Modifier.fillMaxWidth()
                .background(shape = Theme.v2.radius.sm, color = Theme.v2.colors.backgrounds.dark)
                .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "Instruction $index",
                style = Theme.brockmann.button.medium.regular,
                color = Theme.v2.colors.text.primary,
                fontSize = 10.sp,
            )
            Text(
                text = ": $type",
                style = Theme.brockmann.button.medium.medium,
                color = Theme.v2.colors.text.primary,
                fontSize = 10.sp,
            )
        }
        Text(
            text = "Program: $programName",
            style = Theme.brockmann.button.medium.medium,
            color = Theme.v2.colors.neutrals.n100,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "Program ID: $programId",
            color = Theme.v2.colors.neutrals.n100,
            style = Theme.brockmann.button.medium.medium,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "Accounts: $accounts | Data length: $dataLength bytes",
            color = Theme.v2.colors.neutrals.n100,
            style = Theme.brockmann.button.medium.medium,
            fontSize = 10.sp,
        )
    }
}

@Composable
private fun TonDisplayPreview(messageCount: Int) {
    val messages =
        when (messageCount) {
            1 -> listOf(TON_JETTON_MESSAGE)
            else ->
                listOf(
                    TON_JETTON_MESSAGE,
                    TonMessageUiModel(
                        operation = TonMessageOperation.Transfer,
                        recipient = "EQAB0000000000ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghij",
                        amount = "0.25 GRAM",
                        rawPayload = null,
                        hasStateInit = true,
                    ),
                    TonMessageUiModel(
                        operation = TonMessageOperation.ExcessGasRefund,
                        recipient = null,
                        amount = null,
                        rawPayload = "te6cckEBAQEADgAAGNUydtsAAAAAAAAABxylUgg=",
                        hasStateInit = false,
                    ),
                    // A jetton the vault does not hold: no ticker resolved, raw base units.
                    TON_JETTON_MESSAGE.copy(
                        recipient = "EQBynBO23ywHy_CgarY9NK9FTz0yDsG82PtcbSTQgGoXwiuA",
                        tokenAmount = "250000000000",
                    ),
                    TonMessageUiModel(
                        operation = TonMessageOperation.NftTransfer,
                        recipient = "EQAB7777777777ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghij",
                        amount = "0.1 GRAM",
                        rawPayload = "te6cckEBAQEAVAAAo1/MPRQ...",
                        hasStateInit = false,
                    ),
                )
        }
    Column(
        modifier =
            Modifier.padding(24.dp)
                .fillMaxSize()
                .background(Theme.v2.colors.backgrounds.primary)
                .padding(16.dp)
    ) {
        SignTonDisplayView(messages = messages, initiallyExpanded = true)
    }
}

private val TON_JETTON_MESSAGE =
    TonMessageUiModel(
        operation = TonMessageOperation.JettonTransfer,
        recipient = "EQDrLq9I7m6lvP6zUGZqJ8r4y0sP3pQ1n2vWk5tXcB9aZ7eF",
        amount = "0.05 GRAM",
        tokenAmount = "100 USDT",
        rawPayload =
            "te6cckEBAQEAWQAArg+KfqUAAAAAAAAwOUBfXhAIAf//////////////////" +
                "////////////////////////AAvDfWFG0oYX19jwNDNBBL1rKNT9XfaGP9HyTb5" +
                "nb2Emhh6EgOvlFRU=",
        hasStateInit = false,
    )

/**
 * Full-screen keysign verify for a TonConnect jetton transfer. [decoded] = true shows the resolved
 * jetton hero (100 USDT) + decoded message rows; false is the pre-decode state (the outer gas value
 * as the hero, opaque transfer rows).
 *
 * [heldInVault] = false is the dApp-supplied jetton the vault has never added: the hero resolver
 * matches vault coins only, so nothing headlines the transfer and the message row is the only place
 * its quantity can appear.
 */
@Composable
private fun VerifyTonJettonPreview(decoded: Boolean, heldInVault: Boolean = true) {
    VerifySendScreen(
        state = tonJettonSendState(decoded, heldInVault),
        isConsentsEnabled = false,
        confirmTitle = "Sign",
        onFastSignClick = {},
        onConfirm = {},
        onConsentAddress = {},
        onConsentAmount = {},
        onBackClick = {},
        onConfirmScanning = {},
        onDismissScanning = {},
        hasToolbar = true,
        initiallyExpandedDetails = true,
    )
}

private fun tonJettonSendState(
    decoded: Boolean,
    heldInVault: Boolean = true,
): VerifyTransactionUiModel {
    val senderJettonWallet = "EQByz1234senderJettonWallet5678abcdEFGHijklMNOpqRsT"
    val recipient = "EQDrLq9I7m6lvP6zUGZqJ8r4y0sP3pQ1n2vWk5tXcB9aZ7eF"
    val tx =
        TransactionDetailsUiModel(
            // The outer message value is the forwarded gas, not the jetton amount.
            token = ValuedToken(token = Coins.Ton.TON, value = "0.32", fiatValue = "$1.79"),
            srcAddress = "UQAowner1234567890abcdefVaultTonAddress0987654321xY",
            srcVaultName = "Main Vault",
            dstAddress = senderJettonWallet,
            networkFeeFiatValue = "$0.04",
            networkFeeTokenValue = "0.0066 GRAM",
            heroContent =
                if (decoded && heldInVault) {
                    HeroContent.Send(
                        title = null,
                        coin =
                            HeroCoinAmount(
                                amount = "100",
                                ticker = "USDT",
                                logo = Coins.Ton.USDT.logo,
                            ),
                    )
                } else {
                    null
                },
            tonMessages =
                if (decoded) {
                    listOf(
                        TonMessageUiModel(
                            operation = TonMessageOperation.JettonTransfer,
                            recipient = recipient,
                            amount = "0.05 GRAM",
                            tokenAmount = if (heldInVault) "100 USDT" else "250000000000",
                            rawPayload = TON_JETTON_MESSAGE.rawPayload,
                            hasStateInit = false,
                        )
                    )
                } else {
                    listOf(
                        TonMessageUiModel(
                            operation = TonMessageOperation.Transfer,
                            recipient = senderJettonWallet,
                            amount = "0.32 GRAM",
                            rawPayload = TON_JETTON_MESSAGE.rawPayload,
                            hasStateInit = false,
                        )
                    )
                },
        )
    return VerifyTransactionUiModel(
        transaction = tx,
        consentAddress = false,
        consentAmount = false,
        hasFastSign = false,
    )
}

/**
 * The done card as the decoder drives it: the past-tense verb, and the asset and amount read from
 * the signed content rather than from the payload's carrier coin.
 *
 * Stands in for a registered chain decoder, which the app does not have yet — every real payload
 * currently decodes to `Unknown` and takes the [SendTxDonePreview] fallback instead.
 */
@Composable
private fun SendTxDoneDecodedPreview() {
    SendTxDoneWithOperationHero(
        HeroContent.Send(
            title = stringResource(R.string.done_verb_staked),
            coin =
                HeroCoinAmount(
                    amount = "1,250.5",
                    ticker = "TCY",
                    logo = Coins.ThorChain.TCY.logo,
                    fiatValue = "$412.66",
                ),
        )
    )
}

/** The same card for an execution-set amount, where the projected quantity stays approximate. */
@Composable
private fun SendTxDoneProjectedPreview() {
    SendTxDoneWithOperationHero(
        HeroContent.Projected(
            title = stringResource(R.string.done_verb_unstaked),
            estimate =
                HeroCoinAmount(
                    amount = "625.25",
                    ticker = "TCY",
                    logo = Coins.ThorChain.TCY.logo,
                    fiatValue = "$206.33",
                ),
            scope = stringResource(R.string.withdrawing_share_of_staked_position, "50%"),
        )
    )
}

/**
 * The guard that matters: a position read that failed or timed out. The verb and the asset are
 * still true, so both are shown — the amount and the fiat line are omitted rather than filled with
 * the payload's carrier value, which for a fractional unstake is dust.
 */
@Composable
private fun SendTxDoneUnresolvedPreview() {
    SendTxDoneWithOperationHero(
        HeroContent.Projected(
            title = stringResource(R.string.done_verb_unstaked),
            estimate = null,
            scope = stringResource(R.string.withdrawing_share_of_staked_position, "50%"),
        )
    )
}

/** A reading that names the operation but states no quantity at all. */
@Composable
private fun SendTxDoneTitleOnlyPreview() {
    SendTxDoneWithOperationHero(
        HeroContent.Title(stringResource(R.string.done_verb_claimed_rewards))
    )
}

@Composable
private fun SendTxDoneWithOperationHero(operationHero: HeroContent) {
    val runeCoin = Coins.ThorChain.RUNE

    SendTxOverviewScreen(
        showToolbar = true,
        showSaveToAddressBook = false,
        transactionHash = "9F2C1B...7A4E",
        transactionLink = "https://runescan.io/tx/9F2C1B",
        transactionStatus = TransactionStatus.Confirmed,
        onComplete = {},
        onBack = {},
        onAddToAddressBook = {},
        tx =
            UiTransactionInfo(
                type = UiTransactionInfoType.Deposit,
                token = ValuedToken(token = runeCoin, value = "0.00000001", fiatValue = "$0.00"),
                from = "thor1abcdefghijklmnopqrstuvwxyz0123456789ab",
                to = "",
                memo = "tcy-:5000",
                networkFeeTokenValue = "0.02 RUNE",
                networkFeeFiatValue = "$0.03",
                operationHero = operationHero,
            ),
        isTransactionDetailVisible = false,
        onTransactionDetailVisibleChange = {},
    )
}

/**
 * The three heroes a decoded reading can produce on Verify, against the surfaces that render them.
 *
 * They exist because the reading itself is not reachable yet: `SignedTransactionDecoder` registers
 * no chain readers, so every transaction decodes to `Unknown` and each screen keeps its own
 * presentation. These feed the resolved hero straight into the UI model, which is exactly what the
 * view models do once a chain decoder lands, so the rendering, the vocabulary, and the left-aligned
 * verb are all verifiable now.
 *
 * The data is the TCY position the done-screen previews use, so a Verify and a Done capture read as
 * the same transaction at two points in time.
 */
@Composable
private fun decodedStakeHero(): HeroContent =
    HeroContent.Send(
        title = stringResource(R.string.cosmos_staking_youre_staking),
        coin =
            HeroCoinAmount(
                amount = "1,250.5",
                ticker = "TCY",
                logo = Coins.ThorChain.TCY.logo,
                fiatValue = "$412.66",
            ),
    )

/**
 * An execution-set quantity. [resolved] = true is a position read that answered; false is the guard
 * that matters — a read that failed or timed out. The verb and the signed scope are true either
 * way, so both are shown; only the estimate is dropped, rather than being backfilled with the
 * payload's carrier amount, which for a fractional unstake is dust.
 */
@Composable
private fun decodedUnstakeProjection(resolved: Boolean): HeroContent =
    HeroContent.Projected(
        title = stringResource(R.string.cosmos_staking_youre_unstaking),
        estimate =
            if (resolved) {
                HeroCoinAmount(
                    amount = "625.25",
                    ticker = "TCY",
                    logo = Coins.ThorChain.TCY.logo,
                    fiatValue = "$206.33",
                )
            } else {
                null
            },
        scope = stringResource(R.string.withdrawing_share_of_staked_position, "50%"),
    )

@Composable
private fun decodedBondHero(): HeroContent =
    HeroContent.Send(
        title = stringResource(R.string.verify_verb_bonding),
        coin =
            HeroCoinAmount(
                amount = "75",
                ticker = "RUNE",
                logo = Coins.ThorChain.RUNE.logo,
                fiatValue = "$337.50",
            ),
    )

/**
 * The function-call Verify surface. A null [hero] is the state before a chain decoder lands: the
 * generic "You’re sending" header over the carrier amount, which for a `tcy-` unstake is one
 * satoshi-scale dust figure that says nothing about the position being closed.
 */
@Composable
private fun VerifyDecodedDepositPreview(hero: HeroContent?, memo: String = "tcy-:5000") {
    val rune = Coins.ThorChain.RUNE
    VerifyDepositScreen(
        state =
            VerifyDepositUiModel(
                depositTransactionUiModel =
                    DepositTransactionUiModel(
                        token =
                            ValuedToken(token = rune, value = "0.00000001", fiatValue = "$0.00"),
                        srcAddress = "thor1abcdefghijklmnopqrstuvwxyz0123456789ab",
                        srcVaultName = "Main Vault",
                        dstAddress = "thor1zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz9k8lqe",
                        memo = memo,
                        networkFeeTokenValue = "0.02 RUNE",
                        networkFeeFiatValue = "$0.03",
                        titleRes = R.string.verify_deposit_sending,
                        heroContent = hero,
                    ),
                isLoading = false,
            ),
        hasToolbar = true,
        confirmTitle = stringResource(R.string.verify_swap_sign_button),
        onFastSignClick = {},
        onConfirm = {},
        onBackClick = {},
    )
}

/**
 * The Send Verify surface, which both the initiator and a joining co-signer render. A null [hero]
 * is the current state: the native-amount card with no verb over it.
 */
@Composable
private fun VerifyDecodedSendHeroPreview(hero: HeroContent?) {
    val rune = Coins.ThorChain.RUNE
    VerifySendScreen(
        state =
            VerifyTransactionUiModel(
                transaction =
                    TransactionDetailsUiModel(
                        token = ValuedToken(token = rune, value = "75", fiatValue = "$337.50"),
                        srcAddress = "thor1abcdefghijklmnopqrstuvwxyz0123456789ab",
                        srcVaultName = "Main Vault",
                        dstAddress = "thor1zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz9k8lqe",
                        memo = "BOND:thor1node0000000000000000000000000000000000",
                        networkFeeTokenValue = "0.02 RUNE",
                        networkFeeFiatValue = "$0.03",
                        heroContent = hero,
                    ),
                hasFastSign = true,
            ),
        isConsentsEnabled = true,
        hasToolbar = true,
        confirmTitle = stringResource(R.string.keysign_sign_transaction),
        onFastSignClick = {},
        onConfirm = {},
        onConsentAddress = {},
        onConsentAmount = {},
        onBackClick = {},
    )
}

/**
 * The co-signer's join review of a dApp `signAmino` request, as `JoinSendUiModelBuilder` builds it:
 * a single send of 1000 ATOM to B whose wire copy claims 1 ATOM to A, or two sends (1 ATOM to A,
 * 1000 ATOM to B) that the extension relays with a blank `toAddress` and a 1001 ATOM total. A
 * [partial] request pairs a 1 ATOM send to A with a contract call carrying 2 ATOM of funds.
 */
@Composable
private fun JoinAminoSendPreview(
    dstAddress: String,
    value: String,
    multi: Boolean = false,
    partial: Boolean = false,
    unverified: Boolean = false,
    transfers: CosmosTransfersUiModel? = null,
) {
    val msgs =
        if (partial) {
            listOf(aminoSendJson(AMINO_RECIPIENT_A, "1000000"), AMINO_CONTRACT_CALL_JSON)
        } else if (multi) {
            listOf(
                aminoSendJson(AMINO_RECIPIENT_A, "1000000"),
                aminoSendJson(AMINO_RECIPIENT_B, "1000000000"),
            )
        } else {
            listOf(aminoSendJson(AMINO_RECIPIENT_B, "1000000000"))
        }
    VerifySendScreen(
        state =
            VerifyTransactionUiModel(
                transaction =
                    TransactionDetailsUiModel(
                        token =
                            ValuedToken(
                                token = Coins.GaiaChain.ATOM,
                                value = value,
                                fiatValue = "",
                            ),
                        srcAddress = AMINO_SENDER,
                        srcVaultName = "Main Vault",
                        dstAddress = dstAddress,
                        networkFeeTokenValue = "0.0075 ATOM",
                        networkFeeFiatValue = "$0.03",
                        signAmino =
                            msgs.joinToString(separator = ",\n", prefix = "[\n", postfix = "\n]"),
                        isUnverifiedCosmosSign = unverified,
                        cosmosTransfers = transfers,
                    )
            ),
        isConsentsEnabled = false,
        hasToolbar = true,
        confirmTitle = stringResource(R.string.verify_swap_sign_button),
        onFastSignClick = {},
        onConfirm = {},
        onBackClick = {},
    )
}

private fun aminoSendJson(recipient: String, amount: String) =
    """  {
    "type": "cosmos-sdk/MsgSend",
    "value": {
      "from_address": "$AMINO_SENDER",
      "to_address": "$recipient",
      "amount": [{ "denom": "uatom", "amount": "$amount" }]
    }
  }"""

private const val AMINO_SENDER = "cosmos1x8n4jcc3jm8l4mjvzvcyvlz0ysgsd0e5svh5mw"
private const val AMINO_RECIPIENT_A = "cosmos1aaq6ccxt5xsu4wnxdzrvjx3g7xq2cvjhd8w0ax"
private const val AMINO_CONTRACT =
    "cosmos14hj2tavq8fpesdwxxcu44rty3hh90vhujrvcmstl4zr3txmfvw9s4hmalr"

private const val AMINO_CONTRACT_CALL_JSON =
    """  {
    "type": "wasm/MsgExecuteContract",
    "value": {
      "sender": "$AMINO_SENDER",
      "contract": "$AMINO_CONTRACT",
      "msg": { "swap": {} },
      "funds": [{ "denom": "uatom", "amount": "2000000" }]
    }
  }"""

private const val AMINO_RECIPIENT_B = "cosmos1bbz5u7e8v4yq2rf3lc0m9xgqh6x7d3n2kx5pfb"

/** The 32-byte digest from the reported case: opaque, and not calldata. */
private const val SIGN_MESSAGE_DIGEST =
    "0xfc2e852f3d6effd607b325d140a32237c00ef518b06e0b02c420ba62f9964bd8"

/** The Permit2 `PermitSingle` Uniswap asks for before a USDT swap, as the extension forwards it. */
private const val SIGN_MESSAGE_PERMIT_SINGLE =
    """{"domain":{"chainId":"1","name":"Permit2","verifyingContract":"0x000000000022d473030f116ddee9f6b43ac78ba3"},""" +
        """"message":{"details":{"amount":"1461501637330902918203684832716283019655932542975","expiration":"1792662996","nonce":"0","token":"0xdac17f958d2ee523a2206206994597c13d831ec7"},""" +
        """"sigDeadline":"1790072796","spender":"0x23617e59a5925b2a4bf75d73ff6711cd0b29de85"},"primaryType":"PermitSingle"}"""

/** The rows [SIGN_MESSAGE_PERMIT_SINGLE] decodes to once USDT has been resolved. */
private fun permitSingleRows(): List<DecodedFunctionParam> =
    listOf(
        DecodedFunctionParam(
            label = UiText.StringResource(R.string.typed_data_action),
            value = UiText.StringResource(R.string.typed_data_token_approval),
        ),
        DecodedFunctionParam(
            label = UiText.StringResource(R.string.typed_data_token),
            value = UiText.DynamicString("USDT"),
            copyableValue = "0xdac17f958d2ee523a2206206994597c13d831ec7",
            secondary = "0xdac17f958d2ee523a2206206994597c13d831ec7",
            logo = R.drawable.usdt,
        ),
        DecodedFunctionParam(
            label = UiText.StringResource(R.string.typed_data_approval_amount),
            value =
                UiText.FormattedText(R.string.decoded_function_unlimited_amount, listOf("USDT")),
            isWarning = true,
        ),
        DecodedFunctionParam(
            label = UiText.StringResource(R.string.typed_data_approval_expires),
            value = UiText.DynamicString("Oct 22, 2026, 1:26:36 PM"),
        ),
        DecodedFunctionParam(
            label = UiText.StringResource(R.string.erc20_approval_spender),
            value = UiText.DynamicString("0x23617e59a5925b2a4bf75d73ff6711cd0b29de85"),
            copyableValue = "0x23617e59a5925b2a4bf75d73ff6711cd0b29de85",
        ),
        DecodedFunctionParam(
            label = UiText.StringResource(R.string.decoded_function_deadline),
            value = UiText.DynamicString("Sep 22, 2026, 1:56:36 PM"),
        ),
    )

/** Real `transfer(address,uint256)` calldata: a 4-byte selector plus two 32-byte words. */
private const val SIGN_MESSAGE_CALLDATA =
    "0xa9059cbb0000000000000000000000009876543210fedcba9876543210fedcba98765432" +
        "0000000000000000000000000000000000000000000000000000000007735940"

/** Mainnet Cardano transaction 4303cc80…: three outputs, two carrying FLOW, as a dApp sends it. */
private const val CARDANO_SIGN_TX_ID =
    "4303cc8055daffa4a5930603845e3790c459ce2a7590e8d97b54cbd6033d8b46"
private const val CARDANO_SIGN_TX =
    "0x" +
        "84a400d90102868258202440bf7bf2498fd8958f137105e263b22eb36ca35ee3a1d5b9bd7193d1b6cb88028258" +
        "2029f8fcb093b31fbc7a70eb595d5c65eb7b4d9b39ee6aa2b3eef83e360b558315038258203d6daf54eb89098f" +
        "794295d5c628df9cc0c96f99149242e6942952f6b17ece450182582074245bcbb2afed788deb3729e2b28664f5" +
        "d739c4735cb7c6576f9ba6dacf0f1f02825820ce432f342e354b96569bbdcfe66c024265738677bcf5e5922d61" +
        "660609fcae0703825820f354731ef5518b1d084504564c8ecdd7b0fac81f8acb8e3a47e93bc56ac565cd010183" +
        "a300581d71c3e28c36c3447315ba5a56f33da6a6ddc1770a876a8d9f0cb3a97c4c01821a003d0900a1581c2d9d" +
        "b8a89f074aa045eab177f23a3395f62ced8b53499a9e4ad46c80a144464c4f571b000000011542d0ec028201d8" +
        "18590134d8799fd8799f581c636d0d0118a8933ac167d4c448150bb325deaf7a4fdfb44adc7f2f5affd8799fd8" +
        "799f581c636d0d0118a8933ac167d4c448150bb325deaf7a4fdfb44adc7f2f5affd8799fd8799fd8799f581ce3" +
        "9b5f40aa85fbc121a625d777a776eca1cb4c923426949c997d8828ffffffffd87980d8799fd8799f581c636d0d" +
        "0118a8933ac167d4c448150bb325deaf7a4fdfb44adc7f2f5affd8799fd8799fd8799f581ce39b5f40aa85fbc1" +
        "21a625d777a776eca1cb4c923426949c997d8828ffffffffd87980d8799f581cf5808c2c990d86da54bfc97d89" +
        "cee6efa20cd8461616359478d96b4c5820b623827076d8b01e7529a77d9f0a9c2fb863dc9aa36416a4ebb12f9d" +
        "0a6e7f15ffd8799fd87980d8799f1b000000011542d0ecff1a6aebf2e6d87980ff1a001e8480d87a80ff825839" +
        "01636d0d0118a8933ac167d4c448150bb325deaf7a4fdfb44adc7f2f5ae39b5f40aa85fbc121a625d777a776ec" +
        "a1cb4c923426949c997d8828821a001e8480a1581c2d9db8a89f074aa045eab177f23a3395f62ced8b53499a9e" +
        "4ad46c80a144464c4f571b000000020a24611982583901636d0d0118a8933ac167d4c448150bb325deaf7a4fdf" +
        "b44adc7f2f5ae39b5f40aa85fbc121a625d777a776eca1cb4c923426949c997d88281b000000017d8bd64e021a" +
        "0002ff51031a0c3923f2a100d901028182582062e8297eae4d6a606981e93afec220dda426b38d38c3f504efe7" +
        "ea44288a619458407a3961665a6ff209c4521b93f026d205c7ed3b31e0474e02a32519e6e840945681c93cd128" +
        "3825410e93e17bb631ec5959f113244a3a17cbe49494a45c6d3b0bf5f6"

/** [CARDANO_SIGN_TX] read the way the co-signer reads it, through the production decoder. */
private fun cardanoSignTxDecoded(): DecodedCustomMessage =
    DecodedCustomMessage.CardanoTransaction(
        cardanoTransactionRows(
            body = CardanoSignTx.decode(CardanoSignTx.body(CARDANO_SIGN_TX)),
            txHash = CardanoSignTx.digest(CARDANO_SIGN_TX),
            vaultCardanoKey = null,
        )
    )

/**
 * The sign_message Verify screen, which renders a reading of the payload above the payload itself.
 *
 * [decoded] `null` is the state before a reading lands — and the state this screen was always in: a
 * bare 32-byte digest with nothing saying that is what it is. [DecodedCustomMessage.Hash] names it.
 * The other two are the cases that carry real content.
 *
 * The digest is the one from issue reproduction: iOS labels it "Contract Function Call (fc2e852f)"
 * by reading its first four bytes as a selector, which is not what those bytes are.
 */
@Composable
private fun SignMessageDecodedPreview(
    decoded: DecodedCustomMessage?,
    message: String = SIGN_MESSAGE_DIGEST,
    method: String = "sign_message",
) {
    VerifySignMessageScreen(
        state =
            VerifySignMessageUiModel(
                model =
                    SignMessageTransactionUiModel(
                        method = method,
                        message = message,
                        decoded = decoded,
                    )
            ),
        hasToolbar = true,
        confirmTitle = stringResource(R.string.verify_swap_sign_button),
        onBackClick = {},
        onFastSignClick = {},
        onConfirm = {},
    )
}

@Composable
private fun SendTxDonePreview() {
    val ethCoin = Coins.Ethereum.ETH

    SendTxOverviewScreen(
        showToolbar = true,
        showSaveToAddressBook = true,
        transactionHash = "0x1a2b3c...d4e5f6",
        transactionLink = "https://etherscan.io/tx/0x1a2b3c",
        transactionStatus = TransactionStatus.Broadcasted,
        onComplete = {},
        onBack = {},
        onAddToAddressBook = {},
        tx =
            UiTransactionInfo(
                type = UiTransactionInfoType.Send,
                token = ValuedToken(token = ethCoin, value = "1.5", fiatValue = "$3,847.50"),
                from = "0xAbCdEf1234567890AbCdEf1234567890AbCdEf12",
                to = "0x9876543210FeDcBa9876543210FeDcBa98765432",
                memo = "",
                networkFeeTokenValue = "0.0024 ETH",
                networkFeeFiatValue = "$6.15",
            ),
        isTransactionDetailVisible = false,
        onTransactionDetailVisibleChange = {},
    )
}

@Composable
private fun DepositMintDonePreview() {
    SendTxOverviewScreen(
        showToolbar = true,
        showSaveToAddressBook = false,
        transactionHash = "EEBE3...69B9B",
        transactionLink = "",
        transactionStatus = TransactionStatus.Confirmed,
        onComplete = {},
        onBack = {},
        onAddToAddressBook = {},
        tx =
            TransactionTypeUiModel.Deposit(
                    DepositTransactionUiModel(
                        token =
                            ValuedToken(
                                token = Coins.MayaChain.CACAO,
                                value = "1 CACAO",
                                fiatValue = "$0.12",
                            ),
                        srcAddress = "maya12a9rpf9u2ul4x7nde8um6z3zm",
                        srcVaultName = "AE_QBTC_SAM",
                        dstAddress = "",
                        operation = "Mint",
                        pool = "ARB.GLD-0XAFD091F140C21770F4E5D53D26B2859AE97555AA",
                        memo = "+:ARB.GLD-0XAFD091F140C21770F4E5D53D26B2859AE97555AA",
                        networkFeeTokenValue = "0.2 CACAO",
                        networkFeeFiatValue = "$0.02",
                    )
                )
                .toUiTransactionInfo(),
        isTransactionDetailVisible = true,
        onTransactionDetailVisibleChange = {},
    )
}

@Composable
private fun ContentRowPreview() {
    Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ContentRow(text = "ABCD-1234") { UiIcon(drawableResId = R.drawable.ic_copy, size = 18.dp) }
        ContentRow(
            text =
                "https://vultisig.com/referral/very-long-referral-code-that-would-definitely-overflow-the-container-width"
        ) {
            UiIcon(drawableResId = R.drawable.ic_copy, size = 18.dp)
        }
    }
}

@Composable
private fun TierBottomSheetFullPreview() {
    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xFF1A2335)),
        contentAlignment = Alignment.BottomCenter,
    ) {
        TierDiscountBottomSheetContent(tier = TierType.BRONZE, onContinue = {})
    }
}

@Composable
private fun SwapErrorBeforePreview() {
    SwapScreen(
        state =
            SwapFormUiModel(
                formError =
                    UiText.DynamicString(
                        "ExactOutRoute: slippage tolerance exceeded; inputAmount 542891003 is higher than the desired 502212966"
                    ),
                isSwapDisabled = true,
            ),
        srcAmountTextFieldState = TextFieldState("1000"),
    )
}

@Composable
private fun SwapErrorPreview() {
    val errorMessage = "Price impact is too high. Try a smaller amount or a different token pair."
    SwapScreen(
        state =
            SwapFormUiModel(formError = UiText.DynamicString(errorMessage), isSwapDisabled = true),
        srcAmountTextFieldState = TextFieldState("1000"),
    )
}

@Composable
private fun ImportSeedphrasePreview() {
    ImportSeedphraseContent(
        state = ImportSeedphraseUiModel(wordCount = 0, expectedWordCount = 12),
        mnemonicFieldState = TextFieldState(),
        onBackClick = {},
        onImportClick = {},
    )
}

@Composable
private fun DeFiAccountListPreview() {
    val accounts =
        listOf(
            deFiAccount(
                chain = Chain.ThorChain,
                chainName = "THORChain",
                address = "thor1mtqtupwgjwn397w3dx9fqmqgzrjcal5yxz8q7v",
                fiat = "$32,201.15",
                native = "32,020.12 RUNE",
            ),
            deFiAccount(
                chain = Chain.Ethereum,
                chainName = "Ethereum",
                address = "0xAbCdEf1234567890AbCdEf1234567890AbCdEf12",
                fiat = "$7,400.00",
                assets = 4,
            ),
            deFiAccount(
                chain = Chain.MayaChain,
                chainName = "Maya",
                address = "maya1mtqtupwgjwn397w3dx9fqmqgzrjcal5yxz8q7v",
                fiat = "$1,240.50",
                assets = 3,
            ),
            deFiAccount(
                chain = Chain.Solana,
                chainName = "Solana",
                address = "8FE27ioQh3T7o22QsYVT5Re8NnHFqmFNbdqwiF3ywuZQ",
                fiat = "$990.00",
                assets = 3,
            ),
            deFiAccount(
                chain = Chain.Tron,
                chainName = "Tron",
                address = "TXYZopq123abc456def789ghi012jkl345mno678",
                fiat = "$865.75",
                native = "10,829.10 TRX",
            ),
        )

    Box(
        modifier =
            Modifier.fillMaxSize()
                .background(Theme.v2.colors.backgrounds.primary)
                .padding(horizontal = 16.dp, vertical = 24.dp)
    ) {
        Column(
            modifier =
                Modifier.background(
                    color = Theme.v2.colors.backgrounds.secondary,
                    shape = Theme.v2.radius.md,
                )
        ) {
            AccountList(
                onAccountClick = {},
                snackbarState = rememberVsSnackbarState(),
                accounts = accounts,
                isBalanceVisible = true,
                showAddress = false,
            )
        }
    }
}

private fun deFiAccount(
    chain: Chain,
    chainName: String,
    address: String,
    fiat: String,
    native: String? = null,
    assets: Int = 0,
): AccountUiModel =
    AccountUiModel(
        model = Address(chain = chain, address = address, accounts = emptyList()),
        chainName = chainName,
        logo = chain.logo,
        address = address,
        nativeTokenAmount = native,
        fiatAmount = fiat,
        assetsSize = assets,
    )

@Composable
private fun ShareQrKeysignPreview() {
    val context = LocalContext.current
    val usdcIcon = remember { BitmapFactory.decodeResource(context.resources, R.drawable.usdc) }
    ShareQrPreview(
        info =
            QrShareInfo(
                title = "Join Keysign",
                fields =
                    listOf(
                        QrShareField("Vault", "Honeypot Vault DKLS"),
                        QrShareField("Amount", "100 USDC", usdcIcon),
                        QrShareField("To", "0xe3F83...6CE1e8b2"),
                    ),
            )
    )
}

@Composable
private fun ShareQrKeysignSwapPreview() {
    val context = LocalContext.current
    val srcIcon = remember { BitmapFactory.decodeResource(context.resources, R.drawable.usdc) }
    val dstIcon = remember { BitmapFactory.decodeResource(context.resources, R.drawable.bitcoin) }
    ShareQrPreview(
        info =
            QrShareInfo(
                title = "Join Keysign Swap",
                fields =
                    listOf(
                        QrShareField("Vault", "Honeypot Vault DKLS"),
                        QrShareField("From", "100 USDC", srcIcon),
                        QrShareField("To", "0.0012 BTC", dstIcon),
                    ),
            )
    )
}

@Composable
private fun ShareQrKeygenPreview() {
    ShareQrPreview(
        info =
            QrShareInfo(
                title = "Join Keygen",
                fields =
                    listOf(
                        QrShareField("Vault", "Honeypot Vault DKLS"),
                        QrShareField("Type", "Fast Vault"),
                    ),
            )
    )
}

// Token logos and fiat balances are mocked, but the HeroContent shape
// (transfer / swap / unverified) matches what the production parser produces
// from a real Blockaid response.
@Composable
private fun BlockaidHeroVerifySendPreview() {
    VerifySendScreen(
        state = blockaidHeroSendState(),
        isConsentsEnabled = true,
        confirmTitle = "Sign",
        onFastSignClick = {},
        onConfirm = {},
        onConsentAddress = {},
        onConsentAmount = {},
        onBackClick = {},
        onConfirmScanning = {},
        onDismissScanning = {},
        hasToolbar = true,
    )
}

/**
 * THORChain Unbond "Function overview" confirmation (#5301). [after] = false reproduces the
 * reported bug: the generic "You're sending" header and raw `thor1…` From/To. [after] = true is the
 * fix — "Unbonding" header and From/To formatted as "VaultName (address)" (the destination is the
 * vault's own self-operated node, so it resolves to the vault name). Data mirrors the issue
 * screenshot.
 */
@Composable
private fun UnbondVerifyPreview(after: Boolean) {
    val nodeAddress = "thor12a9rpf9u2ulwuezxkh6uas4au7xnde8umdua5t"
    val tx =
        DepositTransactionUiModel(
            token = ValuedToken(token = Coins.ThorChain.RUNE, value = "0", fiatValue = "$0.00"),
            networkFeeTokenValue = "0.02 RUNE",
            networkFeeFiatValue = "$0.00843",
            srcAddress = nodeAddress,
            dstAddress = nodeAddress,
            srcVaultName = if (after) "Main Vault" else null,
            dstVaultName = if (after) "Main Vault" else null,
            memo = "UNBOND:$nodeAddress:75000000",
            titleRes =
                if (after) R.string.verify_deposit_unbonding else R.string.verify_deposit_sending,
        )
    VerifyDepositScreen(
        state = VerifyDepositUiModel(depositTransactionUiModel = tx, isLoading = false),
        hasToolbar = true,
        confirmTitle = stringResource(R.string.verify_swap_sign_button),
        onFastSignClick = {},
        onConfirm = {},
        onBackClick = {},
    )
}

@Composable
private fun VerifySendAllowDeathPreview() {
    val tao = Coins.Bittensor.TAO
    VerifySendScreen(
        state =
            VerifyTransactionUiModel(
                transaction =
                    TransactionDetailsUiModel(
                        token = ValuedToken(token = tao, value = "1.25", fiatValue = "$412.50"),
                        srcAddress = "5Ej64CJQSZFsPK4byPVCZhNWiYeRXnELwYw4KYQBq6yfvaQ3",
                        srcVaultName = "Main Vault",
                        dstAddress = "5DtJMgqtYZg6NyCM1KDkmgZ6nW7pKgL1fneDHQtwPjBrQuXG",
                        emptiesSenderAccount = true,
                        networkFeeFiatValue = "$0.07",
                        networkFeeTokenValue = "0.0002 TAO",
                    )
            ),
        isConsentsEnabled = true,
        confirmTitle = "Sign",
        onFastSignClick = {},
        onConfirm = {},
        onConsentAddress = {},
        onConsentAmount = {},
        onBackClick = {},
        onConfirmScanning = {},
        onDismissScanning = {},
        hasToolbar = true,
    )
}

@Composable
private fun VerifySendEmptyMemoPreview() {
    val rune = Coins.ThorChain.RUNE
    VerifySendScreen(
        state =
            VerifyTransactionUiModel(
                transaction =
                    TransactionDetailsUiModel(
                        token = ValuedToken(token = rune, value = "10", fiatValue = "$45.00"),
                        srcAddress = "thor1qqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqxf3l5h",
                        srcVaultName = "Main Vault",
                        dstAddress = "thor1zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz9k8lqe",
                        memo = "",
                        networkFeeFiatValue = "$0.02",
                        networkFeeTokenValue = "0.02 RUNE",
                    )
            ),
        isConsentsEnabled = true,
        confirmTitle = "Sign",
        onFastSignClick = {},
        onConfirm = {},
        onConsentAddress = {},
        onConsentAmount = {},
        onBackClick = {},
        onConfirmScanning = {},
        onDismissScanning = {},
        hasToolbar = true,
    )
}

@Composable
private fun BlockaidHeroVerifySwapPreview() {
    VerifySendScreen(
        state = blockaidHeroSwapState(),
        isConsentsEnabled = true,
        confirmTitle = "Sign",
        onFastSignClick = {},
        onConfirm = {},
        onConsentAddress = {},
        onConsentAmount = {},
        onBackClick = {},
        onConfirmScanning = {},
        onDismissScanning = {},
        hasToolbar = true,
    )
}

@Composable
private fun BlockaidHeroVerifyUnverifiedPreview() {
    VerifySendScreen(
        state = blockaidHeroUnverifiedState(),
        isConsentsEnabled = true,
        confirmTitle = "Sign",
        onFastSignClick = {},
        onConfirm = {},
        onConsentAddress = {},
        onConsentAmount = {},
        onBackClick = {},
        onConfirmScanning = {},
        onDismissScanning = {},
        hasToolbar = true,
    )
}

@Composable
private fun BlockaidHeroVerifyScanningPreview() {
    VerifySendScreen(
        state = blockaidHeroSendState().copy(txScanStatus = TransactionScanStatus.Scanning),
        isConsentsEnabled = true,
        confirmTitle = "Sign",
        onFastSignClick = {},
        onConfirm = {},
        onConsentAddress = {},
        onConsentAmount = {},
        onBackClick = {},
        onConfirmScanning = {},
        onDismissScanning = {},
        hasToolbar = true,
    )
}

@Composable
private fun BlockaidHeroVerifyNotScannedPreview() {
    VerifySendScreen(
        state =
            blockaidHeroSendState()
                .copy(
                    txScanStatus =
                        TransactionScanStatus.Error(
                            message = "chain not supported",
                            provider = "blockaid",
                        )
                ),
        isConsentsEnabled = true,
        confirmTitle = "Sign",
        onFastSignClick = {},
        onConfirm = {},
        onConsentAddress = {},
        onConsentAmount = {},
        onBackClick = {},
        onConfirmScanning = {},
        onDismissScanning = {},
        hasToolbar = true,
    )
}

@Composable
private fun BlockaidHeroDoneSendPreview() {
    TransactionDoneView(
        showToolbar = true,
        transactionHash = "0xabc123def456...",
        approveTransactionHash = "",
        transactionLink = "https://etherscan.io/tx/0xabc123",
        approveTransactionLink = "",
        onComplete = {},
        onBack = {},
        onUriClick = {},
        transactionTypeUiModel = TransactionTypeUiModel.Send(blockaidHeroSendDetails()),
    )
}

@Composable
private fun BlockaidHeroDoneSwapPreview() {
    TransactionDoneView(
        showToolbar = true,
        transactionHash = "0xabc123def456...",
        approveTransactionHash = "",
        transactionLink = "https://etherscan.io/tx/0xabc123",
        approveTransactionLink = "",
        onComplete = {},
        onBack = {},
        onUriClick = {},
        transactionTypeUiModel = TransactionTypeUiModel.Send(blockaidHeroSwapDetails()),
    )
}

// The three surfaces that named a swap provider as plain text, plus verify as the control. Each
// uses a provider whose logo getProviderLogo can resolve, so a missing icon means the surface is
// not wired up rather than that the provider has no drawable.
@Composable
private fun swapProviderDoneTx() =
    SwapTransactionUiModel(
        src = ValuedToken(token = Coins.Ethereum.ETH, value = "1.5", fiatValue = "$3,847.50"),
        dst = ValuedToken(token = Coins.Bitcoin.BTC, value = "0.0589", fiatValue = "$3,820.00"),
        networkFee = ValuedToken(token = Coins.Ethereum.ETH, value = "0.0024", fiatValue = "$6.15"),
        providerFee =
            ValuedToken(token = Coins.Ethereum.ETH, value = "0.0045", fiatValue = "$11.52"),
        totalFee = "$17.67",
        networkFeeFormatted = "0.0024 ETH ($6.15)",
        providerFeeFormatted = "0.0045 ETH ($11.52)",
        provider = "SwapKit",
        providerLabel = "SwapKit (CHAINFLIP)",
    )

@Composable
private fun SwapProviderTxDonePreview() {
    TransactionDoneView(
        showToolbar = true,
        transactionHash = "0xabc123def456...",
        approveTransactionHash = "",
        transactionLink = "https://etherscan.io/tx/0xabc123",
        approveTransactionLink = "",
        onComplete = {},
        onBack = {},
        onUriClick = {},
        transactionTypeUiModel = TransactionTypeUiModel.Swap(swapProviderDoneTx()),
    )
}

@Composable
private fun SwapProviderDetailSheetPreview() {
    TransactionDetailBottomSheet(
        item =
            TransactionHistoryItemUiModel.Swap(
                id = "2",
                txHash = "0xdef456",
                chain = "Ethereum",
                status = TransactionStatusUiModel.Confirmed,
                explorerUrl = "https://etherscan.io/tx/0xdef456",
                timestamp = 1_754_400_000_000,
                fromToken = "RUNE",
                fromAmount = "1,000.12",
                fromChain = "THORChain",
                fromTokenLogo = R.drawable.rune,
                toToken = "WBTC",
                toAmount = "0.1251",
                toChain = "Ethereum",
                toTokenLogo = R.drawable.wbtc,
                provider = "THORChain",
                providerLogo = getProviderLogo("THORChain"),
                fiatValue = "$1,116.28",
                fromAddress = "0xF43jf9840fkfjn38fk0dk9Ac5",
                toAddress = "0xF43jf9840fkfjn38fk0dk9Ac5",
                feeEstimate = "0.2 ETH",
            ),
        onDismiss = {},
        onViewExplorer = {},
    )
}

@Composable
private fun SwapProviderVerifyPreview() {
    VerifySwapScreen(
        state =
            VerifySwapUiModel(
                tx = swapProviderDoneTx(),
                consentAmount = true,
                consentReceiveAmount = true,
                consentAllowance = false,
                hasFastSign = true,
                vaultName = "Main Vault",
            ),
        hasToolbar = true,
        confirmTitle = "Sign",
        onFastSignClick = {},
        onConfirm = {},
        onBackClick = {},
    )
}

@Composable
private fun BlockaidPopupHighRiskPreview() {
    BlockaidPopupOverlay(
        title = "High risk transaction detected",
        description =
            "This transaction involves a malicious address. Interacting with it may compromise your assets. Proceed only if you are certain.",
        iconRes = R.drawable.ic_triangle_alert,
        iconColor = Theme.v2.colors.alerts.error,
    )
}

@Composable
private fun BlockaidPopupMediumRiskPreview() {
    BlockaidPopupOverlay(
        title = "Medium risk transaction detected",
        description =
            "This transaction involves a malicious address. Interacting with it may compromise your assets. Proceed only if you are certain.",
        iconRes = R.drawable.alert,
        iconColor = Theme.v2.colors.alerts.warning,
    )
}

/**
 * Renders the security scanner popup the way users actually see it: a modal sheet docked to the
 * bottom of the screen, sitting on top of a scrim that partially obscures the verify screen behind.
 * Hand-assembled here because the real popup is a [androidx.compose.material3.ModalBottomSheet]
 * that can't be captured statically.
 */
@Composable
private fun BlockaidPopupOverlay(
    title: String,
    description: String,
    iconRes: Int,
    iconColor: Color,
) {
    Box(modifier = Modifier.fillMaxSize().background(Theme.v2.colors.backgrounds.background)) {
        // Stand-in for the verify screen visible behind the modal.
        VerifySendScreen(
            state = blockaidHeroSendState(),
            isConsentsEnabled = true,
            confirmTitle = "Sign",
            onFastSignClick = {},
            onConfirm = {},
            onConsentAddress = {},
            onConsentAmount = {},
            onBackClick = {},
            onConfirmScanning = {},
            onDismissScanning = {},
            hasToolbar = true,
        )

        // Scrim — Material's bottom-sheet scrim is black @ ~32% alpha.
        Box(modifier = Modifier.fillMaxSize().background(Color(0x99000000)))

        // Sheet docked at the bottom with rounded top corners.
        Box(
            modifier =
                Modifier.fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(
                        color = Theme.v2.colors.backgrounds.background,
                        shape = RoundedCornerShape(topStart = 38.dp, topEnd = 38.dp),
                    )
        ) {
            SecurityScannerBottomSheetContent(
                contentStyle =
                    SecurityScannerBottomSheetStyle(
                        title = title,
                        description = description,
                        image = iconRes,
                        imageColor = iconColor,
                    ),
                securityScannerProvider = "blockaid",
                onDismissRequest = {},
                onContinueAnyway = {},
            )
        }
    }
}

@Composable
private fun BlockaidHeroDoneUnverifiedPreview() {
    TransactionDoneView(
        showToolbar = true,
        transactionHash = "0xabc123def456...",
        approveTransactionHash = "",
        transactionLink = "https://etherscan.io/tx/0xabc123",
        approveTransactionLink = "",
        onComplete = {},
        onBack = {},
        onUriClick = {},
        transactionTypeUiModel = TransactionTypeUiModel.Send(blockaidHeroUnverifiedDetails()),
    )
}

// ---- Fixtures ----

private fun blockaidHeroSendDetails(): TransactionDetailsUiModel {
    val ethCoin = Coins.Ethereum.ETH
    return TransactionDetailsUiModel(
        token = ValuedToken(token = ethCoin, value = "0", fiatValue = "$0.00"),
        srcAddress = "0xAbCdEf1234567890AbCdEf1234567890AbCdEf12",
        srcVaultName = "Honeypot Vault DKLS",
        dstAddress = "0x9876543210FeDcBa9876543210FeDcBa98765432",
        dstLabel = "Aave V3: Pool",
        memo =
            "0xa9059cbb000000000000000000000000fedcba98765432109876543210fedcba9876543200000000000000000000000000000000000000000000000000000000077359400",
        functionName = "Approve",
        functionSignature = "approve(address,uint256)",
        functionInputs =
            "[\n  {\"name\": \"spender\", \"value\": \"0x9876...432\"},\n  {\"name\": \"amount\", \"value\": \"125000000\"}\n]",
        networkFeeFiatValue = "$1.84",
        networkFeeTokenValue = "0.000482 ETH",
        heroContent =
            HeroContent.Send(
                title = "Approve",
                coin =
                    HeroCoinAmount(
                        amount = "125",
                        ticker = "USDC",
                        logo = "https://assets.coingecko.com/coins/images/6319/large/usdc.png",
                    ),
            ),
    )
}

private fun blockaidHeroSwapDetails(): TransactionDetailsUiModel {
    val ethCoin = Coins.Ethereum.ETH
    return TransactionDetailsUiModel(
        token = ValuedToken(token = ethCoin, value = "1.0", fiatValue = "$3,847.50"),
        srcAddress = "0xAbCdEf1234567890AbCdEf1234567890AbCdEf12",
        srcVaultName = "Honeypot Vault DKLS",
        dstAddress = "0x68b3465833fb72A70ecDF485E0e4C7bD8665Fc45",
        dstLabel = "Uniswap V3: Router 2",
        memo = "0x5ae401dc...",
        functionName = "Multicall",
        functionSignature = "multicall(uint256,bytes[])",
        functionInputs = "[{\"name\": \"deadline\", \"value\": \"1730000000\"}]",
        networkFeeFiatValue = "$4.15",
        networkFeeTokenValue = "0.00108 ETH",
        heroContent =
            HeroContent.Swap(
                title = "Multicall",
                from = HeroCoinAmount(amount = "1", ticker = "ETH", logo = ""),
                to =
                    HeroCoinAmount(
                        amount = "3,150.42",
                        ticker = "USDC",
                        logo = "https://assets.coingecko.com/coins/images/6319/large/usdc.png",
                    ),
            ),
    )
}

private fun blockaidHeroUnverifiedDetails(): TransactionDetailsUiModel {
    val ethCoin = Coins.Ethereum.ETH
    return TransactionDetailsUiModel(
        token = ValuedToken(token = ethCoin, value = "0", fiatValue = "$0.00"),
        srcAddress = "0xAbCdEf1234567890AbCdEf1234567890AbCdEf12",
        srcVaultName = "Honeypot Vault DKLS",
        dstAddress = "0x1F98431c8aD98523631AE4a59f267346ea31F984",
        dstLabel = "Unknown Contract",
        memo = "0xdeadbeef00000000000000000000000000000000",
        functionName = "Pause",
        functionSignature = "pause()",
        functionInputs = "[]",
        networkFeeFiatValue = "$0.95",
        networkFeeTokenValue = "0.00025 ETH",
        heroContent = HeroContent.Unverified,
    )
}

/**
 * The Send overview sheet with a finished scan, where tapping the header's mark opens the result.
 */
@Composable
private fun OverviewScanMarkPreview(risk: SecurityRiskLevel?) {
    var state by remember {
        mutableStateOf(
            blockaidHeroSendState()
                .copy(
                    txScanStatus =
                        TransactionScanStatus.Scanned(
                            SecurityScannerResult(
                                provider = "blockaid",
                                isSecure = risk == null,
                                riskLevel = risk ?: SecurityRiskLevel.NONE,
                                warnings = emptyList(),
                                description = null,
                                recommendations = "",
                            )
                        )
                )
        )
    }
    Box(Modifier.fillMaxSize().background(Theme.v2.colors.backgrounds.primary)) {
        VerifySendSheet(
            state = state,
            onDismissRequest = {},
            onFastSignClick = {},
            onConfirm = {},
            onDismissScanning = { state = state.copy(showScanningWarning = false) },
            onScanMarkClick = { state = state.copy(showScanningWarning = true) },
        )
    }
}

private fun blockaidHeroSendState() =
    VerifyTransactionUiModel(
        transaction = blockaidHeroSendDetails(),
        consentAddress = false,
        consentAmount = false,
        hasFastSign = true,
        txScanStatus =
            TransactionScanStatus.Scanned(
                SecurityScannerResult(
                    provider = "blockaid",
                    isSecure = true,
                    riskLevel = SecurityRiskLevel.NONE,
                    warnings = emptyList(),
                    description = "Transaction is safe",
                    recommendations = "",
                )
            ),
    )

private fun blockaidHeroSwapState() =
    VerifyTransactionUiModel(
        transaction = blockaidHeroSwapDetails(),
        consentAddress = false,
        consentAmount = false,
        hasFastSign = true,
        txScanStatus =
            TransactionScanStatus.Scanned(
                SecurityScannerResult(
                    provider = "blockaid",
                    isSecure = true,
                    riskLevel = SecurityRiskLevel.NONE,
                    warnings = emptyList(),
                    description = "Transaction is safe",
                    recommendations = "",
                )
            ),
    )

private fun blockaidHeroUnverifiedState() =
    VerifyTransactionUiModel(
        transaction = blockaidHeroUnverifiedDetails(),
        consentAddress = false,
        consentAmount = false,
        hasFastSign = true,
        // No security scanner result — this case maps to the title-only hero
        // because Blockaid couldn't simulate (chain unsupported / 0x function
        // body / network failure).
        txScanStatus = TransactionScanStatus.NotStarted,
    )

private enum class DappBannerVariant {
    FULL,
    NAME_ONLY,
    HOST_ONLY,
}

@Composable
private fun DappBannerVerifyPreview(variant: DappBannerVariant) {
    val metadata =
        when (variant) {
            DappBannerVariant.FULL ->
                DAppMetadata(
                    name = "Uniswap",
                    url = "https://app.uniswap.org/swap",
                    iconUrl = "https://app.uniswap.org/favicon.ico",
                )
            DappBannerVariant.NAME_ONLY -> DAppMetadata(name = "Uniswap", url = "", iconUrl = "")
            DappBannerVariant.HOST_ONLY ->
                DAppMetadata(name = "", url = "https://app.uniswap.org/swap", iconUrl = "")
        }
    VerifySendScreen(
        state = blockaidHeroSendState(),
        dappMetadata = metadata,
        isConsentsEnabled = false,
        confirmTitle = "Sign",
        onFastSignClick = {},
        onConfirm = {},
        onConsentAddress = {},
        onConsentAmount = {},
        onBackClick = {},
        onConfirmScanning = {},
        onDismissScanning = {},
        hasToolbar = true,
    )
}

@Composable
private fun DappBannerSendDonePreview() {
    val ethCoin = Coins.Ethereum.ETH
    SendTxOverviewScreen(
        showToolbar = true,
        showSaveToAddressBook = true,
        transactionHash = "0x1a2b3c...d4e5f6",
        transactionLink = "https://etherscan.io/tx/0x1a2b3c",
        transactionStatus = TransactionStatus.Broadcasted,
        onComplete = {},
        onBack = {},
        onAddToAddressBook = {},
        tx =
            UiTransactionInfo(
                type = UiTransactionInfoType.Send,
                token = ValuedToken(token = ethCoin, value = "1.5", fiatValue = "$3,847.50"),
                from = "0xAbCdEf1234567890AbCdEf1234567890AbCdEf12",
                to = "0x9876543210FeDcBa9876543210FeDcBa98765432",
                memo = "",
                networkFeeTokenValue = "0.0024 ETH",
                networkFeeFiatValue = "$6.15",
            ),
        isTransactionDetailVisible = false,
        onTransactionDetailVisibleChange = {},
        dappMetadata =
            DAppMetadata(
                name = "Uniswap",
                url = "https://app.uniswap.org/swap",
                iconUrl = "https://app.uniswap.org/favicon.ico",
            ),
    )
}

private fun dappBannerSignMessageModel() =
    SignMessageTransactionUiModel(
        method = "personal_sign",
        message = "app.uniswap.org wants you to sign in with your Ethereum account.",
        decoded =
            DecodedCustomMessage.Text(
                "app.uniswap.org wants you to sign in with your Ethereum account."
            ),
    )

private fun dappBannerSignMessageMetadata() =
    DAppMetadata(
        name = "Uniswap",
        url = "https://app.uniswap.org",
        iconUrl = "https://app.uniswap.org/favicon.ico",
    )

@Composable
private fun DappBannerSignMessageVerifyPreview() {
    VerifySignMessageScreen(
        state = VerifySignMessageUiModel(model = dappBannerSignMessageModel()),
        dappMetadata = dappBannerSignMessageMetadata(),
        hasToolbar = true,
        confirmTitle = stringResource(R.string.verify_swap_sign_button),
        onBackClick = {},
        onFastSignClick = {},
        onConfirm = {},
    )
}

@Composable
private fun DappBannerSignMessageDonePreview() {
    TransactionDoneView(
        showToolbar = true,
        transactionHash = "0x8f3a1c2e9b7d4f60a5e1c3b2d4f6a8c0e2b4d6f8a0c2e4b6d8f0a2c4e6b8d0f21b",
        approveTransactionHash = "",
        transactionLink = "",
        approveTransactionLink = "",
        onComplete = {},
        onBack = {},
        onUriClick = {},
        transactionTypeUiModel = TransactionTypeUiModel.SignMessage(dappBannerSignMessageModel()),
        dappMetadata = dappBannerSignMessageMetadata(),
    )
}

@Composable
private fun SelectChainPopupPreview() {
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current

    val networks =
        listOf(
            Chain.Ethereum.toNetworkUiModel(),
            Chain.Bitcoin.toNetworkUiModel(),
            Chain.Solana.toNetworkUiModel(),
            Chain.ThorChain.toNetworkUiModel(),
            Chain.MayaChain.toNetworkUiModel(),
            Chain.BitcoinCash.toNetworkUiModel(),
            Chain.Hyperliquid.toNetworkUiModel(),
            Chain.TerraClassic.toNetworkUiModel(),
        )

    val pressX = with(density) { (configuration.screenWidthDp.dp / 2).toPx() }
    val pressY = with(density) { (configuration.screenHeightDp.dp / 2).toPx() }

    SwapScreen(state = SwapFormUiModel(), srcAmountTextFieldState = TextFieldState())

    SelectPopup(
        uiModel =
            SelectPopupUiModel(
                items = networks,
                initialIndex = 2,
                isLongPressActive = true,
                pressPosition = Offset(pressX, pressY),
            ),
        key = { it.chain },
        onItemSelected = {},
        itemContent = { item, distanceFromCenter ->
            ChainSelectorPickerItem(item = item, distanceFromCenter = distanceFromCenter)
        },
    )
}

private fun securedAssetCoin(ticker: String, contractAddress: String): Coin =
    Coins.ThorChain.RUNE.copy(
        ticker = ticker,
        logo = ticker.lowercase(),
        contractAddress = contractAddress,
        isNativeToken = false,
        decimal = 8,
    )

@Composable
private fun TokenSelectionSecuredPreview() {
    val coins =
        listOf(
            securedAssetCoin("USDC", "eth-usdc-0xa0b86991c6218b36c1d19d4a2e9eb0ce3606eb48"),
            securedAssetCoin("USDT", "eth-usdt-0xdac17f958d2ee523a2206206994597c13d831ec7"),
            securedAssetCoin("ETH", "eth-eth"),
            securedAssetCoin("USDC", "bsc-usdc-0x8ac76a51cc950d9822d68b83fe1ad97b32cd580d"),
            securedAssetCoin("VVV", "base-vvv-0xacfe6019ed1a7dc6f7b508c02d1b04ec88cc21bf"),
            securedAssetCoin("BCH", "bch-bch"),
            securedAssetCoin("BNB", "bsc-bnb"),
            securedAssetCoin("BTCB", "bsc-btcb-0x7130d2a12b9bcbfae4f2634d864a1ee1ce3ead9c"),
            securedAssetCoin("BUSD", "bsc-busd-0xe9e7cea3dedca5984780bafc599bd69add087d56"),
            securedAssetCoin("ETH", "base-eth"),
            securedAssetCoin("USDC", "avax-usdc-0xb97ef9ef8734c71904d8002f8b6bc66dd9c48a6e"),
            securedAssetCoin("USDT", "bsc-usdt-0x55d398326f99059ff775485246999027b3197955"),
        )
    TokenSelectionScreen(
        searchTextFieldState = TextFieldState(),
        state =
            com.vultisig.wallet.ui.models.token.TokenSelectionUiModel(
                tokens =
                    coins.mapIndexed { index, coin ->
                        com.vultisig.wallet.ui.models.token.TokenUiModel(
                            isEnabled = index < 2,
                            coin = coin,
                        )
                    }
            ),
        hasCustomToken = false,
    )
}

/**
 * Renders the swap destination picker over the swap form. `showSecured = false` reproduces the
 * pre-fix catalog (no THORChain secured assets); `showSecured = true` adds them with their
 * "Secured" badge (issue #5251).
 */
@Composable
private fun SelectAssetSecuredPreview(showSecured: Boolean) {
    SwapScreen(state = SwapFormUiModel(), srcAmountTextFieldState = TextFieldState())

    val heldAssets =
        listOf(
            AssetUiModel(
                token = Coins.ThorChain.RUNE,
                logo = getCoinLogo(Coins.ThorChain.RUNE.logo),
                title = "RUNE",
                subtitle = Chain.ThorChain.raw,
                amount = "128.42",
                value = "$591.30",
            ),
            AssetUiModel(
                token = Coins.ThorChain.TCY,
                logo = getCoinLogo(Coins.ThorChain.TCY.logo),
                title = "TCY",
                subtitle = Chain.ThorChain.raw,
                amount = "40.00",
                value = "$12.60",
            ),
        )
    val catalogAssets =
        listOfNotNull(
            AssetUiModel(
                token = Coins.ThorChain.RUJI,
                logo = getCoinLogo(Coins.ThorChain.RUJI.logo),
                title = "RUJI",
                subtitle = Chain.ThorChain.raw,
                amount = "0",
                value = "0",
                isDisabled = true,
            ),
            securedAssetCoin(ticker = "BTC", contractAddress = "btc-btc")
                .let { coin ->
                    AssetUiModel(
                        token = coin,
                        logo = getCoinLogo(coin.logo),
                        title = coin.ticker,
                        subtitle = Chain.ThorChain.raw,
                        amount = "0",
                        value = "0",
                        isDisabled = true,
                        isSecuredAsset = true,
                    )
                }
                .takeIf { showSecured },
            securedAssetCoin(ticker = "ETH", contractAddress = "eth-eth")
                .let { coin ->
                    AssetUiModel(
                        token = coin,
                        logo = getCoinLogo(coin.logo),
                        title = coin.ticker,
                        subtitle = Chain.ThorChain.raw,
                        amount = "0",
                        value = "0",
                        isDisabled = true,
                        isSecuredAsset = true,
                    )
                }
                .takeIf { showSecured },
            // Two different chains' USDC both survive as distinct rows (Johnny's P1: same
            // ticker on different underlying chains must not collide/drop one).
            securedAssetCoin(
                    ticker = "USDC",
                    contractAddress = "eth-usdc-0xa0b86991c6218b36c1d19d4a2e9eb0ce3606eb48",
                )
                .let { coin ->
                    AssetUiModel(
                        token = coin,
                        logo = getCoinLogo(coin.logo),
                        title = coin.ticker,
                        subtitle = Chain.ThorChain.raw,
                        amount = "0",
                        value = "0",
                        isDisabled = true,
                        isSecuredAsset = true,
                    )
                }
                .takeIf { showSecured },
            securedAssetCoin(
                    ticker = "USDC",
                    contractAddress = "avax-usdc-0xb97ef9ef8734c71904d8002f8b6bc66dd9c48a6e",
                )
                .let { coin ->
                    AssetUiModel(
                        token = coin,
                        logo = getCoinLogo(coin.logo),
                        title = coin.ticker,
                        subtitle = Chain.ThorChain.raw,
                        amount = "0",
                        value = "0",
                        isDisabled = true,
                        isSecuredAsset = true,
                    )
                }
                .takeIf { showSecured },
        )

    SelectAssetScreen(
        state =
            SelectAssetUiModel(
                selectedChain = Chain.ThorChain,
                chains =
                    listOf(Chain.ThorChain, Chain.Bitcoin, Chain.Ethereum).map {
                        it.toNetworkUiModel()
                    },
                assets = heldAssets + catalogAssets,
            ),
        searchFieldState = TextFieldState(),
        onAssetClick = {},
        onSelectChain = {},
        onAddCustomTokenClick = {},
    )
}

/**
 * Renders the real verify card with a mocked decoded `approve(USDC, ∞)` call. `useRichRows = false`
 * strips the decoded rows so the raw-JSON variant renders; `useRichRows = true` shows the labelled
 * rows with copy icons. Both variants are otherwise identical.
 */
@Composable
private fun VerifyDecodedSendPreview(expanded: Boolean = false, useRichRows: Boolean = true) {
    VerifySendScreen(
        state = decodedApproveSendState(useRichRows),
        isConsentsEnabled = false,
        confirmTitle = "Sign",
        onFastSignClick = {},
        onConfirm = {},
        onConsentAddress = {},
        onConsentAmount = {},
        onBackClick = {},
        onConfirmScanning = {},
        onDismissScanning = {},
        hasToolbar = true,
        initiallyExpandedDetails = expanded,
    )
}

private fun decodedApproveSendState(useRichRows: Boolean): VerifyTransactionUiModel {
    val ethCoin = Coins.Ethereum.ETH
    val spender = "0x7a250d5630b4cf539739df2c5dacb4c659f2488d"
    val rawArgs =
        "[\"$spender\",\"115792089237316195423570985008687907853269984665640564039457584007913129639935\"]"
    val richRows =
        listOf(
            DecodedFunctionParam(
                label = UiText.StringResource(R.string.erc20_approval_spender),
                value = UiText.DynamicString(spender),
                copyableValue = spender,
                secondary = "Uniswap V2 Router",
            ),
            DecodedFunctionParam(
                label = UiText.StringResource(R.string.decoded_function_amount),
                value =
                    UiText.FormattedText(
                        R.string.decoded_function_unlimited_amount,
                        listOf("USDC"),
                    ),
                isWarning = true,
            ),
        )
    val tx =
        TransactionDetailsUiModel(
            token = ValuedToken(token = ethCoin, value = "0", fiatValue = "$0.00"),
            srcAddress = "0xAbCdEf1234567890AbCdEf1234567890AbCdEf12",
            srcVaultName = "Honeypot Vault DKLS",
            // Realistic mock: approve(USDC, spender) — the call's destination is the USDC token
            // contract, not the spender. `dstContractLabel` stays null because the USDC contract
            // isn't on the [KnownEvmContracts] allowlist; the user sees "USDC" via `dstLabel`
            // and the Uniswap V2 Router label only surfaces on the spender row.
            dstAddress = "0xa0b86991c6218b36c1d19d4a2e9eb0ce3606eb48",
            dstLabel = "USDC",
            functionName = "Approve",
            functionSignature = "approve(address,uint256)",
            functionInputs = rawArgs,
            isUnlimitedApproval = true,
            approvalSpender = spender,
            approvalTokenTicker = "USDC",
            dstContractLabel = null,
            decodedFunctionParams = if (useRichRows) richRows else null,
            networkFeeFiatValue = "$1.84",
            networkFeeTokenValue = "0.000482 ETH",
            heroContent =
                HeroContent.Send(
                    title = "Approve",
                    coin =
                        HeroCoinAmount(
                            amount = "Unlimited",
                            ticker = "USDC",
                            logo = "https://assets.coingecko.com/coins/images/6319/large/usdc.png",
                        ),
                ),
        )
    return VerifyTransactionUiModel(
        transaction = tx,
        consentAddress = false,
        consentAmount = false,
        hasFastSign = false,
        txScanStatus =
            TransactionScanStatus.Scanned(
                SecurityScannerResult(
                    provider = "blockaid",
                    isSecure = true,
                    riskLevel = SecurityRiskLevel.NONE,
                    warnings = emptyList(),
                    description = "Transaction is safe",
                    recommendations = "",
                )
            ),
    )
}

/**
 * Renders the real verify card with a mocked decoded Uniswap Universal Router `execute(...)` call
 * (V3_SWAP_EXACT_IN USDC → DAI). `useUrRows = false` shows the generic positional decoder that
 * can't see inside `bytes[]`; `useUrRows = true` shows the four labelled swap rows.
 */
@Composable
private fun VerifyUniversalRouterPreview(expanded: Boolean = true, useUrRows: Boolean = true) {
    VerifySendScreen(
        state = decodedUniversalRouterSendState(useUrRows),
        isConsentsEnabled = false,
        confirmTitle = "Sign",
        onFastSignClick = {},
        onConfirm = {},
        onConsentAddress = {},
        onConsentAmount = {},
        onBackClick = {},
        onConfirmScanning = {},
        onDismissScanning = {},
        hasToolbar = true,
        initiallyExpandedDetails = expanded,
    )
}

private fun decodedUniversalRouterSendState(useUrRows: Boolean): VerifyTransactionUiModel {
    val ethCoin = Coins.Ethereum.ETH
    val urAddress = "0x66a9893cc07d91d95644aedd05d03f95e1dba8af"
    val usdc = "0xa0b86991c6218b36c1d19d4a2e9eb0ce3606eb48"
    val dai = "0x6b175474e89094c44da98b954eedeac495271d0f"
    // Realistic V3_SWAP_EXACT_IN inputs blob — the same shape the 4byte path emits for a
    // 1 USDC → 0.99 DAI Universal Router swap.
    val v3SwapInput =
        "0x" +
            "0000000000000000000000001111111111111111111111111111111111111111" +
            "00000000000000000000000000000000000000000000000000000000000f4240" +
            "0000000000000000000000000000000000000000000000000dbd2fca82fa0000" +
            "00000000000000000000000000000000000000000000000000000000000000a0" +
            "0000000000000000000000000000000000000000000000000000000000000001" +
            "0000000000000000000000000000000000000000000000000000000000000002" +
            "000000000000000000000000a0b86991c6218b36c1d19d4a2e9eb0ce3606eb48" +
            "0000000000000000000000006b175474e89094c44da98b954eedeac495271d0f"
    val rawArgs = """["0x08",["$v3SwapInput"],"0"]"""
    val urRows =
        listOf(
            DecodedFunctionParam(
                label = UiText.StringResource(R.string.decoded_function_from_token),
                value = UiText.DynamicString("USDC"),
                copyableValue = usdc,
                secondary = usdc,
            ),
            DecodedFunctionParam(
                label = UiText.StringResource(R.string.decoded_function_amount_in),
                value = UiText.DynamicString("1 USDC"),
            ),
            DecodedFunctionParam(
                label = UiText.StringResource(R.string.decoded_function_to_token),
                value = UiText.DynamicString("DAI"),
                copyableValue = dai,
                secondary = dai,
            ),
            DecodedFunctionParam(
                label = UiText.StringResource(R.string.decoded_function_min_amount_out),
                value = UiText.DynamicString("0.99 DAI"),
            ),
        )
    val genericRows =
        listOf(
            DecodedFunctionParam(
                label = UiText.DynamicString("#1 (bytes)"),
                value = UiText.DynamicString("0x08"),
            ),
            DecodedFunctionParam(
                label = UiText.DynamicString("#2 (bytes[])"),
                value = UiText.DynamicString("[$v3SwapInput]".take(64) + "…"),
            ),
            DecodedFunctionParam(
                label = UiText.DynamicString("#3 (uint256)"),
                value = UiText.DynamicString("0"),
            ),
        )
    val tx =
        TransactionDetailsUiModel(
            token = ValuedToken(token = ethCoin, value = "0", fiatValue = "$0.00"),
            srcAddress = "0xAbCdEf1234567890AbCdEf1234567890AbCdEf12",
            srcVaultName = "Honeypot Vault DKLS",
            dstAddress = urAddress,
            dstContractLabel = "Uniswap Universal Router V2",
            functionName = "Execute",
            functionSignature = "execute(bytes,bytes[],uint256)",
            functionInputs = rawArgs,
            decodedFunctionParams = if (useUrRows) urRows else genericRows,
            isUniversalRouterSwap = useUrRows,
            networkFeeFiatValue = "$2.41",
            networkFeeTokenValue = "0.000632 ETH",
        )
    return VerifyTransactionUiModel(
        transaction = tx,
        consentAddress = false,
        consentAmount = false,
        hasFastSign = false,
        txScanStatus = TransactionScanStatus.NotStarted,
    )
}

@Composable
private fun ShareQrPreview(info: QrShareInfo) {
    val context = LocalContext.current
    val bgColor = Theme.v2.colors.backgrounds.primary
    val bitmap =
        remember(info) {
            val entry =
                EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    ShareQrPreviewEntryPoint::class.java,
                )
            val qr =
                entry
                    .generateQrBitmap()
                    .invoke(
                        "vultisig://preview/${info.title.replace(" ", "_")}",
                        Color.White.toArgb(),
                        Color.Transparent.toArgb(),
                        null,
                    )
            val logo = BitmapFactory.decodeResource(context.resources, R.drawable.logo)
            entry.makeQrCodeBitmapShareFormat().invoke(context, qr, bgColor.toArgb(), logo, info)
        }
    Box(
        modifier = Modifier.fillMaxSize().background(bgColor).padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * The "Claim your QBTC" promo banner on the Bitcoin chain-detail screen, surfaced via
 * `showQbtcClaimBanner = true`.
 */
@Composable
private fun BtcDetailClaimPreview() {
    ChainTokensScreen(
        uiModel =
            ChainTokensUiModel(
                chainName = "Bitcoin",
                chainAddress = "btc1qPgm5x8d3f4a2b9c0e1f2g3h4i5j6k97b454",
                totalBalance = "$31,010.77",
                chainLogo = R.drawable.bitcoin,
                explorerURL = "https://mempool.space/",
                showQbtcClaimBanner = true,
                tokens =
                    listOf(
                        ChainTokenUiModel(
                            id = "btc-1",
                            name = "BTC",
                            balance = "0.4372 BTC",
                            fiatBalance = "$31,010.77",
                            price = "$76,694.00",
                            tokenLogo = R.drawable.bitcoin,
                            chainLogo = R.drawable.bitcoin,
                        )
                    ),
            ),
        onBackClick = {},
        onRefresh = {},
        onShowSearchBar = {},
        onHideSearchBar = {},
        onSend = {},
        onSwap = {},
        onBuy = {},
        onDeposit = {},
        onReceive = {},
        onHistory = {},
        onSelectTokens = {},
        onTokenClick = {},
        onClaimQbtc = {},
    )
}

/** An Ethereum chain-detail list long enough to scroll under the floating Wallet/DeFi bar. */
@Composable
private fun EthDetailTokensPreview() {
    val tokens =
        listOf(
            "ETH" to R.drawable.ethereum,
            "USDC" to R.drawable.usdc,
            "USDT" to R.drawable.usdt,
            "DAI" to R.drawable.dai,
            "WBTC" to R.drawable.wbtc,
            "WETH" to R.drawable.weth,
            "LINK" to R.drawable.link,
            "UNI" to R.drawable.uni,
            "AAVE" to R.drawable.aave,
            "PEPE" to R.drawable.pepe,
            "SHIB" to R.drawable.shib,
        )
    BottomNavigatorOverlay(
        isNavigatorVisible = true,
        activeType = CryptoConnectionType.Wallet,
        onTypeClick = {},
        onCameraClick = {},
    ) {
        ChainTokensScreen(
            uiModel =
                ChainTokensUiModel(
                    chainName = "Ethereum",
                    chainAddress = "0x14f6a2b9c0e1f2a3b4c5d6e7f8a9b0c1d2e389b6",
                    totalBalance = "$4,210.55",
                    chainLogo = R.drawable.ethereum,
                    explorerURL = "https://etherscan.io/",
                    tokens =
                        tokens.map { (symbol, logo) ->
                            ChainTokenUiModel(
                                id = "$symbol-Ethereum",
                                name = symbol,
                                balance = "12.5 $symbol",
                                fiatBalance = "$382.78",
                                price = "$30.62",
                                tokenLogo = logo,
                                chainLogo = R.drawable.ethereum,
                            )
                        },
                ),
            onBackClick = {},
            onRefresh = {},
            onShowSearchBar = {},
            onHideSearchBar = {},
            onSend = {},
            onSwap = {},
            onBuy = {},
            onDeposit = {},
            onReceive = {},
            onHistory = {},
            onSelectTokens = {},
            onTokenClick = {},
        )
    }
}

/**
 * The bottom "Claim QBTC" CTA on the QBTC chain-detail screen, surfaced via `showClaimQbtcButton =
 * true`.
 */
@Composable
private fun QbtcDetailClaimPreview() {
    ChainTokensScreen(
        uiModel =
            ChainTokensUiModel(
                chainName = "Quantum Bitcoin",
                chainAddress = "btc1qPgm5x8d3f4a2b9c0e1f2g3h4i5j6k97b454",
                totalBalance = "$31,010.77",
                chainLogo = R.drawable.qbtc,
                explorerURL = "https://mempool.space/",
                showClaimQbtcButton = true,
                tokens =
                    listOf(
                        ChainTokenUiModel(
                            id = "qbtc-1",
                            name = "QBTC",
                            balance = "0.4372 QBTC",
                            fiatBalance = "$31,010.77",
                            price = "$76,694.00",
                            tokenLogo = R.drawable.qbtc,
                            chainLogo = R.drawable.qbtc,
                        )
                    ),
            ),
        onBackClick = {},
        onRefresh = {},
        onShowSearchBar = {},
        onHideSearchBar = {},
        onSend = {},
        onSwap = {},
        onBuy = {},
        onDeposit = {},
        onReceive = {},
        onHistory = {},
        onSelectTokens = {},
        onTokenClick = {},
        onClaimQbtc = {},
    )
}

@Composable
private fun QbtcClaimSelectingPreview() {
    val utxos =
        listOf(
            QbtcClaimUtxoUiModel(
                key = "a3f1:0",
                shortId = "a3f1…8d2c:0",
                subtitleConfirmations = 142,
                qbtcAmount = "0.75 QBTC",
                btcAmount = "0.75 BTC",
            ),
            QbtcClaimUtxoUiModel(
                key = "b7c4:2",
                shortId = "b7c4…1e9f:2",
                subtitleConfirmations = 38,
                qbtcAmount = "0.25 QBTC",
                btcAmount = "0.25 BTC",
            ),
            QbtcClaimUtxoUiModel(
                key = "d9e2:1",
                shortId = "d9e2…4a7b:1",
                subtitleConfirmations = 7,
                qbtcAmount = "0.10 QBTC",
                btcAmount = "0.10 BTC",
            ),
            QbtcClaimUtxoUiModel(
                key = "f0a1:0",
                shortId = "f0a1…22c5:0",
                subtitleConfirmations = 91,
                qbtcAmount = "0.20 QBTC",
                btcAmount = "0.20 BTC",
            ),
            QbtcClaimUtxoUiModel(
                key = "9b6e:3",
                shortId = "9b6e…77fa:3",
                subtitleConfirmations = 256,
                qbtcAmount = "0.15 QBTC",
                btcAmount = "0.15 BTC",
            ),
            QbtcClaimUtxoUiModel(
                key = "4c2d:0",
                shortId = "4c2d…be10:0",
                subtitleConfirmations = 12,
                qbtcAmount = "0.05 QBTC",
                btcAmount = "0.05 BTC",
            ),
            QbtcClaimUtxoUiModel(
                key = "e8f7:1",
                shortId = "e8f7…3d44:1",
                subtitleConfirmations = 504,
                qbtcAmount = "0.00 QBTC",
                btcAmount = "0.00 BTC",
            ),
        )
    val state =
        QbtcClaimUiState.Selecting(
            utxos = utxos,
            selectedKeys = utxos.take(5).map { it.key }.toSet(),
            totalSelectedSats = 125_000_000L,
            totalEligibleSats = 150_000_000L,
            canConfirm = true,
            isAllSelected = false,
        )
    QbtcClaimScreen(
        state = state,
        isFastVault = true,
        onBackClick = {},
        onToggle = {},
        onConfirm = {},
        onStartSecureVault = {},
        onRetry = {},
    )
}

/**
 * The QBTC claim co-sign pairing step, now rendered via the shared PeerDiscoveryScreen. The QR is
 * built exactly like [com.vultisig.wallet.ui.models.qbtc.QbtcClaimViewModel.renderPairingQr] —
 * black-on-white, no logo — so the painter's intrinsic size matches production. Shown in the
 * waiting state of a 2-device co-sign ("1 of 2", one device still to scan).
 */
@Composable
private fun QbtcClaimPairingPreview() {
    val context = LocalContext.current
    val qr = remember {
        val entry =
            EntryPointAccessors.fromApplication(
                context.applicationContext,
                ShareQrPreviewEntryPoint::class.java,
            )
        val deepLink =
            "https://vultisig.com?type=SignTransaction&resharePrefix=0&vault=03a1b2c3" +
                "&jsonData=" +
                "H4sIAAAAAAAA_y2OQQ6CMBBF7zJrFy1Q2rIzkRhciAvdGBfYTrCJgGlL1Bju" +
                "biTu5r2X-fMnsK7vIIPe9Q5KZIxnPGM5zxjnGUtZyhJWZJxJkQqRZpKkUmRS" +
                "ZHLPF_kRbEpyqLclNtyV-7LQ3ko9-Wxqo7VqTpX5-pSXatbdatu1b16VI_qW" +
                "T2rV_WuPtSn-lJf62v9rb_1r_42IIAdwAEcwRm8wAd8wQ_8AQ"
        val bitmap =
            entry
                .generateQrBitmap()
                .invoke(deepLink, Color.White.toArgb(), Color.Transparent.toArgb(), null)
        BitmapPainter(bitmap.asImageBitmap(), filterQuality = FilterQuality.None)
    }
    QbtcClaimScreen(
        state =
            QbtcClaimUiState.Pairing(
                qr = qr,
                joinedDevices = emptyList(),
                localPartyId = "Pixel 9 Pro-C3D4",
                minimumDevices = 2,
            ),
        isFastVault = false,
        onBackClick = {},
        onToggle = {},
        onConfirm = {},
        onStartSecureVault = {},
        onRetry = {},
    )
}

@Composable
private fun QbtcClaimDonePreview() {
    QbtcClaimScreen(
        state =
            QbtcClaimUiState.Done(
                txHash = "774365959AC251DA340851945A053D508A5F2F6CE98861556F83783C72E9CAFC",
                totalSats = 5607L,
                explorerUrl =
                    "https://explorer.qbtc.net/qbtc/tx/774365959AC251DA340851945A053D508A5F2F6CE98861556F83783C72E9CAFC",
            ),
        isFastVault = true,
        onBackClick = {},
        onToggle = {},
        onConfirm = {},
        onStartSecureVault = {},
        onRetry = {},
    )
}

@Composable
private fun QbtcClaimErrorPreview() {
    QbtcClaimScreen(
        state = QbtcClaimUiState.Failed(error = QbtcClaimError.BROADCAST_UNAVAILABLE),
        isFastVault = true,
        onBackClick = {},
        onToggle = {},
        onConfirm = {},
        onStartSecureVault = {},
        onRetry = {},
    )
}

@Composable
private fun QbtcClaimBlockedPreview() {
    QbtcClaimScreen(
        state = QbtcClaimUiState.Blocked(reason = QbtcClaimBlockedReason.NoUtxos),
        isFastVault = true,
        onBackClick = {},
        onToggle = {},
        onConfirm = {},
        onStartSecureVault = {},
        onRetry = {},
    )
}

// The "all maturing" empty state for issue #4798 — no UTXO is claimable yet.
@Composable
private fun QbtcClaimMaturingPreview() {
    QbtcClaimScreen(
        state =
            QbtcClaimUiState.Maturing(
                utxos =
                    listOf(
                        QbtcClaimMaturingUtxoUiModel(
                            key = "a3f1:0",
                            shortId = "a3f1…8d2c:0",
                            confirmationsCount = "112/144",
                            remainingBlocks = 32,
                            qbtcAmount = "0.75 QBTC",
                            btcAmount = "0.75 BTC",
                        ),
                        QbtcClaimMaturingUtxoUiModel(
                            key = "b7c4:2",
                            shortId = "b7c4…1e9f:2",
                            confirmationsCount = "58/144",
                            remainingBlocks = 86,
                            qbtcAmount = "0.25 QBTC",
                            btcAmount = "0.25 BTC",
                        ),
                    )
            ),
        isFastVault = true,
        onBackClick = {},
        onToggle = {},
        onConfirm = {},
        onStartSecureVault = {},
        onRetry = {},
    )
}

// Renders the real keysign "Signing" Rive animation with the non-square LUNC logo injected into the
// "toToken" slot — the repro for issue #4755.
@Composable
private fun KeysignSigningLuncPreview() {
    KeysignView(
        state = KeysignState.KeysignECDSA,
        txHash = "",
        approveTransactionHash = "",
        transactionLink = "",
        approveTransactionLink = "",
        onComplete = {},
        onAddToAddressBook = {},
        progressLink = null,
        transactionTypeUiModel = null,
        hasBackClick = false,
        showSaveToAddressBook = false,
        coinLogoRes = R.drawable.lunc,
    )
}

// A 10-input ZEC send: the signing screen names the input count and warns it takes longer.
@Composable
private fun KeysignSigningManyInputsPreview() {
    KeysignView(
        state = KeysignState.KeysignECDSA,
        signingProgress = 0.6f,
        manyInputsCount = 10,
        txHash = "",
        approveTransactionHash = "",
        transactionLink = "",
        approveTransactionLink = "",
        onComplete = {},
        onAddToAddressBook = {},
        progressLink = null,
        transactionTypeUiModel = null,
        hasBackClick = false,
        showSaveToAddressBook = false,
        coinLogoRes = R.drawable.zcash,
    )
}

@Composable
private fun CosmosStakingVerifyCtaPreview(newButtons: Boolean, qbtc: Boolean = false) {
    val state =
        if (qbtc) {
            // QBTC rides the same chain-generic verify screen as LUNA/LUNC. No price feed, so the
            // fiat fee is hidden ($0.00 equivalent); the fee is the qbtc-testnet min_tx_fee.
            CosmosStakingVerifyUiState(
                headlineRes = R.string.cosmos_staking_youre_staking,
                amount = "0.5",
                ticker = "QBTC",
                vaultName = "Main Vault",
                fromAddress = "qbtc1delegatorxxxxxxxxxxxxxxxxxxxxxxxxxx78wk",
                validatorRows =
                    listOf(
                        CosmosStakingVerifyValidatorRow(
                            labelRes = R.string.cosmos_staking_validator_picker,
                            value = "QBTC Labs (3% commission)",
                        )
                    ),
                networkName = "QBTC",
                feeCrypto = "0.000008 QBTC",
                feeFiat = "",
                hasFastSign = true,
                isLoading = false,
            )
        } else {
            CosmosStakingVerifyUiState(
                headlineRes = R.string.cosmos_staking_youre_staking,
                amount = "12.5",
                ticker = "LUNA",
                vaultName = "Main Vault",
                fromAddress = "terra1delegatorxxxxxxxxxxxxxxxxxxxxxxxxxx78wk",
                validatorRows =
                    listOf(
                        CosmosStakingVerifyValidatorRow(
                            labelRes = R.string.cosmos_staking_validator_picker,
                            value = "Allnodes (5% commission)",
                        )
                    ),
                networkName = "Terra",
                feeCrypto = "0.01 LUNA",
                feeFiat = "$0.02",
                hasFastSign = true,
                isLoading = false,
            )
        }
    CosmosStakingVerifyContent(state = state, onClose = {}) {
        val ctaModifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(16.dp)
        if (newButtons) {
            FastSignPairedButtons(
                onFastSignClick = {},
                onPairedSignClick = {},
                modifier = ctaModifier,
            )
        } else {
            VsButton(
                label = stringResource(R.string.cosmos_staking_verify_sign),
                onClick = {},
                modifier = ctaModifier,
            )
        }
    }
}

@Composable
private fun VerifySignMessageCtaPreview(newButtons: Boolean) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        bottomBar = {
            Column(modifier = Modifier.fillMaxWidth().padding(all = 16.dp)) {
                VerifySignMessageCta(newButtons = newButtons)
            }
        },
    ) { padding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(padding).padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            SignMessageCard(
                title = stringResource(R.string.verify_sign_message_signing_method),
                value = "personal_sign",
            )
            SignMessageCard(
                title = stringResource(R.string.verify_sign_message_message_sign),
                value = "Sign in to Uniswap",
            )
        }
    }
}

@Composable
private fun ColumnScope.VerifySignMessageCta(newButtons: Boolean) {
    if (newButtons) {
        FastSignPairedButtons(onFastSignClick = {}, onPairedSignClick = {})
    } else {
        VsButton(
            label = stringResource(R.string.verify_transaction_fast_sign_btn_title),
            onClick = {},
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(modifier = Modifier.padding(top = 16.dp))
        VsButton(
            label = stringResource(R.string.verify_swap_sign_button),
            onClick = {},
            variant = VsButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Empty QBTC staking state — reproduces issue #4831's screen (balance banner + "Staked" tab +
 * "Delegate to New Validator" + empty-positions hint). The inline edit-chains icon that used to
 * overlap the "Staked" label was removed in #4825, so this row now renders the tab alone.
 */
@Composable
private fun CosmosStakingPositionsEmptyPreview() {
    CosmosStakingPositionsPreviewHost(
        state =
            CosmosStakingPositionsUiState(
                ticker = "QBTC",
                selectedPositions = listOf("QBTC"),
                totalAmountPrice = "$0.00",
                totalStakedFiat = "$0.00",
            )
    )
}

/**
 * Populated state — one active delegation with rewards, so the Claim button + a position card show.
 */
private fun solanaStakingPreviewRow(
    stakePubkey: String,
    validatorName: String,
    staked: String,
    fiat: String,
    stateLabel: String,
    apy: String?,
    canManage: Boolean,
    canUnstake: Boolean,
    canWithdraw: Boolean,
    state: com.vultisig.wallet.data.blockchain.solana.staking.SolanaStakeState =
        com.vultisig.wallet.data.blockchain.solana.staking.SolanaStakeState.Active,
) =
    com.vultisig.wallet.ui.models.solanastaking.SolanaStakePositionRow(
        stakePubkey = stakePubkey,
        validatorName = validatorName,
        validatorAddressDisplay = "CV4X…NNFz",
        validatorLogoUrl = null,
        votePubkey = null,
        stakedDisplay = "$staked SOL",
        stakedFiatDisplay = fiat,
        rentReserveDisplay = "0.00228288 SOL",
        state = state,
        stateLabel = com.vultisig.wallet.ui.utils.UiText.DynamicString(stateLabel),
        apyDisplay = apy,
        canManage = canManage,
        canUnstake = canUnstake,
        canWithdraw = canWithdraw,
        accountLamports = java.math.BigInteger.ZERO,
    )

@Composable
private fun SolanaStakingPositionsLoadedPreview() {
    com.vultisig.wallet.ui.screens.v2.defi.solana.SolanaStakingPositionsContent(
        state =
            com.vultisig.wallet.ui.models.solanastaking.SolanaStakingPositionsUiState(
                isLoading = false,
                totalStakedFiatDisplay = "$78.04",
                chainTotalFiatDisplay = "$78.04",
                totalStakedSolDisplay = "1 SOL",
                positions =
                    listOf(
                        solanaStakingPreviewRow(
                            stakePubkey = "6nJq...aWWM",
                            validatorName = "Helius",
                            staked = "1",
                            fiat = "$78.04",
                            stateLabel = "Active",
                            apy = "5.55%",
                            canManage = true,
                            canUnstake = true,
                            canWithdraw = false,
                        ),
                        // Deactivating (cooling down) shows Move/Stake but not Unstake.
                        solanaStakingPreviewRow(
                            stakePubkey = "CV4X...NNFz",
                            validatorName = "Jupiter",
                            staked = "1",
                            fiat = "$77.97",
                            stateLabel = "Deactivating",
                            apy = "5.26%",
                            canManage = true,
                            canUnstake = false,
                            canWithdraw = false,
                            state =
                                com.vultisig.wallet.data.blockchain.solana.staking.SolanaStakeState
                                    .Deactivating,
                        ),
                        // Fully Inactive → Withdraw + Finish Move.
                        solanaStakingPreviewRow(
                            stakePubkey = "D1ST...T2jy",
                            validatorName = "Figment",
                            staked = "1",
                            fiat = "$77.99",
                            stateLabel = "Inactive",
                            apy = "5.54%",
                            canManage = false,
                            canUnstake = false,
                            canWithdraw = true,
                            state =
                                com.vultisig.wallet.data.blockchain.solana.staking.SolanaStakeState
                                    .Inactive,
                        ),
                    ),
                isBalanceVisible = true,
            )
    )
}

@Composable
private fun SolanaDelegatePreview() {
    com.vultisig.wallet.ui.components.v2.scaffold.V2Scaffold(
        title = "Stake SOL",
        onBackClick = {},
    ) {
        com.vultisig.wallet.ui.screens.v2.defi.solana.SolanaDelegateContent(
            state =
                com.vultisig.wallet.ui.models.solanastaking.SolanaDelegateUiState(
                    ticker = "SOL",
                    stakeableBalance = java.math.BigDecimal("0.094468061"),
                    percentageSelected = 100,
                    selectedValidator =
                        com.vultisig.wallet.ui.models.solanastaking.SolanaValidatorOption(
                            votePubkey = "Figment111",
                            name = "Figment",
                            logoUrl = null,
                            activatedStakeDisplay = "16,179,362 SOL",
                            commissionDisplay = "7%",
                            apyDisplay = "5.15%",
                        ),
                    isLoading = false,
                ),
            amountFieldState =
                androidx.compose.foundation.text.input.rememberTextFieldState("0.094468061"),
            onPercentage = {},
            onPickValidator = {},
            onSubmit = {},
        )
    }
}

@Composable
private fun SolanaStakingPositionsEmptyPreview() {
    com.vultisig.wallet.ui.screens.v2.defi.solana.SolanaStakingPositionsContent(
        state =
            com.vultisig.wallet.ui.models.solanastaking.SolanaStakingPositionsUiState(
                isLoading = false,
                totalStakedFiatDisplay = "$0.00",
                chainTotalFiatDisplay = "$0.00",
                totalStakedSolDisplay = "0 SOL",
                positions = emptyList(),
                isBalanceVisible = true,
            )
    )
}

@Composable
private fun CosmosStakingPositionsWithDelegationPreview() {
    CosmosStakingPositionsPreviewHost(
        state =
            CosmosStakingPositionsUiState(
                ticker = "QBTC",
                selectedPositions = listOf("QBTC"),
                totalStaked = BigDecimal("1250.5"),
                totalAmountPrice = "$842.18",
                totalStakedFiat = "$842.18",
                hasClaimableRewards = true,
                positions =
                    listOf(
                        CosmosStakePositionRow(
                            validatorAddress =
                                "terravaloper1qxv9z8m5n2k7w3pwl4rytsx0d8jh6c2e9abch7",
                            validatorMoniker = "Vultisig Validator",
                            validatorIdentity = null,
                            stakedAmount = BigDecimal("1250.5"),
                            stakedFiatDisplay = "$842.18",
                            pendingReward = BigDecimal("0.453217"),
                            apyPercent = BigDecimal("0.142"),
                            validatorAvatarUrl = null,
                            validatorStatus = CosmosStakePositionRow.ValidatorStatus.Active,
                            pendingUnbondingUnlockDate = null,
                            pendingUnbondingEntryCount = 0,
                        )
                    ),
            )
    )
}

@Composable
private fun CosmosStakingPositionsPreviewHost(state: CosmosStakingPositionsUiState) {
    CosmosStakingPositionsContent(
        chainId = "QBTC",
        state = state,
        isRefreshing = false,
        onRefresh = {},
        onManagePositions = {},
        onClaim = {},
        onDelegateToNewValidator = {},
        onUnstake = {},
        onMove = {},
        onStakeMore = {},
        onPositionSelectionChange = { _, _ -> },
        onPositionSelectionDone = {},
        onDismissDialog = {},
    )
}

private fun cosmosStakingPreviewPosition(
    address: String,
    moniker: String,
    staked: String,
    fiat: String,
    reward: String,
    status: CosmosStakePositionRow.ValidatorStatus,
    apy: BigDecimal? = BigDecimal("0.121"),
) =
    CosmosStakePositionRow(
        validatorAddress = address,
        validatorMoniker = moniker,
        validatorIdentity = null,
        stakedAmount = BigDecimal(staked),
        stakedFiatDisplay = fiat,
        pendingReward = BigDecimal(reward),
        apyPercent = apy,
        validatorAvatarUrl = null,
        validatorStatus = status,
        pendingUnbondingUnlockDate = null,
        pendingUnbondingEntryCount = 0,
    )

private fun cosmosStakingLoadedState() =
    CosmosStakingPositionsUiState(
        ticker = "LUNC",
        coinLogo = "",
        positions =
            listOf(
                cosmosStakingPreviewPosition(
                    address = "terravaloper1allnodes78wk0n3d3kjm0lue0ramln8m8r2x7yg",
                    moniker = "Allnodes",
                    staked = "1000",
                    fiat = "$58.00",
                    reward = "0.512345",
                    status = CosmosStakePositionRow.ValidatorStatus.Active,
                ),
                cosmosStakingPreviewPosition(
                    address = "terravaloper1churned9wk0n3d3kjm0lue0ramln8m8r2zzzz",
                    moniker = "Churned Val",
                    staked = "234.5",
                    fiat = "$13.60",
                    reward = "0.0",
                    status = CosmosStakePositionRow.ValidatorStatus.ChurnedOut,
                    apy = null,
                ),
            ),
        hasClaimableRewards = true,
        totalStaked = BigDecimal("1234.5"),
        totalStakedFiat = "$71.60",
        totalAmountPrice = "$71.60",
        selectedPositions = listOf("LUNC"),
    )

@Composable
private fun CosmosStakingPositionsContentLoadedPreview() {
    CosmosStakingPositionsContent(
        state = cosmosStakingLoadedState(),
        chainId = "TerraClassic",
        isRefreshing = false,
        onRefresh = {},
        onManagePositions = {},
        onClaim = {},
        onDelegateToNewValidator = {},
        onUnstake = {},
        onMove = {},
        onStakeMore = {},
        onPositionSelectionChange = { _, _ -> },
        onPositionSelectionDone = {},
        onDismissDialog = {},
    )
}

@Composable
private fun CosmosStakingPositionsContentLoadingPreview() {
    CosmosStakingPositionsContent(
        state =
            CosmosStakingPositionsUiState(
                ticker = "LUNC",
                coinLogo = "",
                positions = emptyList(),
                isLoading = true,
                selectedPositions = listOf("LUNC"),
            ),
        chainId = "TerraClassic",
        isRefreshing = false,
        onRefresh = {},
        onManagePositions = {},
        onClaim = {},
        onDelegateToNewValidator = {},
        onUnstake = {},
        onMove = {},
        onStakeMore = {},
        onPositionSelectionChange = { _, _ -> },
        onPositionSelectionDone = {},
        onDismissDialog = {},
    )
}

@Composable
private fun StakingPositionSkeletonPreview() {
    Column(
        modifier =
            Modifier.background(Theme.v2.colors.backgrounds.primary).padding(16.dp).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StakingPositionSkeleton()
        StakingPositionSkeleton()
    }
}

/** Wraps [coin] in the [TokenBalanceUiModel] shape the swap token inputs expect. */
private fun previewTokenBalance(coin: Coin, balance: String, fiatValue: String) =
    TokenBalanceUiModel(
        model =
            SendSrc(
                address = Address(chain = coin.chain, address = coin.address, accounts = listOf()),
                account = Account(token = coin, tokenValue = null, fiatValue = null, price = null),
            ),
        title = coin.ticker,
        balance = balance,
        fiatValue = fiatValue,
        isNativeToken = coin.isNativeToken,
        isLayer2 = false,
        tokenStandard = null,
        tokenLogo = getCoinLogo(coin.logo),
        chainLogo = coin.chain.logo,
    )

@Composable
private fun LimitSwapFormPreview(expandedSection: LimitFormSection = LimitFormSection.ExecuteWhen) {
    val usdc = Coins.Ethereum.USDC
    val btc = Coins.Bitcoin.BTC
    val state =
        LimitOrderUiModel(
            priceText = "$5,200.00",
            referenceAmountLabel = "5,200 USDC",
            referenceLogo = getCoinLogo(usdc.logo),
            secondaryPriceLabel = "0.07902 BTC",
            priceUnit = LimitPriceUnit.Fiat,
            selectedPreset = LimitPricePreset.Market,
            selectedExpiry = LimitExpiryOption.TwentyFourHours,
            sellTicker = "USDC",
            sellLogo = getCoinLogo(usdc.logo),
            buyTicker = "BTC",
            buyLogo = getCoinLogo(btc.logo),
            buyAmountText = "0.07902",
        )
    Column(
        modifier =
            Modifier.background(Theme.v2.colors.backgrounds.background)
                .fillMaxSize()
                .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.padding(top = 24.dp))
        Text(
            text = stringResource(R.string.chain_account_view_swap),
            style = Theme.brockmann.headings.title2,
            color = Theme.v2.colors.text.primary,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(
                text = stringResource(R.string.swap_mode_market),
                style = Theme.brockmann.body.m.medium,
                color = Theme.v2.colors.text.tertiary,
            )
            Text(
                text = stringResource(R.string.swap_mode_limit),
                style = Theme.brockmann.body.m.medium,
                color = Theme.v2.colors.text.primary,
            )
        }
        LimitSwapForm(
            state = state,
            srcToken = previewTokenBalance(usdc, balance = "12,200.52", fiatValue = "$12,200.52"),
            dstToken = previewTokenBalance(btc, balance = "0.004", fiatValue = "$5,200.55"),
            srcFiatValue = "$5,200.55",
            srcAmountTextFieldState = rememberTextFieldState("5,200"),
            expandedSection = expandedSection,
            onPresetClick = {},
            onExpiryClick = {},
            onToggleUnit = {},
            onExpandSection = {},
            onSelectSrcNetworkClick = {},
            onSelectSrcTokenClick = {},
            onSelectDstNetworkClick = {},
            onSelectDstTokenClick = {},
            onFlipSelectedTokens = {},
        )
        Spacer(Modifier.weight(1f))
        VsButton(
            label = stringResource(R.string.limit_swap_place_order),
            onClick = {},
            modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp),
        )
    }
}

/**
 * Reproduces the real open of the token detail sheet: it is composed with an empty model, and the
 * account lands a few hundred milliseconds later. Record this to see whether the sheet settles once
 * or slides a second time when the values and action buttons arrive.
 */
@Composable
private fun TokenDetailSheetLoadingPreview() {
    var uiModel by remember { mutableStateOf(TokenDetailUiModel()) }

    LaunchedEffect(Unit) {
        delay(700)
        uiModel =
            TokenDetailUiModel(
                token =
                    ChainTokenUiModel(
                        name = "SOL",
                        balance = "0.07010079 SOL",
                        fiatBalance = "$5.15",
                        tokenLogo = getCoinLogo(Coins.Solana.SOL.logo),
                        chainLogo = Chain.Solana.logo,
                        price = "$73.51",
                        network = Chain.Solana.raw,
                    ),
                canSwap = true,
                canBuy = true,
            )
    }

    Box(modifier = Modifier.fillMaxSize().background(Theme.v2.colors.backgrounds.primary))

    TokenDetailScreen(uiModel = uiModel)
}

// A day of half-hourly candles, which is what the 24H range the chart opens on holds. The instant
// is fixed rather than taken from the clock so two captures of this preview are comparable down to
// the date the chart prints when a point is scrubbed; which day it is doesn't matter beyond being
// a plausible one, and this one is 2025-07-08T20:00Z.
private const val CHART_FIRST_POINT_MILLIS = 1_752_000_000_000L
private val CHART_POINT_INTERVAL = 30.minutes
private const val CHART_POINT_COUNT = 48

/**
 * The token detail sheet with every section a charted coin renders — chart, market stats, price
 * extremes and token info. That is the content that outgrows the screen, so this is the preview
 * that actually exercises the partial rest position, the drag up to full, and the faded cut edge.
 */
@Composable
private fun TokenDetailSheetFullPreview(allActions: Boolean = false) {
    val points =
        List(CHART_POINT_COUNT) { index ->
            val price = 73.5 + sin(index / 5.0) * 6.0 + index * 0.12
            ChartPointUiModel(
                timestampMillis =
                    CHART_FIRST_POINT_MILLIS + index * CHART_POINT_INTERVAL.inWholeMilliseconds,
                price = price,
                priceText = "$${"%.2f".format(price)}",
            )
        }

    Box(modifier = Modifier.fillMaxSize().background(Theme.v2.colors.backgrounds.primary))

    TokenDetailScreen(
        uiModel =
            TokenDetailUiModel(
                token =
                    ChainTokenUiModel(
                        name = "SOL",
                        balance = "0.07010079 SOL",
                        fiatBalance = "$5.15",
                        tokenLogo = getCoinLogo(Coins.Solana.SOL.logo),
                        chainLogo = Chain.Solana.logo,
                        price = "$73.51",
                        network = Chain.Solana.raw,
                    ),
                canSwap = true,
                canBuy = true,
                canDeposit = allActions,
                chainAddress =
                    if (allActions) "9ceRgz57Jj1kmDBQtBWJyeSRhSpxvzWLPQb1LzGxKPWa" else "",
                chart =
                    ChartUiModel(points = points, isPositive = true, changePercentText = "+4.21%"),
                marketStats =
                    MarketStatsUiModel(
                        marketCap = "$34.2B",
                        marketCapRank = "#6",
                        fullyDilutedValuation = "$41.8B",
                        volume24h = "$2.1B",
                        circulatingSupply = "465.2M SOL",
                        maxSupply = "588.9M SOL",
                    ),
                priceExtremes =
                    PriceExtremesUiModel(
                        low24h = "$71.02",
                        high24h = "$75.88",
                        athPrice = "$259.96",
                        athDate = "19 Nov 2021",
                        atlPrice = "$0.50",
                        atlDate = "11 May 2020",
                    ),
                tokenInfo = TokenInfoUiModel(decimals = "9"),
            )
    )
}

/**
 * Vault home (#5473) with the expandable top bar. Renders the bar mid-collapse so the handover can
 * be checked: only one of the two balances may ever be legible.
 *
 * Scrolling the asset list — not dragging the bar — is what drives `expandedFraction`. `input
 * swipe` releases on its own, so hold the gesture instead and stretch the fade wide enough to
 * capture:
 * ```
 * adb shell settings put global animator_duration_scale 10
 * adb shell "input motionevent DOWN 540 1600; input motionevent MOVE 540 1450; \
 *            input motionevent MOVE 540 1150; screencap -p /sdcard/mid.png; \
 *            input motionevent UP 540 1150"
 * ```
 */
@Composable
private fun HomeTopBarPreview() {
    VaultAccountsScreen(
        state =
            VaultAccountsUiModel(
                vaultName = "Main Vault",
                totalFiatValue = "$12,345.67",
                isBalanceValueVisible = true,
                accounts =
                    listOf(
                        homeAccount(
                            Chain.Ethereum,
                            "Ethereum",
                            R.drawable.ethereum,
                            "0xAbCd1234",
                            "0.5 ETH",
                            "$1,234.56",
                            "ETH",
                            3,
                        ),
                        homeAccount(
                            Chain.Bitcoin,
                            "Bitcoin",
                            R.drawable.bitcoin,
                            "bc1qxyz",
                            "0.1 BTC",
                            "$6,500.00",
                            "BTC",
                            1,
                        ),
                        homeAccount(
                            Chain.ThorChain,
                            "THORChain",
                            R.drawable.rune,
                            "thor1abc",
                            "100 RUNE",
                            "$400.00",
                            "RUNE",
                            1,
                        ),
                        homeAccount(
                            Chain.Solana,
                            "Solana",
                            R.drawable.solana,
                            "So1anaAddr",
                            "12 SOL",
                            "$2,210.11",
                            "SOL",
                            2,
                        ),
                    ),
            )
    )
}

/** `--es display combined|separate` and `--ez hint true|false` override the persisted values. */
@Composable
private fun HomeSwipePreview(displayOverride: HomeBalanceDisplay?, hintOverride: Boolean?) {
    val repository = rememberHomeDisplayRepository()
    val scope = rememberCoroutineScope()
    val persistedDisplay by repository.balanceDisplay.collectAsState(initial = null)
    var state by remember {
        mutableStateOf(
            VaultAccountsUiModel(
                vaultName = "Main Vault",
                totalFiatValue = "$10,344.67",
                totalDeFiValue = "$2,481.20",
                combinedFiatValue = "$12,825.87",
                hasLoadedAccounts = true,
                hasLoadedDeFiAccounts = true,
                banners = listOf(HomeBannerType.BuyVult, HomeBannerType.FollowX),
                accounts =
                    listOf(
                        homeAccount(
                            Chain.Ethereum,
                            "Ethereum",
                            R.drawable.ethereum,
                            "0xAbCd1234",
                            "0.5 ETH",
                            "$1,234.56",
                            "ETH",
                            3,
                        ),
                        homeAccount(
                            Chain.Bitcoin,
                            "Bitcoin",
                            R.drawable.bitcoin,
                            "bc1qxyz",
                            "0.1 BTC",
                            "$6,500.00",
                            "BTC",
                            1,
                        ),
                        homeAccount(
                            Chain.ThorChain,
                            "THORChain",
                            R.drawable.rune,
                            "thor1abc",
                            "100 RUNE",
                            "$400.00",
                            "RUNE",
                            1,
                        ),
                        homeAccount(
                            Chain.Solana,
                            "Solana",
                            R.drawable.solana,
                            "So1anaAddr",
                            "12 SOL",
                            "$2,210.11",
                            "SOL",
                            2,
                        ),
                    ),
                defiAccounts =
                    listOf(
                        homeAccount(
                            Chain.ThorChain,
                            "THORChain",
                            R.drawable.rune,
                            "thor1abc",
                            "300 RUNE",
                            "$1,200.00",
                            "RUNE",
                            2,
                        ),
                        homeAccount(
                            Chain.Solana,
                            "Solana",
                            R.drawable.solana,
                            "So1anaAddr",
                            "7 SOL",
                            "$1,281.20",
                            "SOL",
                            1,
                        ),
                    ),
            )
        )
    }
    LaunchedEffect(Unit) {
        state = state.copy(showSwipeHint = hintOverride ?: !repository.hasSeenSwipeHint())
    }
    val dismissHint = {
        if (state.showSwipeHint && hintOverride == null) {
            scope.launch { repository.markSwipeHintSeen() }
        }
        state = state.copy(showSwipeHint = false)
    }
    VaultAccountsScreen(
        state =
            state.copy(
                balanceDisplay = displayOverride ?: persistedDisplay ?: HomeBalanceDisplay.Separate
            ),
        onCryptoConnectionTypeSettle = { type ->
            state = state.copy(cryptoConnectionType = type)
            dismissHint()
        },
        onDismissSwipeHint = dismissHint,
    )
}

/** Settings → Home display against the real, persisted `HomeDisplayRepository`. */
@Composable
private fun HomeDisplaySettingPreview() {
    val repository = rememberHomeDisplayRepository()
    val scope = rememberCoroutineScope()
    val selected by repository.balanceDisplay.collectAsState(initial = null)
    HomeDisplaySettingScreen(
        selected = selected,
        onBackClick = {},
        onSelect = { scope.launch { repository.setBalanceDisplay(it) } },
    )
}

@Composable
private fun rememberHomeDisplayRepository(): HomeDisplayRepository {
    val context = LocalContext.current
    return remember(context) {
        EntryPointAccessors.fromApplication(
                context.applicationContext,
                HomeDisplayPreviewEntryPoint::class.java,
            )
            .homeDisplayRepository()
    }
}

private fun homeAccount(
    chain: Chain,
    chainName: String,
    logo: Int,
    address: String,
    nativeTokenAmount: String,
    fiatAmount: String,
    ticker: String,
    assetsSize: Int,
) =
    AccountUiModel(
        model = Address(chain = chain, address = address, accounts = emptyList()),
        chainName = chainName,
        logo = logo,
        address = address,
        nativeTokenAmount = nativeTokenAmount,
        fiatAmount = fiatAmount,
        assetsSize = assetsSize,
        nativeTokenTicker = ticker,
    )

/**
 * The Limit Orders tab of TX History, rendered as the user sees it: the real screen composable with
 * mock state, not the card in isolation.
 */
@Composable
private fun LimitOrdersTabPreview(orders: List<LimitOrderHistoryUiModel> = previewLimitOrders) {
    TransactionHistoryScreen(
        state =
            TransactionHistoryUiState(
                selectedTab = TransactionHistoryTab.LIMIT,
                isLoading = false,
                limitOrders = orders,
                isLimitTabVisible = true,
            ),
        onBack = {},
        onTabSelected = {},
        onRefresh = {},
        onItemClick = {},
    )
}

/**
 * The Swaps tab of TX History. Exists so the "via" badge is verifiable: it is anchored to the
 * card's bottom-end corner and traces it, so a card radius change has to be looked at here.
 */
@Composable
private fun SwapsTabPreview() {
    TransactionHistoryScreen(
        state =
            TransactionHistoryUiState(
                selectedTab = TransactionHistoryTab.SWAP,
                isLoading = false,
                groups =
                    listOf(
                        TransactionHistoryGroupUiModel(
                            datePrefix = UiText.DynamicString("Today"),
                            dateSuffix = UiText.DynamicString(""),
                            dateKey = "today",
                            transactions =
                                listOf(
                                    TransactionHistoryItemUiModel.Swap(
                                        id = "S1",
                                        txHash = "0xabc",
                                        chain = "THORChain",
                                        status = TransactionStatusUiModel.Confirmed,
                                        explorerUrl = "",
                                        timestamp = 0L,
                                        fromToken = "RUNE",
                                        fromAmount = "125.5",
                                        fromChain = "THORChain",
                                        fromTokenLogo = R.drawable.rune,
                                        toToken = "BTC",
                                        toAmount = "0.0261",
                                        toChain = "Bitcoin",
                                        toTokenLogo = R.drawable.bitcoin,
                                        provider = "THORChain",
                                        providerLogo = R.drawable.rune,
                                        fiatValue = "$1,204.00",
                                        fromAddress = "thor1abc",
                                        toAddress = "bc1qxyz",
                                        feeEstimate = "$0.42",
                                    ),
                                    TransactionHistoryItemUiModel.Swap(
                                        id = "S2",
                                        txHash = "0xdef",
                                        chain = "Ethereum",
                                        status = TransactionStatusUiModel.Broadcasted,
                                        explorerUrl = "",
                                        timestamp = 0L,
                                        fromToken = "ETH",
                                        fromAmount = "0.5",
                                        fromChain = "Ethereum",
                                        fromTokenLogo = R.drawable.ethereum,
                                        toToken = "USDC",
                                        toAmount = "1,610.20",
                                        toChain = "Ethereum",
                                        toTokenLogo = R.drawable.usdc,
                                        provider = "1inch",
                                        providerLogo = null,
                                        fiatValue = "$1,610.20",
                                        fromAddress = "0xAb...234",
                                        toAddress = "0xAb...234",
                                        feeEstimate = "$1.10",
                                    ),
                                    TransactionHistoryItemUiModel.Swap(
                                        id = "S3",
                                        txHash = "0x123",
                                        chain = "Ethereum",
                                        status =
                                            TransactionStatusUiModel.Failed(
                                                reason =
                                                    UiText.DynamicString("Insufficient output"),
                                                explanation =
                                                    TransactionFailureExplanation
                                                        .MIN_OUTPUT_SLIPPAGE,
                                            ),
                                        explorerUrl = "",
                                        timestamp = 0L,
                                        fromToken = "USDC",
                                        fromAmount = "34,752.57",
                                        fromChain = "Ethereum",
                                        fromTokenLogo = R.drawable.usdc,
                                        toToken = "ETH",
                                        toAmount = "20.50",
                                        toChain = "Ethereum",
                                        toTokenLogo = R.drawable.ethereum,
                                        provider = "LI.FI",
                                        providerLogo = null,
                                        fiatValue = "$34,752.57",
                                        fromAddress = "0xAb...234",
                                        toAddress = "0xAb...234",
                                        feeEstimate = "$1.10",
                                    ),
                                    TransactionHistoryItemUiModel.Swap(
                                        id = "S4",
                                        txHash = "0x456",
                                        chain = "THORChain",
                                        status = TransactionStatusUiModel.Confirmed,
                                        explorerUrl = "",
                                        timestamp = 0L,
                                        fromToken = "USDC",
                                        fromAmount = "220.192",
                                        fromChain = "Ethereum",
                                        fromTokenLogo = R.drawable.usdc,
                                        toToken = "SOL",
                                        toAmount = "200.50",
                                        toChain = "Solana",
                                        toTokenLogo = R.drawable.solana,
                                        provider = "THORChain",
                                        providerLogo = R.drawable.rune,
                                        fiatValue = "$220.19",
                                        fromAddress = "0xAb...234",
                                        toAddress = "So1anaAddr",
                                        feeEstimate = "$0.11",
                                        isLimitOrder = true,
                                    ),
                                ),
                        )
                    ),
            ),
        onBack = {},
        onTabSelected = {},
        onRefresh = {},
        onItemClick = {},
    )
}

private val previewLimitOrders =
    listOf(
        LimitOrderHistoryUiModel(
            id = "A1",
            sellTicker = "RUNE",
            buyTicker = "BTC",
            sellAmount = "125.5",
            targetPrice = "0.00021",
            status = LimitOrderHistoryStatus.Resting,
            createdAt = 0L,
            expiry = UiText.DynamicString("in 11h 32m"),
            fillPercent = 42,
            isCancellable = true,
        ),
        LimitOrderHistoryUiModel(
            id = "A2",
            sellTicker = "BTC",
            buyTicker = "ETH",
            sellAmount = "0.25",
            targetPrice = "18.4",
            status = LimitOrderHistoryStatus.Cancelling,
            createdAt = 0L,
            expiry = UiText.DynamicString("in 2h 05m"),
            isCancellable = false,
            cancelBlockedReason =
                UiText.StringResource(R.string.limit_order_cancel_blocked_already_sent),
        ),
        LimitOrderHistoryUiModel(
            id = "A3",
            sellTicker = "ETH",
            buyTicker = "USDC",
            sellAmount = "1.0",
            targetPrice = "4200",
            status = LimitOrderHistoryStatus.Filled,
            createdAt = 0L,
        ),
    )

/** The cancel as it reads before signing and once broadcast — both keyed off the `m=<` memo. */
private const val PREVIEW_CANCEL_MEMO = "m=<:620000000BTC.BTC:12400000ETH.ETH:0"

private val previewCancelDeposit =
    DepositTransactionUiModel(
        token = ValuedToken(token = Coins.Bitcoin.BTC, value = "0.00002", fiatValue = "$1.28"),
        srcAddress = "bc1qrncuculen6deh35at408fv95ng9kx3ve70gjjx",
        dstAddress = "bc1qp6yzmq5kjr8yvyw7v7cw9m7qvz3d7q9j4pqh0s",
        memo = PREVIEW_CANCEL_MEMO,
        networkFeeTokenValue = "0.00001 BTC",
        networkFeeFiatValue = "$0.64",
        titleRes = R.string.verify_limit_order_cancel_title,
        limitCancelPair = LimitOrderCancelPresentation.pairCaption(PREVIEW_CANCEL_MEMO),
    )

@Composable
private fun LimitOrderCancelVerifyPreview() {
    VerifyDepositScreen(
        state = VerifyDepositUiModel(depositTransactionUiModel = previewCancelDeposit),
        hasToolbar = true,
        confirmTitle = stringResource(R.string.verify_swap_sign_button),
        onFastSignClick = {},
        onConfirm = {},
    )
}

@Composable
private fun LimitOrderCancelDonePreview() {
    TransactionDoneView(
        transactionHash = "aeb458a07d13966eecdc7216bfd9a06dfd643472df456923ea5ffc90d0fa0254",
        approveTransactionHash = "",
        transactionLink = "",
        approveTransactionLink = "",
        onComplete = {},
        onBack = {},
        onUriClick = {},
        transactionTypeUiModel = TransactionTypeUiModel.Deposit(previewCancelDeposit),
        showToolbar = true,
    )
}

/** A plain DASH send with 75% just tapped and the amount still being computed. */
@Composable
private fun SendFormAmountLoadingPreview() {
    val dash = Coins.Dash.DASH
    val account = Account(token = dash, tokenValue = null, fiatValue = null, price = null)
    SendFormScreen(
        state =
            SendFormUiModel(
                fiatCurrency = "USD",
                selectedCoin =
                    TokenBalanceUiModel(
                        model =
                            SendSrc(
                                address =
                                    Address(
                                        chain = Chain.Dash,
                                        address = "XdN9i1nCqzUcXn1n2pQqCkrwiKRv5vJv4z",
                                        accounts = listOf(account),
                                    ),
                                account = account,
                            ),
                        title = "DASH",
                        balance = "12.4801",
                        fiatValue = "$318.42",
                        isNativeToken = true,
                        isLayer2 = false,
                        tokenStandard = null,
                        tokenLogo = dash.logo,
                        chainLogo = Chain.Dash.logo,
                    ),
                expandedSection = SendSections.Amount,
                showGasFee = true,
                totalGas = UiText.DynamicString("0.0000247 DASH"),
                estimatedFee = UiText.DynamicString("$0.01"),
                selectedAmountFraction = AmountFraction.F75,
                isAmountSelectionLoading = true,
            ),
        addressFieldState = rememberTextFieldState("XoAf3bUbwr9d3jd6JcNtsaMgQiJgZKvv1u"),
        addressFocusRequester = remember { FocusRequester() },
        amountFocusRequester = remember { FocusRequester() },
        tokenAmountFieldState = rememberTextFieldState("9.36"),
        fiatAmountFieldState = rememberTextFieldState(),
        memoFieldState = rememberTextFieldState(),
        destinationTagFieldState = rememberTextFieldState(),
        onNetworkDragStart = {},
        onNetworkDrag = {},
        onNetworkDragEnd = {},
        onNetworkDragCancel = {},
        onNetworkLongPressStarted = {},
        onAssetDragStart = {},
        onAssetDrag = {},
        onAssetDragEnd = {},
        onAssetDragCancel = {},
        onAssetLongPressStarted = {},
        slippageFieldState = rememberTextFieldState(),
    )
}

/** A plain DASH send with the Address section open and nothing entered yet. */
@Composable
private fun SendFormAddressPreview() {
    val dash = Coins.Dash.DASH
    val account = Account(token = dash, tokenValue = null, fiatValue = null, price = null)
    SendFormScreen(
        state =
            SendFormUiModel(
                fiatCurrency = "USD",
                selectedCoin =
                    TokenBalanceUiModel(
                        model =
                            SendSrc(
                                address =
                                    Address(
                                        chain = Chain.Dash,
                                        address = "XdN9i1nCqzUcXn1n2pQqCkrwiKRv5vJv4z",
                                        accounts = listOf(account),
                                    ),
                                account = account,
                            ),
                        title = "DASH",
                        balance = "12.4801",
                        fiatValue = "$318.42",
                        isNativeToken = true,
                        isLayer2 = false,
                        tokenStandard = null,
                        tokenLogo = dash.logo,
                        chainLogo = Chain.Dash.logo,
                    ),
                srcVaultName = "Main Vault",
                srcAddress = "XdN9i1nCqzUcXn1n2pQqCkrwiKRv5vJv4z",
                expandedSection = SendSections.Address,
            ),
        addressFieldState = rememberTextFieldState(),
        addressFocusRequester = remember { FocusRequester() },
        amountFocusRequester = remember { FocusRequester() },
        tokenAmountFieldState = rememberTextFieldState(),
        fiatAmountFieldState = rememberTextFieldState(),
        memoFieldState = rememberTextFieldState(),
        destinationTagFieldState = rememberTextFieldState(),
        onNetworkDragStart = {},
        onNetworkDrag = {},
        onNetworkDragEnd = {},
        onNetworkDragCancel = {},
        onNetworkLongPressStarted = {},
        onAssetDragStart = {},
        onAssetDrag = {},
        onAssetDragEnd = {},
        onAssetDragCancel = {},
        onAssetLongPressStarted = {},
        slippageFieldState = rememberTextFieldState(),
    )
}

/** The Circle USDC withdraw form, with a percentage picked and its fee recompute still running. */
@Composable
private fun WithdrawUsdcCirclePreview() {
    val usdc = Coins.Ethereum.USDC
    val account = Account(token = usdc, tokenValue = null, fiatValue = null, price = null)
    SendFormScreen(
        state =
            SendFormUiModel(
                defiType = DeFiNavActions.WITHDRAW_USDC_CIRCLE,
                fiatCurrency = "USD",
                selectedCoin =
                    TokenBalanceUiModel(
                        model =
                            SendSrc(
                                address =
                                    Address(
                                        chain = Chain.Ethereum,
                                        address = "0x14F6Ed6b2b1d05C1F7Fd0Eb46E9C61a19c89B6",
                                        accounts = listOf(account),
                                    ),
                                account = account,
                            ),
                        title = "USDC",
                        balance = "0.701331",
                        fiatValue = "$0.70",
                        isNativeToken = false,
                        isLayer2 = false,
                        tokenStandard = "ERC20",
                        tokenLogo = usdc.logo,
                        chainLogo = Chain.Ethereum.logo,
                    ),
                selectedAmountFraction = AmountFraction.F50,
                isGasFeeLoading = true,
            ),
        addressFieldState = rememberTextFieldState(),
        addressFocusRequester = remember { FocusRequester() },
        amountFocusRequester = remember { FocusRequester() },
        tokenAmountFieldState = rememberTextFieldState("0.350665"),
        fiatAmountFieldState = rememberTextFieldState(),
        memoFieldState = rememberTextFieldState(),
        destinationTagFieldState = rememberTextFieldState(),
        onNetworkDragStart = {},
        onNetworkDrag = {},
        onNetworkDragEnd = {},
        onNetworkDragCancel = {},
        onNetworkLongPressStarted = {},
        onAssetDragStart = {},
        onAssetDrag = {},
        onAssetDragEnd = {},
        onAssetDragCancel = {},
        onAssetLongPressStarted = {},
        slippageFieldState = rememberTextFieldState(),
    )
}

private val KAMINO_PREVIEW_ROWS =
    listOf(
        KaminoEarnRow(
            vaultAddress = "HDsayqAsDWy3QvANGqh2yNraqcD8Fnjgh73Mhb3WRS5E",
            name = "Steakhouse USDC",
            curator = KaminoCurator.STEAKHOUSE_FINANCIAL,
            riskTier = KaminoRiskTier.CONSERVATIVE,
            tokenLogo = "usdc",
            tokenTicker = "USDC",
            depositedDisplay = "1054.427822 USDC",
            depositedFiat = "$1,054.22",
            apyDisplay = "4.00%",
            pnlDisplay = "54.427822 USDC",
            pnlFiat = "$54.42",
            pnlDirection = KaminoEarnRow.PnlDirection.UP,
            fiatValue = java.math.BigDecimal("1054.22"),
            hasPosition = true,
        ),
        KaminoEarnRow(
            vaultAddress = "A1so1bPD3W1TfeFwboDh8yfAAVaVtcdAYBYCjhg2mJQ",
            name = "Allez SOL",
            curator = KaminoCurator.ALLEZ_LABS,
            riskTier = KaminoRiskTier.CONSERVATIVE,
            tokenLogo = "sol",
            tokenTicker = "SOL",
            depositedDisplay = "0 SOL",
            depositedFiat = "$0.00",
            apyDisplay = "5.14%",
            pnlDisplay = "0 SOL",
            pnlFiat = "$0.00",
            pnlDirection = KaminoEarnRow.PnlDirection.FLAT,
            fiatValue = java.math.BigDecimal.ZERO,
            // Read, and holds nothing: the card drops its figure rows and offers only Deposit.
            hasPosition = false,
        ),
        KaminoEarnRow(
            vaultAddress = "DWSXb18xZApz29vnQpgR2m6MynCT7PznaXt7Ut7M7KaP",
            name = "RWA USDC",
            curator = KaminoCurator.ROCKAWAYX,
            riskTier = KaminoRiskTier.PRIVATE_CREDIT,
            tokenLogo = "usdc",
            tokenTicker = "USDC",
            depositedDisplay = "0 USDC",
            depositedFiat = "$0.00",
            apyDisplay = "5.88%",
            pnlDisplay = "0 USDC",
            pnlFiat = "$0.00",
            pnlDirection = KaminoEarnRow.PnlDirection.FLAT,
            fiatValue = java.math.BigDecimal.ZERO,
            hasPosition = false,
        ),
    )

@Composable
private fun SolanaDeFiPreview(tab: DeFiTab, hasEnabledVaults: Boolean = true) {
    SolanaStakingPositionsContent(
        state =
            SolanaStakingPositionsUiState(
                isLoading = false,
                isBalanceVisible = true,
                totalStakedFiatDisplay = "$1,240.50",
                // Staking plus the Earn tab, the way the banner reports it on device.
                chainTotalFiatDisplay = if (hasEnabledVaults) "$2,294.72" else "$1,240.50",
                totalStakedSolDisplay = "12.5 SOL",
                positions =
                    listOf(
                        SolanaStakePositionRow(
                            stakePubkey = "CrqEZ1u6vJb1sV9V4XkKZ6mQx8mUqk5vN7oPzYtWbK1P",
                            validatorName = "Helius",
                            validatorAddressDisplay = "CrqE...bK1P",
                            validatorLogoUrl = null,
                            votePubkey = "CrqEZ1u6vJb1sV9V4XkKZ6mQx8mUqk5vN7oPzYtWbK1P",
                            stakedDisplay = "12.5 SOL",
                            stakedFiatDisplay = "$2,450.00",
                            rentReserveDisplay = "0.00228 SOL",
                            state = SolanaStakeState.Active,
                            stateLabel = UiText.DynamicString("Active"),
                            apyDisplay = "7.1%",
                            canManage = true,
                            canUnstake = true,
                            canWithdraw = false,
                            accountLamports = java.math.BigInteger("12500000000"),
                        )
                    ),
            ),
        kaminoState =
            KaminoEarnUiModel(
                isLoading = false,
                hasEnabledVaults = hasEnabledVaults,
                rows = if (hasEnabledVaults) KAMINO_PREVIEW_ROWS else emptyList(),
                isBalanceVisible = true,
            ),
        selectedTab = tab,
    )
}

/**
 * The Earn tab with the shared "Select positions" sheet open over it, as Manage positions opens it.
 */
@Composable
private fun SolanaDeFiPickerPreview() {
    SolanaDeFiPreview(tab = DeFiTab.EARN)

    PositionsSelectionDialog(
        earnPositions = KAMINO_EARN_PICKER_POSITIONS,
        selectedPositions = listOf(KaminoVaultRegistry.STEAKHOUSE_USDC.address),
        searchTextFieldState = rememberTextFieldState(),
        onPositionSelectionChange = { _, _ -> },
    )
}

@Composable
private fun KaminoAmountPreview(isWithdraw: Boolean) {
    KaminoAmountContent(
        state =
            KaminoAmountUiState(
                isWithdraw = isWithdraw,
                vaultName = "Steakhouse USDC",
                ticker = "USDC",
                available =
                    if (isWithdraw) java.math.BigDecimal("1054.427822")
                    else java.math.BigDecimal("2500"),
                minimum = java.math.BigDecimal(if (isWithdraw) "0.001" else "0.1"),
                isLoading = false,
            ),
        amountFieldState = rememberTextFieldState(if (isWithdraw) "500" else "1000"),
        onPercentage = {},
        onSubmit = {},
    )
}

@Composable
private fun BackupPasswordPreview() {
    val password = rememberTextFieldState()
    val confirmPassword = rememberTextFieldState()
    var state by remember { mutableStateOf(BackupPasswordState()) }
    val passwordsMatch =
        password.text.isNotEmpty() && password.text.toString() == confirmPassword.text.toString()

    // Mirrors MainActivityContent, which pads every screen for the system bars and the IME.
    Box(modifier = Modifier.background(Theme.v2.colors.backgrounds.primary).safeDrawingPadding()) {
        BackupPasswordScreen(
            state = state.copy(isNextButtonEnabled = passwordsMatch),
            passwordTextFieldState = password,
            confirmPasswordTextFieldState = confirmPassword,
            onBackClick = {},
            onBackupClick = {},
            onShowMoreInfo = { state = state.copy(isMoreInfoVisible = true) },
            onHideMoreInfo = { state = state.copy(isMoreInfoVisible = false) },
            onTogglePasswordVisibilityClick = {
                state = state.copy(isPasswordVisible = !state.isPasswordVisible)
            },
            onToggleConfirmPasswordVisibilityClick = {
                state = state.copy(isConfirmPasswordVisible = !state.isConfirmPasswordVisible)
            },
        )
    }
}
