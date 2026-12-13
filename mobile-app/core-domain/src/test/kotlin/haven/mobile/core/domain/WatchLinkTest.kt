package haven.mobile.core.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * The receiving half of the share link: [watchItemIdFromUrl] must recognise the
 * links [MediaItem.shareUrl] mints (and the app's own `haven://watch` spelling)
 * and refuse everything else, so an incoming intent can only ever navigate to a
 * real entity key. Ids are `0x` + 64 hex chars — the shape `getMedia` accepts.
 */
class WatchLinkTest {

    private val hex64 = "ab".repeat(32)
    private val id = "0x$hex64"

    @Test
    fun `dapp share link resolves to its entity key`() {
        assertEquals(id, watchItemIdFromUrl("https://haven-dapp.pinme.dev/watch?v=$id"))
    }

    @Test
    fun `extra query params, a fragment and a trailing slash are ignored`() {
        assertEquals(id, watchItemIdFromUrl("https://haven-dapp.pinme.dev/watch/?foo=1&v=$id#top"))
        assertEquals(id, watchItemIdFromUrl("https://haven-dapp.pinme.dev/watch?v=$id&ref=share"))
    }

    @Test
    fun `uppercase hex and a missing 0x prefix normalize to the canonical key`() {
        val upper = "0x${hex64.uppercase()}"
        assertEquals(id, watchItemIdFromUrl("https://haven-dapp.pinme.dev/watch?v=$upper"))
        assertEquals(id, watchItemIdFromUrl("https://haven-dapp.pinme.dev/watch?v=$hex64"))
        assertEquals(id, watchItemIdFromUrl("https://haven-dapp.pinme.dev/watch?v=0X${hex64.uppercase()}"))
    }

    @Test
    fun `the app's own haven watch links resolve`() {
        assertEquals(id, watchItemIdFromUrl("haven://watch?v=$id"))
        assertEquals(id, watchItemIdFromUrl("haven://watch/$id"))
        assertEquals(id, watchItemIdFromUrl("haven://watch/$id?from=share"))
    }

    @Test
    fun `a path-segment id on the dapp host resolves too`() {
        assertEquals(id, watchItemIdFromUrl("https://haven-dapp.pinme.dev/watch/$id"))
    }

    @Test
    fun `wrong host or wrong scheme never resolves`() {
        assertNull(watchItemIdFromUrl("https://evil.example/watch?v=$id"))
        assertNull(watchItemIdFromUrl("https://haven-dapp.pinme.dev.evil.example/watch?v=$id"))
        assertNull(watchItemIdFromUrl("http://haven-dapp.pinme.dev/watch?v=$id"))
        assertNull(watchItemIdFromUrl("haven://connect?v=$id"))
    }

    @Test
    fun `a wrong path on the right host never resolves`() {
        assertNull(watchItemIdFromUrl("https://haven-dapp.pinme.dev/library?v=$id"))
        assertNull(watchItemIdFromUrl("https://haven-dapp.pinme.dev/?v=$id"))
    }

    @Test
    fun `malformed ids never resolve`() {
        // Short fixture-style ids are not entity keys.
        assertNull(watchItemIdFromUrl("https://haven-dapp.pinme.dev/watch?v=0xAbC123"))
        assertNull(watchItemIdFromUrl("https://haven-dapp.pinme.dev/watch?v=0x${"ab".repeat(31)}a"))
        assertNull(watchItemIdFromUrl("https://haven-dapp.pinme.dev/watch?v=0x${"ab".repeat(32)}a"))
        assertNull(watchItemIdFromUrl("https://haven-dapp.pinme.dev/watch?v=0x${"zz".repeat(32)}"))
        assertNull(watchItemIdFromUrl("https://haven-dapp.pinme.dev/watch?v="))
        assertNull(watchItemIdFromUrl("https://haven-dapp.pinme.dev/watch?v"))
        assertNull(watchItemIdFromUrl("https://haven-dapp.pinme.dev/watch"))
        assertNull(watchItemIdFromUrl("haven://watch"))
        assertNull(watchItemIdFromUrl("haven://watch/"))
    }

    @Test
    fun `garbage input never resolves`() {
        assertNull(watchItemIdFromUrl(""))
        assertNull(watchItemIdFromUrl("   "))
        assertNull(watchItemIdFromUrl("not a url"))
        assertNull(watchItemIdFromUrl("watch?v=$id"))
    }
}
