package haven.mobile.core.xmtp

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GunWireTest {

    @Test
    fun `get frame shape`() {
        val frame = JSONObject(GunWire.getFrame("shoutbox-v1/groups/abc", id = "get000001"))
        assertEquals("get000001", frame.getString("#"))
        assertEquals("shoutbox-v1/groups/abc", frame.getJSONObject("get").getString("#"))
    }

    @Test
    fun `put frame carries node metadata and fields`() {
        val soul = "shoutbox-v1/presence/room1/inbox1"
        val frame = JSONObject(
            GunWire.putFrame(
                soul = soul,
                fields = mapOf(
                    "inboxId" to "inbox1",
                    "address" to "0xabc",
                    "ts" to 123L,
                    "status" to "online",
                ),
                nowMs = 999L,
                id = "put000001",
            ),
        )
        assertEquals("put000001", frame.getString("#"))
        val node = frame.getJSONObject("put").getJSONObject(soul)
        assertEquals(soul, node.getJSONObject("_").getString("#"))
        val states = node.getJSONObject("_").getJSONObject(">")
        assertEquals(999L, states.getLong("ts"))
        assertEquals(999L, states.getLong("status"))
        assertEquals("online", node.getString("status"))
        assertEquals(123L, node.getLong("ts"))
    }

    @Test
    fun `put frame encodes child links as relations`() {
        val frame = JSONObject(
            GunWire.putFrame(
                soul = "shoutbox-v1/presence/room1",
                fields = mapOf("inbox1" to GunWire.GunRef("shoutbox-v1/presence/room1/inbox1")),
                nowMs = 1L,
                id = "put000002",
            ),
        )
        val node = frame.getJSONObject("put").getJSONObject("shoutbox-v1/presence/room1")
        assertEquals(
            "shoutbox-v1/presence/room1/inbox1",
            node.getJSONObject("inbox1").getString("#"),
        )
    }

    @Test
    fun `parses a real relay get reply`() {
        // Captured from the live relay answering a groups-soul get.
        val text = """{"#":"6BA3rFtj8","##":-409610754,"@":"getgrp01","put":{"shoutbox-v1/groups/f3a65fc278b0ed45ef55b5d7eb8870059b28555e8cbab040b050e8881aee3d91":{"_":{"#":"shoutbox-v1/groups/f3a65fc278b0ed45ef55b5d7eb8870059b28555e8cbab040b050e8881aee3d91",">":{"createdAt":1796088800609,"epoch":1796088800609}},"createdAt":1796088800609,"createdBy":"cef0b776b665880a305faf4468ac74fd78fd71c79f42a418226388080d887811","epoch":1,"expiresAt":1796089700609,"groupId":"36c80d5e49d61f7c69dd877d868213df","windowMinutes":15}}}"""
        val frames = GunWire.parseFrame(text)
        assertEquals(1, frames.size)
        val put = frames.single() as GunWire.Frame.Put
        val soul = "shoutbox-v1/groups/f3a65fc278b0ed45ef55b5d7eb8870059b28555e8cbab040b050e8881aee3d91"
        val fields = put.graph.getValue(soul)
        assertEquals("36c80d5e49d61f7c69dd877d868213df", fields["groupId"])
        assertEquals(1L, fields["epoch"])
        assertEquals(1796089700609L, fields["expiresAt"])
    }

    @Test
    fun `parses presence parent relations`() {
        val text = """{"#":"x","@":"getpres1","put":{"shoutbox-v1/presence/room1":{"_":{"#":"shoutbox-v1/presence/room1",">":{}},"inboxA":{"#":"shoutbox-v1/presence/room1/inboxA"},"inboxB":{"#":"shoutbox-v1/presence/room1/inboxB"}}}}"""
        val put = GunWire.parseFrame(text).single() as GunWire.Frame.Put
        val fields = put.graph.getValue("shoutbox-v1/presence/room1")
        assertEquals(GunWire.GunRef("shoutbox-v1/presence/room1/inboxA"), fields["inboxA"])
        assertEquals(GunWire.GunRef("shoutbox-v1/presence/room1/inboxB"), fields["inboxB"])
    }

    @Test
    fun `parses acks and ignores handshakes`() {
        val ack = GunWire.parseFrame("""{"#":"SOcRLaWLQ","@":"putpres1","ok":true}""").single()
        assertEquals(GunWire.Frame.Ack("putpres1", true), ack)
        val err = GunWire.parseFrame("""{"#":"x","@":"put000001","err":"boom"}""").single()
        assertEquals(GunWire.Frame.Ack("put000001", false), err)
        assertTrue(GunWire.parseFrame("""{"#":"x","dam":"?","pid":"peer1"}""").single() is GunWire.Frame.Other)
        assertTrue(GunWire.parseFrame("not json").single() is GunWire.Frame.Other)
    }

    @Test
    fun `parses pushed puts carrying relay ok metadata`() {
        // Subscription pushes arrive with an "ok" hop-count object, not "@".
        val text = """{"#":"OU7kXIa5v","ok":{"/":2,"@":2},"put":{"shoutbox-v1/presence/room1/inboxA":{"_":{"#":"shoutbox-v1/presence/room1/inboxA",">":{"ts":42}},"ts":42,"status":"online"}}}"""
        val put = GunWire.parseFrame(text).single() as GunWire.Frame.Put
        assertEquals(42L, put.graph.getValue("shoutbox-v1/presence/room1/inboxA")["ts"])
    }

    @Test
    fun `parses array frames`() {
        val frames = GunWire.parseFrame("""[{"#":"a","@":"id1","ok":true},{"#":"b","dam":"?"}]""")
        assertEquals(2, frames.size)
        assertEquals(GunWire.Frame.Ack("id1", true), frames[0])
        assertTrue(frames[1] is GunWire.Frame.Other)
    }
}
