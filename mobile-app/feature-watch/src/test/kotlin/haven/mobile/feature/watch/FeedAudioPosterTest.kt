package haven.mobile.feature.watch

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The audio poster is a placeholder for unsettled / not-yet-playing pages.
 * Once the live stage renders on the settled page it owns the cover and
 * title; keeping the poster underneath showed both through the stage's
 * translucent ambient ground (large cover behind the smaller one, title twice).
 */
class FeedAudioPosterTest {

    @Test
    fun `poster hides when the settled page has a live audio stage`() {
        assertFalse(audioPosterVisible(isSettled = true, stageLive = true))
    }

    @Test
    fun `poster shows while the settled page is still preparing`() {
        assertTrue(audioPosterVisible(isSettled = true, stageLive = false))
    }

    @Test
    fun `poster shows on neighbouring pages that have no stage`() {
        assertTrue(audioPosterVisible(isSettled = false, stageLive = false))
        assertTrue(audioPosterVisible(isSettled = false, stageLive = true))
    }
}
