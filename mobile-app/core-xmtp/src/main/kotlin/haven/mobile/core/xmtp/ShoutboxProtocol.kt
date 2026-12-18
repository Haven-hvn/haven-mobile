package haven.mobile.core.xmtp

import java.net.URI
import java.security.MessageDigest

/**
 * The shoutbox room protocol, as spoken by web3-desktop's Clippy engine
 * (`src/services/clippy/clippyEngine.ts`). Pure functions only — Gun wire
 * framing lives in [GunWire], the transport in [GunClient] /
 * [ShoutboxRepositoryImpl]. Byte compatibility with the desktop (and with
 * the Node standing agent) is the whole point of this file: same room URL
 * normalization, same SHA-256 room key, same Gun souls, same record rules.
 */
object ShoutboxProtocol {

    /** The public room web3-desktop defaults to — also the app's default. */
    const val DEFAULT_ROOM_URL = "https://shoutbox.pinme.dev/default"

    /** Default GunDB relay (web3-desktop `VITE_GUN_RELAY_PEERS` default). */
    const val DEFAULT_GUN_RELAY = "https://108-165-23-53.sslip.io/gun"

    const val GUN_NAMESPACE = "shoutbox-v1"

    /** Companion contract version expected on the agent's GunDB presence node. */
    const val COMPANION_PROTOCOL_VERSION = 1

    /** XMTP environment this Android client connects to. */
    const val LOCAL_XMTP_ENV = "production"

    // Timing constants mirror clippyEngine.ts:17-23.
    const val HEARTBEAT_INTERVAL_MS = 10_000L
    const val PRESENCE_STALE_MS = 35_000L
    const val JOIN_POLL_INTERVAL_MS = 2_000L
    const val JOIN_POLL_MAX_MS = 20_000L
    const val WAITING_GROUP_TIMEOUT_MS = 35_000L
    const val WINDOW_MINUTES = 60L

    /**
     * Standing-agent addresses seated in the public room. A message from one
     * of these renders as "agent" in the UI. The app itself never depends on
     * any of them being online — the room works without any agent present.
     */
    val AGENT_ADDRESSES: Set<String> = setOf(
        // web3-desktop's default standing ("Clippy") agent.
        "0x90779a7582aafb91b9ad78e9f3a3cba88ed44042",
        // The xmtp-bridge room identity (documented public address).
        "0x26a1525f38a1949a5cb8339fd5225bccd164f2e5",
        // The haven feed agent (answers feed/ask in the room).
        "0x9b057da03e29f07ee534e68de7c7f0e7ebbd6403",
    )

    /**
     * Room URL normalization, byte-compatible with the desktop's
     * `normalizeUrl`: trim, parse, keep scheme + lower-cased host + path with
     * trailing slashes stripped. Port, query, fragment and userinfo are
     * dropped; path case is preserved. Unparseable input (or a URL with no
     * host) falls back to [DEFAULT_ROOM_URL] — the desktop's silent fallback.
     */
    fun normalizeRoomUrl(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return DEFAULT_ROOM_URL
        return try {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase() ?: return DEFAULT_ROOM_URL
            val host = uri.host?.lowercase() ?: return DEFAULT_ROOM_URL
            val path = (uri.path ?: "").trimEnd('/')
            "$scheme://$host$path"
        } catch (_: Exception) {
            DEFAULT_ROOM_URL
        }
    }

    /** `roomKey = hex_lowercase(SHA-256(UTF-8(normalizedRoomUrl)))`. */
    fun roomKeyFor(normalizedRoomUrl: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(normalizedRoomUrl.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun groupsSoul(roomKey: String): String = "$GUN_NAMESPACE/groups/$roomKey"

    fun presenceParentSoul(roomKey: String): String = "$GUN_NAMESPACE/presence/$roomKey"

    fun presenceSoul(roomKey: String, inboxId: String): String =
        "${presenceParentSoul(roomKey)}/$inboxId"

    /** The inboxId segment of a presence child soul, or null for any other soul. */
    fun presenceInboxIdOf(soul: String, roomKey: String): String? {
        val parent = presenceParentSoul(roomKey)
        if (!soul.startsWith("$parent/")) return null
        return soul.removePrefix("$parent/").takeIf { it.isNotEmpty() && '/' !in it }
    }

    /** HTTPS relay URL → websocket URL, the conversion gun.js performs for peers. */
    fun relayWebSocketUrl(httpsOrHttpUrl: String): String {
        val trimmed = httpsOrHttpUrl.trim()
        return when {
            trimmed.startsWith("https://") -> "wss://" + trimmed.removePrefix("https://")
            trimmed.startsWith("http://") -> "ws://" + trimmed.removePrefix("http://")
            else -> trimmed
        }
    }

    /**
     * Parses a `haven://pair?...` companion pairing URI into a normalized config.
     * Supports `roomUrl` / `room`, `gunRelay` / `relay`, `xmtpEnv` / `env`,
     * `agentAddress` / `agent`, and `protocolVersion` / `v`. Returns null when
     * the URI is not a `haven://pair` link.
     */
    fun parsePairingUri(rawUri: String?): CompanionPairingConfig? {
        val trimmed = rawUri?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return try {
            val uri = URI(trimmed)
            if (!uri.scheme.equals("haven", ignoreCase = true)) return null
            if (!uri.host.equals("pair", ignoreCase = true)) return null
            val params = parseQueryParams(uri.rawQuery)
            val room = normalizeRoomUrl(params["roomUrl"] ?: params["room"])
            val relay = (params["gunRelay"] ?: params["relay"])
                ?.trim()
                ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                ?: DEFAULT_GUN_RELAY
            val xmtpEnv = (params["xmtpEnv"] ?: params["env"])
                ?.trim()
                ?.lowercase()
                ?.takeIf { it in setOf("production", "dev", "local") }
                ?: LOCAL_XMTP_ENV
            val agent = (params["agentAddress"] ?: params["agent"])
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.matches(Regex("^0x[0-9a-f]{40}$")) }
            val protocolVersion = (params["protocolVersion"] ?: params["v"])
                ?.trim()
                ?.toIntOrNull()
            CompanionPairingConfig(
                roomUrl = room,
                gunRelay = relay,
                xmtpEnv = xmtpEnv,
                agentAddress = agent,
                protocolVersion = protocolVersion,
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val result = linkedMapOf<String, String>()
        for (pair in rawQuery.split('&')) {
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            val key = java.net.URLDecoder.decode(pair.substring(0, idx), Charsets.UTF_8.name())
            val value = java.net.URLDecoder.decode(pair.substring(idx + 1), Charsets.UTF_8.name())
            if (key.isNotEmpty() && value.isNotEmpty()) result[key] = value
        }
        return result
    }
}

/** Pairing payload carried by `haven://pair?...` from an `openmausbot` container. */
data class CompanionPairingConfig(
    val roomUrl: String = ShoutboxProtocol.DEFAULT_ROOM_URL,
    val gunRelay: String = ShoutboxProtocol.DEFAULT_GUN_RELAY,
    val xmtpEnv: String = ShoutboxProtocol.LOCAL_XMTP_ENV,
    val agentAddress: String? = null,
    val protocolVersion: Int? = null,
)

/** One Gun group-window record (`shoutbox-v1/groups/<roomKey>`). */
data class GroupWindowRecord(
    val groupId: String,
    val epoch: Long,
    val createdBy: String,
    val createdAt: Long,
    val expiresAt: Long,
    val windowMinutes: Long,
) {
    fun isExpired(nowMs: Long): Boolean = expiresAt <= nowMs

    companion object {
        /**
         * Coerces raw Gun node fields into a record with the desktop's
         * read-side defaults (epoch 1, createdBy "", createdAt/expiresAt
         * now-based, windowMinutes 60). No string groupId, no record.
         */
        fun parse(fields: Map<String, Any?>, nowMs: Long): GroupWindowRecord? {
            val groupId = fields["groupId"] as? String
            if (groupId.isNullOrEmpty()) return null
            val windowMinutes = numberOrNull(fields["windowMinutes"]) ?: ShoutboxProtocol.WINDOW_MINUTES
            return GroupWindowRecord(
                groupId = groupId,
                epoch = numberOrNull(fields["epoch"]) ?: 1L,
                createdBy = fields["createdBy"] as? String ?: "",
                createdAt = numberOrNull(fields["createdAt"]) ?: nowMs,
                expiresAt = numberOrNull(fields["expiresAt"]) ?: (nowMs + windowMinutes * 60_000L),
                windowMinutes = windowMinutes,
            )
        }

        /** Higher epoch wins; equal epoch → lexicographically smallest groupId. */
        fun winner(current: GroupWindowRecord, incoming: GroupWindowRecord): GroupWindowRecord =
            when {
                incoming.epoch != current.epoch ->
                    if (incoming.epoch > current.epoch) incoming else current
                incoming.groupId < current.groupId -> incoming
                else -> current
            }
    }
}

/** One presence record (`shoutbox-v1/presence/<roomKey>/<inboxId>`). */
data class PresenceRecord(
    val inboxId: String,
    /** Lower-cased `0x…` address, or null when the record carries none. */
    val address: String?,
    val ts: Long,
    val status: String,
    /** Optional companion protocol version published by OpenFileBot agents. */
    val protocolVersion: Int? = null,
    /** Optional XMTP environment (`production`, `dev`, `local`) published by OpenFileBot agents. */
    val xmtpEnv: String? = null,
) {
    fun isOnlineAt(nowMs: Long): Boolean =
        status == "online" && nowMs - ts < ShoutboxProtocol.PRESENCE_STALE_MS

    companion object {
        /**
         * Parses presence node fields. The Gun KEY (inboxId) is authoritative
         * over the record's own inboxId field, matching the desktop handler;
         * callers pass the soul-derived key in.
         */
        fun parse(inboxId: String, fields: Map<String, Any?>): PresenceRecord? {
            val address = (fields["address"] as? String)
                ?.takeIf { it.isNotBlank() }
                ?.lowercase()
            val status = fields["status"] as? String ?: return null
            val protocolVersion = numberOrNull(fields["protocolVersion"])?.toInt()
            val xmtpEnv = (fields["xmtpEnv"] as? String)
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.isNotEmpty() }
            return PresenceRecord(
                inboxId = inboxId,
                address = address,
                ts = numberOrNull(fields["ts"]) ?: 0L,
                status = status,
                protocolVersion = protocolVersion,
                xmtpEnv = xmtpEnv,
            )
        }
    }
}

/**
 * Leader election, the desktop's `computeLeader` rule:
 * 1. creator of the accepted group record, if that creator is online;
 * 2. otherwise the lexicographically smallest online inboxId;
 * 3. empty candidate set → self.
 * [onlineInboxIds] must already be staleness-filtered by the caller.
 */
fun computeLeaderInboxId(
    onlineInboxIds: Collection<String>,
    activeWindow: GroupWindowRecord?,
    selfInboxId: String,
): String {
    if (onlineInboxIds.isEmpty()) return selfInboxId
    val creator = activeWindow?.createdBy
    if (creator != null && creator in onlineInboxIds) return creator
    return onlineInboxIds.min()
}

internal fun numberOrNull(value: Any?): Long? = when (value) {
    is Number -> value.toLong()
    is String -> value.toLongOrNull()
    else -> null
}
