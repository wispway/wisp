package com.wisp.core.compile

import com.wisp.core.model.Node
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.ProfilePolicy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopCompileTest {

    @Test
    fun compile_desktopSystemProxyMode_omitsTunEnablesMixedClashApiAndProcessName() {
        val cfg = WispConfig(
            nodes = listOf(
                Node(
                    id = "n1",
                    name = "Tokyo 01",
                    type = NodeTypes.SOCKS,
                    server = "198.51.100.10",
                    port = 1080,
                ),
            ),
            defaultProxy = "n1",
        )
        val settings = EffectiveSettings(
            enableTun = false,
            perAppMode = PerAppMode.ALLOW, // inactive TUN options must not be validated
            enableProbeSlots = false,
            enableSelectorCache = false,
            enableMixedInbound = true,
            allowLan = false,
            mixedPort = 7890,
            clashApiAddress = "127.0.0.1:19090",
            clashApiSecret = "secret-desktop-key",
            useProcessNameForApps = true,
        )
        val policy = ProfilePolicy(appPolicies = mapOf("steam.exe" to Targets.DIRECT))
        val res = Compiler.compile(
            config = cfg,
            mode = ProxyMode.RULE,
            settings = settings,
            globalPolicy = policy,
        )
        val root = Json.parseToJsonElement(res.configJson).jsonObject

        // 1. Clash API configured under experimental
        val clashApi = root["experimental"]!!.jsonObject["clash_api"]?.jsonObject
        assertNotNull(clashApi)
        assertEquals("127.0.0.1:19090", clashApi!!["external_controller"]!!.jsonPrimitive.content)
        assertEquals("secret-desktop-key", clashApi["secret"]!!.jsonPrimitive.content)

        // 2. TUN omitted, loopback mixed-in present on 127.0.0.1:7890
        val inbounds = root["inbounds"]!!.jsonArray.map { it.jsonObject }
        assertEquals(1, inbounds.size)
        assertFalse(root["experimental"]!!.jsonObject.containsKey("cache_file"))
        assertFalse(res.configJson.contains(ProbeSpec.selectorTag(0)))
        assertFalse(res.configJson.contains(ProbeSpec.inboundTag(0)))
        assertFalse(inbounds.any { it["type"]!!.jsonPrimitive.content == "tun" })
        val mixed = inbounds.firstOrNull { it["tag"]!!.jsonPrimitive.content == Compiler.MIXED_TAG }
        assertNotNull(mixed)
        assertEquals("127.0.0.1", mixed!!["listen"]!!.jsonPrimitive.content)
        assertEquals(7890, mixed["listen_port"]!!.jsonPrimitive.content.toInt())

        // 3. Windows app policy emitted as process_name (not package_name)
        assertEquals("true", root.getValue("route").jsonObject.getValue("find_process").jsonPrimitive.content)
        assertTrue(res.configJson.contains("\"process_name\""))
        assertTrue(res.configJson.contains("steam.exe"))
        assertFalse(res.configJson.contains("\"package_name\""))
    }

    @Test fun processLookupIsDesktopOnlyAndDoesNotRequireAnAppRule() {
        val cfg = WispConfig(
            nodes = listOf(Node("n1", "Node", type = NodeTypes.SOCKS, server = "198.51.100.1", port = 1080)),
            defaultProxy = "n1",
        )
        val desktop = Compiler.compile(cfg, ProxyMode.GLOBAL, EffectiveSettings(useProcessNameForApps = true))
        val route = Json.parseToJsonElement(desktop.configJson).jsonObject.getValue("route").jsonObject
        assertEquals("true", route.getValue("find_process").jsonPrimitive.content)

        val android = Compiler.compile(
            cfg, ProxyMode.RULE, EffectiveSettings(),
            globalPolicy = ProfilePolicy(appPolicies = mapOf("org.example.app" to Targets.DIRECT)),
        )
        assertFalse(android.configJson.contains("find_process"))
        assertFalse(android.configJson.contains("process_name"))
        assertTrue(android.configJson.contains("package_name"))
        assertTrue(android.configJson.contains("org.example.app"))
    }
}
