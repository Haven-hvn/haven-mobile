package haven.mobile.core.xmtp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShoutboxProtocolTest {

    @Test
    fun `room url normalization matches the desktop byte for byte`() {
        assertEquals(
            "https://shoutbox.pinme.dev/default",
            ShoutboxProtocol.normalizeRoomUrl("https://shoutbox.pinme.dev/default"),
        )
        // Trim + scheme/host lower-case + trailing slashes stripped.
        assertEquals(
            "https://shoutbox.pinme.dev/default",
            ShoutboxProtocol.normalizeRoomUrl("  HTTPS://SHOUTBOX.Pinme.Dev/default/// "),
        )
        // Port/query/fragment/userinfo dropped; path case preserved.
        assertEquals(
            "https://shoutbox.pinme.dev/Default",
            ShoutboxProtocol.normalizeRoomUrl("https://user@shoutbox.pinme.dev:8443/Default?x=1#frag"),
        )
        // Root-only URL: no trailing slash.
        assertEquals(
            "https://example.com",
            ShoutboxProtocol.normalizeRoomUrl("https://example.com/"),
        )
    }

    @Test
    fun `unparseable room urls fall back to the public default`() {
        val default = ShoutboxProtocol.DEFAULT_ROOM_URL
        assertEquals(default, ShoutboxProtocol.normalizeRoomUrl("not a url"))
        assertEquals(default, ShoutboxProtocol.normalizeRoomUrl("shoutbox.pinme.dev/default"))
        assertEquals(default, ShoutboxProtocol.normalizeRoomUrl(""))
        assertEquals(default, ShoutboxProtocol.normalizeRoomUrl(null))
    }

    @Test
    fun `room key matches the known vector`() {
        assertEquals(
            "f3a65fc278b0ed45ef55b5d7eb8870059b28555e8cbab040b050e8881aee3d91",
            ShoutboxProtocol.roomKeyFor("https://shoutbox.pinme.dev/default"),
        )
    }

    @Test
    fun `souls are the desktop paths`() {
        val key = ShoutboxProtocol.roomKeyFor(ShoutboxProtocol.DEFAULT_ROOM_URL)
        assertEquals("shoutbox-v1/groups/$key", ShoutboxProtocol.groupsSoul(key))
        assertEquals("shoutbox-v1/presence/$key/inbox1", ShoutboxProtocol.presenceSoul(key, "inbox1"))
        assertEquals("inbox1", ShoutboxProtocol.presenceInboxIdOf("shoutbox-v1/presence/$key/inbox1", key))
        assertNull(ShoutboxProtocol.presenceInboxIdOf("shoutbox-v1/presence/$key", key))
        assertNull(ShoutboxProtocol.presenceInboxIdOf("shoutbox-v1/groups/$key", key))
    }

    @Test
    fun `relay url converts to websocket form`() {
        assertEquals(
            "wss://108-165-23-53.sslip.io/gun",
            ShoutboxProtocol.relayWebSocketUrl("https://108-165-23-53.sslip.io/gun"),
        )
        assertEquals("ws://localhost:8765/gun", ShoutboxProtocol.relayWebSocketUrl("http://localhost:8765/gun"))
    }

    private fun record(groupId: String, epoch: Long, expiresAt: Long = 60_000L) = GroupWindowRecord(
        groupId = groupId,
        epoch = epoch,
        createdBy = "creator",
        createdAt = 1_000L,
        expiresAt = expiresAt,
        windowMinutes = 60L,
    )

    @Test
    fun `group window parse defaults and rejects`() {
        assertNull(GroupWindowRecord.parse(emptyMap(), nowMs = 5_000L))
        assertNull(GroupWindowRecord.parse(mapOf("groupId" to 42), nowMs = 5_000L))
        assertEquals(
            GroupWindowRecord("g9", 1L, "", 5_000L, 5_000L + 60 * 60_000L, 60L),
            GroupWindowRecord.parse(mapOf("groupId" to "g9"), nowMs = 5_000L),
        )
        // Numbers arriving as Double (org.json) coerce to Long.
        assertEquals(
            3L,
            GroupWindowRecord.parse(
                mapOf("groupId" to "g", "epoch" to 3.0),
                nowMs = 0L,
            )?.epoch,
        )
    }

    @Test
    fun `group window winner rule is epoch then smallest groupId`() {
        assertEquals("zzz", GroupWindowRecord.winner(record("aaa", 1), record("zzz", 2)).groupId)
        assertEquals("zzz", GroupWindowRecord.winner(record("zzz", 2), record("aaa", 1)).groupId)
        assertEquals("aaa", GroupWindowRecord.winner(record("bbb", 1), record("aaa", 1)).groupId)
        assertEquals("aaa", GroupWindowRecord.winner(record("aaa", 1), record("bbb", 1)).groupId)
        assertFalse(record("g", 1, expiresAt = 2_000L).isExpired(1_999L))
        assertTrue(record("g", 1, expiresAt = 2_000L).isExpired(2_000L))
    }

    @Test
    fun `presence parse and staleness`() {
        val now = 100_000L
        val fresh = PresenceRecord.parse(
            "inboxA",
            mapOf("address" to "0xAbC", "ts" to now - 1_000L, "status" to "online"),
        )
        assertEquals("0xabc", fresh?.address)
        assertTrue(fresh!!.isOnlineAt(now))
        // Stale: last heard longer ago than the 35 s window.
        assertFalse(fresh.copy(ts = now - 36_000L).isOnlineAt(now))
        // Offline records never count, whatever the timestamp says.
        assertFalse(fresh.copy(status = "offline").isOnlineAt(now))
        // No status → no record; no address → record with null address.
        assertNull(PresenceRecord.parse("inboxA", mapOf("address" to "0xabc")))
        assertNull(PresenceRecord.parse("inboxA", mapOf("address" to "0xabc", "ts" to 1L))?.address)
    }

    @Test
    fun `leader election prefers the online creator then smallest inboxId`() {
        val window = record("g", 1).copy(createdBy = "creator-inbox")
        assertEquals(
            "creator-inbox",
            computeLeaderInboxId(listOf("aaa", "creator-inbox"), window, selfInboxId = "zzz"),
        )
        // Creator offline → smallest online inbox wins.
        assertEquals(
            "aaa",
            computeLeaderInboxId(listOf("bbb", "aaa"), window, selfInboxId = "zzz"),
        )
        // Nobody online → self (desktop rule 1).
        assertEquals("zzz", computeLeaderInboxId(emptyList(), window, selfInboxId = "zzz"))
        assertEquals("bbb", computeLeaderInboxId(listOf("bbb"), null, selfInboxId = "zzz"))
    }

    @Test
    fun `presence parses companion protocolVersion and xmtpEnv`() {
        val parsed = PresenceRecord.parse(
            "agent-inbox",
            mapOf(
                "address" to "0x9b057da03e29f07ee534e68de7c7f0e7ebbd6403",
                "ts" to 10_000L,
                "status" to "online",
                "protocolVersion" to 1.0,
                "xmtpEnv" to "PRODUCTION",
            ),
        )
        assertEquals(1, parsed?.protocolVersion)
        assertEquals("production", parsed?.xmtpEnv)
    }

    @Test
    fun `pairing uri parses openmausbot companion config and ignores other links`() {
        val config = ShoutboxProtocol.parsePairingUri(
            "haven://pair?roomUrl=https%3A%2F%2Fexample.com%2Froom%2F&gunRelay=https%3A%2F%2Frelay.example.com%2Fgun&xmtpEnv=dev&agentAddress=0x9B057DA03E29F07EE534E68DE7C7F0E7EBBD6403&protocolVersion=1",
        )
        assertEquals("https://example.com/room", config?.roomUrl)
        assertEquals("https://relay.example.com/gun", config?.gunRelay)
        assertEquals("dev", config?.xmtpEnv)
        assertEquals("0x9b057da03e29f07ee534e68de7c7f0e7ebbd6403", config?.agentAddress)
        assertEquals(1, config?.protocolVersion)

        // Non-pairing links return null.
        assertNull(ShoutboxProtocol.parsePairingUri("haven://watch/abc"))
        assertNull(ShoutboxProtocol.parsePairingUri("https://haven-dapp.pinme.dev/watch?v=abc"))
        assertNull(ShoutboxProtocol.parsePairingUri("not a uri"))
    }
}
