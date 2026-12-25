package com.wisp.core

import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.APP_FOLLOW
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.AuditFixAction
import com.wisp.core.policy.AuditIssueKind
import com.wisp.core.policy.IpPrefix
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyAuditor
import com.wisp.core.policy.PolicyCondition
import com.wisp.core.policy.PolicyEngine
import com.wisp.core.policy.PolicyLayer
import com.wisp.core.policy.PolicyQuery
import com.wisp.core.policy.PolicyQueryInput
import com.wisp.core.policy.PolicyScope
import com.wisp.core.policy.PolicyTarget
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.Scheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PolicyV080Test {
    private val configA = WispConfig(
        id = "p_a",
        name = "订阅 A",
        nodes = listOf(
            Node(id = "n_hk", name = "香港 01", type = "ss", server = "1.1.1.1", port = 443),
            Node(id = "n_jp", name = "日本 02", type = "ss", server = "2.2.2.2", port = 443),
        ),
        groups = listOf(
            Group(id = "g_default", name = "默认代理", type = GroupType.SELECT, members = listOf("n_hk", "n_jp")),
        ),
        defaultProxy = "g_default",
    )

    private val configB = WispConfig(
        id = "p_b",
        name = "单节点 B",
        nodes = listOf(
            Node(id = "n_sg", name = "新加坡", type = "ss", server = "3.3.3.3", port = 443),
        ),
        groups = listOf(
            Group(id = "g_b", name = "Proxy", type = GroupType.SELECT, members = listOf("n_sg")),
        ),
        defaultProxy = "g_b",
    )

    @Test
    fun twoTierPolicyAppliesGlobalAcrossProfilesAndRespectsProfileOverride() {
        val global = ProfilePolicy(
            personalRules = listOf(
                PersonalRule("g1", RuleTypes.DOMAIN_SUFFIX, "shared.example", Targets.DIRECT),
                // Invalid node binding in global tier must be ignored defensively.
                PersonalRule("g_bad", RuleTypes.DOMAIN, "bad.example", PolicyTargets.node("n_hk")),
            ),
            appPolicies = mapOf(
                "com.netease.uuremote" to Targets.DIRECT,
                "com.demo.chat" to PolicyTargets.PROXY,
            ),
        )
        val profileA = ProfilePolicy(
            personalRules = listOf(
                PersonalRule("p1", RuleTypes.DOMAIN, "sub.shared.example", PolicyTargets.node("n_jp")),
            ),
            appPolicies = mapOf(
                // Profile A explicitly cancels global override for com.demo.chat.
                "com.demo.chat" to APP_FOLLOW,
            ),
        )

        // Profile A: profile override wins over global, APP_FOLLOW cancels global com.demo.chat, UU remains DIRECT.
        val effA = PolicyEngine.build(configA, Scheme.SMART, profileA, AdSettings(), globalPolicy = global)
        val personalEntriesA = effA.entries.filter { it.layer == PolicyLayer.PERSONAL }
        assertEquals(2, personalEntriesA.size) // g_bad skipped
        assertEquals(PolicyScope.PROFILE, personalEntriesA[0].scope)
        assertEquals(PolicyScope.GLOBAL, personalEntriesA[1].scope)

        val appEntriesA = effA.entries.filter { it.layer == PolicyLayer.APP }
        assertEquals(1, appEntriesA.size)
        val appCondA = appEntriesA.single().condition as PolicyCondition.AppPackage
        assertEquals("com.netease.uuremote", appCondA.packageName)
        assertEquals(PolicyScope.GLOBAL, appEntriesA.single().scope)

        // Query on Profile A: sub.shared.example hits profile rule (n_jp); other.shared.example hits global rule (DIRECT).
        val qSubA = PolicyQuery.evaluate(
            configA, ProxyMode.RULE, Scheme.SMART, profileA, AdSettings(), EffectiveSettings(),
            PolicyQueryInput("sub.shared.example"), globalPolicy = global,
        )
        assertEquals("日本 02", qSubA.targetLabel)

        val qOtherA = PolicyQuery.evaluate(
            configA, ProxyMode.RULE, Scheme.SMART, profileA, AdSettings(), EffectiveSettings(),
            PolicyQueryInput("other.shared.example"), globalPolicy = global,
        )
        assertEquals("直连", qOtherA.targetLabel)

        // Profile B (completely separate profile with empty local policy): inherits both global rules and both global app policies.
        val effB = PolicyEngine.build(configB, Scheme.SMART, ProfilePolicy(), AdSettings(), globalPolicy = global)
        assertTrue(effB.entries.any { it.layer == PolicyLayer.APP && (it.condition as PolicyCondition.AppPackage).packageName == "com.netease.uuremote" && it.target == PolicyTarget.DIRECT })
        assertTrue(effB.entries.any { it.layer == PolicyLayer.APP && (it.condition as PolicyCondition.AppPackage).packageName == "com.demo.chat" && it.target == PolicyTarget.PROXY })

        // Compiler compiles cleanly with globalPolicy forwarded.
        val compiled = Compiler.compile(
            config = configB,
            mode = ProxyMode.RULE,
            settings = EffectiveSettings(appRoutingSupported = true),
            scheme = Scheme.SMART,
            policy = ProfilePolicy(),
            adSettings = AdSettings(),
            globalPolicy = global,
        )
        assertNotNull(compiled.appliedPolicy)
        assertTrue(compiled.configJson.contains("shared.example"))
        assertTrue(compiled.configJson.contains("com.netease.uuremote"))
    }

    @Test
    fun ipPrefixSubsumptionHandlesV4AndV6() {
        val slash16 = IpPrefix.parse("10.20.0.0/16")!!
        val slash24 = IpPrefix.parse("10.20.3.0/24")!!
        val other = IpPrefix.parse("10.21.3.0/24")!!
        assertTrue(slash16.subsumes(slash24))
        assertFalse(slash24.subsumes(slash16))
        assertFalse(slash16.subsumes(other))

        val v6Broad = IpPrefix.parse("2001:db8::/32")!!
        val v6Narrow = IpPrefix.parse("2001:db8:abcd::/48")!!
        assertTrue(v6Broad.subsumes(v6Narrow))
        assertFalse(v6Narrow.subsumes(v6Broad))
        assertFalse(slash16.subsumes(v6Narrow))
    }

    @Test
    fun auditorIsSilentWhenHealthy() {
        val global = ProfilePolicy(
            personalRules = listOf(
                PersonalRule("g1", RuleTypes.DOMAIN, "api.example.com", Targets.DIRECT),
                PersonalRule("g2", RuleTypes.DOMAIN_SUFFIX, "example.com", PolicyTargets.PROXY),
            ),
            appPolicies = mapOf("com.app.one" to Targets.DIRECT),
        )
        val profile = ProfilePolicy(
            personalRules = listOf(
                PersonalRule("p1", RuleTypes.DOMAIN, "special.org", PolicyTargets.node("n_hk")),
            ),
            appPolicies = mapOf("com.app.two" to PolicyTargets.group("g_default")),
        )
        val issues = PolicyAuditor.audit(configA, profile, global)
        assertTrue(issues.isEmpty())
        assertNull(PolicyAuditor.summaryText(issues))
    }

    @Test
    fun auditorDetectsInvalidTargetsDuplicatesShadowedRulesAndRedundantApps() {
        val global = ProfilePolicy(
            personalRules = listOf(
                // Broad suffix BEFORE specific subdomain -> shadows g_sub (different target => MOVE_ABOVE)
                PersonalRule("g_broad", RuleTypes.DOMAIN_SUFFIX, "example.com", PolicyTargets.PROXY),
                PersonalRule("g_sub", RuleTypes.DOMAIN, "api.example.com", Targets.DIRECT),
                // Exact duplicate in same scope -> DELETE_RULE
                PersonalRule("g_dup", RuleTypes.DOMAIN_SUFFIX, "example.com", Targets.DIRECT),
                // CIDR subsumption with same target -> DELETE_RULE
                PersonalRule("g_cidr_broad", RuleTypes.IP_CIDR, "192.168.0.0/16", Targets.DIRECT),
                PersonalRule("g_cidr_narrow", RuleTypes.IP_CIDR, "192.168.1.0/24", Targets.DIRECT),
                // Shared rule also duplicated identically in profile below
                PersonalRule("g_shared", RuleTypes.DOMAIN, "dup-cross.org", Targets.DIRECT),
            ),
            appPolicies = mapOf("com.app.same" to Targets.DIRECT),
        )
        val profile = ProfilePolicy(
            personalRules = listOf(
                // Vanished node target -> INVALID_TARGET + REPOINT_DEFAULT_PROXY
                PersonalRule("p_dead", RuleTypes.DOMAIN, "dead.example", PolicyTargets.node("n_vanished")),
                // Redundant copy of global g_shared -> DUPLICATE_RULE on PROFILE + DELETE_RULE
                PersonalRule("p_dup_cross", RuleTypes.DOMAIN, "dup-cross.org", Targets.DIRECT),
            ),
            appPolicies = mapOf(
                "com.app.dead" to PolicyTargets.group("g_vanished"),
                "com.app.same" to Targets.DIRECT,
                "com.app.redundant_follow" to APP_FOLLOW,
            ),
        )

        val issues = PolicyAuditor.audit(configA, profile, global)
        assertNotNull(PolicyAuditor.summaryText(issues))

        val deadRule = issues.single { it.ruleId == "p_dead" }
        assertEquals(AuditIssueKind.INVALID_TARGET, deadRule.kind)
        assertEquals(AuditFixAction.REPOINT_DEFAULT_PROXY, deadRule.fixAction)

        val deadApp = issues.single { it.packageName == "com.app.dead" }
        assertEquals(AuditIssueKind.INVALID_TARGET, deadApp.kind)
        assertEquals(AuditFixAction.REPOINT_DEFAULT_PROXY, deadApp.fixAction)

        val sameApp = issues.single { it.packageName == "com.app.same" }
        assertEquals(AuditIssueKind.REDUNDANT_APP_POLICY, sameApp.kind)
        assertEquals(AuditFixAction.REMOVE_PROFILE_APP, sameApp.fixAction)

        val redundantFollow = issues.single { it.packageName == "com.app.redundant_follow" }
        assertEquals(AuditIssueKind.REDUNDANT_APP_POLICY, redundantFollow.kind)
        assertEquals(AuditFixAction.REMOVE_PROFILE_APP, redundantFollow.fixAction)

        val shadowed = issues.single { it.ruleId == "g_sub" }
        assertEquals(AuditIssueKind.SHADOWED_RULE, shadowed.kind)
        assertEquals(AuditFixAction.MOVE_ABOVE, shadowed.fixAction)
        assertEquals("g_broad", shadowed.relatedRuleId)

        val dupSame = issues.single { it.ruleId == "g_dup" }
        assertEquals(AuditIssueKind.DUPLICATE_RULE, dupSame.kind)
        assertEquals(AuditFixAction.DELETE_RULE, dupSame.fixAction)

        val cidrShadow = issues.single { it.ruleId == "g_cidr_narrow" }
        assertEquals(AuditIssueKind.SHADOWED_RULE, cidrShadow.kind)
        assertEquals(AuditFixAction.DELETE_RULE, cidrShadow.fixAction)

        val crossDup = issues.single { it.ruleId == "p_dup_cross" }
        assertEquals(AuditIssueKind.DUPLICATE_RULE, crossDup.kind)
        assertEquals(PolicyScope.PROFILE, crossDup.scope)
        assertEquals(AuditFixAction.DELETE_RULE, crossDup.fixAction)
    }

    @Test
    fun cleanupMustNotMoveAnExceptionBehindAnInterveningRoute() {
        val direct = PersonalRule("local", RuleTypes.DOMAIN, "api.example.org", Targets.DIRECT)
        val broad = PersonalRule("broad", RuleTypes.DOMAIN_SUFFIX, "example.org", PolicyTargets.PROXY)
        val global = ProfilePolicy(personalRules = listOf(direct.copy(id = "shared")))
        val profile = ProfilePolicy(personalRules = listOf(direct, broad))
        fun result(p: ProfilePolicy) = PolicyQuery.evaluate(
            configA, ProxyMode.RULE, Scheme.SMART, p, AdSettings(), EffectiveSettings(),
            PolicyQueryInput("api.example.org"), globalPolicy = global,
        ).target
        assertEquals(PolicyTarget.DIRECT, result(profile))
        assertEquals(PolicyTarget.PROXY, result(ProfilePolicy(personalRules = listOf(broad))))
        val issues = PolicyAuditor.audit(configA, profile, global)
        assertFalse(issues.any { it.ruleId == direct.id && it.fixAction == AuditFixAction.DELETE_RULE })
    }

    @Test
    fun aGlobalRuleIgnoredByTheEngineCannotShadowValidRules() {
        val illegal = PersonalRule("bad", RuleTypes.DOMAIN_SUFFIX, "example.org", PolicyTargets.node("n_hk"))
        val valid = PersonalRule("ok", RuleTypes.DOMAIN, "api.example.org", Targets.DIRECT)
        val global = ProfilePolicy(personalRules = listOf(illegal, valid))
        assertFalse(PolicyAuditor.audit(configA, ProfilePolicy(), global).any { it.ruleId == valid.id })
    }

    @Test
    fun conflictingInterveningNetworksProtectNarrowProfileExceptions() {
        val narrow = PersonalRule("local", RuleTypes.IP_CIDR, "192.0.2.0/24", Targets.DIRECT)
        val shared = narrow.copy(id = "shared")
        val other = PersonalRule("other", RuleTypes.IP_CIDR, "192.0.2.128/25", PolicyTargets.PROXY)
        fun canDelete(middle: PersonalRule) = PolicyAuditor.audit(
            configA, ProfilePolicy(personalRules = listOf(narrow)), ProfilePolicy(personalRules = listOf(middle, shared)),
        ).any { it.ruleId == narrow.id && it.fixAction == AuditFixAction.DELETE_RULE }
        assertFalse(canDelete(other))
        assertTrue(canDelete(other.copy(value = "198.51.100.0/24")))
    }
}
