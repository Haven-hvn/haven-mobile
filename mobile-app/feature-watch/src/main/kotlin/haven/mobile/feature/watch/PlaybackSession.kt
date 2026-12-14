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
