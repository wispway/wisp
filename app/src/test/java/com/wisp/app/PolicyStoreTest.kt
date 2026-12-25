package com.wisp.app

import com.wisp.app.data.AppEntry
import com.wisp.app.data.PolicyStore
import com.wisp.app.data.PolicyState
import com.wisp.app.feature.connections.outboundKind
import com.wisp.app.feature.connections.resolveOutboundName
import com.wisp.app.feature.proxy.RuleDraft
import com.wisp.app.feature.proxy.hostFromDestination
import com.wisp.app.feature.proxy.normalizeRuleValue
import com.wisp.app.feature.proxy.ruleDraftForDestination
import com.wisp.app.service.ConnectionUi
import com.wisp.core.model.Node
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyTargets
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyStoreTest {
    private fun tempDir(): File = Files.createTempDirectory("wisp-policy-test").toFile()

    private fun rule(id: String, value: String, target: String = "DIRECT", enabled: Boolean = true) =
        PersonalRule(id = id, type = RuleTypes.DOMAIN_SUFFIX, value = value, target = target, enabled = enabled)

    @Test
    fun personalRulesCrudOrderAndPersistence() = runBlocking {
        val dir = tempDir()
        val store = PolicyStore(dir)
        store.initialize()
        val p1 = "p_one"
        assertTrue(store.policyFor(p1).personalRules.isEmpty())

        assertTrue(store.setPersonalRules(p1, listOf(rule("a", "a.example"), rule("b", "b.example"))))
        // Upsert appends new IDs and replaces existing ones without moving position.
        assertTrue(store.upsertPersonalRule(p1, rule("c", "c.example", enabled = false)))
        assertTrue(store.upsertPersonalRule(p1, rule("a", "a2.example", target = PolicyTargets.node("n2"))))
        val afterUpsert = store.policyFor(p1).personalRules
        assertEquals(listOf("a", "b", "c"), afterUpsert.map { it.id })
        assertEquals("a2.example", afterUpsert[0].value)
        assertEquals(PolicyTargets.node("n2"), afterUpsert[0].target)
        assertFalse(afterUpsert[2].enabled)

        // Move changes ordering; out-of-range moves are no-ops.
        assertTrue(store.movePersonalRule(p1, "c", -1))
        assertEquals(listOf("a", "c", "b"), store.policyFor(p1).personalRules.map { it.id })
        assertTrue(store.movePersonalRule(p1, "b", 1)) // no-op at the end
        assertEquals(listOf("a", "c", "b"), store.policyFor(p1).personalRules.map { it.id })
        assertTrue(store.movePersonalRule(p1, "a", -1)) // no-op at the start
        assertEquals(listOf("a", "c", "b"), store.policyFor(p1).personalRules.map { it.id })

        assertTrue(store.deletePersonalRule(p1, "c"))
        assertEquals(listOf("a", "b"), store.policyFor(p1).personalRules.map { it.id })

        // App policies: FOLLOW or null removes the entry.
        assertTrue(store.setAppPolicy(p1, "com.video", "DIRECT"))
        assertTrue(store.setAppPolicy(p1, "com.chat", PolicyTargets.node("n2")))
        assertEquals(mapOf("com.video" to "DIRECT", "com.chat" to PolicyTargets.node("n2")), store.policyFor(p1).appPolicies)
        assertTrue(store.setAppPolicy(p1, "com.video", "FOLLOW"))
        assertTrue(store.setAppPolicy(p1, "com.chat", null))
        assertTrue(store.policyFor(p1).appPolicies.isEmpty())
        assertTrue(store.setAppPolicy(p1, "com.video", "DIRECT"))
        assertTrue(store.resetAppPolicies(p1))
        assertTrue(store.policyFor(p1).appPolicies.isEmpty())

        // A fresh instance reads back the persisted state.
        val reloaded = PolicyStore(dir)
        reloaded.initialize()
        assertEquals(store.state.value, reloaded.state.value)
        assertTrue(reloaded.policyFor(p1).personalRules.map { it.value } == listOf("a2.example", "b.example"))
    }

    @Test
    fun adSettingsAreGlobalAndProfileScopedDataIsIsolated() = runBlocking {
        val dir = tempDir()
        val store = PolicyStore(dir)
        store.initialize()
        assertFalse(store.adSettings().enabled)
        assertTrue(store.setAdEnabled(true))
        assertTrue(store.setAdLists(
            allowDomains = listOf(" Keep.Example.com ", "keep.example.com", "  "),
            blockDomains = listOf("ADS.Example.com", "ads2.example.com"),
        ))
        val ads = store.adSettings()
        assertTrue(ads.enabled)
        assertEquals(listOf("keep.example.com"), ads.allowDomains)
        assertEquals(listOf("ads.example.com", "ads2.example.com"), ads.blockDomains)

        assertTrue(store.setPersonalRules("p_a", listOf(rule("r1", "a.example"))))
        assertTrue(store.setAppPolicy("p_b", "com.app", "DIRECT"))
        assertTrue(store.clearProfile("p_a"))
        assertTrue(store.policyFor("p_a").personalRules.isEmpty())
        assertEquals(mapOf("com.app" to "DIRECT"), store.policyFor("p_b").appPolicies)
        // Clearing a profile keeps global ad preferences.
        assertTrue(store.adSettings().enabled)
        assertEquals(listOf("ads.example.com", "ads2.example.com"), store.adSettings().blockDomains)

        // Persisted global settings survive reload.
        val reloaded = PolicyStore(dir)
        reloaded.initialize()
        assertTrue(reloaded.adSettings().enabled)
        assertEquals(ads, reloaded.adSettings())
        assertEquals(mapOf("com.app" to "DIRECT"), reloaded.policyFor("p_b").appPolicies)
    }

    @Test
    fun malformedFileFallsBackToEmptyAndIsRepairedOnNextWrite() = runBlocking {
        val dir = tempDir()
        val policyDir = File(dir, "policy").apply { mkdirs() }
        File(policyDir, "policy.json").writeText("{not valid json")
        val store = PolicyStore(dir)
        store.initialize()
        assertEquals(PolicyState(), store.state.value)
        assertTrue(store.setAdEnabled(true))
        val reloaded = PolicyStore(dir)
        reloaded.initialize()
        assertTrue(reloaded.adSettings().enabled)
    }

    @Test
    fun connectionDestinationParsingAndRulePrefill() {
        assertEquals("example.com", hostFromDestination("example.com:443"))
        assertEquals("sub.example.com", hostFromDestination("sub.example.com:8443"))
        assertEquals("1.2.3.4", hostFromDestination("1.2.3.4:80"))
        assertEquals("2001:db8::1", hostFromDestination("[2001:db8::1]:443"))
        assertEquals("2001:db8::1", hostFromDestination("2001:db8::1"))
        assertEquals("Example.org", hostFromDestination("https://Example.org:8443/a?b=1"))
        assertNull(hostFromDestination("未知"))
        assertNull(hostFromDestination(""))
        assertNull(hostFromDestination("not a host"))

        // Default prefill stays exact: never widened to a suffix or a whole site.
        assertEquals(RuleDraft(RuleTypes.DOMAIN, "www.example.com"), ruleDraftForDestination("www.example.com:443"))
        assertEquals(RuleDraft(RuleTypes.IP_CIDR, "1.2.3.4/32"), ruleDraftForDestination("1.2.3.4:443"))
        assertEquals(RuleDraft(RuleTypes.IP_CIDR, "2001:db8::1/128"), ruleDraftForDestination("[2001:db8::1]:443"))
        assertNull(ruleDraftForDestination("未知"))
        assertNull(ruleDraftForDestination("198.18.1.2:443"))
        assertNull(ruleDraftForDestination("198.19.255.255"))
        assertEquals(RuleDraft(RuleTypes.IP_CIDR, "198.20.0.1/32"), ruleDraftForDestination("198.20.0.1"))
    }

    @Test
    fun ruleValueNormalizationAndValidation() {
        assertEquals("example.com", normalizeRuleValue(RuleTypes.DOMAIN, " Example.COM. "))
        assertEquals("example.com", normalizeRuleValue(RuleTypes.DOMAIN_SUFFIX, "*.Example.com"))
        assertNull(normalizeRuleValue(RuleTypes.DOMAIN, "https://example.com/x"))
        assertNull(normalizeRuleValue(RuleTypes.DOMAIN, "localhost"))
        assertNull(normalizeRuleValue(RuleTypes.DOMAIN, "bad domain"))
        assertEquals("doubleclick", normalizeRuleValue(RuleTypes.DOMAIN_KEYWORD, " DoubleClick "))
        assertNull(normalizeRuleValue(RuleTypes.DOMAIN_KEYWORD, "two words"))
        assertEquals("1.2.3.4/32", normalizeRuleValue(RuleTypes.IP_CIDR, "1.2.3.4"))
        assertEquals("10.0.0.0/8", normalizeRuleValue(RuleTypes.IP_CIDR, "10.0.0.5/8"))
        assertEquals("2001:db8:0:0:0:0:0:1/128", normalizeRuleValue(RuleTypes.IP_CIDR, "2001:db8::1"))
        assertNull(normalizeRuleValue(RuleTypes.IP_CIDR, "999.1.1.1"))
        assertNull(normalizeRuleValue(RuleTypes.IP_CIDR, "10.0.0.0/33"))
        assertNull(normalizeRuleValue(RuleTypes.DOMAIN, "  "))
    }

    @Test
    fun connectionOutboundKindUsesActualTags() {
        val config = WispConfig(nodes = listOf(Node(id = "n1", name = "A")))
        fun conn(outbound: String, chain: List<String> = emptyList()) = ConnectionUi(
            id = "1", destination = "example.com:443", network = "tcp", protocol = "tls",
            rule = "rule", outbound = outbound, chain = chain, upload = 0, download = 0, createdAtMs = 0,
        )
        assertEquals(1, outboundKind(config, conn("n1")))
        assertEquals(2, outboundKind(config, conn("direct")))
        assertEquals(3, outboundKind(config, conn("reject")))
        assertEquals(2, outboundKind(config, conn("n1", listOf("direct"))))
        assertEquals(3, outboundKind(config, conn("n1", listOf("reject"))))
        assertEquals("直连", resolveOutboundName(config, conn("n1", listOf("DIRECT"))))
        assertEquals("拒绝", resolveOutboundName(config, conn("n1", listOf("reject"))))
        assertEquals(1, outboundKind(config, conn("group", listOf("n1"))))
    }

    @Test
    fun unreportedExitIsNotFilteredAsAProxyOrInferredFromGroupName() {
        val config = WispConfig(nodes = listOf(Node(id = "n1", name = "A")))
        val missing = ConnectionUi("1", "test", "tcp", "tls", "未知", "", emptyList(), 0, 0, 0)
        for (event in listOf(missing, missing.copy(outbound = "group"), missing.copy(chain = listOf("removed")))) {
            assertEquals(0, outboundKind(config, event))
            assertEquals("未知", resolveOutboundName(config, event))
        }
        assertEquals("未知", resolveOutboundName(null, missing.copy(outbound = "g")))
    }

    @Test
    fun appEntriesKeepPackageAndLabel() {
        val entry = AppEntry("com.example.app", "示例应用", null)
        assertEquals("com.example.app", entry.packageName)
        // Existing WispConfig model remains usable for UI helpers (sanity guard).
        assertEquals("", WispConfig().id)
    }
}
