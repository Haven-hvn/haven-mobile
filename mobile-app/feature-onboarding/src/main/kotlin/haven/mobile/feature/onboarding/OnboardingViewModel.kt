package haven.mobile.feature.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import haven.mobile.core.wallet.WalletConfig
import haven.mobile.core.wallet.WalletSession
import haven.mobile.core.xmtp.ShoutboxRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface OnboardingUiState {
    data object Idle : OnboardingUiState
    data object Connecting : OnboardingUiState
    data class Connected(val address: String) : OnboardingUiState
    data class Error(val message: String) : OnboardingUiState
}

sealed interface XmtpStepState {
    data object Unknown : XmtpStepState
    data object NeedsJoin : XmtpStepState
    data object Joining : XmtpStepState
    data object Ready : XmtpStepState
    data class Error(val message: String) : XmtpStepState
}

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val walletSession: WalletSession,
    private val walletConfig: WalletConfig,
    private val shoutboxRepository: ShoutboxRepository,
) : ViewModel() {
    val isWalletConfigured: Boolean = walletConfig.projectId.isNotBlank() && !walletConfig.projectId.startsWith("dummy-")

    private val _uiState = MutableStateFlow<OnboardingUiState>(OnboardingUiState.Idle)
    val uiState: StateFlow<OnboardingUiState> = _uiState.asStateFlow()

    val diagnostics: StateFlow<List<String>> = walletSession.diagnostics

    val pairingUri: StateFlow<String?> = walletSession.pairingUri

    /**
     * The one explained XMTP signature: creates/restores this wallet's inbox
     * so the agent can judge replies by holdings and seat the user in the
     * room group. Ready when an inbox already exists (returning users skip
     * the step entirely); NeedsJoin otherwise — the screen offers it with a
     * "skip for now" exit, never auto-fired behind the connect tap.
     */
    private val _xmtpStep = MutableStateFlow<XmtpStepState>(XmtpStepState.Unknown)
    val xmtpStep: StateFlow<XmtpStepState> = _xmtpStep.asStateFlow()

    init {
        viewModelScope.launch {
            walletSession.address.collect { address ->
                if (address == null) {
                    _xmtpStep.value = XmtpStepState.Unknown
                } else if (_xmtpStep.value != XmtpStepState.Ready) {
                    _xmtpStep.value = if (shoutboxRepository.hasStoredIdentity()) {
                        XmtpStepState.Ready
                    } else {
                        XmtpStepState.NeedsJoin
                    }
                }
            }
        }
    }

    fun joinAgentRoom() {
        if (_xmtpStep.value is XmtpStepState.Joining || _xmtpStep.value is XmtpStepState.Ready) return
        viewModelScope.launch {
            _xmtpStep.value = XmtpStepState.Joining
            _xmtpStep.value = if (shoutboxRepository.ensureIdentity()) {
                XmtpStepState.Ready
            } else {
                XmtpStepState.Error("The room signature didn't complete. You can skip this and join later from the Agent tab.")
            }
        }
    }

    init {
        observeWallet()
    }

    private fun observeWallet() {
        viewModelScope.launch {
            walletSession.address.collect { address ->
                _uiState.update {
                    if (address != null) {
                        OnboardingUiState.Connected(address)
                    } else {
                        OnboardingUiState.Idle
                    }
                }
            }
        }
    }

    fun connect() {
        viewModelScope.launch {
            _uiState.value = OnboardingUiState.Connecting
            val result = walletSession.connect()
            val address = result.getOrNull()
            if (result.isSuccess && address != null) {
                _uiState.value = OnboardingUiState.Connected(address)
            } else {
                _uiState.value = OnboardingUiState.Error(
                    result.exceptionOrNull()?.message ?: "Unknown error"
                )
            }
        }
    }

    fun disconnect() {
        viewModelScope.launch {
            walletSession.disconnect()
            _uiState.value = OnboardingUiState.Idle
        }
    }
}