package haven.mobile.feature.watch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Session state must survive a viewer rebuild (mini-bar re-expand) but not a genuine item switch. */
class PlaybackSessionTest {

    private val shuffledQueue = listOf(
        QueueTrack("album-1", "Album", "/files/album.mp3", 2, "C", 300_000L, null),
        QueueTrack("album-1", "Album", "/files/album.mp3", 0, "A", 0L, 120_000L),
    )

    @Test
    fun `re-expanding the same item restores the exact shuffled queue`() {
        val session = PlaybackSession()
        session.attach("album-1", WatchViewModel.ShuffleMode.ALBUM, shuffledQueue)

        val restored = session.stateFor("album-1")
        assertEquals(WatchViewModel.ShuffleMode.ALBUM, restored.shuffleMode)
        assertEquals(shuffledQueue, restored.playQueue)
    }

    @Test
    fun `opening a different item starts a fresh session`() {
        val session = PlaybackSession()
        session.attach("album-1", WatchViewModel.ShuffleMode.GLOBAL, shuffledQueue)

        val fresh = session.stateFor("album-2")
        assertEquals(WatchViewModel.ShuffleMode.OFF, fresh.shuffleMode)
        assertEquals(emptyList<QueueTrack>(), fresh.playQueue)
        assertEquals("album-2", fresh.itemId)
    }

    @Test
    fun `update keeps the owning item but changes the queue`() {
        val session = PlaybackSession()
        session.attach("album-1", WatchViewModel.ShuffleMode.OFF, emptyList())
        val natural = listOf(
            QueueTrack("album-1", "Album", "/files/album.mp3", 0, "A", 0L, null),
        )
        session.update(WatchViewModel.ShuffleMode.OFF, natural)

        assertEquals("album-1", session.state.value.itemId)
        assertEquals(natural, session.stateFor("album-1").playQueue)
    }

    @Test
    fun `sleep deadline survives attach but dies with clear`() {
        val session = PlaybackSession()
        session.setSleepDeadline(1_700_000_000_000L)
        session.attach("album-1", WatchViewModel.ShuffleMode.OFF, emptyList())
        assertEquals(1_700_000_000_000L, session.sleepDeadlineMs.value)

        session.clear()
        assertEquals(null, session.sleepDeadlineMs.value)
    }

    @Test
    fun `sleep presets cycle off through the options and wrap`() {
        assertEquals(15, nextSleepMinutes(0))
        assertEquals(30, nextSleepMinutes(15))
        assertEquals(45, nextSleepMinutes(30))
        assertEquals(60, nextSleepMinutes(45))
        assertEquals(0, nextSleepMinutes(60))
        assertEquals(15, nextSleepMinutes(999))
    }

    @Test
    fun `remaining minutes shrink and clamp at zero`() {
        val deadline = 1_700_000_000_000L
        assertEquals(30, sleepRemainingMinutes(deadline, deadline - 30 * 60_000L))
        assertEquals(29, sleepRemainingMinutes(deadline, deadline - 29 * 60_000L - 30_000L))
        assertEquals(0, sleepRemainingMinutes(deadline, deadline + 5_000L))
    }

    @Test
    fun `speed survives clear but cycles through presets`() {
        val session = PlaybackSession()
        session.setPlaybackSpeed(1.5f)
        session.clear()
        // A listening preference, not session data: identity switches keep it.
        assertEquals(1.5f, session.playbackSpeed.value)

        assertEquals(1f, nextPlaybackSpeed(0.75f))
        assertEquals(1.25f, nextPlaybackSpeed(1f))
        assertEquals(1.5f, nextPlaybackSpeed(1.25f))
        assertEquals(2f, nextPlaybackSpeed(1.5f))
        assertEquals(0.75f, nextPlaybackSpeed(2f))
        assertEquals(1.25f, nextPlaybackSpeed(9f))
    }

    @Test
    fun `persisted speeds snap to presets, junk falls back to normal`() {
        assertEquals(1.5f, snapPlaybackSpeed(1.5f))
        assertEquals(0.75f, snapPlaybackSpeed(0.75f))
        assertEquals(1f, snapPlaybackSpeed(9f))
        assertEquals(1f, snapPlaybackSpeed(0f))
        assertEquals(1f, snapPlaybackSpeed(-2f))
        assertEquals(1f, snapPlaybackSpeed(1.1f))
    }

    @Test
    fun `speed labels stay compact`() {
        assertEquals("0.75×", formatPlaybackSpeed(0.75f))
        assertEquals("1×", formatPlaybackSpeed(1f))
        assertEquals("1.25×", formatPlaybackSpeed(1.25f))
        assertEquals("1.5×", formatPlaybackSpeed(1.5f))
        assertEquals("2×", formatPlaybackSpeed(2f))
    }

    @Test
    fun `preset for a ticking countdown rounds up to its preset`() {
        assertEquals(0, sleepPresetForRemaining(0))
        assertEquals(15, sleepPresetForRemaining(14))
        assertEquals(30, sleepPresetForRemaining(29))
        assertEquals(60, sleepPresetForRemaining(60))
        assertEquals(0, sleepPresetForRemaining(61))
    }
}
