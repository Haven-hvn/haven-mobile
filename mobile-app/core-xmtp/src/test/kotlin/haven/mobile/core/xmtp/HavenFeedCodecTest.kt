package haven.mobile.core.xmtp

import haven.mobile.core.domain.MediaKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HavenFeedCodecTest {

    private val sample = """
        HAVEN_FEED/1 3
        {"id":"0xaaa","kind":"VIDEO","locked":false,"title":"Picnic","owner":"0xowner","mimeType":"video/mp4"}
        {"id":"0xbbb","kind":"AUDIO","locked":true}
        {"id":"0xccc","kind":"FILE","locked":false,"title":"Notes"}
    """.trimIndent()

    @Test
    fun `parses a feed reply`() {
        val lines = HavenFeedCodec.parseFeedReply(sample).orEmpty()
        assertEquals(3, lines.size)
        assertEquals(MediaKind.VIDEO, lines[0].kind)
        assertEquals("Picnic", lines[0].title)
        assertEquals("0xowner", lines[0].owner)
        assertTrue(lines[1].locked)
        assertEquals(MediaKind.AUDIO, lines[1].kind)
        assertEquals(MediaKind.FILE, lines[2].kind)
    }

    @Test
    fun `locked lines never surface smuggled metadata`() {
        // Even if a sender puts title/owner on a locked line, the codec drops it.
        val text = """
            HAVEN_FEED/1 1
            {"id":"0xbbb","kind":"IMAGE","locked":true,"title":"Secret","owner":"0xowner","description":"leak"}
        """.trimIndent()
        val line = HavenFeedCodec.parseFeedReply(text)?.single()
        assertEquals(true, line?.locked)
        assertNull(line?.title)
        assertNull(line?.description)
        assertNull(line?.owner)
    }

    @Test
    fun `plain chat is not a feed reply`() {
        assertNull(HavenFeedCodec.parseFeedReply("hello room"))
        assertNull(HavenFeedCodec.parseFeedReply(""))
        assertTrue(HavenFeedCodec.isFeedReply(sample))
    }

    @Test
    fun `malformed feed lines fail the whole parse`() {
        assertNull(HavenFeedCodec.parseFeedReply("HAVEN_FEED/1 1\nnot json"))
        assertNull(HavenFeedCodec.parseFeedReply("""HAVEN_FEED/1 1
{"id":"0x1","kind":"NOPE","locked":false}"""))
        assertNull(HavenFeedCodec.parseFeedReply("""HAVEN_FEED/1 1
{"kind":"VIDEO","locked":false}"""))
    }
}
