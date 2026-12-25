package com.wisp.app

import com.wisp.app.data.CustomRuleSetService
import com.wisp.app.data.PolicyState
import com.wisp.app.data.PolicyStore
import com.wisp.app.feature.connections.HitLayer
import com.wisp.app.feature.connections.translateRuleReason
import com.wisp.app.service.ConnectionUi
import com.wisp.app.service.policy.PolicyTransactionCoordinator
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.APP_FOLLOW
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.AttachedNodeRef
import com.wisp.core.policy.AttachedNodeResolver
import com.wisp.core.policy.CustomRuleSet
import com.wisp.core.policy.MissingTargetResolution
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyImportDecisions
import com.wisp.core.policy.PolicyImportMode
import com.wisp.core.policy.PolicyTransfer
import com.wisp.core.policy.PolicyAuditor
import com.wisp.core.policy.PolicyEngine
import com.wisp.core.policy.PolicyScope
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.Scheme
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit coverage for v0.8.0 two-tier policy store, transactional coordinator and rule-hit scopes. */
class PolicyTransactionTest {
    private val configA = WispConfig(
        id = "p_a",
        name = "单节点配置",
        nodes = listOf(Node(id = "n_a", name = "日本 01")),
        groups = listOf(Group(id = "g_a", name = "默认代理", type = GroupType.SELECT, members = listOf("n_a"))),
        defaultProxy = "g_a",
    )

    private val configB = WispConfig(
        id = "p_b",
        name = "主力订阅",
        nodes = listOf(
            Node(id = "n_hk", name = "香港 01"),
            Node(id = "n_jp", name = "日本 02"),
        ),
        groups = listOf(Group(id = "g_b", name = "默认代理", type = GroupType.SELECT, members = listOf("n_hk", "n_jp"))),
        defaultProxy = "g_b",
    )

    private class FakeHost(
        val configs: MutableMap<String, WispConfig>,
        var ctx: PolicyTransactionCoordinator.ActiveContext? = PolicyTransactionCoordinator.ActiveContext(1L, "p_a", true),
        var mode: String = "ok", // ok | fail_before | fail_after
    ) : PolicyTransactionCoordinator.Host {
        var gen = 0
        var applyCount = 0
        var appliedProfile: String? = null
        var appAvailable = true
        var beforeCommit: suspend () -> Unit = {}

        override fun activeContext(): PolicyTransactionCoordinator.ActiveContext? = ctx
        override fun canAssignApp(packageName: String): Boolean = appAvailable
        override fun isCurrent(profileId: String): Boolean = ctx?.profileId == profileId
        override suspend fun loadConfig(profileId: String): WispConfig? = configs[profileId]
        override suspend fun resolveAttached(profileId: String, refs: List<AttachedNodeRef>) =
            AttachedNodeResolver.resolve(profileId, refs, configs)
        override suspend fun applyCandidate(
            epoch: Long,
            profileId: String,
            affectedPackages: Set<String>,
            candidateState: PolicyState,
            commit: suspend () -> Unit,
        ): Int? {
            applyCount++
            appliedProfile = profileId
            if (mode == "fail_before") return null
            beforeCommit()
            commit()
            if (mode == "fail_after") return null
            return ++gen
        }

        override fun log(message: String, isWarning: Boolean) = Unit
    }

    @Test
    fun policyStoreLoadsLegacyV070JsonWithoutGlobalField() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("wisp-policy-legacy").toFile()
        try {
            val policyDir = File(dir, "policy").apply { mkdirs() }
            File(policyDir, "policy.json").writeText(
                """{"profiles":{"p_a":{"appPolicies":{"com.uu":"DIRECT"}}},"adSettings":{"enabled":true}}""",
            )
            val store = PolicyStore(dir).apply { initialize() }
            assertEquals(ProfilePolicy(), store.globalPolicy())
            assertEquals(Targets.DIRECT to PolicyScope.PROFILE, store.current().effectiveAppPolicy("p_a", "com.uu"))
            assertEquals(null to null, store.current().effectiveAppPolicy("p_b", "com.uu"))
            assertTrue(store.adSettings().enabled)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun globalAppPolicyCarriesAcrossProfilesAndProfileCanOverrideOrPromote() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("wisp-policy-v080-app").toFile()
        try {
            val store = PolicyStore(dir).apply { initialize() }
            val host = FakeHost(mutableMapOf("p_a" to configA, "p_b" to configB))
            val coord = PolicyTransactionCoordinator(store, host, this)

            // 1. Set UU Remote DIRECT in GLOBAL on Profile A -> effective on BOTH Profile A and Profile B!
            val r1 = coord.setAppPolicy("p_a", "com.netease.uuremote", Targets.DIRECT, PolicyScope.GLOBAL, configA)
            assertTrue(r1.ok && r1.appliedLive && r1.appliedGeneration == 1)
            assertEquals(Targets.DIRECT to PolicyScope.GLOBAL, store.current().effectiveAppPolicy("p_a", "com.netease.uuremote"))
            assertEquals(Targets.DIRECT to PolicyScope.GLOBAL, store.current().effectiveAppPolicy("p_b", "com.netease.uuremote"))

            // 2. Switching active profile to B and overriding UU Remote with node n_hk auto-narrows to PROFILE.
            host.ctx = PolicyTransactionCoordinator.ActiveContext(2L, "p_b", true)
            val r2 = coord.setAppPolicy("p_b", "com.netease.uuremote", PolicyTargets.node("n_hk"), PolicyScope.GLOBAL, configB)
            assertTrue(r2.ok)
            assertEquals(PolicyTargets.node("n_hk") to PolicyScope.PROFILE, store.current().effectiveAppPolicy("p_b", "com.netease.uuremote"))
            assertEquals(Targets.DIRECT to PolicyScope.GLOBAL, store.current().effectiveAppPolicy("p_a", "com.netease.uuremote"))

            // 3. Cannot promote a node-bound policy to GLOBAL.
            assertFalse(coord.promoteAppPolicyToGlobal("p_b", "com.netease.uuremote").ok)

            // 4. Setting a profile-only abstract policy then promoting it moves it cleanly to GLOBAL.
            val r3 = coord.setAppPolicy("p_b", "com.chat.app", PolicyTargets.PROXY, PolicyScope.PROFILE, configB)
            assertTrue(r3.ok)
            assertEquals(PolicyTargets.PROXY to PolicyScope.PROFILE, store.current().effectiveAppPolicy("p_b", "com.chat.app"))
            assertEquals(null to null, store.current().effectiveAppPolicy("p_a", "com.chat.app"))

            val promoted = coord.promoteAppPolicyToGlobal("p_b", "com.chat.app")
            assertTrue(promoted.ok)
            assertEquals(PolicyTargets.PROXY to PolicyScope.GLOBAL, store.current().effectiveAppPolicy("p_a", "com.chat.app"))
            assertEquals(PolicyTargets.PROXY to PolicyScope.GLOBAL, store.current().effectiveAppPolicy("p_b", "com.chat.app"))
            assertFalse("com.chat.app" in store.policyFor("p_b").appPolicies)

            // 5. Explicit PROFILE follow cancels GLOBAL on Profile B without affecting Profile A.
            val rFollow = coord.setAppPolicy("p_b", "com.chat.app", null, PolicyScope.PROFILE, configB)
            assertTrue(rFollow.ok)
            assertEquals(null to PolicyScope.PROFILE, store.current().effectiveAppPolicy("p_b", "com.chat.app"))
            assertEquals(APP_FOLLOW, store.policyFor("p_b").appPolicies["com.chat.app"])
            assertEquals(PolicyTargets.PROXY to PolicyScope.GLOBAL, store.current().effectiveAppPolicy("p_a", "com.chat.app"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun batchRuleCommitAuditFixesAdSettingsAndRollbackWorkTransactionally() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("wisp-policy-v080-rules").toFile()
        try {
            val store = PolicyStore(dir).apply { initialize() }
            val host = FakeHost(mutableMapOf("p_b" to configB), PolicyTransactionCoordinator.ActiveContext(1L, "p_b", true))
            val coord = PolicyTransactionCoordinator(store, host, this)

            // Batch commit in a single reload: creates shadowed, duplicate and dead-target rules.
            val gRules = listOf(
                PersonalRule("g_broad", RuleTypes.DOMAIN_SUFFIX, "example.com", PolicyTargets.PROXY),
                PersonalRule("g_sub", RuleTypes.DOMAIN, "api.example.com", Targets.DIRECT),
                PersonalRule("g_dup", RuleTypes.DOMAIN_SUFFIX, "example.com", Targets.DIRECT),
            )
            val pRules = listOf(
                PersonalRule("p_dead", RuleTypes.DOMAIN, "old.test", PolicyTargets.node("n_deleted")),
            )
            // Validation rejects invalid node on normal commitRuleLists -> seed dead rule directly in store to simulate post-sub-update state.
            assertFalse(coord.commitRuleLists("p_b", gRules, pRules).ok)
            assertEquals(0, host.applyCount)

            assertTrue(coord.commitRuleLists("p_b", gRules, emptyList()).ok)
            assertEquals(1, host.applyCount)
            assertTrue(store.upsertPersonalRule("p_b", pRules.single()))

            // Auditor finds all 3 defects and applyAuditFix repairs each one cleanly.
            var issues = PolicyAuditor.audit(configB, store.policyFor("p_b"), store.globalPolicy())
            assertEquals(3, issues.size)

            for (i in 0 until 5) {
                val next = PolicyAuditor.audit(configB, store.policyFor("p_b"), store.globalPolicy()).firstOrNull { it.fixAction != null } ?: break
                val res = coord.applyAuditFix("p_b", next)
                assertTrue("Fix failed for ${next.id}: ${res.message}", res.ok)
            }
            issues = PolicyAuditor.audit(configB, store.policyFor("p_b"), store.globalPolicy())
            assertTrue("Expected zero remaining issues, got $issues", issues.isEmpty())
            assertEquals(listOf("g_sub", "g_broad"), store.globalPolicy().personalRules.map { it.id })
            assertEquals(PolicyTargets.PROXY, store.policyFor("p_b").personalRules.single().target)

            // Kernel rejection after commit rolls back state cleanly.
            host.mode = "fail_after"
            val failedToggle = coord.togglePersonalRule("p_b", PolicyScope.GLOBAL, "g_sub")
            assertFalse(failedToggle.ok)
            assertTrue(store.globalPolicy().personalRules.first { it.id == "g_sub" }.enabled)

            // Live ad-settings update triggers single reload; offline persists without reloading.
            host.mode = "ok"
            val beforeAd = host.applyCount
            assertTrue(coord.updateAdSettings("p_b") { it.copy(enabled = true, blockDomains = listOf("ads.test")) }.ok)
            assertEquals(beforeAd + 1, host.applyCount)
            assertTrue(store.adSettings().enabled)

            host.ctx = null
            assertTrue(coord.updateAdSettings("p_b") { it.copy(enabled = false) }.ok)
            assertEquals(beforeAd + 1, host.applyCount)
            assertFalse(store.adSettings().enabled)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun translateRuleReasonDistinguishesGlobalAndProfileRules() {
        val global = ProfilePolicy(
            personalRules = listOf(PersonalRule("g1", RuleTypes.DOMAIN_SUFFIX, "global.dev", Targets.DIRECT)),
            appPolicies = mapOf("com.global.app" to Targets.DIRECT),
        )
        val profile = ProfilePolicy(
            personalRules = listOf(PersonalRule("p1", RuleTypes.DOMAIN, "local.dev", PolicyTargets.node("n_hk"))),
            appPolicies = mapOf("com.local.app" to PolicyTargets.node("n_hk")),
        )
        val eff = PolicyEngine.build(configB, Scheme.SMART, profile, AdSettings(), globalPolicy = global)

        fun conn(rule: String) = ConnectionUi(
            id = "c1", destination = "x:443", network = "tcp", protocol = "tls",
            rule = rule, outbound = "direct", chain = listOf("direct"),
            upload = 0, download = 0, createdAtMs = 1L,
        )

        val gRule = translateRuleReason(conn("domain_suffix=global.dev => direct"), configB, eff, ProxyMode.RULE)
        assertEquals(HitLayer.PERSONAL, gRule.layer)
        assertTrue(gRule.summary.startsWith("通用规则"))

        val pRule = translateRuleReason(conn("domain=local.dev => n_hk"), configB, eff, ProxyMode.RULE)
        assertEquals(HitLayer.PERSONAL, pRule.layer)
        assertTrue(pRule.summary.startsWith("个人规则"))

        val gApp = translateRuleReason(conn("package_name=com.global.app => direct"), configB, eff, ProxyMode.RULE)
        assertEquals(HitLayer.APP_POLICY, gApp.layer)
        assertEquals("通用应用分流", gApp.summary)

        val pApp = translateRuleReason(conn("package_name=com.local.app => n_hk"), configB, eff, ProxyMode.RULE)
        assertEquals(HitLayer.APP_POLICY, pApp.layer)
        assertEquals("应用分流", pApp.summary)
    }

    private fun checkEdit(block: suspend (PolicyStore, FakeHost, PolicyTransactionCoordinator) -> Unit) = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("wisp-edit").toFile()
        try {
            val store = PolicyStore(dir).apply { initialize() }
            val host = FakeHost(mutableMapOf("p_a" to configA, "p_b" to configB))
            block(store, host, PolicyTransactionCoordinator(store, host, this))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun staleRefreshCannotReenableOrRestoreDeletedRules() = checkEdit { store, host, coord ->
        val original = CustomRuleSet("list", "规则", "https://example.org/a.srs")
        assertTrue(coord.upsertCustomRuleSet("p_a", original).ok)
        val refreshed = original.copy(updatedAtMs = 5)
        assertTrue(coord.toggleCustomRuleSet(original.id).ok)
        assertFalse(coord.upsertCustomRuleSet("p_a", refreshed, original).ok)
        assertFalse(store.customRuleSets().single().enabled)
        val disabled = store.customRuleSets().single()
        assertTrue(coord.deleteCustomRuleSet(original.id).ok)
        assertFalse(coord.upsertCustomRuleSet("p_a", refreshed, disabled).ok)
        assertTrue(store.customRuleSets().isEmpty())
        assertEquals(2, host.applyCount)
    }

    @Test
    fun metadataRefreshDoesNotRestartVpnButRemovingGlobalScopeDoes() = checkEdit { store, host, coord ->
        val original = CustomRuleSet("list", "规则", "https://example.org/a.srs")
        assertTrue(coord.upsertCustomRuleSet("p_a", original).ok)
        val refreshed = original.copy(updatedAtMs = 5, lastError = "更新失败")
        assertTrue(coord.upsertCustomRuleSet("p_a", refreshed, original).ok)
        assertEquals(refreshed, store.customRuleSets().single())
        assertEquals(1, host.applyCount)
        assertTrue(coord.upsertCustomRuleSet("p_b", refreshed.copy(profileId = "p_b"), refreshed).appliedLive)
        assertEquals(2, host.applyCount)
    }

    @Test
    fun replacementCacheKeepsOldBytesThroughRollbackAndPrunesOnlyAfterCommit() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("wisp-rule-cache").toFile()
        try {
            val store = PolicyStore(dir).apply { initialize() }
            val host = FakeHost(mutableMapOf("p_a" to configA))
            var body: ByteArray? = "+.example.org".toByteArray()
            val cache = CustomRuleSetService(dir, fetchBytes = { body })
            val coord = PolicyTransactionCoordinator(store, host, this, ruleCache = cache)
            val rs = CustomRuleSet("list", "规则", "https://example.org/a.txt", "text", "domain")
            val old = (cache.fetchAndCache(rs) as CustomRuleSetService.FetchOutcome.Updated).updated
            assertTrue(coord.upsertCustomRuleSet("p_a", old).ok)
            body = "+.example.net".toByteArray()
            val next = (cache.fetchAndCache(old) as CustomRuleSetService.FetchOutcome.Updated).updated
            host.mode = "fail_after"
            assertFalse(coord.upsertCustomRuleSet("p_a", next, old).ok)
            assertEquals(old, store.customRuleSets().single())
            assertEquals("+.example.org", cache.readVerified(old)?.decodeToString())
            body = null
            assertTrue(cache.fetchAndCache(old.copy(url = "https://example.org/b.txt"), old) is CustomRuleSetService.FetchOutcome.Failed)
            assertTrue(cache.fetchAndCache(old.copy(behavior = "ipcidr"), old) is CustomRuleSetService.FetchOutcome.Failed)
            host.mode = "ok"
            assertTrue(coord.upsertCustomRuleSet("p_a", next, old).ok)
            assertNull(cache.readVerified(old))
            assertEquals("+.example.net", cache.readVerified(next)?.decodeToString())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun globalEditsFromAnotherProfileReloadOnlyTheRunningProfile() = checkEdit { store, host, coord ->
        assertTrue(coord.setAppPolicy("p_b", "chat", Targets.DIRECT, PolicyScope.PROFILE).ok)
        assertEquals(0, host.applyCount)
        val result = coord.setAppPolicy("p_b", "chat", Targets.DIRECT, PolicyScope.GLOBAL)
        assertTrue(result.ok && result.appliedLive)
        assertEquals("p_a", host.appliedProfile)
        assertEquals(Targets.DIRECT, store.current().effectiveAppPolicy("p_a", "chat").first)
        assertEquals(1, host.applyCount)
    }

    @Test
    fun sharedAdChangeMustNotPersistIfRunningProfileRejectsIt() = checkEdit { store, host, coord ->
        host.mode = "fail_after"
        assertFalse(coord.updateAdSettings("p_b") { it.copy(enabled = true) }.ok)
        assertFalse(store.adSettings().enabled)
        assertEquals("p_a", host.appliedProfile)
    }

    @Test
    fun appDisappearingDuringReloadDoesNotLeaveAnOverride() = checkEdit { store, host, coord ->
        host.beforeCommit = { host.appAvailable = false }
        val result = coord.setAppPolicy("p_a", "chat", Targets.DIRECT, PolicyScope.GLOBAL)
        assertFalse(result.ok)
        assertTrue(store.globalPolicy().appPolicies.isEmpty())
    }

    @Test
    fun staleCleanupDoesNotDeleteARuleThatIsNowNeeded() = checkEdit { store, host, coord ->
        val rule = PersonalRule("one", RuleTypes.DOMAIN, "example.org", Targets.DIRECT)
        val copy = rule.copy(id = "two")
        store.setPersonalRules("p_a", listOf(rule, copy))
        val issue = PolicyAuditor.audit(configA, store.policyFor("p_a"), store.globalPolicy()).single()
        store.setPersonalRules("p_a", listOf(copy))
        assertFalse(coord.applyAuditFix("p_a", issue).ok)
        assertEquals(listOf(copy), store.policyFor("p_a").personalRules)
        assertEquals(0, host.applyCount)
    }

    @Test
    fun aMissingNodeAfterRefreshDoesNotBlockDisablingTheBrokenRule() = checkEdit { store, _, coord ->
        val gone = PersonalRule("gone", RuleTypes.DOMAIN, "example.org", PolicyTargets.node("removed"))
        store.setPersonalRules("p_a", listOf(gone))
        val disabled = gone.copy(enabled = false)
        assertTrue(coord.commitRuleLists("p_a", emptyList(), listOf(disabled)).ok)
        assertEquals(listOf(disabled), store.policyFor("p_a").personalRules)
        assertFalse(coord.commitRuleLists("p_a", emptyList(), listOf(gone)).ok)
    }

    @Test
    fun repairAllOverFortyItemsHasOneCommitAndNoPartialStateOnFailure() = checkEdit { store, host, coord ->
        val broad = PersonalRule("broad", RuleTypes.DOMAIN_SUFFIX, "example.org", PolicyTargets.PROXY)
        val specific = PersonalRule("one", RuleTypes.DOMAIN, "api.example.org", Targets.DIRECT)
        val duplicates = List(43) { broad.copy(id = "dup$it") }
        store.setPersonalRules("p_a", listOf(broad, specific) + duplicates)
        store.setAppPolicy("p_a", "chat", PolicyTargets.node("removed"))
        val original = store.current()
        val issues = PolicyAuditor.audit(configA, original.policyFor("p_a"), original.global)
        assertEquals(45, issues.size)
        host.mode = "fail_after"
        assertFalse(coord.applyAllAuditFixes("p_a", issues).ok)
        assertEquals(original, store.current())
        assertEquals(1, host.applyCount)
        host.mode = "ok"
        assertTrue(coord.applyAllAuditFixes("p_a", issues).ok)
        assertEquals(2, host.applyCount)
        assertEquals(listOf(specific, broad), store.policyFor("p_a").personalRules)
        assertEquals(PolicyTargets.PROXY, store.policyFor("p_a").appPolicies["chat"])
        assertTrue(PolicyAuditor.audit(configA, store.policyFor("p_a"), store.globalPolicy()).isEmpty())
    }

    @Test
    fun outdatedBatchDoesNotOverwriteMoreRecentRules() = checkEdit { store, host, coord ->
        val rule = PersonalRule("one", RuleTypes.DOMAIN, "example.org", Targets.DIRECT)
        store.setPersonalRules("p_a", listOf(rule))
        val original = store.current()
        val more = listOf(rule, rule.copy(id = "two", value = "other.org"))
        store.setPersonalRules("p_a", more)
        assertFalse(coord.commitRuleLists("p_a", emptyList(), emptyList(), original).ok)
        assertEquals(more, store.policyFor("p_a").personalRules)
        assertEquals(0, host.applyCount)
    }

    @Test
    fun promotionKeepsTheEditedValuesInsteadOfThePersistedRule() = checkEdit { store, host, coord ->
        val previous = PersonalRule("one", RuleTypes.DOMAIN, "old.org", PolicyTargets.node("n_a"))
        store.setPersonalRules("p_a", listOf(previous))
        val edited = previous.copy(value = "new.org", target = Targets.DIRECT, enabled = false)
        assertTrue(coord.upsertPersonalRule("p_a", edited, PolicyScope.GLOBAL, PolicyScope.PROFILE, first = true).ok)
        assertEquals(listOf(edited), store.globalPolicy().personalRules)
        assertTrue(store.policyFor("p_a").personalRules.isEmpty())
        assertEquals(1, host.applyCount)
    }

    @Test
    fun cancelledGlobalOverrideIsSearchableButNotAnEffectiveRoute() {
        val state = PolicyState(
            global = ProfilePolicy(appPolicies = mapOf("chat" to Targets.DIRECT)),
            profiles = mapOf("p_a" to ProfilePolicy(appPolicies = mapOf("chat" to APP_FOLLOW))),
        )
        assertEquals(mapOf("chat" to APP_FOLLOW), state.managedAppPolicies("p_a"))
        assertTrue(state.effectiveAppPolicies("p_a").isEmpty())
        assertEquals(mapOf("chat" to Targets.DIRECT), state.managedAppPolicies("p_b"))
    }

    @Test
    fun batchRepairPreservesHealthyAttachedTargetsThroughEveryRecheck() = checkEdit { store, host, coord ->
        val ref = AttachedNodeRef("ref1", "p_b", "n_hk")
        val rule = PersonalRule("one", RuleTypes.DOMAIN, "sample.org", ref.policyTarget)
        store.setAttachedNodes("p_a", listOf(ref))
        store.setPersonalRules("p_a", listOf(rule, rule.copy(id = "dup")))
        store.setAppPolicy("p_a", "chat", ref.policyTarget)
        val resolved = host.resolveAttached("p_a", listOf(ref))
        val issues = PolicyAuditor.audit(configA, store.policyFor("p_a"), store.globalPolicy(), resolved)
        assertEquals(1, issues.size)
        assertTrue(coord.applyAllAuditFixes("p_a", issues).ok)
        assertEquals(listOf(rule), store.policyFor("p_a").personalRules)
        assertEquals(ref.policyTarget, store.policyFor("p_a").appPolicies["chat"])
        assertEquals(1, host.applyCount)
    }

    @Test
    fun staleAuditCannotRepointARestoredAttachedNode() = checkEdit { store, host, coord ->
        val ref = AttachedNodeRef("ref1", "p_b", "n_hk")
        store.setAttachedNodes("p_a", listOf(ref))
        store.setAppPolicy("p_a", "chat", ref.policyTarget)
        val issue = PolicyAuditor.audit(configA, store.policyFor("p_a"), store.globalPolicy()).single()
        assertFalse(coord.applyAuditFix("p_a", issue).ok)
        assertEquals(ref.policyTarget, store.policyFor("p_a").appPolicies["chat"])
        assertEquals(0, host.applyCount)
    }

    @Test
    fun batchEnableAcceptsOnlyLiveAttachedNodes() = checkEdit { store, host, coord ->
        val ref = AttachedNodeRef("ref1", "p_b", "n_hk")
        val rule = PersonalRule("one", RuleTypes.DOMAIN, "sample.org", ref.policyTarget)
        store.setAttachedNodes("p_a", listOf(ref))
        store.setPersonalRules("p_a", listOf(rule.copy(enabled = false)))
        assertTrue(coord.commitRuleLists("p_a", emptyList(), listOf(rule)).ok)
        host.configs.remove("p_b")
        assertTrue(coord.commitRuleLists("p_a", emptyList(), listOf(rule.copy(enabled = false))).ok)
        assertFalse(coord.commitRuleLists("p_a", emptyList(), listOf(rule)).ok)
    }

    @Test
    fun attachmentChangesRejectStaleSheetsAndOnlyCommitAfterLiveApply() = checkEdit { store, host, coord ->
        val ref = AttachedNodeRef("ref1", "p_b", "n_hk")
        assertFalse(coord.setAttachedNodes("p_a", listOf(ref.copy(sourceNodeId = "gone"))).ok)
        assertFalse(coord.setAttachedNodes("p_a", listOf(ref.copy(paramHash = "old"))).ok)
        assertTrue(coord.setAttachedNodes("p_a", listOf(ref)).appliedLive)
        val saved = store.attachedNodesFor("p_a")
        assertEquals("香港 01", saved.single().cachedNodeName)
        assertFalse(coord.setAttachedNodes("p_a", emptyList(), original = emptyList()).ok)
        assertEquals(1, host.applyCount)
        host.configs.remove("p_b")
        host.mode = "fail_after"
        assertFalse(coord.setAttachedNodes("p_a", emptyList(), original = saved).ok)
        assertEquals(saved, store.attachedNodesFor("p_a"))
        host.mode = "ok"
        assertTrue(coord.setAttachedNodes("p_a", emptyList(), original = saved).ok)
        assertTrue(store.attachedNodesFor("p_a").isEmpty())
    }

    @Test
    fun importedBindingsRequireExplicitRepickAndRevalidateBeforeApply() = checkEdit { store, host, coord ->
        val ref = AttachedNodeRef("ref1", "p_b", "n_hk")
        store.setAttachedNodes("p_a", listOf(ref))
        val source = ProfilePolicy(
            personalRules = listOf(PersonalRule("one", RuleTypes.DOMAIN, "sample.org", ref.policyTarget)),
            appPolicies = mapOf("test.chat" to ref.policyTarget), attachedNodes = listOf(ref),
        )
        val backup = PolicyTransfer.exportBackup(ProfilePolicy(), AdSettings(), source, configA, includeProfile = true)
        assertFalse(PolicyTransfer.encode(backup).contains("ref1"))
        val old = store.current()
        val plan = PolicyTransfer.planImport(backup, old.global, old.policyFor("p_a"), old.adSettings,
            configA, setOf("test.chat"), true, PolicyImportMode.MERGE)
        assertEquals(2, plan.missingTargets.size)
        val choices = PolicyImportDecisions(defaultMissingTarget = MissingTargetResolution.Repick(ref.policyTarget))
        host.configs.remove("p_b")
        assertFalse(coord.importPolicy(plan, choices, old, configA).ok)
        assertEquals(old, store.current())
        host.configs["p_b"] = configB
        assertTrue(coord.importPolicy(plan, choices, old, configA).appliedLive)
        assertEquals(ref.policyTarget, store.policyFor("p_a").personalRules.single().target)
        assertEquals(ref.policyTarget, store.policyFor("p_a").appPolicies["test.chat"])
        assertEquals(listOf(ref), store.attachedNodesFor("p_a"))
    }
}
