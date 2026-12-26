package com.wisp.core

import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProbeCompiler
import com.wisp.core.compile.ProbeOutboundSpec
import com.wisp.core.compile.ProxyMode
import com.wisp.core.compile.ResourceSnapshot
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.RuleSet
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.parse.ProfileParser
import com.wisp.core.parse.ShareLinkEncoder
import com.wisp.core.policy.ChainHop
import com.wisp.core.policy.ChainHopKind
import com.wisp.core.policy.CustomGroupDef
import com.wisp.core.policy.CustomNodeRef
import com.wisp.core.policy.ProxyChainDef
import com.wisp.core.policy.ServicePolicy
import com.wisp.core.sync.SyncMergeEngine
import com.wisp.core.sync.SyncPayload
import com.wisp.core.sync.SyncRecord
import com.wisp.core.validate.Validator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V200CoreProtocolsAndEngineTest {

    private fun parse(text: String) = ProfileParser.parse(text, "p_v200", "v200", "2026-12-26T20:00:00Z")

    @Test
    fun wireguardAndAnyTlsShareLinksRoundTripAndCompileToSingBox114() {
        val links = """
            wireguard://cHJpdmF0ZWtleTEyMzQ1Njc4OTAxMjM0NTY3ODkwMTI=@engage.cloudflareclient.com:2408?publickey=cHVibGlja2V5MTIzNDU2Nzg5MDEyMzQ1Njc4OTAxMjM=&address=172.16.0.2/32,2606:4700:110::2/128&reserved=1,2,3&mtu=1280#CF-WARP
            anytls://super-secret@any.example.com:443?sni=any.example.com&fp=chrome&alpn=h2,http/1.1&idle_session_check_interval=30s&min_idle_session=2#AnyTLS-HK
            vless://11111111-1111-1111-1111-111111111111@cdn.example.com:443?security=tls&sni=cdn.example.com&type=httpupgrade&path=/up&host=cdn.example.com#VLESS-Upgrade
            hy2://hy2pass@hop.example.com:443?mport=20000-30000,40000-45000&hop-interval=30&sni=hop.example.com#Hy2-Hop
        """.trimIndent()

        val outcome = parse(links)
        assertTrue("errors=${outcome.errors}", outcome.ok)
        val cfg = outcome.config!!
        assertEquals(emptyList<String>(), Validator.validate(cfg).map { it.message })
        assertEquals(4, cfg.nodes.size)

        val wg = cfg.nodes.first { it.type == NodeTypes.WIREGUARD }
        assertEquals(listOf("172.16.0.2/32", "2606:4700:110::2/128"), wg.params.localAddress)
        assertEquals(listOf(1, 2, 3), wg.params.reserved)
        assertEquals(1280, wg.params.mtu)
        val wgEncoded = ShareLinkEncoder.encode(wg)
        assertNotNull(wgEncoded)
        assertTrue(wgEncoded!!.startsWith("wireguard://"))
        assertTrue(parse(wgEncoded).ok)

        val any = cfg.nodes.first { it.type == NodeTypes.ANYTLS }
        assertEquals("super-secret", any.params.password)
        assertEquals("30s", any.params.idleSessionCheckInterval)
        assertEquals(2, any.params.minIdleSession)
        val anyEncoded = ShareLinkEncoder.encode(any)
        assertNotNull(anyEncoded)
        assertTrue(anyEncoded!!.startsWith("anytls://"))
        assertTrue(parse(anyEncoded).ok)

        val vless = cfg.nodes.first { it.type == NodeTypes.VLESS }
        assertEquals("httpupgrade", vless.transport?.type)
        assertEquals("/up", vless.transport?.path)

        val hy2 = cfg.nodes.first { it.type == NodeTypes.HYSTERIA2 }
        assertEquals(listOf("20000:30000", "40000:45000"), hy2.params.serverPorts)
        assertEquals("30s", hy2.params.hopInterval)

        // Compile to sing-box 1.14 JSON: WireGuard must be in top-level endpoints, AnyTLS & Hy2 in outbounds
        val compiled = Compiler.compile(
            cfg,
            ProxyMode.RULE,
            EffectiveSettings(
                tunStack = EffectiveSettings.TUN_STACK_MIXED,
                tunMtu = 9000,
                ipv6Enabled = true,
                fakeIpV6 = true,
                directDns = "https://dns.alidns.com/dns-query",
            ),
        )
        val root = Json.parseToJsonElement(compiled.configJson).jsonObject
        val endpoints = root["endpoints"]!!.jsonArray
        assertEquals(1, endpoints.size)
        assertEquals("wireguard", endpoints[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(wg.id, endpoints[0].jsonObject["tag"]!!.jsonPrimitive.content)

        val outbounds = root["outbounds"]!!.jsonArray
        assertFalse(outbounds.any { it.jsonObject["type"]?.jsonPrimitive?.content == "wireguard" })
        val compiledAny = outbounds.first { it.jsonObject["tag"]?.jsonPrimitive?.content == any.id }.jsonObject
        assertEquals("anytls", compiledAny["type"]!!.jsonPrimitive.content)
        assertEquals(2, compiledAny["min_idle_session"]!!.jsonPrimitive.content.toInt())

        val compiledHy2 = outbounds.first { it.jsonObject["tag"]?.jsonPrimitive?.content == hy2.id }.jsonObject
        assertTrue("server_ports" in compiledHy2)
        assertFalse("server_port" in compiledHy2)
        assertEquals("30s", compiledHy2["hop_interval"]!!.jsonPrimitive.content)

        val tun = root["inbounds"]!!.jsonArray.first { it.jsonObject["type"]?.jsonPrimitive?.content == "tun" }.jsonObject
        assertEquals("mixed", tun["stack"]!!.jsonPrimitive.content)
        assertEquals(9000, tun["mtu"]!!.jsonPrimitive.content.toInt())

        val dns = root["dns"]!!.jsonObject
        val dnsServers = dns["servers"]!!.jsonArray
        assertTrue(dnsServers.any { it.jsonObject["tag"]?.jsonPrimitive?.content == Compiler.DNS_BOOTSTRAP })
        val directDnsObj = dnsServers.first { it.jsonObject["tag"]?.jsonPrimitive?.content == Compiler.DNS_DIRECT }.jsonObject
        assertEquals("https", directDnsObj["type"]!!.jsonPrimitive.content)
        assertEquals(Compiler.DNS_BOOTSTRAP, directDnsObj["domain_resolver"]!!.jsonPrimitive.content)
        val fakeIpObj = dnsServers.first { it.jsonObject["tag"]?.jsonPrimitive?.content == Compiler.DNS_FAKEIP }.jsonObject
        assertEquals("fc00::/18", fakeIpObj["inet6_range"]!!.jsonPrimitive.content)

        // ProbeCompiler also emits WireGuard into endpoints & accepts DoH direct DNS
        val probeJson = ProbeCompiler.compile(
            outbounds = listOf(ProbeOutboundSpec("p_wg", wg), ProbeOutboundSpec("p_any", any)),
            slotPorts = listOf(21001, 21002, 21003, 21004),
            secret = "test-secret",
            dnsServer = "https://223.5.5.5/dns-query",
        )
        val probeRoot = Json.parseToJsonElement(probeJson).jsonObject
        assertEquals(1, probeRoot["endpoints"]!!.jsonArray.size)
    }

    @Test
    fun clashYamlImportsWireGuardAnyTlsHttpUpgradeAndDialerProxy() {
        val yaml = """
            proxies:
              - name: Relay-AnyTLS
                type: anytls
                server: relay.example.com
                port: 443
                password: pass1
                sni: relay.example.com
                client-fingerprint: chrome
              - name: Landing-WG
                type: wireguard
                server: wg.example.com
                port: 51820
                ip: 10.10.0.2
                private-key: privkey123
                public-key: pubkey456
                reserved: [10, 20, 30]
                mtu: 1408
                dialer-proxy: Relay-AnyTLS
              - name: Node-Upgrade
                type: trojan
                server: tr.example.com
                port: 443
                password: trpw
                network: httpupgrade
                httpupgrade-opts:
                  path: /hu
                  host: hu.example.com
            proxy-groups:
              - name: Proxy
                type: select
                proxies:
                  - Landing-WG
                  - Node-Upgrade
            rules:
              - MATCH,Proxy
        """.trimIndent()

        val outcome = parse(yaml)
        assertTrue("errors=${outcome.errors}", outcome.ok)
        val cfg = outcome.config!!
        assertEquals(3, cfg.nodes.size)
        val relay = cfg.nodes.first { it.name == "Relay-AnyTLS" }
        val wg = cfg.nodes.first { it.name == "Landing-WG" }
        assertEquals(relay.id, wg.detour)
        assertEquals(listOf("10.10.0.2/32"), wg.params.localAddress)
        val compiled = Compiler.compile(cfg, ProxyMode.RULE, EffectiveSettings(ipv6Enabled = false))
        val root = Json.parseToJsonElement(compiled.configJson).jsonObject
        val ep = root["endpoints"]!!.jsonArray.single().jsonObject
        assertEquals(relay.id, ep["detour"]!!.jsonPrimitive.content)
        val tunAddrs = root["inbounds"]!!.jsonArray.first { it.jsonObject["type"]?.jsonPrimitive?.content == "tun" }
            .jsonObject["address"]!!.jsonArray
        assertEquals(1, tunAddrs.size)
        assertEquals("ipv4_only", root["dns"]!!.jsonObject["strategy"]!!.jsonPrimitive.content)
    }

    @Test
    fun singBoxJsonImportsEndpointsPlumbingActionsAndRemoteRuleSets() {
        val sbJson = """
            {
              "endpoints": [
                {
                  "type": "wireguard",
                  "tag": "WG-Exit",
                  "address": ["172.16.0.2/32"],
                  "private_key": "priv-key",
                  "peers": [
                    {
                      "address": "wg.example.com",
                      "port": 2408,
                      "public_key": "pub-key",
                      "reserved": [7, 8, 9]
                    }
                  ]
                }
              ],
              "outbounds": [
                { "type": "anytls", "tag": "Any-HK", "server": "hk.example.com", "server_port": 443, "password": "pw", "tls": { "enabled": true, "server_name": "hk.example.com" } },
                { "type": "selector", "tag": "Proxy", "outbounds": ["Any-HK", "WG-Exit"] },
                { "type": "direct", "tag": "direct" }
              ],
              "route": {
                "rule_set": [
                  { "tag": "geosite-openai", "type": "remote", "format": "binary", "url": "https://example.com/openai.srs" },
                  { "tag": "custom-json", "type": "remote", "format": "source", "url": "https://example.com/custom.json" }
                ],
                "rules": [
                  { "action": "sniff" },
                  { "protocol": "dns", "action": "hijack-dns" },
                  { "rule_set": ["geosite-openai"], "outbound": "WG-Exit" },
                  { "rule_set": ["custom-json"], "outbound": "direct" }
                ],
                "final": "Proxy"
              }
            }
        """.trimIndent()

        val outcome = parse(sbJson)
        assertTrue("errors=${outcome.errors}", outcome.ok)
        val cfg = outcome.config!!
        assertEquals(2, cfg.nodes.size)
        assertEquals(2, cfg.ruleSets.size)
        assertTrue(cfg.ruleSets.any { it.name == "geosite-openai" && it.format == RuleSet.FORMAT_SRS })
        assertTrue(cfg.ruleSets.any { it.name == "custom-json" && it.format == RuleSet.FORMAT_JSON })
        assertEquals(2, cfg.rules.count { it.type == RuleTypes.RULE_SET })

        val rsSrs = cfg.ruleSets.first { it.format == RuleSet.FORMAT_SRS }
        val rsJson = cfg.ruleSets.first { it.format == RuleSet.FORMAT_JSON }
        val compiled = Compiler.compile(
            cfg,
            ProxyMode.RULE,
            EffectiveSettings(),
            scheme = com.wisp.core.policy.Scheme.ORIGINAL,
            resources = ResourceSnapshot(
                ruleSetBinary = mapOf(rsSrs.id to byteArrayOf('S'.code.toByte(), 'R'.code.toByte(), 'S'.code.toByte(), 1, 2, 3)),
                ruleSetContents = mapOf(rsJson.id to """{"version":1,"rules":[{"domain_suffix":["example.org"]}]}"""),
            ),
        )
        assertTrue(compiled.ruleSetFiles.keys.any { it.endsWith("${rsSrs.id}.srs") })
        assertTrue(compiled.ruleSetFiles.keys.any { it.endsWith("${rsJson.id}.json") })
    }

    @Test
    fun syncPayloadV2MergesCustomGroupsServicesAndProxyChainsDeterministically() {
        val localGroup = CustomGroupDef("cg_hk", "香港优选")
        val remoteGroup = CustomGroupDef("cg_ai", "AI 专线")
        val localSvc = ServicePolicy("chatgpt", "GROUP:cg_hk")
        val remoteSvcNewer = ServicePolicy("chatgpt", "GROUP:cg_ai")
        val remoteChain = ProxyChainDef(
            id = "pc_ai",
            name = "中转落地",
            front = ChainHop(ChainHopKind.CUSTOM_GROUP, groupId = "cg_hk"),
            exit = ChainHop(ChainHopKind.NODE, CustomNodeRef("p_1", "n_1")),
        )

        val local = SyncPayload(
            revision = 1,
            updatedAtMs = 1000L,
            customGroups = listOf(SyncRecord("cg_hk", 1000L, "and_1", false, localGroup)),
            servicePolicies = listOf(SyncRecord("chatgpt", 1000L, "and_1", false, localSvc)),
        )
        val remote = SyncPayload(
            revision = 2,
            updatedAtMs = 2000L,
            customGroups = listOf(SyncRecord("cg_ai", 2000L, "win_1", false, remoteGroup)),
            servicePolicies = listOf(SyncRecord("chatgpt", 2000L, "win_1", false, remoteSvcNewer)),
            proxyChains = listOf(SyncRecord("pc_ai", 2000L, "win_1", false, remoteChain)),
        )
        val res = SyncMergeEngine.merge(local, remote)
        assertEquals(2, res.merged.schemaVersion)
        assertEquals(setOf("cg_hk", "cg_ai"), res.merged.customGroups.map { it.id }.toSet())
        assertEquals("GROUP:cg_ai", res.merged.servicePolicies.single().value?.target)
        assertEquals(listOf("pc_ai"), res.merged.proxyChains.map { it.id })
        assertTrue(res.remoteChangesApplied >= 3)
        assertEquals(1, res.conflictsResolved)
    }
}
