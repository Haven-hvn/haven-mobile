package haven.mobile.feature.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DiagnosticsShareTextTest {

    @Test
    fun `export carries the version header and every event in stored order`() {
        val text = diagnosticsShareText(
            "OpenFileBot 0.1.42",
            listOf("cache cleared for wallet", "CLEAR_CACHE_FAILED"),
        )
        assertTrue(text.startsWith("OpenFileBot diagnostics (OpenFileBot 0.1.42)"), text)
        assertTrue(text.contains("cache cleared for wallet"), text)
        assertTrue(text.contains("CLEAR_CACHE_FAILED"), text)
        assertTrue(
            text.indexOf("cache cleared for wallet") < text.indexOf("CLEAR_CACHE_FAILED"),
            text,
        )
    }

    @Test
    fun `empty log still produces a readable export`() {
        assertEquals(
            "OpenFileBot diagnostics (OpenFileBot 0.1.42)\n\nNo events recorded this session.\n",
            diagnosticsShareText("OpenFileBot 0.1.42", emptyList()),
        )
    }
}
