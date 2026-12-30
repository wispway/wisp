package com.wisp.desktop

import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.Shadowsocks2022
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.parse.ProfileParser
import com.wisp.core.parse.ShareLinkEncoder
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.Scheme
import com.wisp.core.policy.TemporaryRules
import com.wisp.core.validate.Validator
import com.wisp.desktop.runtime.DesktopRecoveryMonitor
import com.wisp.desktop.runtime.DesktopUnlockChecker
import com.wisp.desktop.runtime.WindowsSystemProxy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class DesktopV210DailyCraftTest {
    private val key16 = Base64.getEncoder().encodeToString(ByteArray(16) { (it + 1).toByte() })
    private val key16User = Base64.getEncoder().encodeToString(ByteArray(16) { (it + 33).toByte() })
    private val key32 = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 7).toByte() })

    @Test
    fun shadowsocks2022ValidatesParsesAndEncodesSingleAndMultiUser() {
        assertTrue(Shadowsocks2022.isValidPassword("2022-blake3-aes-128-gcm", key16))
        assertTrue(Shadowsocks2022.isValidPassword("2022-blake3-aes-128-gcm", "$key16:$key16User"))
        assertTrue(Shadowsocks2022.isValidPassword("2022-blake3-aes-256-gcm", key32))
        assertTrue(Shadowsocks2022.isValidPassword("2022-blake3-chacha20-poly1305", key32))
        assertFalse(Shadowsocks2022.isValidPassword("2022-blake3-aes-256-gcm", key16))
        assertFalse(Shadowsocks2022.isValidPassword("2022-blake3-aes-128-gcm", "not-valid-base64"))
        assertFalse(Shadowsocks2022.isValidPassword("2022-blake3-unknown", key16))

        val link = "ss://2022-blake3-aes-128-gcm:$key16:$key16User@ss.example.com:8388#JP-2022"
        val parsed = ProfileParser.parse(link, "p_ss2022", "SS2022", "2026-12-30T00:00:00Z")
        assertTrue(parsed.errors.isEmpty())
        val node = parsed.config!!.nodes.single()
        assertEquals("2022-blake3-aes-128-gcm", node.params.method)
        assertEquals("$key16:$key16User", node.params.password)
        assertTrue(Validator.validate(parsed.config!!).isEmpty())

        // SIP022 share link round-trip preserves method & multi-user PSK
        val encoded = ShareLinkEncoder.encode(node)
        assertNotNull(encoded)
        assertTrue(encoded!!.startsWith("ss://2022-blake3-aes-128-gcm:"))
        val reparsed = ProfileParser.parse(encoded, "p_ss2022", "SS2022", "2026-12-30T00:00:00Z")
        assertTrue(reparsed.errors.isEmpty())
        assertEquals(node.params.password, reparsed.config!!.nodes.single().params.password)

        // Clash YAML import rejects malformed SS-2022 PSK cleanly
        val badClash = """
            proxies:
              - name: Bad2022
                type: ss
                server: ss.example.com
                port: 8388
                cipher: 2022-blake3-aes-256-gcm
                password: $key16
        """.trimIndent()
        val badParsed = ProfileParser.parse(badClash, "p_ss2022", "SS2022", "2026-12-30T00:00:00Z")
        assertNull(badParsed.config)
    }

    @Test
    fun systemProxyBypassMergesSafelyAndRejectsUnsafeTokens() {
        val defaultOnly = WindowsSystemProxy.buildBypassList("")
        assertEquals(WindowsSystemProxy.DEFAULT_BYPASS, defaultOnly)

        val merged = WindowsSystemProxy.buildBypassList("*.corp.local\nnas.home;100.64.*;bad\"inject;localhost;<local>")
        assertTrue(merged.contains("*.corp.local"))
        assertTrue(merged.contains("nas.home"))
        assertTrue(merged.contains("100.64.*"))
        assertFalse(merged.contains("bad\"inject"))
        assertTrue(merged.endsWith(";<local>"))
        assertEquals(1, merged.split(';').count { it.equals("localhost", ignoreCase = true) })
    }

    @Test
    fun recoveryMonitorDebouncesAndIgnoresVirtualAdapters() {
        val events = mutableListOf<String>()
        val monitor = DesktopRecoveryMonitor(
            enabledProvider = { true },
            onRecover = { events += it },
            cooldownMs = 5000L,
        )
        assertTrue(monitor.triggerIfEligible("power_resume", nowNs = 10_000_000_000L))
        assertFalse(monitor.triggerIfEligible("network_change", nowNs = 12_000_000_000L))
        assertTrue(monitor.triggerIfEligible("network_change", nowNs = 16_000_000_000L))
        assertEquals(listOf("power_resume", "network_change"), events)

        assertTrue(DesktopRecoveryMonitor.isIgnoredAdapter("Wintun Userspace Tunnel"))
        assertTrue(DesktopRecoveryMonitor.isIgnoredAdapter("sing-box tun"))
        assertTrue(DesktopRecoveryMonitor.isIgnoredAdapter("vEthernet (WSL)"))
        assertFalse(DesktopRecoveryMonitor.isIgnoredAdapter("Intel(R) Wi-Fi 6E AX211"))
    }

    @Test
    fun unlockProbeConfigIsolatesTargetNodeAndParsesTraceLocation() {
        val node = Node(
            id = "n_jp",
            name = "JP-SS2022",
            type = NodeTypes.SHADOWSOCKS,
            server = "jp.example.com",
            port = 8388,
            params = NodeParams(method = "2022-blake3-aes-128-gcm", password = key16),
        )
        val jsonText = DesktopUnlockChecker.buildSingleNodeProbeConfig(
            node = node,
            listenPort = 18999,
            username = "u123",
            password = "secret",
            directDns = "223.5.5.5",
            ipv6Enabled = false,
            autoDetectInterface = false,
        )
        val root = Json.parseToJsonElement(jsonText).jsonObject
        val inbound = root["inbounds"]!!.jsonArray.single().jsonObject
        assertEquals("http", inbound["type"]?.jsonPrimitive?.content)
        assertEquals("127.0.0.1", inbound["listen"]?.jsonPrimitive?.content)
        assertEquals("18999", inbound["listen_port"]?.jsonPrimitive?.content)
        assertEquals("probe_out", root["route"]!!.jsonObject["final"]?.jsonPrimitive?.content)
        assertFalse(root["route"]!!.jsonObject.containsKey("auto_detect_interface"))

        assertEquals("JP", DesktopUnlockChecker.parseCloudflareTraceLoc("fl=123\nloc=JP\ncolo=NRT\n"))
        assertNull(DesktopUnlockChecker.parseCloudflareTraceLoc("loc=invalid"))
    }

    @Test
    fun temporaryDomainAndProcessRulesCompileWithDesktopProcessNames() {
        val now = 1_000_000L
        val cfg = WispConfig(
            id = "p1",
            name = "Demo",
            nodes = listOf(
                Node(
                    id = "n1",
                    name = "JP",
                    type = NodeTypes.SHADOWSOCKS,
                    server = "jp.example.com",
                    port = 8388,
                    params = NodeParams(method = "2022-blake3-aes-128-gcm", password = key16),
                ),
            ),
            groups = emptyList(),
            rules = emptyList(),
            defaultProxy = "n1",
        )
        val tmpDomain = requireNotNull(
            TemporaryRules.create("t1", "p1", "bank.example.com", Targets.DIRECT, now, now + 900_000L, "s1"),
        )
        val tmpProc = requireNotNull(
            TemporaryRules.createForApp("t2", "p1", "AyuGram.exe", PolicyTargets.PROXY, now, now + 3_600_000L, "s1"),
        )
        val compiled = Compiler.compile(
            config = cfg,
            mode = ProxyMode.RULE,
            settings = EffectiveSettings(enableTun = false, enableMixedInbound = true, useProcessNameForApps = true, ipv6Enabled = false),
            scheme = Scheme.SMART,
            temporaryRules = listOf(tmpDomain, tmpProc),
        )
        val rules = Json.parseToJsonElement(compiled.configJson).jsonObject["route"]!!.jsonObject["rules"]!!.jsonArray
        assertTrue(rules.any { it.jsonObject["domain"]?.toString()?.contains("bank.example.com") == true })
        assertTrue(rules.any { it.jsonObject["process_name"]?.toString()?.contains("AyuGram.exe") == true })
    }
}
