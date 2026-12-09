package haven.mobile.feature.watch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedWindowTest {

    @Test
    fun `window centres on the settled page`() {
        assertEquals(
            setOf("b", "c", "d"),
            feedWindowIds(listOf("a", "b", "c", "d", "e"), settledIndex = 2),
        )
    }

    @Test
    fun `window clamps at the edges`() {
        assertEquals(setOf("a", "b"), feedWindowIds(listOf("a", "b", "c"), settledIndex = 0))
        assertEquals(setOf("b", "c"), feedWindowIds(listOf("a", "b", "c"), settledIndex = 2))
    }

    @Test
    fun `radius widens the window`() {
        assertEquals(
            setOf("a", "b", "c", "d", "e"),
            feedWindowIds(listOf("a", "b", "c", "d", "e"), settledIndex = 2, radius = 2),
        )
    }

    @Test
    fun `window is empty for an out-of-range settle`() {
        assertTrue(feedWindowIds(emptyList(), settledIndex = 0).isEmpty())
        assertTrue(feedWindowIds(listOf("a"), settledIndex = 5).isEmpty())
        assertTrue(feedWindowIds(listOf("a"), settledIndex = -1).isEmpty())
    }
}
