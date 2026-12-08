package haven.mobile.core.xmtp

import haven.mobile.core.domain.MediaKind
import org.json.JSONObject

/**
 * Client side of the `HAVEN_FEED/1` wire format (see the agent's feed.ts,
 * which is the shared source of truth). One XMTP text message:
 *
 * ```
 * HAVEN_FEED/1 <count>
 * {"id":"…","kind":"VIDEO","locked":false,"title":"…",…}
 * {"id":"…","kind":"AUDIO","locked":true}
 * ```
 *
 * Redaction is enforced HERE as well as in the agent: a locked line yields
 * only id/kind/locked — any other fields a sender might smuggle into the
 * JSON are dropped, never read. Chat text that is not a feed reply parses
 * to null and renders as a plain bubble.
 */
object HavenFeedCodec {

    const val HEADER_PREFIX = "HAVEN_FEED/1"

    data class FeedLine(
        val id: String,
        val kind: MediaKind,
        val locked: Boolean,
        val title: String? = null,
        val description: String? = null,
        val owner: String? = null,
    )

    fun isFeedReply(text: String): Boolean = text.trimStart().startsWith(HEADER_PREFIX)

    /** Parses a feed reply, or null when [text] is not one (or is malformed). */
    fun parseFeedReply(text: String): List<FeedLine>? {
        val lines = text.lines()
        val headerIndex = lines.indexOfFirst { it.trim().isNotEmpty() }
        if (headerIndex < 0) return null
        if (!lines[headerIndex].trim().startsWith(HEADER_PREFIX)) return null

        val out = mutableListOf<FeedLine>()
        for (raw in lines.drop(headerIndex + 1)) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            out += parseLine(line) ?: return null
        }
        return out
    }

    private fun parseLine(line: String): FeedLine? {
        val obj = try {
            JSONObject(line)
        } catch (_: Exception) {
            return null
        }
        val id = obj.optString("id", "").takeIf { it.isNotEmpty() } ?: return null
        val kind = obj.optString("kind", "")
            .let { runCatching { MediaKind.valueOf(it) }.getOrNull() }
            ?: return null
        val locked = obj.optBoolean("locked", false)
        if (locked) {
            // Type only — by construction below, nothing else is read.
            return FeedLine(id = id, kind = kind, locked = true)
        }
        return FeedLine(
            id = id,
            kind = kind,
            locked = false,
            title = obj.optString("title", "").takeIf { it.isNotEmpty() },
            description = obj.optString("description", "").takeIf { it.isNotEmpty() },
            owner = obj.optString("owner", "").takeIf { it.isNotEmpty() },
        )
    }
}
