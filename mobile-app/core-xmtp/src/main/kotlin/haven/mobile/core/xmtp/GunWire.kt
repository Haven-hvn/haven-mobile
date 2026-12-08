package haven.mobile.core.xmtp

import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

/**
 * Minimal GunDB relay wire protocol — the subset a shoutbox client needs:
 * `get` (subscribe + fetch a soul), `put` (write a node), and the relay's
 * `put` pushes / `ack` replies. Verified against the live relay: frames are
 * JSON objects (or arrays of them); a node is
 * `{"_":{"#":soul,">":{field:stateMs}},field:value,…}` where a child link is
 * `{"#":childSoul}`. Everything else gun.js does (mesh gossip, HAM clocks,
 * radisk) is deliberately not reimplemented — the relay does it for us.
 */
object GunWire {

    /** A relation value in a node: a link to a child soul. */
    data class GunRef(val soul: String)

    sealed interface Frame {
        /** `{"put": {soul: node, …}}` — a full or incremental graph push. */
        data class Put(val graph: Map<String, Map<String, Any?>>) : Frame

        /** `{"@":"<put-id>","ok":true}` (or `"err"` present on failure). */
        data class Ack(val id: String, val ok: Boolean) : Frame

        /** Anything else (dam handshakes, forwarded gets, …): ignorable. */
        data object Other : Frame
    }

    private val ID_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    fun newId(): String = buildString(9) {
        repeat(9) { append(ID_CHARS[Random.nextInt(ID_CHARS.length)]) }
    }

    /** `{"#":"id","get":{"#":"soul"}}` — subscribe to a soul's future puts too. */
    fun getFrame(soul: String, id: String = newId()): String =
        JSONObject()
            .put("#", id)
            .put("get", JSONObject().put("#", soul))
            .toString()

    /**
     * `{"#":"id","put":{soul:node}}` — writes [fields] as one node. Every
     * field's state timestamp is [nowMs] (HAM: newer wins at the relay).
     * Values are String/Number/Boolean, or [GunRef] for a child link.
     */
    fun putFrame(soul: String, fields: Map<String, Any?>, nowMs: Long, id: String = newId()): String {
        val states = JSONObject()
        val node = JSONObject().put("_", JSONObject().put("#", soul).put(">", states))
        for ((field, value) in fields) {
            states.put(field, nowMs)
            node.put(field, when (value) {
                is GunRef -> JSONObject().put("#", value.soul)
                else -> value
            })
        }
        return JSONObject()
            .put("#", id)
            .put("put", JSONObject().put(soul, node))
            .toString()
    }

    /** Parses one relay text frame (object or array of objects) into frames. */
    fun parseFrame(text: String): List<Frame> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return listOf(Frame.Other)
        return try {
            when (trimmed.first()) {
                '[' -> {
                    val array = JSONArray(trimmed)
                    (0 until array.length()).map { parseObject(array.optJSONObject(it)) }
                }
                else -> listOf(parseObject(JSONObject(trimmed)))
            }
        } catch (_: Exception) {
            listOf(Frame.Other)
        }
    }

    private fun parseObject(obj: JSONObject?): Frame {
        if (obj == null) return Frame.Other
        val ackId = obj.optString("@", "")
        if (ackId.isNotEmpty() && (obj.has("ok") || obj.has("err"))) {
            return Frame.Ack(id = ackId, ok = obj.optBoolean("ok", false) && !obj.has("err"))
        }
        val put = obj.optJSONObject("put") ?: return Frame.Other
        val graph = LinkedHashMap<String, Map<String, Any?>>()
        val souls = put.keys()
        while (souls.hasNext()) {
            val soul = souls.next()
            val node = put.optJSONObject(soul) ?: continue
            graph[soul] = parseNode(node)
        }
        return Frame.Put(graph)
    }

    private fun parseNode(node: JSONObject): Map<String, Any?> {
        val fields = LinkedHashMap<String, Any?>()
        val keys = node.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key == "_") continue
            fields[key] = parseValue(node.opt(key))
        }
        return fields
    }

    private fun parseValue(value: Any?): Any? = when (value) {
        null, JSONObject.NULL -> null
        is JSONObject -> {
            val ref = value.optString("#", "")
            if (ref.isNotEmpty() && value.length() == 1) GunRef(ref) else null
        }
        is JSONArray -> null
        is Number -> if (value.toDouble() % 1.0 == 0.0) value.toLong() else value
        else -> value
    }
}
