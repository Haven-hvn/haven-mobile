package haven.mobile.feature.watch

import haven.mobile.core.domain.HavenChain
import haven.mobile.core.domain.LaunchStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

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
    fun `next probe wei scales proportionally with ceiling`() {
        // 0.1 ETH bought 50 of 200 needed -> next probe 0.4 ETH exactly.
        assertEquals(BigInteger("400000000000000000"), nextProbeWei(BigInteger("100000000000000000"), BigInteger.valueOf(50), BigInteger.valueOf(200)))
        // Ceiling: 100 wei for 3 of 10 needed -> ceil(1000/3)=334, never below target scale.
        assertEquals(BigInteger.valueOf(334), nextProbeWei(BigInteger.valueOf(100), BigInteger.valueOf(3), BigInteger.TEN))
        // Zero-out probe: widen instead of dividing by zero.
        assertEquals(BigInteger.valueOf(800), nextProbeWei(BigInteger.valueOf(100), BigInteger.ZERO, BigInteger.TEN))
    }

    @Test
    fun `wei to eth text trims`() {
        assertEquals("1", weiToEthText(BigInteger("1000000000000000000")))
        assertEquals("0.25", weiToEthText(BigInteger("250000000000000000")))
        assertEquals("0", weiToEthText(BigInteger.ZERO))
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
