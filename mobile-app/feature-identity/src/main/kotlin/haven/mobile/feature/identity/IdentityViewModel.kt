package haven.mobile.feature.identity

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import haven.mobile.core.security.SecurityCleanup
import haven.mobile.core.wallet.WalletIdentity
import haven.mobile.core.wallet.WalletSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class IdentityUiState(
    val identities: List<WalletIdentity> = emptyList(),
    val active: WalletIdentity? = null,
    val isLive: Boolean = false,
    val working: Boolean = false,
    val message: String? = null,
    val messageIsError: Boolean = false,
)

/**
 * Identity switching. Switching is instant and clears nothing — it only
 * re-points the active partition (see planning/IDENTITY_SWITCHING_PLAN.md).
 * Removal is the one destructive action and goes through [SecurityCleanup],
 * which wipes only that identity.
 */
@HiltViewModel
class IdentityViewModel @Inject constructor(
    private val walletSession: WalletSession,
    private val securityCleanup: SecurityCleanup,
) : ViewModel() {

    private data class IdentityMessage(val text: String, val isError: Boolean)

    private val working = MutableStateFlow(false)
    private val message = MutableStateFlow<IdentityMessage?>(null)

    val uiState: StateFlow<IdentityUiState> =
        combine(
            walletSession.identities,
            walletSession.activeIdentity,
            walletSession.isLive,
            working,
            message,
        ) { identities, active, live, isWorking, msg ->
            IdentityUiState(
                identities = identities,
                active = active,
                isLive = live,
                working = isWorking,
                message = msg?.text,
                messageIsError = msg?.isError == true,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), IdentityUiState())

    /** Instant, no wipe. The previous identity's data stays for switch-back. */
    fun switchTo(address: String) {
        viewModelScope.launch {
            message.value = null
            walletSession.switchTo(address)
                .onFailure {
                    message.value = IdentityMessage(
                        friendlyIdentityError(it, "Couldn't switch identity"),
                        isError = true,
                    )
                }
        }
    }

    fun addIdentity() {
        viewModelScope.launch {
            message.value = null
            working.value = true
            val result = walletSession.connectNewIdentity()
            working.value = false
            result.onFailure {
                message.value = IdentityMessage(
                    friendlyIdentityError(it, "Couldn't connect that wallet"),
                    isError = true,
                )
            }
        }
    }

    /** Re-establishes the live WalletConnect session for the active identity. */
    fun reconnect() {
        viewModelScope.launch {
            message.value = null
            working.value = true
            val result = walletSession.reconnect()
            working.value = false
            result.onFailure {
                message.value = IdentityMessage(
                    friendlyIdentityError(it, "Couldn't reconnect"),
                    isError = true,
                )
            }
        }
    }

    fun rename(address: String, label: String) {
        viewModelScope.launch {
            message.value = null
            walletSession.renameIdentity(address, label)
                .onFailure {
                    message.value = IdentityMessage(
                        friendlyIdentityError(it, "Couldn't rename identity"),
                        isError = true,
                    )
                }
        }
    }

    /** Wipes only this identity (keys, cache, mirror, settings), then forgets it. */
    fun removeIdentity(address: String) {
        viewModelScope.launch {
            message.value = null
            working.value = true
            val report = runCatching { securityCleanup.removeIdentity(address) }.getOrNull()
            working.value = false
            message.value = when {
                report == null -> IdentityMessage("Couldn't remove that identity", isError = true)
                report.overallOk -> IdentityMessage("Identity removed", isError = false)
                else -> IdentityMessage(
                    "Identity removed, but some of its local data could not be deleted",
                    isError = true,
                )
            }
        }
    }

    fun consumeMessage() {
        message.value = null
    }
}

/**
 * Wallet plumbing failures arrive as JSON-RPC codes and connector text. The reader gets
 * a sentence and a next step; the raw cause stays in diagnostics. The caller's [fallback]
 * (switch / connect / reconnect / rename) covers anything unrecognised.
 */
internal fun friendlyIdentityError(throwable: Throwable, fallback: String): String {
    val haystack = generateSequence(throwable) { it.cause }
        .joinToString(" ") { listOfNotNull(it.javaClass.simpleName, it.message).joinToString(":") }
        .lowercase()
    return when {
        "4001" in haystack || "rejected" in haystack || "denied" in haystack ||
            "cancel" in haystack ->
            "The wallet request was cancelled. Nothing changed - try again when you're ready."
        "appkitnotinitialized" in haystack || "projectid" in haystack ||
            "not initialized" in haystack || "not initialised" in haystack ->
            "Wallet connections aren't available in this build of OpenFileBot."
        "noaddressreturned" in haystack || "no address" in haystack ||
            "didn't return an address" in haystack ->
            "That wallet didn't return an address. Try another wallet."
        "timeout" in haystack || "timed out" in haystack || "unable to resolve" in haystack ||
            "socket" in haystack || "network" in haystack || "no connection" in haystack ->
            "Couldn't reach the wallet. Check your connection and try again."
        else -> fallback
    }
}
