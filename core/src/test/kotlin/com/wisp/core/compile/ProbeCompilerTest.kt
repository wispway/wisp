package com.wisp.core.compile

import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeCompilerTest {
    private val nodeA = Node(
        id = "node-a", name = "A", type = NodeTypes.SHADOWSOCKS, server = "10.0.2.2", port = 19001,
        params = NodeParams(method = "aes-256-gcm", password = "pw-a"),
    )
    private val nodeB = nodeA.copy(id = "node-b", name = "B", server = "10.0.2.2", port = 19002)

    @Test
    fun compilesNonTunIsolatedConfigWithFourAuthenticatedSlotsAndSelectors() {
        val text = ProbeCompiler.compile(
            outbounds = listOf(ProbeOutboundSpec("x_1", nodeA), ProbeOutboundSpec("x_2", nodeB)),
            slotPorts = listOf(41001, 41002, 41003, 41004),
            secret = "test-secret-123",
        )
        val root = Json.parseToJsonElement(text).jsonObject
        val inbounds = root.getValue("inbounds").jsonArray.map { it.jsonObject }
        assertEquals(4, inbounds.size)
        assertFalse(inbounds.any { it.getValue("type").jsonPrimitive.content == "tun" })
        inbounds.forEachIndexed { i, ib ->
            assertEquals("socks", ib.getValue("type").jsonPrimitive.content)
            assertEquals("127.0.0.1", ib.getValue("listen").jsonPrimitive.content)
            assertEquals(41001 + i, ib.getValue("listen_port").jsonPrimitive.content.toInt())
            assertEquals("wisp-probe", ib.getValue("users").jsonArray[0].jsonObject.getValue("username").jsonPrimitive.content)
            assertEquals("test-secret-123", ib.getValue("users").jsonArray[0].jsonObject.getValue("password").jsonPrimitive.content)
        }
        val experimental = root.getValue("experimental").jsonObject
        assertEquals("false", experimental.getValue("cache_file").jsonObject.getValue("enabled").jsonPrimitive.content)

        val outbounds = root.getValue("outbounds").jsonArray.map { it.jsonObject }
        val outTags = outbounds.map { it.getValue("tag").jsonPrimitive.content }
        assertEquals(7, outTags.size) // direct + 2 nodes + 4 selectors
        assertTrue(outTags.contains("x_1") && outTags.contains("x_2"))
        // Compiled nodes use the explicit probe tag, never the raw node id, and carry connection fields.
        val ob1 = outbounds.first { it["tag"]?.jsonPrimitive?.content == "x_1" }!!
        assertEquals("19001", ob1.getValue("server_port").jsonPrimitive.content)
        assertEquals("shadowsocks", ob1.getValue("type").jsonPrimitive.content)

        for (slot in 0 until ProbeSpec.SLOT_COUNT) {
            val sel = outbounds.first { it.getValue("tag").jsonPrimitive.content == ProbeSpec.selectorTag(slot) }
            assertEquals("selector", sel.getValue("type").jsonPrimitive.content)
            val members = sel.getValue("outbounds").jsonArray.map { it.jsonPrimitive.content }
            assertEquals(listOf("x_1", "x_2"), members)
        }
        val route = root.getValue("route").jsonObject
        val rules = route.getValue("rules").jsonArray.map { it.jsonObject }
        for (slot in 0 until ProbeSpec.SLOT_COUNT) {
            val rule = rules[slot]
            assertEquals(ProbeSpec.inboundTag(slot), rule.getValue("inbound").jsonArray[0].jsonPrimitive.content)
            assertEquals("route", rule.getValue("action").jsonPrimitive.content)
            assertEquals(ProbeSpec.selectorTag(slot), rule.getValue("outbound").jsonPrimitive.content)
        }
        assertEquals("sniff", rules.last().getValue("action").jsonPrimitive.content)
        assertEquals("true", route.getValue("auto_detect_interface").jsonPrimitive.content)
    }

    @Test
    fun emptyOutboundsStillProducesValidConfig() {
        val root = Json.parseToJsonElement(
            ProbeCompiler.compile(emptyList(), listOf(41101, 41102, 41103, 41104), "secret")
        ).jsonObject
        val outbounds = root.getValue("outbounds").jsonArray.map { it.jsonObject }
        val sel = outbounds.first { it.getValue("type").jsonPrimitive.content == "selector" }
        assertEquals("direct", sel.getValue("outbounds").jsonArray[0].jsonPrimitive.content)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsDuplicatePorts() {
        ProbeCompiler.compile(listOf(ProbeOutboundSpec("x_1", nodeA)), listOf(41001, 41001, 41002, 41003), "secret")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsWrongSlotCount() {
        ProbeCompiler.compile(listOf(ProbeOutboundSpec("x_1", nodeA)), listOf(41001, 41002), "secret")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsPrivilegedOrOutOfRangePorts() {
        ProbeCompiler.compile(emptyList(), listOf(80, 41002, 41003, 41004), "secret")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBlankSecret() {
        ProbeCompiler.compile(emptyList(), listOf(41001, 41002, 41003, 41004), " ")
    }
}
