package haven.mobile.feature.watch

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Session-wide playback queue state, shared across every [WatchViewModel] instance.
 *
 * Shuffle mode and the play queue are properties of the *listening session*, not of one screen:
 * the service player keeps playing when the viewer is collapsed, but the nav entry (and its
 * ViewModel) is destroyed and rebuilt when the mini bar re-expands it. A per-ViewModel queue was
 * reset on that rebuild — the album's chapter list came back unshuffled and, worse, was
 * re-applied to the player from track one. Keeping the queue here means a re-expand restores the
 * exact same queue (including a random shuffle order) that is already loaded in the player, so
 * reconnecting is a genuine no-op and the current track and position survive.
 *
 * The [itemId] tags which library item the state belongs to: opening a genuinely different item
 * starts a fresh session, while re-opening the same one restores it.
 */
@Singleton
class PlaybackSession @Inject constructor() {

    data class State(
        val itemId: String? = null,
        val shuffleMode: WatchViewModel.ShuffleMode = WatchViewModel.ShuffleMode.OFF,
        val playQueue: List<QueueTrack> = emptyList(),
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** Restore the state for [itemId], or start a fresh session if it belongs to another item. */
    fun stateFor(itemId: String): State =
        _state.value.takeIf { it.itemId == itemId } ?: State(itemId = itemId)

    /** Begin (or restore the identity of) a session owned by [itemId]. */
    fun attach(itemId: String, shuffleMode: WatchViewModel.ShuffleMode, queue: List<QueueTrack>) {
        _state.value = State(itemId = itemId, shuffleMode = shuffleMode, playQueue = queue)
    }

    /**
     * Playback speed multiplier (1f = normal). A listening preference, not
     * session data: [clear] deliberately does not reset it, and the service
     * player keeps it across reconnects until a surface re-applies it.
     */
    private val _playbackSpeed = MutableStateFlow(1f)
    val playbackSpeed: StateFlow<Float> = _playbackSpeed.asStateFlow()

    fun setPlaybackSpeed(speed: Float) {
        _playbackSpeed.value = speed
    }

    private val _sleepDeadlineMs = MutableStateFlow<Long?>(null)

    /** Epoch-ms when the sleep timer pauses playback, or null when off. */
    val sleepDeadlineMs: StateFlow<Long?> = _sleepDeadlineMs.asStateFlow()

    fun setSleepDeadline(deadlineMs: Long?) {
        _sleepDeadlineMs.value = deadlineMs
    }

    /** Drops the session entirely (identity switch: the queue belongs to the previous wallet). */
    fun clear() {
        _state.value = State()
        _sleepDeadlineMs.value = null
    }

    /** Mirror a queue/shuffle change made in a viewer into the session. */
    fun update(shuffleMode: WatchViewModel.ShuffleMode, queue: List<QueueTrack>) {
        _state.value = _state.value.copy(shuffleMode = shuffleMode, playQueue = queue)
    }
}

/** Sleep-timer presets in minutes (0 = off), cycled by tapping the chip. */
internal val SLEEP_TIMER_PRESETS_MINUTES: List<Int> = listOf(0, 15, 30, 45, 60)

/** The next preset after [current] (unknown values count as off). Pure/tested. */
internal fun nextSleepMinutes(current: Int): Int {
    val index = SLEEP_TIMER_PRESETS_MINUTES.indexOf(current).let { if (it < 0) 0 else it }
    return SLEEP_TIMER_PRESETS_MINUTES[(index + 1).mod(SLEEP_TIMER_PRESETS_MINUTES.size)]
}

/**
 * Whole minutes remaining until [deadlineMs] (0 when already past), for the
 * sleep chip label. Pure/tested. [nowMs] is injected so tests control time.
 */
internal fun sleepRemainingMinutes(deadlineMs: Long, nowMs: Long): Int =
    ((deadlineMs - nowMs).coerceAtLeast(0L) / 60_000L).toInt()

/**
 * The preset a live countdown belongs to (smallest preset ≥ remaining), so
 * tapping the chip cycles predictably even as the remaining label ticks down.
 * Past-due (0) maps to the 0 preset - the next tap starts at 15. Pure/tested.
 */
internal fun sleepPresetForRemaining(remainingMinutes: Int): Int =
    SLEEP_TIMER_PRESETS_MINUTES.firstOrNull { it >= remainingMinutes } ?: 0

/** Playback-speed presets (all exact binary fractions, so equality is safe). */
internal val PLAYBACK_SPEED_PRESETS: List<Float> = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)

/** The next preset after [current]; unknown values restart at normal speed's next step. Pure/tested. */
internal fun nextPlaybackSpeed(current: Float): Float {
    val index = PLAYBACK_SPEED_PRESETS.indexOfFirst { kotlin.math.abs(it - current) < 0.001f }
        .let { if (it < 0) 1 else it }
    return PLAYBACK_SPEED_PRESETS[(index + 1).mod(PLAYBACK_SPEED_PRESETS.size)]
}

/**
 * Snaps a persisted speed to a preset (1× for anything unrecognised), so a
 * corrupt or hand-edited stored value can never reach the player. Pure/tested.
 */
internal fun snapPlaybackSpeed(speed: Float): Float =
    PLAYBACK_SPEED_PRESETS.firstOrNull { kotlin.math.abs(it - speed) < 0.001f } ?: 1f

/** `1×` / `1.25×` / `0.75×` - presets are dyadic, so this stays exact. Pure/tested. */
internal fun formatPlaybackSpeed(speed: Float): String = when (speed) {
    0.75f -> "0.75×"
    1f -> "1×"
    1.25f -> "1.25×"
    1.5f -> "1.5×"
    2f -> "2×"
    else -> "${speed}×"
}
