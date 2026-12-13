package haven.mobile.feature.watch

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.SocketTimeoutException

class FeedPrepErrorCopyTest {

    @Test
    fun `network failures read as a connection problem with a retry`() {
        val copy = friendlyFeedPrepError(SocketTimeoutException("Read timed out"))
        assertTrue(copy.startsWith("Couldn't load this item"), copy)
        assertTrue(copy.contains("Try again"), copy)
    }

    @Test
    fun `quota failures name the storage fix`() {
        val copy = friendlyFeedPrepError(IllegalStateException("CACHE_QUOTA_EXCEEDED: no space left"))
        assertTrue(copy.startsWith("Not enough storage for this item"), copy)
    }

    @Test
    fun `unknown failures never leak the raw exception text`() {
        val copy = friendlyFeedPrepError(RuntimeException("spool write failed /data/user/0/haven/cache?key=abc123"))
        assertFalse(copy.contains("/data/"), copy)
        assertFalse(copy.contains("abc123"), copy)
        assertTrue(copy.startsWith("This item couldn't be prepared"), copy)
    }
}
