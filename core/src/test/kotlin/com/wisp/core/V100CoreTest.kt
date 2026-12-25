package com.wisp.core

import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.compile.ResourceSnapshot
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.Obfs
import com.wisp.core.model.ProfileSource
import com.wisp.core.model.Reality
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.SourceKind
import com.wisp.core.model.Targets
import com.wisp.core.model.TlsConfig
import com.wisp.core.model.Transport
import com.wisp.core.model.WispConfig
import com.wisp.core.parse.ImportContext
import com.wisp.core.parse.ShareLinkEncoder
import com.wisp.core.parse.ShareLinkImporter
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.CustomRuleSet
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyEngine
import com.wisp.core.policy.PolicyLayer
import com.wisp.core.policy.PolicyQuery
import com.wisp.core.policy.PolicyQueryInput
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.Scheme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class V100CoreTest {

    private val ctx = ImportContext("p_test1", "Test", "2026-12-25T00:00:00Z", ProfileSource(SourceKind.SHARE_LINKS, null))

    private fun roundTrip(node: Node): Node {
        val encoded = ShareLinkEncoder.encode(node)
        assertNotNull(encoded, "Expected non-null share link for ${node.type}")
        val parsed = ShareLinkImporter.parse(encoded, ctx)
        assertTrue(parsed.ok, "Failed to re-parse $encoded: ${parsed.errors} ${parsed.warnings}")
        return parsed.config!!.nodes.single()
    }

    @Test
    fun shareLinkEncoderRoundTripsAllSixProtocols() {
        val vlessReality = Node(
            id = "n1", name = "日本 Reality", type = NodeTypes.VLESS,
            server = "jp.example.com", port = 443,
            params = NodeParams(uuid = "11111111-2222-3333-4444-555555555555", flow = "xtls-rprx-vision"),
            tls = TlsConfig(
                enabled = true, sni = "www.cloudflare.com", alpn = listOf("h2", "http/1.1"),
                fingerprint = "chrome", reality = Reality(publicKey = "abcDEF123456", shortId = "01ab"),
            ),
            transport = Transport(type = "grpc", serviceName = "grpc-svc"),
        )
        val rtVless = roundTrip(vlessReality)
        assertEquals(NodeTypes.VLESS, rtVless.type)
        assertEquals("日本 Reality", rtVless.name)
        assertEquals(vlessReality.params.uuid, rtVless.params.uuid)
        assertEquals("xtls-rprx-vision", rtVless.params.flow)
        assertEquals("abcDEF123456", rtVless.tls?.reality?.publicKey)
        assertEquals("01ab", rtVless.tls?.reality?.shortId)
        assertEquals("grpc-svc", rtVless.transport?.serviceName)

        val vmessWs = Node(
            id = "n2", name = "香港 VMess", type = NodeTypes.VMESS,
            server = "hk.example.com", port = 8443,
            params = NodeParams(uuid = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee", alterId = 0, security = "aes-128-gcm"),
            tls = TlsConfig(enabled = true, sni = "cdn.example.com", fingerprint = "firefox"),
            transport = Transport(type = "ws", path = "/ws-path", host = "cdn.example.com"),
        )
        val rtVmess = roundTrip(vmessWs)
        assertEquals(NodeTypes.VMESS, rtVmess.type)
        assertEquals("香港 VMess", rtVmess.name)
        assertEquals("/ws-path", rtVmess.transport?.path)
        assertEquals("cdn.example.com", rtVmess.transport?.host)
        assertEquals("aes-128-gcm", rtVmess.params.security)

        val trojan = Node(
            id = "n3", name = "新加坡 Trojan", type = NodeTypes.TROJAN,
            server = "sg.example.com", port = 443,
            params = NodeParams(password = "s3cr3t!pass"),
            tls = TlsConfig(enabled = true, sni = "sg.example.com", insecure = true),
            transport = Transport(type = "ws", path = "/tj", host = "ws.sg.example.com"),
        )
        val rtTrojan = roundTrip(trojan)
        assertEquals(NodeTypes.TROJAN, rtTrojan.type)
        assertEquals("s3cr3t!pass", rtTrojan.params.password)
        assertEquals(true, rtTrojan.tls?.insecure)
        assertEquals("/tj", rtTrojan.transport?.path)

        val ss = Node(
            id = "n4", name = "美国 SS", type = NodeTypes.SHADOWSOCKS,
            server = "2001:db8::1", port = 8388,
            params = NodeParams(
                method = "aes-256-gcm", password = "ss-password:with:colon",
                plugin = "obfs-local", pluginOpts = "obfs=http;obfs-host=example.com",
            ),
        )
        val rtSs = roundTrip(ss)
        assertEquals(NodeTypes.SHADOWSOCKS, rtSs.type)
        assertEquals("2001:db8::1", rtSs.server)
        assertEquals("aes-256-gcm", rtSs.params.method)
        assertEquals("ss-password:with:colon", rtSs.params.password)
        assertEquals("obfs-local", rtSs.params.plugin)
        assertEquals("obfs=http;obfs-host=example.com", rtSs.params.pluginOpts)

        val hy2 = Node(
            id = "n5", name = "德国 Hy2", type = NodeTypes.HYSTERIA2,
            server = "de.example.com", port = 443,
            params = NodeParams(
                password = "hy2-secret",
                obfs = Obfs("salamander", "obfs-key"),
                upMbps = 50,
                downMbps = 200,
            ),
            tls = TlsConfig(enabled = true, sni = "de.example.com", insecure = true),
        )
        val rtHy2 = roundTrip(hy2)
        assertEquals(NodeTypes.HYSTERIA2, rtHy2.type)
        assertEquals("hy2-secret", rtHy2.params.password)
        assertEquals("salamander", rtHy2.params.obfs?.type)
        assertEquals("obfs-key", rtHy2.params.obfs?.password)
        assertEquals(50, rtHy2.params.upMbps)
        assertEquals(200, rtHy2.params.downMbps)

        val tuic = Node(
            id = "n6", name = "英国 TUIC", type = NodeTypes.TUIC,
            server = "uk.example.com", port = 8443,
            params = NodeParams(
                uuid = "12345678-1234-1234-1234-1234567890ab",
                password = "tuic-pass",
                congestionControl = "bbr",
                udpRelayMode = "native",
            ),
            tls = TlsConfig(enabled = true, sni = "uk.example.com", alpn = listOf("h3")),
        )
        val rtTuic = roundTrip(tuic)
        assertEquals(NodeTypes.TUIC, rtTuic.type)
        assertEquals("tuic-pass", rtTuic.params.password)
        assertEquals("bbr", rtTuic.params.congestionControl)
        assertEquals("native", rtTuic.params.udpRelayMode)

        // Invalid node returns null cleanly.
        assertNull(ShareLinkEncoder.encode(Node(id = "bad", name = "bad", type = NodeTypes.VLESS, server = "", port = 0)))
    }

    private fun sampleConfig(): WispConfig {
        val n1 = Node(id = "n1", name = "Exit A", type = NodeTypes.SHADOWSOCKS, server = "1.1.1.1", port = 443, params = NodeParams(method = "aes-256-gcm", password = "p"))
        val n2 = Node(id = "n2", name = "Exit B", type = NodeTypes.SHADOWSOCKS, server = "2.2.2.2", port = 443, params = NodeParams(method = "aes-256-gcm", password = "p"))
        val g1 = Group(id = "g_main", name = "默认代理", type = GroupType.SELECT, members = listOf("n1", "n2"))
        val g2 = Group(id = "g_media", name = "流媒体", type = GroupType.SELECT, members = listOf("n2", "n1"))
        return WispConfig(id = "p1", name = "Test", nodes = listOf(n1, n2), groups = listOf(g1, g2), defaultProxy = "g_main")
    }

    @Test
    fun customRuleSetsCompileWithExactPrecedenceAndFormats() {
        val cfg = sampleConfig()
        val personal = ProfilePolicy(
            personalRules = listOf(PersonalRule("r1", RuleTypes.DOMAIN, "exact.example.com", Targets.DIRECT)),
            appPolicies = mapOf("com.example.app" to Targets.DIRECT),
        )
        val srsSet = CustomRuleSet(
            id = "crs_srs", name = "SRS 集合", url = "https://example.com/test.srs",
            format = "srs", target = PolicyTargets.group("g_media"), profileId = "p1", enabled = true,
        )
        val textSet = CustomRuleSet(
            id = "crs_txt", name = "文本直连", url = "https://example.com/direct.txt",
            format = "text", behavior = "domain", target = Targets.DIRECT, profileId = null, enabled = true,
        )
        val disabledSet = CustomRuleSet(
            id = "crs_off", name = "已停用", url = "https://example.com/off.txt",
            format = "text", behavior = "domain", target = Targets.REJECT, profileId = null, enabled = false,
        )
        val missingCacheSet = CustomRuleSet(
            id = "crs_missing", name = "无缓存", url = "https://example.com/missing.srs",
            format = "srs", target = Targets.REJECT, profileId = null, enabled = true,
        )

        val effective = PolicyEngine.build(
            config = cfg, scheme = Scheme.SMART, policy = personal,
            customRuleSets = listOf(srsSet, textSet, disabledSet, missingCacheSet),
        )
        val layers = effective.entries.map { it.layer }
        val personalIdx = layers.indexOf(PolicyLayer.PERSONAL)
        val customFirstIdx = layers.indexOf(PolicyLayer.CUSTOM_RULE_SET)
        val customLastIdx = layers.lastIndexOf(PolicyLayer.CUSTOM_RULE_SET)
        val appIdx = layers.indexOf(PolicyLayer.APP)
        assertTrue(personalIdx in 0 until customFirstIdx, "Custom rule-sets must follow personal rules")
        assertTrue(customLastIdx < appIdx, "Custom rule-sets must precede app and scheme rules")

        val fakeSrs = byteArrayOf('S'.code.toByte(), 'R'.code.toByte(), 'S'.code.toByte(), 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
        val compiled = Compiler.compile(
            config = cfg,
            mode = ProxyMode.RULE,
            settings = EffectiveSettings(),
            resources = ResourceSnapshot(
                workDirRel = "work/session-a",
                customRuleSetBinary = mapOf("crs_srs" to fakeSrs),
                customRuleSetContents = mapOf("crs_txt" to "+.lan.example.org\nfull.example.org\n"),
            ),
            policy = personal,
            scheme = Scheme.SMART,
            customRuleSets = listOf(srsSet, textSet, disabledSet, missingCacheSet),
        )
        assertTrue("work/session-a/rule_sets/custom-crs_srs.srs" in compiled.ruleSetFiles)
        assertTrue("work/session-a/rule_sets/custom-crs_txt.json" in compiled.ruleSetFiles)
        assertTrue(compiled.warnings.any { it.where == "policy.custom_ruleset.crs_missing" })

        val root = Json.parseToJsonElement(compiled.configJson).jsonObject
        val ruleSets = root["route"]!!.jsonObject["rule_set"]!!.jsonArray
        val srsDecl = ruleSets.first { it.jsonObject["tag"]?.jsonPrimitive?.content == "custom-crs_srs" }.jsonObject
        assertEquals("binary", srsDecl["format"]?.jsonPrimitive?.content)
        val txtDecl = ruleSets.first { it.jsonObject["tag"]?.jsonPrimitive?.content == "custom-crs_txt" }.jsonObject
        assertEquals("source", txtDecl["format"]?.jsonPrimitive?.content)

        // PolicyQuery notes custom rule-sets as conditional when matching unknown domains.
        val queryRes = PolicyQuery.evaluate(
            config = cfg, mode = ProxyMode.RULE, scheme = Scheme.SMART,
            policy = personal, adSettings = AdSettings(), settings = EffectiveSettings(),
            input = PolicyQueryInput("unknown.example.net"),
            customRuleSets = listOf(srsSet, textSet),
        )
        assertTrue(queryRes.conditions.any { it.contains("SRS 集合") })
        assertTrue(queryRes.conditions.any { it.contains("文本直连") })
    }
}
