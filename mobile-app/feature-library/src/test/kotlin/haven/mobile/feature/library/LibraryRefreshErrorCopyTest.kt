package haven.mobile.feature.library

import haven.mobile.core.domain.error.HavenError
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class LibraryRefreshErrorCopyTest {

    @Test
    fun `timeouts read as a slow connection, with the saved library still usable`() {
        val copy = friendlyRefreshError(SocketTimeoutException("Read timed out"))
        assertTrue(copy.startsWith("Checking timed out"), copy)
        assertTrue(copy.contains("saved on this device"), copy)
    }

    @Test
    fun `dns failures read as no connection`() {
        val copy = friendlyRefreshError(UnknownHostException("rpc.example.com"))
        assertTrue(copy.startsWith("No connection just now"), copy)
    }

    @Test
    fun `rate limiting keeps the busy-index wording`() {
        val copy = friendlyRefreshError(HavenError.RateLimited(0L))
        assertTrue(copy.startsWith("The library index is busy right now"), copy)
    }

    @Test
    fun `wrapped causes are classified through the chain`() {
        val copy = friendlyRefreshError(RuntimeException("wrap", SocketTimeoutException("Read timed out")))
        assertTrue(copy.startsWith("Checking timed out"), copy)
    }

    @Test
    fun `unknown failures never leak the raw exception text`() {
        val copy = friendlyRefreshError(RuntimeException("https://rpc-secret.internal/api?key=abc123"))
        assertFalse(copy.contains("https"), copy)
        assertFalse(copy.contains("secret"), copy)
        assertFalse(copy.contains("abc123"), copy)
        assertTrue(copy.contains("pull to refresh"), copy)
    }
}
