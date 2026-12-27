package com.wisp.app

import com.wisp.app.data.AppUpdateLogic
import com.wisp.app.data.EgressChecker
import com.wisp.app.data.EgressLookupResult
import com.wisp.app.data.GitHubAsset
import com.wisp.app.data.ProbeHttpResponse
import com.wisp.app.data.ProbeOutcome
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
import com.wisp.core.compile.LocalNetworkOptions
import com.wisp.core.compile.ProbeSpec
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.Scheme
import kotlinx.coroutines.runBlocking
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
        val routes = root["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        val guard = routes.takeWhile { it["action"]?.jsonPrimitive?.content != "sniff" }.single {
            it["action"]?.jsonPrimitive?.content == "reject"
        }
        assertEquals("and", guard["mode"]?.jsonPrimitive?.content)
        val checks = guard["rules"]!!.jsonArray
        assertEquals(Compiler.MIXED_TAG, checks[0].jsonObject["inbound"]?.jsonPrimitive?.content)
        assertEquals("true", checks[1].jsonObject["invert"]?.jsonPrimitive?.content)
        assertEquals(setOf("127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16"),
            checks[1].jsonObject["source_ip_cidr"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet())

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
        assertEquals("Cloudflare", info.isp)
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

    @Test fun hideUnmeasuredKeepsOnlySuccessfulResults() {
        val nodes = (1..6).map { ssNode("n$it", "HK $it") }
        val states = mapOf("n1" to SpeedState.Untested, "n2" to SpeedState.Failed,
            "n3" to SpeedState.Cancelled, "n4" to SpeedState.Testing, "n5" to SpeedState.Success(23, 1L))
        assertEquals(listOf("n5"), NodeRegionClassifier.filterAndSort(
            nodes, "香港", emptyMap(), states, sortByLatency = false, hideUnreachable = true,
        ).map { it.id })
    }

    @Test fun egressRejectsInvalidAddressesAndSkipsNullLabels() {
        assertNull(EgressChecker.parseIpInfo("""{"ip":"unavailable"}""", 4))
        assertNull(EgressChecker.parseIpSb("""{"ip":null}""", 4))
        assertNull(EgressChecker.parseIpSb("""{"ip":"192.0.002.3"}""", 4))
        assertNull(EgressChecker.parseIpInfo("""{"ip":"fe80::1%eth0"}""", 4))
        val ipv6 = EgressChecker.parseIpSb("""{"ip":"2001:db8::2","city":null,"region":"Tokyo","isp":null}""", 10)
        assertEquals("Tokyo", ipv6?.locationLabel)
        assertEquals("", ipv6?.isp)
    }

    @Test fun releaseAcceptsNullableFieldsAndUsesSelectedAssetDigest() {
        val hash = "ab".repeat(32)
        val release = AppUpdateLogic.parseRelease("""{"tag_name":"v1.5.1","name":null,"body":null,
            "assets":[{"name":"Wisp-arm64-v8a.apk","digest":"sha256:$hash","browser_download_url":"https://example.com/a.apk"}]}""")
        assertEquals(hash, release?.inlineSha256)
        assertEquals("v1.5.1", release?.title)
    }

    @Test fun updateCannotUseOtherArchitectureOrItsChecksum() {
        assertNull(AppUpdateLogic.selectArm64Apk(listOf(GitHubAsset("Wisp-x86_64.apk", "https://example.com/a.apk"))))
        val other = "ab".repeat(32)
        assertNull(AppUpdateLogic.parseSha256("$other  Wisp-x86.apk", "Wisp-arm64.apk"))
        assertNull(AppUpdateLogic.parseSha256("$other  old-Wisp-arm64.apk", "Wisp-arm64.apk"))
        val r = AppUpdateLogic.parseRelease("""{"tag_name":"v1.5.1","assets":[
            {"name":"Wisp-arm64.apk","browser_download_url":"https://example.com/app"},
            {"name":"Wisp-x86.apk.sha256","browser_download_url":"https://example.com/x86"},
            {"name":"Wisp-arm64.apk.sha256","browser_download_url":"https://example.com/arm64"}]}""")
        assertEquals("https://example.com/arm64", r?.checksumUrl)
    }

    @Test fun egressFallbackUsesTheSameNodeAndNeverAcceptsAnHttpError() = runBlocking {
        val requests = mutableListOf<String>()
        val result = EgressChecker.lookup("n2") { id, url ->
            assertEquals("n2", id)
            requests += url
            val first = requests.size == 1
            val ip = if (first) "192.0.2.1" else "192.0.2.2"
            ProbeOutcome.Ok(ProbeHttpResponse(if (first) 503 else 200, emptyMap(), """{"ip":"$ip"}""", 45))
        }
        assertEquals(2, requests.distinct().size)
        assertEquals("192.0.2.2", (result as EgressLookupResult.Ok).info.ip)
        assertTrue(EgressChecker.lookup("n2") { _, _ -> ProbeOutcome.Failed("offline") } is EgressLookupResult.Error)
    }

    @Test fun updatesRequireCurrentSignerSetAndExpectedNewerBuild() {
        fun verify(signers: Set<String>, installed: Set<String> = setOf("a"), version: String? = "1.5.0", code: Long = 27) =
            AppUpdateLogic.archiveError("1.5.0", version, code, 26, signers, installed)
        assertNull(verify(setOf("a")))
        assertNotNull(verify(emptySet()))
        assertNotNull(verify(setOf("a"), installed = emptySet()))
        assertNotNull(verify(setOf("a", "b")))
        assertNotNull(verify(setOf("b")))
        assertNotNull(verify(setOf("a"), version = "1.4.0"))
        assertNotNull(verify(setOf("a"), code = 26))
    }

    @Test fun checksumMustBeUnambiguousAndMatchTheSelectedFile() {
        val sha = "a1".repeat(32)
        val other = "b2".repeat(32)
        assertNull(AppUpdateLogic.parseSha256("$sha *app.apk\n$other *app.apk", "app.apk"))
        assertNull(AppUpdateLogic.parseSha256("$sha *app.apk.sha256", "app.apk"))
        assertEquals(sha, AppUpdateLogic.parseSha256("SHA256 (app.apk) = $sha", "app.apk"))
        assertEquals(sha, AppUpdateLogic.parseSha256(sha, "app.apk"))
        assertNull(AppUpdateLogic.parseRelease("""{"tag_name":"latest"}"""))
        assertNull(AppUpdateLogic.parseRelease("""{"tag_name":"v2.0","prerelease":true}"""))
    }

    @Test fun releaseFingerprintIsNotAnApkChecksum() {
        val fingerprint = "01".repeat(32)
        val apkHash = "cd".repeat(32)
        val signer = "证书 SHA-256: $fingerprint"
        assertNull(AppUpdateLogic.parseSha256(signer, "app.apk"))
        assertEquals(apkHash, AppUpdateLogic.parseSha256("$signer\n- **APK SHA-256**：`$apkHash`", "app.apk"))
    }

    @Test fun localNetworkValidationRejectsCollisionsAndNormalizesHostLiterals() {
        val cfg = sampleConfig(listOf(ssNode("n1", "SG")))
        for (slot in 0 until ProbeSpec.SLOT_COUNT) {
            val port = ProbeSpec.port(slot)
            assertFalse(LocalNetworkOptions.validPort(port))
            val bad = EffectiveSettings(allowLan = true, mixedPort = port)
            assertTrue(runCatching { Compiler.compile(cfg, ProxyMode.RULE, bad) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertTrue(LocalNetworkOptions.validPort(7890))
        assertEquals("nas.home", LocalNetworkOptions.host(" NAS.Home. "))
        assertNull(LocalNetworkOptions.host("a".repeat(64) + ".home"))
        assertNull(LocalNetworkOptions.host("192.168.1.5"))
        assertNull(LocalNetworkOptions.address("192.168.001.2"))
        assertNull(LocalNetworkOptions.address("fe80::1%eth0"))
        assertEquals("fd00::1", LocalNetworkOptions.address("[fd00::1]"))
    }
}
