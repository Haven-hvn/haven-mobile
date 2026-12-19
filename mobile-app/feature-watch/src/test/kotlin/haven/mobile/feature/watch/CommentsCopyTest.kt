package haven.mobile.feature.watch

import haven.mobile.core.cache.mirror.BoardComment
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** The comments section's placeholder and reply copy: what a reader sees instead of comment text. */
class CommentsCopyTest {

    private fun comment(
        key: String = "k1",
        parentRef: String? = null,
        author: String = "0x1234567890abcdef1234567890abcdef12345678",
        text: String? = "Nice set",
        sealed: Boolean = false,
        hasMedia: Boolean = false,
    ) = BoardComment(
        key = key,
        parentRef = parentRef,
        author = author,
        text = text,
        sealed = sealed,
        hasMedia = hasMedia,
        createdAtBlock = 1L,
    )

    @Test
    fun `readable text is shown as-is`() {
        assertEquals("Nice set", commentBodyText(comment()))
    }

    @Test
    fun `sealed comment says the app cannot open it`() {
        assertEquals(
            "Sealed comment \u2014 this app can't open it.",
            commentBodyText(comment(text = null, sealed = true)),
        )
    }

    @Test
    fun `attachment-only comment says attachments are not shown`() {
        assertEquals(
            "This comment is only a media attachment, which the app doesn't show.",
            commentBodyText(comment(text = null, hasMedia = true)),
        )
    }

    @Test
    fun `comment with no text says so plainly`() {
        assertEquals("This comment has no text.", commentBodyText(comment(text = null)))
    }

    @Test
    fun `reply names the author it answers`() {
        val parent = comment(key = "k0", author = "0xabcdefabcdefabcdefabcdefabcdefabcdefabcd")
        val reply = comment(key = "k2", parentRef = "k0")
        assertEquals(
            "Reply to ${shortAddress(parent.author)}",
            commentReplyLabel(reply, mapOf(parent.key to parent)),
        )
    }

    @Test
    fun `top-level and orphaned comments have no reply label`() {
        assertNull(commentReplyLabel(comment(), emptyMap()))
        assertNull(commentReplyLabel(comment(parentRef = "missing"), emptyMap()))
    }
}
