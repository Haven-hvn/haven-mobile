package haven.mobile.core.arkiv

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Board comments are read defensively (`redhaven/arkiv/schema.md` was written unrun):
 * anything unplaceable or expired is skipped, sealed bodies stay sealed, and nothing in
 * the parse throws. These pin that without network.
 */
class BoardPostParseTest {

    private val client = ArkivClientImpl(ArkivConfig(endpointUrl = "https://example.com"))

    private fun row(payload: String, vararg extra: Pair<String, Any>): JSONObject {
        val json = JSONObject()
        json.put("grp", "haven.board.post")
        json.put("key", "0xABC")
        json.put("root_ref", "0xDEF")
        json.put("owner", "0xAAbb")
        json.put("createdAtBlock", 42L)
        json.put("payloadJson", payload)
        extra.forEach { (name, value) -> json.put(name, value) }
        return json
    }

    @Test
    fun `clear comment parses with lowercased identity`() {
        val post = client.boardPostOrNull(
            row("""{"text":{"clear":"great cut"}}""", "parent_ref" to "0xFEED"),
            headBlock = 100,
        )!!
        assertEquals("0xabc", post.key)
        assertEquals("0xdef", post.rootRef)
        assertEquals("0xfeed", post.parentRef)
        assertEquals("0xaabb", post.author)
        assertEquals("great cut", post.text)
        assertFalse(post.sealed)
        assertFalse(post.hasMedia)
        assertEquals(42L, post.createdAtBlock)
    }

    @Test
    fun `sealed comment stays sealed`() {
        val post = client.boardPostOrNull(row("""{"text":{"sealed":"aabbcc"}}"""), headBlock = 100)!!
        assertNull(post.text)
        assertTrue(post.sealed)
    }

    @Test
    fun `media attachment is flagged`() {
        val post = client.boardPostOrNull(
            row("""{"text":{"clear":"look"},"media":{"cid":"bafy"}}"""),
            headBlock = 100,
        )!!
        assertTrue(post.hasMedia)
        assertEquals("look", post.text)
    }

    @Test
    fun `missing root cannot be placed and is skipped`() {
        val json = row("""{"text":{"clear":"orphan"}}""")
        json.remove("root_ref")
        assertNull(client.boardPostOrNull(json, headBlock = 100))
    }

    @Test
    fun `other groups are not comments`() {
        val json = row("""{"text":{"clear":"thread"}}""")
        json.put("grp", "haven.board.thread")
        assertNull(client.boardPostOrNull(json, headBlock = 100))
    }

    @Test
    fun `expired comment drops against the head`() {
        val json = row("""{"text":{"clear":"old"}}""", "expiresAtBlock" to 99L)
        assertNull(client.boardPostOrNull(json, headBlock = 100))
    }

    @Test
    fun `text is capped at parse`() {
        // MAX_COMMENT_CHARS in ArkivClientImpl's private companion: 20_000.
        val cap = 20_000
        val long = "x".repeat(cap + 1)
        val post = client.boardPostOrNull(row("""{"text":{"clear":"$long"}}"""), headBlock = 100)!!
        assertEquals(cap, post.text!!.length)
    }
}
