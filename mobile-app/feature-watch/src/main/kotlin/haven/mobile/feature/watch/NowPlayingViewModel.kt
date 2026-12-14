package haven.mobile.feature.watch

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import haven.mobile.core.wallet.WalletSession
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Shell-scoped reader for the mini player. The repository itself is a `@Singleton`, so this
 * ViewModel is only a Hilt-friendly accessor the app shell can `hiltViewModel()` at the
 * activity scope — the viewer publishes through [WatchViewModel], the bar reads through this.
 *
 * Also the identity-switch guard for playback: staged plaintext and keys are
 * per-wallet, so a track published under one identity is cleared the moment
 * another identity becomes active instead of playing across the switch.
 */
@HiltViewModel
class NowPlayingViewModel @Inject constructor(
    nowPlaying: NowPlayingRepository,
    walletSession: WalletSession,
    playbackSession: PlaybackSession,
    @ApplicationContext private val appContext: Context,
) : ViewModel() {
    val track: StateFlow<NowPlayingTrack?> = nowPlaying.track

    /** Sleep-timer deadline + speed, as session facts the mini bar captions with. */
    val sleepDeadlineMs: StateFlow<Long?> = playbackSession.sleepDeadlineMs
    val playbackSpeed: StateFlow<Float> = playbackSession.playbackSpeed

    /**
     * True while the one-time notification-permission ask is owed to the user:
     * playback has staged, the permission is ungranted, and it has never been
     * asked on this install (see [NotificationPermissionPolicy]). The shell
     * (`HavenApp`) owns the dialog + system prompt and reports the outcome via
     * [onNotificationPermissionOutcome].
     */
    private val _notificationPermissionPending = MutableStateFlow(false)
    val notificationPermissionPending: StateFlow<Boolean> = _notificationPermissionPending.asStateFlow()

    init {
        // First staging is the ask's context: the reader is demonstrably here
        // to play something, which is exactly what the permission surfaces.
        viewModelScope.launch {
            nowPlaying.track.collect { staged ->
                if (staged == null || _notificationPermissionPending.value) return@collect
                val prefs = appContext.getSharedPreferences(
                    NOTIFICATION_PERMISSION_PREFS,
                    Context.MODE_PRIVATE,
                )
                val granted = appContext.packageManager.checkPermission(
                    POST_NOTIFICATIONS_PERMISSION,
                    appContext.packageName,
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                if (
                    NotificationPermissionPolicy.shouldRequest(
                        sdkInt = android.os.Build.VERSION.SDK_INT,
                        granted = granted,
                        askedBefore = prefs.getBoolean(NOTIFICATION_PERMISSION_ASKED_KEY, false),
                    )
                ) {
                    _notificationPermissionPending.value = true
                }
            }
        }
    }

    /**
     * Records the one ask as spent — granted, denied and dismissed all count —
     * and clears the pending flag. Called by the shell on every exit path from
     * the rationale dialog and the system prompt.
     */
    fun onNotificationPermissionOutcome() {
        appContext.getSharedPreferences(NOTIFICATION_PERMISSION_PREFS, Context.MODE_PRIVATE)
            .edit { putBoolean(NOTIFICATION_PERMISSION_ASKED_KEY, true) }
        _notificationPermissionPending.value = false
    }

    init {
        viewModelScope.launch {
            walletSession.address.collect { address ->
                val current = nowPlaying.track.value ?: return@collect
                val owner = current.walletAddress
                if (owner != null && !owner.equals(address, ignoreCase = true)) {
                    nowPlaying.clear()
                    playbackSession.clear()
                    stopServicePlayback(appContext)
                }
            }
        }
    }

    /**
     * Sleep-timer expiry watcher. App-scoped like the identity guard above, so
     * the deadline survives navigating away from the audio viewer (the timer
     * lives in [PlaybackSession], not in any composition). Expiry pauses only
     * - queue and position survive for a morning-after resume.
     */
    init {
        var timerJob: Job? = null
        viewModelScope.launch {
            playbackSession.sleepDeadlineMs.collect { deadline ->
                timerJob?.cancel()
                timerJob = null
                if (deadline == null) return@collect
                timerJob = viewModelScope.launch {
                    val waitMs = deadline - System.currentTimeMillis()
                    if (waitMs > 0) delay(waitMs)
                    if (playbackSession.sleepDeadlineMs.value == deadline) {
                        fadeOutAndPauseServicePlayback(appContext)
                        playbackSession.setSleepDeadline(null)
                    }
                }
            }
        }
    }
}
