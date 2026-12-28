package com.wisp.core

import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.sync.SyncMergeEngine
import com.wisp.core.sync.SyncPayload
import com.wisp.core.sync.SyncRecord
import com.wisp.core.sync.SyncRuleSetDef
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class V290CoreFeaturesTest {
    private fun minimalConfig(groups: List<Group> = emptyList()) = WispConfig(
        id = "p1",
        name = "test",
        nodes = listOf(
            Node(
                id = "n1",
                name = "HK 01",
                type = NodeTypes.SHADOWSOCKS,
                server = "1.2.3.4",
                port = 8388,
                params = NodeParams(method = "aes-256-gcm", password = "pw"),
            ),
        ),
        groups = groups,
        defaultProxy = groups.firstOrNull()?.id ?: "n1",
    )

    @Test fun nestedDnsMappingsRouteMostSpecificSuffixFirst() {
        val settings = EffectiveSettings(dnsMappings = mapOf(
            "example.org" to "1.1.1.1", "vpn.example.org" to "10.0.0.1", "dev.vpn.example.org" to "1.1.1.1",
        ))
        val compiled = Compiler.compile(minimalConfig(), ProxyMode.RULE, settings)
        val rules = Json.parseToJsonElement(compiled.configJson).jsonObject["dns"]!!.jsonObject["rules"]!!.jsonArray
        val suffixes = rules.mapNotNull { it.jsonObject["domain_suffix"]?.jsonArray?.first()?.jsonPrimitive?.content }
        assertEquals(listOf("dev.vpn.example.org", "vpn.example.org", "example.org"), suffixes.take(3))
    }

    @Test fun ruleSetIdentityAndInterpretationArePartOfTheCacheContract() {
        val def = SyncRuleSetDef("rs_test", "test", "https://example.org/test.txt", "text", "domain")
        val cached = def.toCustomRuleSet().copy(sha256 = "digest", cachePath = "old")
        assertTrue(def.copy(enabled = false).toCustomRuleSet(cached).hasCache)
        assertFalse(def.copy(behavior = "ipcidr").toCustomRuleSet(cached).hasCache)
        assertFalse(def.copy(behavior = "unknown").isValid())
        val unsafe = def.copy(id = "../other")
        assertFalse(unsafe.isValid())
        assertThrows(IllegalArgumentException::class.java) {
            Compiler.compile(minimalConfig(), ProxyMode.RULE, EffectiveSettings(), customRuleSets = listOf(unsafe.toCustomRuleSet()))
        }
    }

    @Test fun domainRuleRegexPreservesEscapeCase() {
        val converted = com.wisp.core.convert.RuleSetConverter.convertRules("domain", "text", "regexp:^ABC\\D+")
        val rule = Json.parseToJsonElement(converted.json).jsonObject["rules"]!!.jsonArray.single().jsonObject
        assertEquals("^ABC\\D+", rule["domain_regex"]!!.jsonArray.single().jsonPrimitive.content)
    }

    @Test fun dnsMappingsCompileToDedicatedServersAndRulesBeforeFakeIp() {
        val compiled = Compiler.compile(
            config = minimalConfig(),
            mode = ProxyMode.RULE,
            settings = EffectiveSettings(
                fakeIp = true,
                directDns = "223.5.5.5",
                dnsMappings = mapOf(
                    "corp.internal" to "10.0.0.53",
                    "nas.home" to "10.0.0.53",
                    "secure.example" to "https://dns.example.org/dns-query",
                    "invalid..domain" to "1.1.1.1",
                ),
            ),
        )
        val root = Json.parseToJsonElement(compiled.configJson).jsonObject
        val dns = root["dns"]!!.jsonObject
        val servers = dns["servers"]!!.jsonArray.map { it.jsonObject }
        val rules = dns["rules"]!!.jsonArray.map { it.jsonObject }

        assertTrue(servers.any { it["tag"]?.jsonPrimitive?.content == "dns-map-1" && it["server"]?.jsonPrimitive?.content == "10.0.0.53" })
        assertTrue(servers.any { it["tag"]?.jsonPrimitive?.content == "dns-map-2" && it["type"]?.jsonPrimitive?.content == "https" })
        assertTrue(servers.any { it["tag"]?.jsonPrimitive?.content == Compiler.DNS_BOOTSTRAP })

        val map1RuleIdx = rules.indexOfFirst { it["server"]?.jsonPrimitive?.content == "dns-map-1" }
        val fakeIpRuleIdx = rules.indexOfFirst { it["server"]?.jsonPrimitive?.content == Compiler.DNS_FAKEIP }
        assertTrue(map1RuleIdx >= 0 && fakeIpRuleIdx > map1RuleIdx)
        val suffixes = rules[map1RuleIdx]["domain_suffix"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("corp.internal", "nas.home"), suffixes)
    }

    @Test fun customProbeUrlAppliesToUrlTestGroupWithoutExplicitUrl() {
        val customUrl = "https://cp.cloudflare.com/generate_204"
        val cfg = minimalConfig(
            groups = listOf(Group(id = "auto", name = "Auto", type = GroupType.URL_TEST, members = listOf("n1"))),
        )
        val compiled = Compiler.compile(
            config = cfg,
            mode = ProxyMode.RULE,
            settings = EffectiveSettings(probeUrl = customUrl),
        )
        val outbounds = Json.parseToJsonElement(compiled.configJson).jsonObject["outbounds"]!!.jsonArray
        val autoOut = outbounds.first { it.jsonObject["tag"]?.jsonPrimitive?.content == "auto" }.jsonObject
        assertEquals(customUrl, autoOut["url"]?.jsonPrimitive?.content)
    }

    @Test fun syncPayloadMergesAndValidatesCustomRuleSetsAndDnsMappings() {
        val rs = SyncRuleSetDef(
            id = "rs_1",
            name = "OpenAI",
            url = "https://raw.githubusercontent.com/example/rules/main/openai.srs",
            format = "srs",
            target = PolicyTargets.PROXY,
        )
        val local = SyncPayload(
            revision = 2,
            updatedAtMs = 200L,
            customRuleSets = listOf(SyncRecord(id = "rs_1", updatedAtMs = 200L, originDeviceId = "win", value = rs)),
            dnsMappings = listOf(SyncRecord(id = "corp.local", updatedAtMs = 150L, originDeviceId = "win", value = "10.0.0.53")),
        )
        val remote = SyncPayload(
            revision = 2,
            updatedAtMs = 250L,
            dnsMappings = listOf(SyncRecord(id = "corp.local", updatedAtMs = 250L, originDeviceId = "and", value = "10.0.0.54")),
        )
        assertTrue(local.isSupported())
        assertTrue(remote.isSupported())
        val merged = SyncMergeEngine.merge(local, remote)
        assertEquals(3L, merged.merged.revision)
        assertEquals(1, merged.merged.customRuleSets.size)
        assertEquals("10.0.0.54", merged.merged.dnsMappings.single().value)

        // Reject invalid customRuleSet URL or invalid DNS mapping
        val badRs = SyncPayload(
            customRuleSets = listOf(SyncRecord("rs_bad", 1L, value = rs.copy(id = "rs_bad", url = "http://insecure.test/a.srs"))),
        )
        assertFalse(badRs.isSupported())
        val badDns = SyncPayload(
            dnsMappings = listOf(SyncRecord("corp.local", 1L, value = "not-a-dns")),
        )
        assertFalse(badDns.isSupported())
    }
}
