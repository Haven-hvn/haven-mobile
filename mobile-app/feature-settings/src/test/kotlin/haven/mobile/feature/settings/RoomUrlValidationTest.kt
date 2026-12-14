package haven.mobile.feature.settings

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RoomUrlValidationTest {

    @Test
    fun `full room addresses are usable`() {
        assertTrue(isUsableRoomUrl("https://shoutbox.pinme.dev/default"))
        assertTrue(isUsableRoomUrl("https://shoutbox.pinme.dev/default/"))
        assertTrue(isUsableRoomUrl("  https://meet.example.org/room  "))
    }

    @Test
    fun `hostless or schemeless input would silently fall back to the public room`() {
        assertFalse(isUsableRoomUrl("myroom"))
        assertFalse(isUsableRoomUrl("shoutbox.pinme.dev/default"))
        assertFalse(isUsableRoomUrl("/just/a/path"))
        assertFalse(isUsableRoomUrl("https://"))
        assertFalse(isUsableRoomUrl(""))
    }
}
