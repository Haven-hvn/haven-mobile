package haven.mobile.feature.watch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class TradeErrorCopyTest {

    @Test
    fun `wallet rejection reads as cancelled, with nothing spent`() {
        val copy = friendlyTradeError(RuntimeException("JsonRpcError 4001: User rejected the request"))
        assertEquals("Cancelled in your wallet - nothing was spent.", copy)
        assertFalse(copy.contains("4001"), copy)
    }

    @Test
    fun `insufficient balance names the amount as the problem`() {
        val copy = friendlyTradeError(Exception("Insufficient allowance for Permit2"))
        assertTrue(copy.startsWith("Not enough balance for this swap"), copy)
    }

    @Test
    fun `network failures read as a connection problem`() {
        for (failure in listOf(SocketTimeoutException("Read timed out"), UnknownHostException("rpc.example.com"))) {
            val copy = friendlyTradeError(failure)
            assertTrue(copy.startsWith("Couldn't reach the network"), copy)
            assertFalse(copy.contains("rpc.example.com"), copy)
        }
    }

    @Test
    fun `wrapped causes are classified through the chain`() {
        val copy = friendlyTradeError(RuntimeException("wrap", RuntimeException("user rejected transaction")))
        assertEquals("Cancelled in your wallet - nothing was spent.", copy)
    }

    @Test
    fun `connect failures map to sentences, never raw wallet text`() {
        assertEquals(
            "The wallet request was cancelled. Nothing changed - try again when you're ready.",
            friendlyTradeConnectError(RuntimeException("JsonRpcError 4001 user rejected")),
        )
        assertEquals(
            "Wallet connections aren't available in this build of OpenFileBot.",
            friendlyTradeConnectError(RuntimeException("AppKitNotInitialized: missing projectId")),
        )
        assertEquals(
            "Your wallet didn't respond. Open the wallet app and approve the connection.",
            friendlyTradeConnectError(RuntimeException("Wallet not connected — no session was approved in time.")),
        )
        val copy = friendlyTradeConnectError(RuntimeException("https://wallet.internal/session?key=abc123"))
        assertEquals("Couldn't connect to your wallet. Please try again.", copy)
        assertFalse(copy.contains("abc123"), copy)
    }

    @Test
    fun `an empty quote admits both causes and names both next steps`() {
        val copy = quoteFailureMessage("Base")
        assertTrue(copy.contains("Base"), copy)
        assertTrue(copy.contains("Check your connection"), copy)
        assertTrue(copy.contains("enable that network in Settings"), copy)
        // Never asserts "no pool" as fact: a dead RPC looks identical client-side.
        assertFalse(copy.contains("No Uniswap v4 pool"), copy)
    }

    @Test
    fun `unknown failures never leak rpc text`() {
        val copy = friendlyTradeError(RuntimeException("HTTP 503 https://rpc.internal/swap?key=abc123 execution reverted"))
        assertFalse(copy.contains("https"), copy)
        assertFalse(copy.contains("abc123"), copy)
        assertFalse(copy.contains("503"), copy)
        assertTrue(copy.startsWith("The swap couldn't go through"), copy)
    }
}
