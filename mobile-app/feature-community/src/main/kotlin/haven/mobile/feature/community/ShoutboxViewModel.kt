package haven.mobile.feature.community

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import haven.mobile.core.xmtp.ShoutboxRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ShoutboxViewModel @Inject constructor(
    private val repository: ShoutboxRepository,
) : ViewModel() {

    val state: StateFlow<haven.mobile.core.xmtp.ShoutboxUiState> = repository.state

    // Disconnect must outlive the ViewModel: viewModelScope is already
    // cancelled by the time onCleared runs, so teardown goes on its own scope.
    private val stopScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // No auto-connect on tab entry: the first-ever join needs a wallet
    // signature to create the XMTP identity, and that signature is always
    // explained in the UI (onboarding step, or this screen's join gate)
    // before it is requested. Returning users (identityReady) connect
    // silently via joinRoom() from the gate's button -- Client.build never
    // touches the signer.

    fun joinRoom() {
        viewModelScope.launch { repository.connect() }
    }

    init {
        // Returning user: inbox already exists on-device, so reconnecting is
        // signature-free (Client.build) — do it silently. First-ever users
        // get the explained join gate in the UI instead of a cold popup.
        viewModelScope.launch {
            if (repository.hasStoredIdentity()) repository.connect()
        }
    }

    /**
     * Sends [text]; [onResult] reports whether it went out, so the composer only
     * clears a draft that actually sent. A failed send keeps the text for a retry
     * and surfaces as the repository's sendError line above the composer.
     */
    fun send(text: String, onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch { onResult(repository.send(text)) }
    }

    fun retry() {
        viewModelScope.launch {
            repository.disconnect()
            repository.connect()
        }
    }

    override fun onCleared() {
        stopScope.launch { repository.disconnect() }
    }
}
