package com.wisp.core

import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.PerAppMode
import com.wisp.core.compile.ProxyMode
import com.wisp.core.compile.ResourceSnapshot
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.Rule
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyEngine
import com.wisp.core.policy.PolicyLayer
import com.wisp.core.policy.PolicyQuery
import com.wisp.core.policy.PolicyQueryInput
import com.wisp.core.policy.PolicyTargetKind
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.Scheme
import com.wisp.core.policy.TemporaryException
import com.wisp.core.policy.TemporaryRules
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class TemporaryPolicyCoreTest {
    private fun config() = WispConfig(
        id = "p1", name = "测试", updatedAt = "2026-12-24T00:00:00Z",
        nodes = listOf(Node(id = "n1", name = "节点1", type = "shadowsocks", server = "127.0.0.1", port = 19081)),
        groups = listOf(Group(id = "g1", name = "主选", type = GroupType.SELECT, members = listOf("n1"))),
        defaultProxy = "g1",
        rules = listOf(
            Rule(id = "r1", type = RuleTypes.DOMAIN_SUFFIX, value = "sub.example.com", target = "n1"),
            Rule(id = "m", type = RuleTypes.MATCH, target = Targets.DIRECT),
        ),
    )

    private val settings = EffectiveSettings(perAppMode = PerAppMode.ALL)

    private fun temp(host: String, target: String = PolicyTargets.PROXY, now: Long = 1_000L, expires: Long? = null, port: Int? = null, session: String = "s1") =
        TemporaryRules.create("te_1", "p1", host, target, now, expires, session, port)!!

    @Test fun temporaryBeatsPersonalButNotAdLayerAndOnlyInRuleMode() {
        val cfg = config()
        val personal = ProfilePolicy(personalRules = listOf(
            PersonalRule("pr1", RuleTypes.DOMAIN, "example.com", Targets.DIRECT),
        ))
        val ads = AdSettings(enabled = true, blockDomains = listOf("ads.example.com"))
        val temps = listOf(
            temp("example.com", PolicyTargets.PROXY),
            temp("ads.example.com", Targets.DIRECT),
        )
        val pol = PolicyEngine.build(cfg, Scheme.ORIGINAL, personal, ads, temporaryRules = temps)
        val personalIdx = pol.entries.indexOfFirst { it.layer == PolicyLayer.PERSONAL }
        val tempIdx = pol.entries.indexOfFirst { it.layer == PolicyLayer.TEMPORARY }
        assertTrue(tempIdx >= 0 && personalIdx > tempIdx)
        // Rule mode: temp beats personal for exact domain; ad layer still beats temp.
        val q1 = PolicyQuery.evaluate(cfg, ProxyMode.RULE, Scheme.ORIGINAL, personal, ads, settings, PolicyQueryInput("example.com"), temporaryRules = temps)
        assertEquals(PolicyTargetKind.DEFAULT_PROXY, q1.target?.kind)
        assertEquals("临时例外 · 代理", q1.source)
        val qAd = PolicyQuery.evaluate(cfg, ProxyMode.RULE, Scheme.ORIGINAL, personal, ads, settings, PolicyQueryInput("ads.example.com"), temporaryRules = temps)
        assertEquals(PolicyTargetKind.REJECT, qAd.target?.kind)
        assertTrue(qAd.source.startsWith("广告过滤"))

        // Global mode: temporary rules are never emitted into effective policy or compiler routes.
        val globalRes = Compiler.compile(cfg, ProxyMode.GLOBAL, settings, policy = personal, adSettings = ads, scheme = Scheme.ORIGINAL, temporaryRules = temps)
        assertNull(globalRes.appliedPolicy)
        val globalRoutes = Json.parseToJsonElement(globalRes.configJson).jsonObject.getValue("route").jsonObject.getValue("rules").jsonArray
        assertTrue(globalRoutes.none { it.toString().contains("example.com") })

        // Verify rule mode compiler route order: ad block rule set appears before temp domain rule which precedes personal domain rule.
        val ruleRes = Compiler.compile(cfg, ProxyMode.RULE, settings, policy = personal, adSettings = ads, scheme = Scheme.ORIGINAL, temporaryRules = temps)
        val routeRules = Json.parseToJsonElement(ruleRes.configJson).jsonObject.getValue("route").jsonObject.getValue("rules").jsonArray
        val adIdx = routeRules.indexOfFirst { it.toString().contains("policy-ad-block") }
        val tempRuleIdx = routeRules.indexOfFirst { it.toString().contains("\"domain\"") && it.toString().contains("example.com") && !it.toString().contains("ads.example.com") }
        val personalRuleIdx = routeRules.indexOfLast { it.toString().contains("example.com") }
        assertTrue(adIdx >= 0 && tempRuleIdx > adIdx && personalRuleIdx > tempRuleIdx)
        assertNotNull(ruleRes.appliedPolicy)
        assertEquals(Scheme.ORIGINAL, ruleRes.appliedPolicy!!.scheme)
        assertTrue(ruleRes.appliedPolicy!!.entries.any { it.layer == PolicyLayer.TEMPORARY })
    }

    @Test fun exactDomainOrSingleIpNeverWidenedAndFakeIpRejected() {
        assertNull(TemporaryRules.create("x", "p1", "198.18.0.2", Targets.DIRECT, 0, null, "s"))
        assertNull(TemporaryRules.create("x", "p1", "198.18.0.2:443", Targets.DIRECT, 0, null, "s"))
        assertNull(TemporaryRules.create("x", "p1", "10.0.2.2", "NODE:n1", 0, null, "s"))
        val d = temp("Example.COM:443")
        assertEquals(RuleTypes.DOMAIN, d.type)
        assertEquals("example.com", d.value)
        val ip = temp("203.0.113.5:8080", Targets.DIRECT)
        assertEquals(RuleTypes.IP_CIDR, ip.type)
        assertEquals("203.0.113.5/32", ip.value)
        val ip6 = temp("2001:db8::1", Targets.DIRECT)
        assertTrue(ip6.value.endsWith("/128"))
        assertEquals("10.0.2.2/32", TemporaryRules.create("x", "p1", "10.0.2.2/32", Targets.DIRECT, 0, null, "s")!!.value)
        assertNull(TemporaryRules.create("x", "p1", "10.0.2.2/24", Targets.DIRECT, 0, null, "s"))

        val cfg = config()
        val pol = PolicyEngine.build(cfg, Scheme.ORIGINAL, ProfilePolicy(), temporaryRules = listOf(d))
        val exactDomain = pol.entries.first { it.layer == PolicyLayer.TEMPORARY }
        // sub.example.com must NOT match exact domain example.com
        val qSub = PolicyQuery.evaluate(cfg, ProxyMode.RULE, Scheme.ORIGINAL, ProfilePolicy(), AdSettings(), settings, PolicyQueryInput("sub.example.com"), temporaryRules = listOf(d))
        assertEquals("节点1", qSub.targetLabel)
        assertTrue(exactDomain.condition is com.wisp.core.policy.PolicyCondition.DomainExact)

        val qIpHit = PolicyQuery.evaluate(cfg, ProxyMode.RULE, Scheme.ORIGINAL, ProfilePolicy(), AdSettings(), settings, PolicyQueryInput("203.0.113.5"), temporaryRules = listOf(ip))
        assertEquals(Targets.DIRECT, qIpHit.target?.let { if (it.kind == PolicyTargetKind.DIRECT) Targets.DIRECT else "other" })
        val qIpMiss = PolicyQuery.evaluate(cfg, ProxyMode.RULE, Scheme.ORIGINAL, ProfilePolicy(), AdSettings(), settings, PolicyQueryInput("203.0.113.6"), temporaryRules = listOf(ip))
        assertEquals(PolicyTargetKind.DIRECT, qIpMiss.target?.kind) // falls through to MATCH DIRECT, not via temp
        assertNotEquals("临时例外 · 直连", qIpMiss.source)
    }

    @Test fun portConstraintAndNoResolvePreventsStealingPersonalRules() {
        val cfg = config()
        val portTemp = temp("example.com", Targets.DIRECT, port = 8443)
        val ipTemp = temp("203.0.113.9", Targets.DIRECT).let { it.copy(type = RuleTypes.IP_CIDR, value = "203.0.113.0/24") }
        // Invalid non /32? PolicyEngine accepts valid CIDR generally, create() only makes /32,/128.
        assertNotNull(ipTemp)
        val qPortOther = PolicyQuery.evaluate(cfg, ProxyMode.RULE, Scheme.ORIGINAL, ProfilePolicy(), AdSettings(), settings, PolicyQueryInput("example.com", port = 443), temporaryRules = listOf(portTemp))
        assertNotEquals("临时例外 · 直连", qPortOther.source)
        val qPortMatch = PolicyQuery.evaluate(cfg, ProxyMode.RULE, Scheme.ORIGINAL, ProfilePolicy(), AdSettings(), settings, PolicyQueryInput("example.com", port = 8443), temporaryRules = listOf(portTemp))
        assertEquals("临时例外 · 直连", qPortMatch.source)

        val ipOnly = temp("203.0.113.9", Targets.DIRECT)
        val res = Compiler.compile(cfg, ProxyMode.RULE, settings, temporaryRules = listOf(ipOnly))
        val rules = Json.parseToJsonElement(res.configJson).jsonObject.getValue("route").jsonObject.getValue("rules").jsonArray
        val firstTempIdx = rules.indexOfFirst { it.toString().contains("203.0.113.9/32") }
        assertTrue(firstTempIdx >= 0)
        assertFalse("no resolve action inserted before temp IP rule", rules.take(firstTempIdx).any { it.jsonObject["action"]?.jsonPrimitive?.content == "resolve" })
        assertFalse("sing-box 1.14 rule action rejects no_resolve field", rules[firstTempIdx].jsonObject.containsKey("no_resolve"))
        // Query domain must NOT claim an IP temp rule will match via resolution.
        val qDom = PolicyQuery.evaluate(cfg, ProxyMode.RULE, Scheme.ORIGINAL, ProfilePolicy(), AdSettings(), settings, PolicyQueryInput("foo.other.org"), temporaryRules = listOf(ipOnly))
        assertNotEquals("临时例外 · 直连", qDom.source)
    }
}
