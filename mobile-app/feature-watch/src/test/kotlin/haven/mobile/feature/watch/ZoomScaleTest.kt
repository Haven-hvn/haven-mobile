package haven.mobile.feature.watch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ZoomScaleTest {

    @Test
    fun `pinch scale clamps between 1x and the cap`() {
        assertEquals(1f, coerceZoomScale(1f, 0.5f))
        assertEquals(2f, coerceZoomScale(1f, 2f))
        assertEquals(4f, coerceZoomScale(2f, 4f))
        assertEquals(1.5f, coerceZoomScale(3f, 0.5f))
    }

    @Test
    fun `pan offset clamps to half the overflow and zeroes at 1x`() {
        // 1000px view at 2x: overflow is 1000px, so at most ±500 pan.
        assertEquals(500f, clampZoomOffset(400f, 200f, 1000f, 2f))
        assertEquals(-500f, clampZoomOffset(-400f, -200f, 1000f, 2f))
        assertEquals(100f, clampZoomOffset(50f, 50f, 1000f, 2f))
        assertEquals(0f, clampZoomOffset(300f, 100f, 1000f, 1f))
    }

    @Test
    fun `holder zooms, pans within bounds, and double-tap toggles`() {
        val zoom = ZoomHolder()
        zoom.viewWidthPx = 1000f
        zoom.viewHeightPx = 800f

        zoom.onTransform(zoomChange = 2f, panX = 0f, panY = 0f)
        assertEquals(2f, zoom.scale)

        zoom.onTransform(zoomChange = 1f, panX = 10_000f, panY = 10_000f)
        assertEquals(500f, zoom.offsetX)
        assertEquals(400f, zoom.offsetY)

        zoom.toggleDoubleTap()
        assertEquals(1f, zoom.scale)
        assertEquals(0f, zoom.offsetX)
        assertEquals(0f, zoom.offsetY)

        zoom.toggleDoubleTap()
        assertEquals(2.5f, zoom.scale)
    }

    @Test
    fun `pinching back to 1x recentres the image`() {
        val zoom = ZoomHolder()
        zoom.viewWidthPx = 1000f
        zoom.viewHeightPx = 1000f
        zoom.onTransform(zoomChange = 3f, panX = 100f, panY = 100f)
        zoom.onTransform(zoomChange = 0.1f, panX = 0f, panY = 0f)
        assertEquals(1f, zoom.scale)
        assertEquals(0f, zoom.offsetX)
        assertEquals(0f, zoom.offsetY)
    }
}
