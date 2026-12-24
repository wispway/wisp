package com.wisp.core

import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Codes
import com.wisp.core.model.Node
import com.wisp.core.model.Rule
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.BundledPolicyData
import com.wisp.core.policy.DomainRuleSet
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyData
import com.wisp.core.policy.PolicyQuery
import com.wisp.core.policy.PolicyQueryInput
import com.wisp.core.policy.PolicyTarget
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.Scheme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartRoutingTest {
    private val remote = "com.netease.uuremote"
    private val host = "relay.example"
    private val config = WispConfig(
        id = "p", name = "test", updatedAt = "2026-12-24T00:00:00Z",
        nodes = listOf(Node(id = "n", name = "A", type = "shadowsocks", server = "a.example", port = 8388)),
        groups = emptyList(), defaultProxy = "n",
        rules = listOf(Rule(id = "default", type = RuleTypes.MATCH, target = "n")),
    )

    private fun query(
        address: String = host, pkg: String? = remote, policy: ProfilePolicy = ProfilePolicy(),
        scheme: String = Scheme.SMART, mode: ProxyMode = ProxyMode.RULE,
        ads: AdSettings = AdSettings(), settings: EffectiveSettings = EffectiveSettings(),
    ) = PolicyQuery.evaluate(config, mode, scheme, policy, ads, settings, PolicyQueryInput(address, pkg))

    @Test fun onlyTheExactAppFollowsTheDomesticControlPlane() {
        assertEquals(PolicyTarget.DIRECT, query().target)
        assertEquals("智能分流 · UU 远程", query("203.0.113.7").source)
        for (pkg in listOf(null, "com.netease.uu", "$remote.beta", "other.app")) {
            assertEquals(PolicyTarget.PROXY, query(pkg = pkg).target)
            assertEquals(PolicyTarget.DIRECT, query("uuyc.163.com", pkg).target)
            assertEquals(PolicyTarget.PROXY, query("163.com.example", pkg).target)
        }
        assertEquals(PolicyTarget.node("n"), query(scheme = Scheme.ORIGINAL).target)
        assertEquals(PolicyTarget.PROXY, query(mode = ProxyMode.GLOBAL).target)
        assertEquals("仅指定代理 · 其余直连", query(scheme = Scheme.PROXY_ONLY).source)
    }

    @Test fun explicitAppOverridesPersonalRulesAndAdsKeepTheirOrder() {
        val forced = ProfilePolicy(appPolicies = mapOf(remote to PolicyTargets.PROXY))
        assertEquals(PolicyTarget.PROXY, query("10.0.0.8", policy = forced).target)
        val personal = forced.copy(personalRules = listOf(PersonalRule("p", RuleTypes.DOMAIN, host, "DIRECT")))
        assertEquals("个人规则「$host」", query(policy = personal).source)
        val ads = AdSettings(enabled = true, blockDomains = listOf(host))
        assertEquals(PolicyTarget.REJECT, query(policy = personal, ads = ads).target)
        val json = Compiler.compile(config, ProxyMode.RULE, EffectiveSettings(), policy = forced, scheme = Scheme.SMART)
        val rules = Json.parseToJsonElement(json.configJson).jsonObject.getValue("route").jsonObject.getValue("rules").jsonArray
        val app = rules.single { it.jsonObject["package_name"]?.jsonArray?.single()?.jsonPrimitive?.content == remote }
        assertEquals("n", app.jsonObject.getValue("outbound").jsonPrimitive.content)
    }

    @Test fun smartLanBoundariesNeverCoverFakeIpOrPublicNeighbors() {
        for (ip in listOf("10.1.2.3", "172.16.0.1", "172.31.255.254", "192.168.1.1", "169.254.2.9", "fdab::1", "fe80::1", "::1")) {
            assertEquals(ip, "智能分流 · 本地网络", query(ip, null).source)
        }
        for (ip in listOf("172.15.255.255", "172.32.0.1", "192.169.0.1", "100.64.0.1", "2001:db8::1")) {
            assertEquals(ip, PolicyTarget.PROXY, query(ip, null).target)
        }
        assertFalse(query("198.18.0.5").ok)
        assertEquals(PolicyTarget.node("n"), query("10.0.0.8", null, scheme = Scheme.ORIGINAL).target)
        assertEquals(PolicyTarget.PROXY, query("10.0.0.8", null, mode = ProxyMode.GLOBAL).target)
        assertTrue(query(pkg = null, settings = EffectiveSettings(fakeIp = false)).conditional)
    }

    @Test fun unsupportedOwnerLookupCannotPretendToMatchAppRules() {
        val settings = EffectiveSettings(appRoutingSupported = false)
        val policy = ProfilePolicy(appPolicies = mapOf("a.test" to "DIRECT"))
        val compiled = Compiler.compile(config, ProxyMode.RULE, settings, policy = policy, scheme = Scheme.SMART)
        assertFalse(compiled.configJson.contains("package_name"))
        assertEquals(PolicyTarget.PROXY, query(settings = settings).target)
        assertEquals(PolicyTarget.PROXY, query(pkg = "a.test", settings = settings, policy = policy).target)
        assertEquals(PolicyTarget.DIRECT, query("uuyc.163.com", settings = settings).target)
    }

    @Test fun missingOneDatasetStillWarnsAndKeepsTheOther() {
        val base = BundledPolicyData.data
        for (data in listOf(base.copy(domesticDomains = DomainRuleSet()), base.copy(domesticIps = emptyList()), PolicyData())) {
            val compiled = Compiler.compile(config, ProxyMode.RULE, EffectiveSettings(), scheme = Scheme.SMART, policyData = data)
            assertTrue(compiled.warnings.any { it.code == Codes.W_POLICY_DATA_MISSING })
            assertEquals(data.hasDomesticDomains, compiled.configJson.contains(Compiler.POLICY_DOMESTIC_DOMAINS_TAG))
            assertEquals(data.hasDomesticIps, compiled.configJson.contains(Compiler.POLICY_DOMESTIC_IPS_TAG))
            assertEquals(PolicyTarget.PROXY, compiled.appliedPolicy!!.finalTarget)
        }
    }
}
