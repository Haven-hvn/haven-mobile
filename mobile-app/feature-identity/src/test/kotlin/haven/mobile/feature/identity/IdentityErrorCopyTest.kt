package haven.mobile.feature.identity

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.SocketTimeoutException

class IdentityErrorCopyTest {

    @Test
    fun `wallet rejection reads as a cancellation, not a JSON-RPC code`() {
        val copy = friendlyIdentityError(
            RuntimeException("JsonRpcError code=4001 message=User rejected the request"),
            fallback = "Couldn't reconnect",
        )
        assertTrue(copy.startsWith("The wallet request was cancelled"), copy)
        assertFalse(copy.contains("4001"), copy)
        assertFalse(copy.contains("JsonRpc"), copy)
    }

    @Test
    fun `unconfigured build reads as our fault`() {
        val copy = friendlyIdentityError(
            RuntimeException("AppKitNotInitialized: missing projectId"),
            fallback = "Couldn't connect that wallet",
        )
        assertEquals("Wallet connections aren't available in this build of OpenFileBot.", copy)
    }

    @Test
    fun `address-less wallet names the next step`() {
        val copy = friendlyIdentityError(
            RuntimeException("NoAddressReturned"),
            fallback = "Couldn't connect that wallet",
        )
        assertEquals("That wallet didn't return an address. Try another wallet.", copy)
    }

    @Test
    fun `timeouts read as a connection problem`() {
        val copy = friendlyIdentityError(
            SocketTimeoutException("Read timed out"),
            fallback = "Couldn't reconnect",
        )
        assertTrue(copy.startsWith("Couldn't reach the wallet"), copy)
    }

    @Test
    fun `unknown failures fall back to the caller's sentence and never leak raw text`() {
        val copy = friendlyIdentityError(
            RuntimeException("https://wallet.internal/session?key=abc123"),
            fallback = "Couldn't switch identity",
        )
        assertEquals("Couldn't switch identity", copy)
        assertFalse(copy.contains("https"), copy)
        assertFalse(copy.contains("abc123"), copy)
    }

    @Test
    fun `wrapped causes are classified through the chain`() {
        val copy = friendlyIdentityError(
            RuntimeException("wrap", RuntimeException("4001 user rejected")),
            fallback = "Couldn't switch identity",
        )
        assertTrue(copy.startsWith("The wallet request was cancelled"), copy)
    }
}
