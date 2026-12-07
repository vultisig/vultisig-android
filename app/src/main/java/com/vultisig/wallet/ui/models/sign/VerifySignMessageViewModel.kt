package com.vultisig.wallet.ui.models.sign

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vultisig.wallet.R
import com.vultisig.wallet.data.chains.helpers.CardanoSignTx
import com.vultisig.wallet.data.repositories.CustomMessagePayloadRepo
import com.vultisig.wallet.data.repositories.VaultPasswordRepository
import com.vultisig.wallet.data.usecases.IsVaultHasFastSignByIdUseCase
import com.vultisig.wallet.data.utils.safeLaunch
import com.vultisig.wallet.ui.models.keysign.KeysignInitType
import com.vultisig.wallet.ui.navigation.Destination
import com.vultisig.wallet.ui.navigation.Navigator
import com.vultisig.wallet.ui.navigation.Route
import com.vultisig.wallet.ui.navigation.SendDst
import com.vultisig.wallet.ui.navigation.back
import com.vultisig.wallet.ui.navigation.util.LaunchKeysignUseCase
import com.vultisig.wallet.ui.utils.UiText
import com.vultisig.wallet.ui.utils.asUiText
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber

internal data class SignMessageTransactionUiModel(
    val method: String = "",
    /**
     * The payload exactly as it will be signed. Always rendered: a reading is shown alongside it,
     * never instead of it.
     */
    val message: String = "",
    /** What [message] turned out to be, or null when it is already plain text. */
    val decoded: DecodedCustomMessage? = null,
) {
    /** [message] as the cards show it: typed data pretty-printed, anything else as signed. */
    val displayMessage: String = typedDataForDisplay(method, message)

    /**
     * False for a dApp Cardano transaction until its outputs and fee have been read into rows: its
     * tx id says nothing on its own, so it is never signed unseen. Any other message, a hash-only
     * Cardano one included, signs as shown.
     */
    val canSign: Boolean =
        !CardanoSignTx.isSignTx(method) || decoded is DecodedCustomMessage.CardanoTransaction
}

internal data class VerifySignMessageUiModel(
    val model: SignMessageTransactionUiModel = SignMessageTransactionUiModel(),
    val errorText: UiText? = null,
    val hasFastSign: Boolean = false,
)

@HiltViewModel
internal class VerifySignMessageViewModel
@Inject
constructor(
    savedStateHandle: SavedStateHandle,
    private val customMessagePayloadRepo: CustomMessagePayloadRepo,
    private val customMessageDecoder: CustomMessageDecoder,
    private val vaultPasswordRepository: VaultPasswordRepository,
    private val launchKeysignUseCase: LaunchKeysignUseCase,
    private val isVaultHasFastSignById: IsVaultHasFastSignByIdUseCase,
    private val navigator: Navigator<Destination>,
) : ViewModel() {

    val state = MutableStateFlow(VerifySignMessageUiModel())
    private val password = MutableStateFlow<String?>(null)

    private val transactionId: String = requireNotNull(savedStateHandle[SendDst.ARG_TRANSACTION_ID])
    private val vaultId: String = requireNotNull(savedStateHandle[SendDst.ARG_VAULT_ID])

    init {
        viewModelScope.safeLaunch(
            onError = {
                Timber.e(it, "Failed to load sign message payload")
                navigator.back()
            }
        ) {
            val payload =
                customMessagePayloadRepo.get(transactionId)?.payload
                    ?: error("Sign message payload not found: $transactionId")

            state.update {
                it.copy(
                    model =
                        SignMessageTransactionUiModel(
                            method = payload.method,
                            message = payload.message,
                        )
                )
            }

            // Best-effort and never a signing dependency: the payload above is already on screen,
            // and a reading that fails or is refused simply adds nothing to it.
            val decoded =
                customMessageDecoder.decode(
                    method = payload.method,
                    message = payload.message,
                    chain = payload.chain,
                    vaultId = vaultId,
                )
            state.update {
                it.copy(
                    model = it.model.copy(decoded = decoded),
                    // A Cardano transaction that can't be read is refused rather than signed blind.
                    errorText =
                        if (CardanoSignTx.isSignTx(payload.method) && decoded == null) {
                            R.string.sign_message_unsupported_cardano_transaction.asUiText()
                        } else {
                            it.errorText
                        },
                )
            }
        }

        loadFastSign()
        loadPassword()
    }

    fun dismissError() {
        state.update { it.copy(errorText = null) }
    }

    fun confirm() {
        keysign(KeysignInitType.QR_CODE)
    }

    fun authFastSign() {
        keysign(KeysignInitType.BIOMETRY)
    }

    fun tryToFastSignWithPassword(): Boolean {
        if (password.value != null) {
            return false
        } else {
            keysign(KeysignInitType.PASSWORD)
            return true
        }
    }

    private fun keysign(keysignInitType: KeysignInitType) {
        if (!state.value.model.canSign) return
        viewModelScope.launch {
            launchKeysignUseCase(
                keysignInitType,
                transactionId,
                password.value,
                Route.Keysign.Keysign.TxType.Sign,
                vaultId,
            )
        }
    }

    private fun loadPassword() {
        viewModelScope.launch { password.value = vaultPasswordRepository.getPassword(vaultId) }
    }

    private fun loadFastSign() {
        viewModelScope.launch {
            val hasFastSign = isVaultHasFastSignById(vaultId)
            state.update { it.copy(hasFastSign = hasFastSign) }
        }
    }
}
