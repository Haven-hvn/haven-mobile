package haven.mobile.feature.watch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The queue-idempotency logic that keeps a collapse/expand from restarting the album. Both
 * helpers are plain data (no MediaController, no Uri), so the reconnect decision is testable on
 * the JVM without a device.
 */
class PlaybackQueueTest {

    private fun albumQueue() = listOf(
        QueueTrack("album-1", "Album", "/files/album.mp3", 0, "Intro", 0L, 120_000L),
        QueueTrack("album-1", "Album", "/files/album.mp3", 1, "Second", 120_000L, 300_000L),
        QueueTrack("album-1", "Album", "/files/album.mp3", 2, "Outro", 300_000L, null),
    )

    @Test
    fun `fingerprint is file path plus clip start, in order`() {
        assertEquals(
            listOf(
                "/files/album.mp3" to 0L,
                "/files/album.mp3" to 120_000L,
                "/files/album.mp3" to 300_000L,
            ),
            queueFingerprint(albumQueue()),
        )
    }

    @Test
    fun `a matching player timeline is recognised as already loaded`() {
        val queue = albumQueue()
        val timeline = queueFingerprint(queue)
        // Reconnect: the service still holds exactly this queue, so re-applying is skipped.
        assertTrue(queueAlreadyLoaded(timeline, queue))
    }

    @Test
    fun `a cold-start single whole-file item does not match a chaptered queue`() {
        val queue = albumQueue()
        // rememberPlaybackController installs one unclipped whole-file item on a cold start.
        val coldStartTimeline = listOf("/files/album.mp3" to 0L)
        assertFalse(queueAlreadyLoaded(coldStartTimeline, queue))
    }

    @Test
    fun `a shuffled reorder is a different queue and is re-applied`() {
        val queue = albumQueue()
        val shuffled = listOf(queue[2], queue[0], queue[1])
        assertFalse(queueAlreadyLoaded(queueFingerprint(queue), shuffled))
        assertTrue(queueAlreadyLoaded(queueFingerprint(shuffled), shuffled))
    }

    @Test
    fun `a different album is a different queue`() {
        val queue = albumQueue()
        val other = queue.map { it.copy(filePath = "/files/other.mp3") }
        assertFalse(queueAlreadyLoaded(queueFingerprint(queue), other))
    }

    @Test
    fun `late chapter queue resumes a playing stream at its absolute position`() {
        // Streaming starts as one havenfee:// item (mediaId = album id, timeline
        // path is not the staged file); chapters materialise later and publish
        // this file queue. 150s in belongs in track 2 (120s..300s), 30s into it.
        val target = queueResumeTarget(
            queue = albumQueue(),
            currentMediaId = "album-1",
            currentFilePath = "/stream/piece-cid",
            absolutePositionMs = 150_000L,
        )
        assertEquals(QueueResumeTarget(index = 1, positionMs = 30_000L), target)
    }

    @Test
    fun `late chapter queue resumes a playing whole file at its absolute position`() {
        val target = queueResumeTarget(
            queue = albumQueue(),
            currentMediaId = "album-1",
            currentFilePath = "/files/album.mp3",
            absolutePositionMs = 305_000L,
        )
        assertEquals(QueueResumeTarget(index = 2, positionMs = 5_000L), target)
    }

    @Test
    fun `resume target at an exact chapter start is that chapter at zero`() {
        val target = queueResumeTarget(
            queue = albumQueue(),
            currentMediaId = "album-1#0",
            currentFilePath = "/files/album.mp3",
            absolutePositionMs = 120_000L,
        )
        assertEquals(QueueResumeTarget(index = 1, positionMs = 0L), target)
    }

    @Test
    fun `a queue for a different album has no resume target`() {
        val target = queueResumeTarget(
            queue = albumQueue(),
            currentMediaId = "album-9",
            currentFilePath = "/files/other.mp3",
            absolutePositionMs = 150_000L,
        )
        assertEquals(null, target)
    }

    @Test
    fun `resume in a multi-album queue stays on the playing album`() {
        val other = QueueTrack("album-2", "Other", "/files/other.mp3", 0, "Other intro", 0L, 120_000L)
        val queue = listOf(other, albumQueue()[1], albumQueue()[0])
        val target = queueResumeTarget(
            queue = queue,
            currentMediaId = "album-1",
            currentFilePath = "/files/album.mp3",
            absolutePositionMs = 150_000L,
        )
        assertEquals(QueueResumeTarget(index = 1, positionMs = 30_000L), target)
    }

    @Test
    fun `chapterless single-track album matches its cold-start item`() {
        val wholeFile = listOf(
            QueueTrack("album-1", "Album", "/files/album.mp3", -1, "Album", 0L, null),
        )
        // Both are [(path, 0)] so nothing needs re-applying — functionally identical media.
        assertTrue(queueAlreadyLoaded(listOf("/files/album.mp3" to 0L), wholeFile))
    }
}
