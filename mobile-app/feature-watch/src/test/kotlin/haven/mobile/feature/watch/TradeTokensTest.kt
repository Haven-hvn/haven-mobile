package haven.mobile.feature.watch

import haven.mobile.core.domain.HavenChain
import haven.mobile.core.domain.LaunchStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TradeTokensTest {
    private val token = "0x" + "ab".repeat(20)

    @Test
    fun `address shaped check`() {
        assertTrue(isTokenAddressShaped(token))
        assertFalse(isTokenAddressShaped("0x1234"))
        assertFalse(isTokenAddressShaped("not-an-address"))
        assertFalse(isTokenAddressShaped(""))
    }

    @Test
    fun `distinct tokens dedupe launches first`() {
        val launch = LaunchStage(
            id = "s1", title = "Premiere", gateToken = token, gateChain = HavenChain.ARBITRUM_ONE,
            marketCapTargetUsd = 1_000, stageIndex = 0, stageTotal = 1, seriesId = "series",
            creatorHandle = null, createdAtBlock = 1,
        )
        val dupe = launch.copy(id = "s2", stageIndex = 1)
        val blank = launch.copy(id = "s3", gateToken = " ")
        val tokens = distinctTradeTokens(listOf(launch, dupe, blank), emptyList())
        assertEquals(1, tokens.size)
        assertEquals("Launch", tokens[0].source)
        assertEquals(token, tokens[0].address)
    }
}
