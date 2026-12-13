package haven.mobile.feature.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.SocketTimeoutException

class PackAndDisconnectedCopyTest {

    // friendlyPackError: shelf first-error line reads as a sentence about the item.

    @Test
    fun `network failures name the item and the signal fix`() {
        val copy = friendlyPackError(SocketTimeoutException("Read timed out"), "Genesis Drop")
        assertTrue(copy.contains("Couldn't reach the network to save"), copy)
        assertTrue(copy.contains("Genesis Drop"), copy)
        assertFalse(copy.contains("timed out"), copy.lowercase())
    }

    @Test
    fun `wallet denials read as an approval problem`() {
        val copy = friendlyPackError(Exception("Signing failed: user rejected (4001)"), "Genesis Drop")
        assertTrue(copy.contains("didn't approve unlocking"), copy)
    }

    @Test
    fun `quota failures name the storage fix`() {
        val copy = friendlyPackError(Exception("CACHE_QUOTA_EXCEEDED"), "Genesis Drop")
        assertTrue(copy.contains("Not enough storage"), copy)
    }

    @Test
    fun `null and unknown failures never leak raw text`() {
        assertEquals("Couldn't unlock \u201cGenesis Drop\u201d.", friendlyPackError(null, "Genesis Drop"))
        val copy = friendlyPackError(Exception("https://canister.internal/call?key=abc123"), "Genesis Drop")
        assertFalse(copy.contains("https"), copy)
        assertFalse(copy.contains("abc123"), copy)
        assertTrue(copy.contains("Try the pack again"), copy)
    }

    // disconnectedBody: a failed reconnect is visible on the screen that owns the action.

    @Test
    fun `no identity message keeps the plain connect body`() {
        assertEquals(
            "Connect a wallet to load the content it has access to.",
            disconnectedBody(null),
        )
        assertEquals(
            "Connect a wallet to load the content it has access to.",
            disconnectedBody("  "),
        )
    }

    @Test
    fun `a reconnect failure is appended instead of swallowed`() {
        val body = disconnectedBody("Couldn't reach the wallet. Check your connection and try again.")
        assertTrue(body.startsWith("Connect a wallet"), body)
        assertTrue(body.contains("Couldn't reach the wallet"), body)
    }
}
