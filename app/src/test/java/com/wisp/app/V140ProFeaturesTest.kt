package com.wisp.app

import com.wisp.app.data.AppUpdateLogic
import com.wisp.app.data.EgressChecker
import com.wisp.app.data.GitHubAsset
import com.wisp.app.data.NetworkScene
import com.wisp.app.data.NetworkSceneResolver
import com.wisp.app.data.NetworkSceneState
import com.wisp.app.data.NodePref
import com.wisp.app.data.NodeRegionClassifier
import com.wisp.app.data.SceneTrigger
import com.wisp.app.data.SpeedState
import com.wisp.app.service.network.NetworkSnapshot
import com.wisp.app.service.network.NetworkTransport
import com.wisp.app.service.network.SessionRouting
import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.Scheme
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

/**
 * v1.4.0 regression suite:
 * 1. LAN mixed inbound & sing-box 1.14 local DNS hosts compilation
 * 2. Network scene allowLan override & SessionRouting reload detection
 * 3. GitHub Releases cloud updater version comparison, arm64 asset pick & SHA-256 extraction
 * 4. On-demand egress geo JSON parsing (ip.sb & ipinfo.io)
 * 5. Large-subscription region classifier, favorite filter, latency sort & unreachable hiding
 */
class V140ProFeaturesTest {

    private fun ssNode(id: String, name: String, port: Int = 10801) = Node(
        id = id,
        name = name,
        type = NodeTypes.SHADOWSOCKS,
        server = "1.2.3.4",
        port = port,
        params = NodeParams(method = "aes-128-gcm", password = "pass"),
    )

    private fun sampleConfig(nodes: List<Node>) = WispConfig(
        id = "p1",
        name = "主力订阅",
        nodes = nodes,
        groups = listOf(Group("g_default", "默认代理", GroupType.SELECT, nodes.map { it.id })),
        defaultProxy = "g_default",
    )

    @Test
    fun compilerEmitsLanMixedInboundAndLocalHostsDnsServer() {
        val cfg = sampleConfig(listOf(ssNode("n1", "香港 01")))
        val base = Compiler.compile(cfg, ProxyMode.RULE, EffectiveSettings(allowLan = false))
        val baseJson = Json.parseToJsonElement(base.configJson).jsonObject
        val baseInbounds = baseJson["inbounds"]!!.jsonArray
        assertFalse(baseInbounds.any { it.jsonObject["tag"]?.jsonPrimitive?.content == Compiler.MIXED_TAG })
        val baseDnsServers = baseJson["dns"]!!.jsonObject["servers"]!!.jsonArray
        assertFalse(baseDnsServers.any { it.jsonObject["tag"]?.jsonPrimitive?.content == Compiler.DNS_HOSTS })

        val pro = Compiler.compile(
            cfg,
            ProxyMode.RULE,
            EffectiveSettings(
                allowLan = true,
                mixedPort = 7899,
                customHosts = mapOf(
                    "NAS.Home." to "192.168.1.10",
                    "dev.local" to "fd00::50",
                    "bad host!" to "192.168.1.99",
                    "badip.home" to "not-an-ip",
                ),
            ),
        )
        val root = Json.parseToJsonElement(pro.configJson).jsonObject
        val mixed = root["inbounds"]!!.jsonArray.firstOrNull {
            it.jsonObject["tag"]?.jsonPrimitive?.content == Compiler.MIXED_TAG
        }?.jsonObject
        assertNotNull(mixed)
        assertEquals("mixed", mixed!!["type"]?.jsonPrimitive?.content)
        assertEquals("0.0.0.0", mixed["listen"]?.jsonPrimitive?.content)
        assertEquals(7899, mixed["listen_port"]?.jsonPrimitive?.content?.toInt())

        val dns = root["dns"]!!.jsonObject
        val hostsServer = dns["servers"]!!.jsonArray.firstOrNull {
            it.jsonObject["tag"]?.jsonPrimitive?.content == Compiler.DNS_HOSTS
        }?.jsonObject
        assertNotNull(hostsServer)
        assertEquals("hosts", hostsServer!!["type"]?.jsonPrimitive?.content)
        val predefined = hostsServer["predefined"]!!.jsonObject
        assertEquals(2, predefined.size)
        assertEquals("192.168.1.10", predefined["nas.home"]!!.jsonArray.first().jsonPrimitive.content)
        assertEquals("fd00::50", predefined["dev.local"]!!.jsonArray.first().jsonPrimitive.content)

        // Hosts rule must be placed FIRST in dns.rules so it bypasses Fake-IP and domestic rules
        val firstRule = dns["rules"]!!.jsonArray.first().jsonObject
        assertEquals(Compiler.DNS_HOSTS, firstRule["server"]?.jsonPrimitive?.content)
    }

    @Test
    fun networkSceneAllowLanOverrideTriggersCleanSessionRoutingReload() {
        val cfg = sampleConfig(listOf(ssNode("n1", "香港 01")))
        val scenes = NetworkSceneState(
            enabled = true,
            scenes = listOf(
                NetworkScene(id = "s_home", name = "家庭 Wi-Fi", trigger = SceneTrigger.WIFI_SSID, ssid = "HomeNet", allowLan = true),
                NetworkScene(id = "s_cell", name = "移动数据", trigger = SceneTrigger.CELLULAR, allowLan = false),
            ),
        )
        val homeNet = NetworkSnapshot("1@wlan0", NetworkTransport.WIFI, connected = true, validated = true, ssid = "HomeNet")
        val cellNet = NetworkSnapshot("2@rmnet0", NetworkTransport.CELLULAR, connected = true, validated = true, ssid = null)

        val homeRoute = SessionRouting.resolve(scenes, homeNet, cfg, Scheme.SMART, ProxyMode.RULE, emptyMap())
        val cellRoute = SessionRouting.resolve(scenes, cellNet, cfg, Scheme.SMART, ProxyMode.RULE, emptyMap())

        assertTrue(homeRoute.effectiveSettingsFor(EffectiveSettings(allowLan = false)).allowLan)
        assertFalse(cellRoute.effectiveSettingsFor(EffectiveSettings(allowLan = true)).allowLan)
        assertTrue(homeRoute.needsReload(cellRoute, cfg))
    }

    @Test
    fun githubReleaseUpdaterParsesVersionsAssetsAndSha256() {
        assertTrue(AppUpdateLogic.isNewerVersion("v1.4.0", "1.3.0"))
        assertTrue(AppUpdateLogic.isNewerVersion("1.10.0", "1.9.9"))
        assertFalse(AppUpdateLogic.isNewerVersion("1.4.0", "1.4.0"))
        assertFalse(AppUpdateLogic.isNewerVersion("1.3.9", "1.4.0"))

        val fakeSha = "66d47d82301b16e9bac405a78e210762d4aab71d0299c3714ac1c2b4c4effc75"
        val releaseJson = """
            {
              "tag_name": "v1.5.0",
              "name": "Wisp v1.5.0",
              "body": "新特性\nAPK SHA-256: $fakeSha",
              "html_url": "https://github.com/wispway/wisp/releases/tag/v1.5.0",
              "draft": false,
              "prerelease": false,
              "assets": [
                {"name": "Wisp-1.5.0-universal.apk", "browser_download_url": "https://example.com/u.apk", "size": 50000000},
                {"name": "Wisp-1.5.0-arm64-v8a.apk", "browser_download_url": "https://example.com/arm64.apk", "size": 38900000},
                {"name": "SHA256SUMS.txt", "browser_download_url": "https://example.com/SHA256SUMS.txt", "size": 120}
              ]
            }
        """.trimIndent()
        val parsed = AppUpdateLogic.parseRelease(releaseJson)
        assertNotNull(parsed)
        assertEquals("1.5.0", parsed!!.versionName)
        assertEquals("Wisp-1.5.0-arm64-v8a.apk", parsed.apkName)
        assertEquals("https://example.com/arm64.apk", parsed.apkUrl)
        assertEquals("https://example.com/SHA256SUMS.txt", parsed.checksumUrl)
        assertEquals(fakeSha, parsed.inlineSha256)

        val sums = """
            aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa  Wisp-1.5.0-universal.apk
            $fakeSha  Wisp-1.5.0-arm64-v8a.apk
        """.trimIndent()
        assertEquals(fakeSha, AppUpdateLogic.parseSha256(sums, "Wisp-1.5.0-arm64-v8a.apk"))

        // Draft releases must be ignored
        assertNull(AppUpdateLogic.parseRelease("""{"tag_name":"v2.0.0","draft":true,"assets":[]}"""))
    }

    @Test
    fun egressCheckerParsesIpSbAndIpInfoPayloads() {
        val sb = EgressChecker.parseIpSb(
            """{"ip":"203.0.113.42","country":"Japan","city":"Tokyo","isp":"Cloudflare"}""",
            latencyMs = 88,
        )
        assertNotNull(sb)
        assertEquals("203.0.113.42", sb!!.ip)
        assertEquals("Japan · Tokyo", sb.locationLabel)
        assertEquals("Cloudflare", sb.isp)

        val info = EgressChecker.parseIpInfo(
            """{"ip":"198.51.100.7","country":"SG","city":"Singapore","org":"AS13335 Cloudflare"}""",
            latencyMs = 64,
        )
        assertNotNull(info)
        assertEquals("198.51.100.7", info!!.ip)
        assertEquals("SG · Singapore", info.locationLabel)
        assertEquals("AS13335 Cloudflare", info.isp)
    }

    @Test
    fun regionClassifierGroupsNodesAndFiltersUnreachableCleanly() {
        val nodes = listOf(
            ssNode("n1", "香港 01 IPLC"),
            ssNode("n2", "JP Tokyo 02"),
            ssNode("n3", "🇸🇬 狮城高速"),
            ssNode("n4", "US Silicon Valley"),
            ssNode("n5", "香港 02 备用"),
            ssNode("n6", "Custom Relay"),
        )
        assertEquals("香港", NodeRegionClassifier.classify("香港 01 IPLC"))
        assertEquals("日本", NodeRegionClassifier.classify("JP Tokyo 02"))
        assertEquals("新加坡", NodeRegionClassifier.classify("🇸🇬 狮城高速"))
        assertEquals("美国", NodeRegionClassifier.classify("US Silicon Valley"))
        assertEquals("其他", NodeRegionClassifier.classify("Custom Relay"))

        val regions = NodeRegionClassifier.availableRegions(nodes)
        assertEquals("香港", regions.first())
        assertEquals("其他", regions.last())

        val prefs = mapOf("n2" to NodePref(favorite = true), "n5" to NodePref(pinned = true))
        val speeds = mapOf<String, SpeedState>(
            "n1" to SpeedState.Success(120, 1L),
            "n5" to SpeedState.Success(260, 1L),
            "n2" to SpeedState.Failed,
        )
        val hk = NodeRegionClassifier.filterAndSort(nodes, "香港", prefs, speeds, sortByLatency = true, hideUnreachable = false)
        // Pinned n5 stays first even with higher ms, followed by n1
        assertEquals(listOf("n5", "n1"), hk.map { it.id })

        val activeOnly = NodeRegionClassifier.filterAndSort(nodes, NodeRegionClassifier.FILTER_ALL, prefs, speeds, sortByLatency = false, hideUnreachable = true)
        assertFalse(activeOnly.any { it.id == "n2" })
    }
}
