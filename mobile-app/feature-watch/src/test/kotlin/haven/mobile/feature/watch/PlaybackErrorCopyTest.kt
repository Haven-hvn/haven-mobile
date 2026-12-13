package haven.mobile.feature.watch

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlaybackErrorCopyTest {

    @Test
    fun `decoder and format failures name the format, not the codec`() {
        for (name in listOf("ERROR_CODE_DECODER_INIT_FAILED", "ERROR_CODE_PARSING_CONTAINER_MALFORMED", "ERROR_CODE_FORMAT_EXCEEDS_CAPABILITIES")) {
            val copy = playerErrorMessage(name)
            assertTrue(copy.contains("format"), copy)
            assertFalse(copy.contains("ERROR_CODE"), copy)
        }
    }

    @Test
    fun `network and io failures name the connection`() {
        for (name in listOf("ERROR_CODE_IO_NETWORK_CONNECTION_FAILED", "ERROR_CODE_IO_UNSPECIFIED")) {
            val copy = playerErrorMessage(name)
            assertTrue(copy.contains("connection dropped"), copy)
            assertFalse(copy.contains("ERROR_CODE"), copy)
        }
    }

    @Test
    fun `anything else gets the generic retryable sentence`() {
        for (name in listOf<String?>("ERROR_CODE_BEHIND_LIVE_WINDOW", "ERROR_CODE_TIMEOUT", null, "")) {
            val copy = playerErrorMessage(name)
            assertTrue(copy.contains("Tap Try again"), copy)
            assertFalse(copy.contains("ERROR_CODE"), copy)
        }
    }
}
