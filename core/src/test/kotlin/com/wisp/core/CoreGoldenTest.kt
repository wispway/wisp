package com.wisp.core

import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.compile.ResourceSnapshot
import com.wisp.core.model.Codes
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.parse.ProfileParser
import com.wisp.core.parse.ClashImporter
import com.wisp.core.parse.WispJsonImporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Golden regression tests for CONTRACT §9 CT-03..CT-06 (import/validation/round-trip).
 */
class CoreGoldenTest {
    private fun golden(name: String): String {
        val candidates = listOf(
            File("src/test/resources/golden/$name"),
            File("core/src/test/resources/golden/$name"),
            File("../core/src/test/resources/golden/$name"),
        )
        return candidates.first { it.exists() }.readText()
    }

    private fun parse(text: String, id: String = "p_test", name: String = "测试", external: Map<String, String> = emptyMap()) =
        ProfileParser.parse(text, id, name, "2026-12-23T00:00:00Z", null, external)

    @Test
    fun ct03_shareLinksSixProtocolsAndBadLines() {
        val outcome = parse(golden("share_links.txt"))
        assertTrue("errors=${outcome.errors}", outcome.ok)
        val cfg = outcome.config!!
        assertEquals(6, cfg.nodes.size)
        assertEquals(
            setOf(
                NodeTypes.VMESS, NodeTypes.VLESS, NodeTypes.TROJAN,
                NodeTypes.SHADOWSOCKS, NodeTypes.HYSTERIA2, NodeTypes.TUIC,
            ),
            cfg.nodes.map { it.type }.toSet(),
        )
        // Structure warnings exist for unknown/bad lines, without leaking link content.
        assertTrue(outcome.warnings.any { it.code == Codes.W_IMPORT_UNKNOWN_LINK })
        assertTrue(outcome.warnings.any { it.code == Codes.W_IMPORT_LINK_PARSE || it.code == Codes.W_IMPORT_NODE_INVALID })
        assertTrue(outcome.warnings.none { it.message.contains("://") })

        val vmess = cfg.nodes.first { it.type == NodeTypes.VMESS }
        assertEquals("vmess.example.com", vmess.server)
        assertEquals(443, vmess.port)
        assertEquals("ws", vmess.transport?.type)
        assertEquals("/ws", vmess.transport?.path)
        assertEquals("cdn.example.com", vmess.transport?.host)
        assertEquals(true, vmess.tls?.enabled)
        assertEquals("cdn.example.com", vmess.tls?.sni)
        assertEquals(listOf("h2", "http/1.1"), vmess.tls?.alpn)

        val vless = cfg.nodes.first { it.type == NodeTypes.VLESS }
        assertEquals("xtls-rprx-vision", vless.params.flow)
        assertEquals("EQECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8", vless.tls?.reality?.publicKey)
        assertEquals("abcd", vless.tls?.reality?.shortId)

        val trojan = cfg.nodes.first { it.type == NodeTypes.TROJAN }
        assertEquals(true, trojan.tls?.insecure)
        assertEquals("ws", trojan.transport?.type)
        assertEquals("/tr", trojan.transport?.path)
        assertEquals("tr.example.com", trojan.transport?.host)

        val ss = cfg.nodes.first { it.type == NodeTypes.SHADOWSOCKS }
        assertEquals("aes-128-gcm", ss.params.method)
        assertEquals("obfs-local", ss.params.plugin)
        assertTrue(ss.params.pluginOpts!!.contains("obfs-host=cdn.example.com"))

        val hy2 = cfg.nodes.first { it.type == NodeTypes.HYSTERIA2 }
        assertEquals("salamander", hy2.params.obfs?.type)
        assertEquals("obfs-pass", hy2.params.obfs?.password)
        assertEquals(100, hy2.params.upMbps)
        assertEquals(200, hy2.params.downMbps)

        val tuic = cfg.nodes.first { it.type == NodeTypes.TUIC }
        assertEquals("bbr", tuic.params.congestionControl)
        assertEquals("native", tuic.params.udpRelayMode)

        // Auto-completed groups and MATCH.
        assertTrue(cfg.groups.any { it.id == "g_default" })
        assertTrue(cfg.groups.any { it.id == "g_auto" && it.type == "url-test" })
        assertEquals("g_default", cfg.defaultProxy)
        assertEquals(RuleTypes.MATCH, cfg.rules.last().type)
        assertTrue(cfg.rules.last().target == "g_default")
        assertTrue(outcome.resourceNeeds.any { it.key == "cn" })
    }

    @Test
    fun ct03_singleShareLinkAndPortHopDegrade() {
        val single = parse(golden("share_link_single.txt"))
        assertTrue("errors=${single.errors}", single.ok)
        val cfg = single.config!!
        assertEquals(1, cfg.nodes.size)
        assertEquals(NodeTypes.VLESS, cfg.nodes[0].type)
        assertEquals("ws", cfg.nodes[0].transport?.type)
        assertEquals("/single", cfg.nodes[0].transport?.path)
        assertFalse(cfg.groups.any { it.id == "g_auto" })
        assertEquals("g_default", cfg.defaultProxy)
        assertEquals(RuleTypes.MATCH, cfg.rules.last().type)

        val hop = parse(golden("share_link_hop.txt"))
        assertTrue("errors=${hop.errors}", hop.ok)
        assertEquals(1, hop.config!!.nodes.size)
        assertEquals(443, hop.config!!.nodes[0].port)
        assertEquals(listOf("443:443", "20000:30000"), hop.config!!.nodes[0].params.serverPorts)
    }

    @Test
    fun ct03_nodeOnlyYamlAutoCompletesGroups() {
        val outcome = parse(golden("node_only.yaml"))
        assertTrue("errors=${outcome.errors}", outcome.ok)
        val cfg = outcome.config!!
        assertEquals(2, cfg.nodes.size)
        assertEquals("g_default", cfg.defaultProxy)
        assertTrue(cfg.groups.any { it.id == "g_default" && it.type == "select" })
        val auto = cfg.groups.first { it.id == "g_auto" }
        assertEquals("url-test", auto.type)
        assertEquals(cfg.nodes.map { it.id }.toSet(), auto.members.toSet())
        assertEquals("g_default", cfg.rules.last().target)
        assertTrue(outcome.warnings.any { it.code == Codes.W_IMPORT_GROUP_ADDED })
    }

    @Test
    fun ct04_clashMappingAndDiagnostics() {
        val provider = golden("clash_provider.yaml")
        assertTrue(ClashImporter.listProxyProviderRefs(golden("clash_sample.yaml")).any { it.name == "airport" })
        val outcome = parse(golden("clash_sample.yaml"), external = mapOf("airport" to provider))
        assertTrue("errors=${outcome.errors} warnings=${outcome.warnings.map { it.code }}", outcome.ok)
        val cfg = outcome.config!!
        val names = cfg.nodes.map { it.name }
        assertEquals(7, cfg.nodes.size)
        assertTrue(names.contains("订阅节点A"))
        assertFalse(names.contains("snell-unknown"))
        assertFalse(names.contains("bad-vmess"))

        val vmess = cfg.nodes.first { it.name == "vmess-ws" }
        assertEquals("ws", vmess.transport?.type)
        assertEquals("cdn.example.com", vmess.transport?.host)
        assertEquals("cdn.example.com", vmess.transport?.host)
        assertTrue(outcome.warnings.any { it.code == Codes.W_IMPORT_FIELD_IGNORED && it.where.startsWith("proxies") })

        val vless = cfg.nodes.first { it.name == "vless-reality" }
        assertEquals("xtls-rprx-vision", vless.params.flow)
        assertEquals("EQECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8", vless.tls?.reality?.publicKey)

        val trojan = cfg.nodes.first { it.name == "trojan-grpc" }
        assertEquals("grpc", trojan.transport?.type)
        assertEquals("tr-service", trojan.transport?.serviceName)
        assertEquals(true, trojan.tls?.enabled)
        assertEquals(true, trojan.tls?.insecure)
        assertEquals(listOf("h2", "http/1.1"), trojan.tls?.alpn)

        val gw = cfg.groups.first { it.name == "自动优选" }
        assertEquals("url-test", gw.type)
        assertFalse("DIRECT must not be a url-test member", gw.members.contains("DIRECT"))
        assertEquals(300, gw.intervalSec)
        assertEquals(50, gw.toleranceMs)

        // Unsupported node types and bad nodes skipped with warnings.
        assertTrue(outcome.warnings.any { it.code == Codes.W_IMPORT_NODE_TYPE })
        assertTrue(outcome.warnings.any { it.code == Codes.W_IMPORT_NODE_INVALID })
        // fallback downgraded.
        assertTrue(cfg.groups.any { it.name == "回退组" && it.type == "select" })
        assertTrue(outcome.warnings.any { it.code == Codes.W_IMPORT_GROUP_DEGRADED })
        // missing member and rule target.
        assertTrue(outcome.warnings.any { it.code == Codes.W_IMPORT_MEMBER_MISSING })
        assertTrue(outcome.warnings.any { it.code == Codes.W_IMPORT_TARGET_MISSING })
        // unsupported rule + unknown rule + rule after MATCH + missing rule-provider.
        assertTrue(outcome.warnings.any { it.code == Codes.W_IMPORT_RULE_TYPE })
        assertTrue(outcome.warnings.any { it.code == Codes.W_IMPORT_RULE_SOURCE_MISSING })
        assertTrue(outcome.warnings.any { it.code == Codes.W_IMPORT_AFTER_MATCH })
        // DNS picks 223.5.5.5 + https fallback.
        assertEquals(true, cfg.dns.fakeIp)
        assertEquals("223.5.5.5", cfg.dns.directDns)
        assertEquals("https://1.1.1.1/dns-query", cfg.dns.remoteDoh)
        // Rule sets: only HTTP provider kept, provider kind clash and source url kept.
        assertEquals(1, cfg.ruleSets.size)
        assertEquals("ads-list", cfg.ruleSets[0].name)
        assertEquals("clash", cfg.source.kind)
        // MATCH target preserved, default proxy cannot point at a group containing DIRECT.
        assertEquals(RulesTypeMatch, cfg.rules.last().type)
        assertTrue(cfg.groups.none { it.name == "手动选择" && it.members.contains("nonexistent-node") })
        assertTrue(cfg.rules.first().type == RuleTypes.DOMAIN_SUFFIX)
        assertEquals("手动选择", cfg.rules.first().let { r -> cfg.groups.first { it.id == r.target }.name })

        // verify resource needs include geosite cn, geoip cn, geosite example, ruleset ads-list.
        val keys = outcome.resourceNeeds.map { "${it.kind}:${it.key}" }.toSet()
        assertTrue(keys.contains("GEOSITE:cn"))
        assertTrue(keys.contains("GEOIP:cn"))
        assertTrue(keys.contains("GEOSITE:example"))
        assertTrue(keys.any { it.startsWith("RULE_SET:") })
    }

    @Test
    fun ct05_wispJsonRoundTripKnownFieldsAndUnknownVersion() {
        val cfg = parse(golden("share_links.txt")).config!!
        val exported = WispJsonImporter.export(cfg)
        // Exported JSON must omit credentials source URL; provider URLs kept.
        assertFalse(exported.contains("\"url\": \"https://provider.example.com"))
        val reimported = WispJsonImporter.parse(exported, com.wisp.core.parse.ImportContext(
            "p_copy", "副本", "2026-12-24T00:00:00Z",
            com.wisp.core.model.ProfileSource("wisp", null),
        ))
        assertTrue("errors=${reimported.errors}", reimported.ok)
        val copy = reimported.config!!
        assertEquals("p_copy", copy.id)
        assertEquals("副本", copy.name)
        assertEquals("wisp", copy.source.kind)
        assertEquals(cfg.nodes.map { it.id }, copy.nodes.map { it.id })
        assertEquals(cfg.nodes.map { it.type }, copy.nodes.map { it.type })
        assertEquals(cfg.groups.map { it.members }, copy.groups.map { it.members })
        assertEquals(cfg.rules.map { it.type to it.value to it.target }, copy.rules.map { it.type to it.value to it.target })

        val unknown = exported.replace("\"ir_version\": 1", "\"ir_version\": 2")
        val rejected = WispJsonImporter.parse(unknown, com.wisp.core.parse.ImportContext(
            "p_bad", "坏版本", "2026-12-24T00:00:00Z",
            com.wisp.core.model.ProfileSource("wisp", null),
        ))
        assertFalse(rejected.ok)
        assertTrue(rejected.errors.any { it.code == Codes.E_IMPORT_002 })

        val broken = WispJsonImporter.parse("{not json", com.wisp.core.parse.ImportContext(
            "p_bad2", "坏JSON", "2026-12-24T00:00:00Z",
            com.wisp.core.model.ProfileSource("wisp", null),
        ))
        assertFalse(broken.ok)
        assertTrue(broken.errors.any { it.code == Codes.E_IMPORT_001 })
    }

    @Test
    fun ct04_badInputsProduceErrorsWithoutConfig() {
        val empty = parse("   \n ")
        assertFalse(empty.ok)
        assertTrue(empty.errors.any { it.code == Codes.E_IMPORT_001 })
        val onlyUnknown = parse("snell://x@example.com:1#x\nss://bad#bad")
        assertFalse(onlyUnknown.ok)
        assertTrue(onlyUnknown.errors.any { it.code == Codes.E_IMPORT_001 })
    }

    @Test
    fun ct06_compileWithResourcesAndWarnings() {
        val cfg = parse(golden("node_only.yaml")).config!!
        val compiled = Compiler.compile(
            cfg, ProxyMode.RULE, EffectiveSettings(),
            resources = ResourceSnapshot(
                workDirRel = "work/test-session",
                geositeFiles = mapOf("cn" to byteArrayOf(1, 2, 3)),
                geoipFiles = mapOf("cn" to byteArrayOf(6, 7)),
            ),
        )
        assertTrue(compiled.ruleSetFiles.keys.any { it == "work/test-session/rule_sets/geosite-cn.srs" })
        assertEquals(compiled.configJson, Compiler.compile(
            cfg, ProxyMode.RULE, EffectiveSettings(),
            resources = ResourceSnapshot(
                workDirRel = "work/test-session",
                geositeFiles = mapOf("cn" to byteArrayOf(1, 2, 3), "example" to byteArrayOf(4, 5)),
                geoipFiles = mapOf("cn" to byteArrayOf(6, 7)),
            ),
        ).configJson)
    }
}

private const val RulesTypeMatch = RuleTypes.MATCH
