package haven.mobile.feature.launches

import haven.mobile.core.domain.error.HavenError
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class LaunchesErrorCopyTest {

    @Test
    fun `timeouts read as a slow connection`() {
        val copy = friendlyLaunchesError(SocketTimeoutException("Read timed out"))
        assertTrue(copy.startsWith("Checking launches timed out"), copy)
    }

    @Test
    fun `dns failures read as no connection`() {
        val copy = friendlyLaunchesError(UnknownHostException("rpc.rabdi.db-chain.testnet.arkiv.network"))
        assertTrue(copy.startsWith("No connection just now"), copy)
        assertFalse(copy.contains("arkiv.network"), copy)
    }

    @Test
    fun `rate limiting reads as busy`() {
        val copy = friendlyLaunchesError(HavenError.RateLimited(0L))
        assertTrue(copy.startsWith("Launches are busy right now"), copy)
    }

    @Test
    fun `wrapped causes are classified through the chain`() {
        val copy = friendlyLaunchesError(RuntimeException("wrap", SocketTimeoutException("Read timed out")))
        assertTrue(copy.startsWith("Checking launches timed out"), copy)
    }

    @Test
    fun `unknown failures never leak the raw exception text`() {
        val copy = friendlyLaunchesError(RuntimeException("https://rpc-secret.internal/api?key=abc123"))
        assertFalse(copy.contains("https"), copy)
        assertFalse(copy.contains("secret"), copy)
        assertFalse(copy.contains("abc123"), copy)
        assertTrue(copy.contains("Pull to refresh"), copy)
    }
}
