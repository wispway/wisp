package com.wisp.core

import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProbeSpec
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.WispConfig
import com.wisp.core.parse.ProfileParser
import com.wisp.core.policy.Scheme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbePolicyTest {
    private val config = WispConfig(
        id = "p",
        name = "Probe",
        nodes = listOf(Node(id = "n1", name = "A"), Node(id = "n2", name = "B")),
        groups = listOf(
            Group(id = "g_auto", name = "Auto", type = GroupType.URL_TEST, members = listOf("n1", "n2")),
            Group(id = "g_sel", name = "Sel", type = GroupType.SELECT, members = listOf("n1", "n2")),
        ),
        defaultProxy = "g_auto",
    )

    private fun compile(settings: EffectiveSettings = EffectiveSettings()): JsonObject {
        val json = Compiler.compile(config, ProxyMode.RULE, settings).configJson
        return Json.parseToJsonElement(json).jsonObject
    }

    @Test fun compileAddsHiddenLoopbackProbeListenersWithPerInstallSecret() {
        val root = compile(EffectiveSettings(probeSecret = "secret-123"))
        val inbounds = root.getValue("inbounds").jsonArray
        val tun = inbounds.first { it.jsonObject["type"] == JsonPrimitive("tun") }
        assertTrue(tun.jsonObject["tag"] == JsonPrimitive(Compiler.TUN_TAG))
        for (slot in 0 until ProbeSpec.SLOT_COUNT) {
            val probe = inbounds.single { it.jsonObject["tag"] == JsonPrimitive(ProbeSpec.inboundTag(slot)) }.jsonObject
            assertEquals(JsonPrimitive("socks"), probe["type"])
            assertEquals(JsonPrimitive("127.0.0.1"), probe["listen"])
            assertEquals(JsonPrimitive(ProbeSpec.port(slot)), probe["listen_port"])
            val user = probe.getValue("users").jsonArray.single().jsonObject
            assertEquals(JsonPrimitive(ProbeSpec.USERNAME), user["username"])
            assertEquals(JsonPrimitive("secret-123"), user["password"])
        }
    }

    @Test fun compileAddsHiddenSelectorsAndRoutesProbeTrafficFirst() {
        val root = compile()
        val outbounds = root.getValue("outbounds").jsonArray
        for (slot in 0 until ProbeSpec.SLOT_COUNT) {
            val sel = outbounds.single { it.jsonObject["tag"] == JsonPrimitive(ProbeSpec.selectorTag(slot)) }.jsonObject
            assertEquals(JsonPrimitive("selector"), sel["type"])
            assertEquals(listOf("n1", "n2"), sel.getValue("outbounds").jsonArray.map { (it as JsonPrimitive).content })
            assertEquals(JsonPrimitive("n1"), sel["default"])
        }
        val route = root.getValue("route").jsonObject
        val rules = route.getValue("rules").jsonArray
        for (slot in 0 until ProbeSpec.SLOT_COUNT) {
            val r = rules[slot].jsonObject
            assertEquals(JsonPrimitive("route"), r["action"])
            assertEquals(JsonPrimitive(ProbeSpec.selectorTag(slot)), r["outbound"])
            assertEquals(JsonPrimitive(ProbeSpec.inboundTag(slot)), r.getValue("inbound").jsonArray.single())
        }
        assertEquals(JsonPrimitive("sniff"), rules[ProbeSpec.SLOT_COUNT].jsonObject["action"])
    }

    @Test fun probeTrafficIsFirstInGlobalModeToo() {
        val json = Compiler.compile(config, ProxyMode.GLOBAL, EffectiveSettings()).configJson
        val rules = Json.parseToJsonElement(json).jsonObject.getValue("route").jsonObject.getValue("rules").jsonArray
        assertTrue(rules.take(ProbeSpec.SLOT_COUNT).all { it.jsonObject["action"] == JsonPrimitive("route") })
        assertEquals(JsonPrimitive("sniff"), rules[ProbeSpec.SLOT_COUNT].jsonObject["action"])
    }

    @Test fun urlTestWithoutUrlFallsBackToBuiltInDefaultOnly() {
        val json = Compiler.compile(config, ProxyMode.RULE, EffectiveSettings()).configJson
        val outbounds = Json.parseToJsonElement(json).jsonObject.getValue("outbounds").jsonArray.map { it.jsonObject }
        val auto = outbounds.single { it["tag"] == JsonPrimitive("g_auto") }
        assertEquals(JsonPrimitive(Compiler.DEFAULT_URLTEST_URL), auto["url"])
        val explicit = config.copy(
            groups = config.groups.map {
                if (it.id == "g_auto") it.copy(url = "https://example.com/generate_204") else it
            },
        )
        val custom = Compiler.compile(explicit, ProxyMode.RULE, EffectiveSettings()).configJson
        val customAuto = Json.parseToJsonElement(custom).jsonObject.getValue("outbounds").jsonArray
            .map { it.jsonObject }.single { it["tag"] == JsonPrimitive("g_auto") }
        assertEquals(JsonPrimitive("https://example.com/generate_204"), customAuto["url"])
    }

    @Test fun schemeDefaultsKeepLegacyProfilesOriginalAndNewProfilesSmart() {
        assertEquals(Scheme.ORIGINAL, Scheme.normalize(null))
        assertEquals(Scheme.ORIGINAL, Scheme.normalize(""))
        assertEquals(Scheme.SMART, Scheme.normalize(Scheme.SMART))
        assertEquals(Scheme.ORIGINAL, Scheme.normalize("unknown"))
        assertEquals("原配置", Scheme.label(null))
        assertEquals("智能分流", Scheme.label(Scheme.SMART))
        assertEquals("仅指定代理", Scheme.label(Scheme.PROXY_ONLY))
    }

    @Test fun explicitMatchIsDetectedBeforeNormalization() {
        val uuid = "11111111-2222-4333-8444-555555555555"
        val link = "vless://$uuid@node.example:443?security=tls&sni=node.example#Solo"
        val plain = ProfileParser.parse(link, "p_test1", "Test", "2026-12-23T00:00:00Z")
        assertTrue(plain.ok)
        assertFalse("auto-completed MATCH must not count as explicit", plain.explicitMatch)

        val yaml = """
            proxies:
              - name: Solo
                type: vless
                server: node.example
                port: 443
                uuid: $uuid
                tls: true
                servername: node.example
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val explicit = ProfileParser.parse(yaml, "p_test2", "Test", "2026-12-23T00:00:00Z")
        assertTrue(explicit.ok)
        assertTrue("user MATCH must be explicit", explicit.explicitMatch)

        val exported = com.wisp.core.parse.WispJsonImporter.export(requireNotNull(plain.config))
        val restored = ProfileParser.parse(exported, "p_test3", "Test", "2026-12-23T00:00:00Z")
        assertTrue(restored.ok)
        assertTrue("Wisp JSON keeps its original routing", restored.explicitMatch)
    }
}
