package com.wisp.desktop

import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.parse.ProfileParser
import com.wisp.core.policy.CompositeRuleHelper
import com.wisp.core.policy.CustomGroupResolution
import com.wisp.core.policy.LogicalMode
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyEngine
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.ProxyChainDef
import com.wisp.core.policy.ProxyChainResolver
import com.wisp.core.policy.RuleConditionGroup
import com.wisp.core.policy.RulePredicate
import com.wisp.core.policy.RulePredicateKind
import com.wisp.core.policy.Scheme
import com.wisp.desktop.data.DesktopProfileMeta
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.ui.screens.chainHop
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopWave2ExpertTest {
    @Test
    fun expertModeDefaultsOffAndPreservesRoundTrip() {
        val defaults = DesktopSettings()
        assertFalse(defaults.expertMode)
        val expert = defaults.copy(expertMode = true)
        assertTrue(expert.expertMode)
    }

    @Test
    fun crossProfileProxyChainResolvesExitNodeFromSecondaryProfile() {
        val p1 = ProfileParser.parse("trojan://secret1@relay.example.org:443#HK-Relay", "p_wave2_1", "RelaySub", "2026-12-30T00:00:00Z").config!!
        val p2 = ProfileParser.parse("trojan://secret2@exit.example.org:443#US-Home", "p_wave2_2", "ExitSub", "2026-12-30T00:00:00Z").config!!
        val meta1 = DesktopProfileMeta(id = "p_wave2_1", name = "RelaySub")
        val meta2 = DesktopProfileMeta(id = "p_wave2_2", name = "ExitSub")

        val chain = ProxyChainDef(
            id = "pc_cross",
            name = "HK -> US",
            front = chainHop(meta1, p1.nodes.single()),
            exit = chainHop(meta2, p2.nodes.single()),
        )
        val res = ProxyChainResolver.resolve(
            hostProfileId = "p_wave2_1",
            hostConfig = p1,
            chains = listOf(chain),
            customGroups = CustomGroupResolution(),
            sourceConfigs = mapOf("p_wave2_1" to p1, "p_wave2_2" to p2),
        )
        assertEquals(1, res.chains.size)
        val injected = ProxyChainResolver.injectOutbounds(p1, res)
        assertTrue(injected.nodes.any { it.server == "exit.example.org" && it.detour != null })
    }

    @Test
    fun compositeRuleValidatesAndCompilesIntoSingBoxRoute() {
        val cfg = ProfileParser.parse("trojan://secret1@relay.example.org:443#HK", "p_wave2_1", "Main", "2026-12-30T00:00:00Z").config!!
        val group = RuleConditionGroup(
            mode = LogicalMode.AND,
            predicates = listOf(
                RulePredicate(RulePredicateKind.DOMAIN_SUFFIX, "corp.example.com"),
                RulePredicate(RulePredicateKind.PORT, "443"),
            ),
        )
        assertEquals(null, CompositeRuleHelper.validate(group))
        val rule = PersonalRule(
            id = "cr_1",
            type = RuleTypes.COMPOSITE,
            value = CompositeRuleHelper.summarize(group),
            target = Targets.DIRECT,
            name = "Corp HTTPS Direct",
            composite = group,
        )
        val compiled = Compiler.compile(
            config = cfg,
            mode = ProxyMode.RULE,
            settings = EffectiveSettings(appRoutingSupported = true),
            scheme = Scheme.SMART,
            globalPolicy = ProfilePolicy(personalRules = listOf(rule)),
        )
        val root = Json.parseToJsonElement(compiled.configJson).jsonObject
        val routeRules = root["route"]!!.jsonObject["rules"]!!.jsonArray
        assertTrue(
            routeRules.any { r ->
                val obj = r.jsonObject
                val text = obj.toString()
                obj["outbound"]?.jsonPrimitive?.content == "direct" &&
                    text.contains("corp.example.com") &&
                    text.contains("443")
            },
        )
    }
}
