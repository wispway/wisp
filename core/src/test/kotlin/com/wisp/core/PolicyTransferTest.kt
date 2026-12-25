package com.wisp.core

import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.APP_FOLLOW
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.ConflictResolution
import com.wisp.core.policy.MissingTargetResolution
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyBackup
import com.wisp.core.policy.PolicyBackupApp
import com.wisp.core.policy.PolicyBackupProfileSection
import com.wisp.core.policy.PolicyBackupRule
import com.wisp.core.policy.PolicyImportApplication
import com.wisp.core.policy.PolicyImportDecisions
import com.wisp.core.policy.PolicyImportMode
import com.wisp.core.policy.PolicyItemKind
import com.wisp.core.policy.PolicyParseResult
import com.wisp.core.policy.PolicyScope
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.PolicyTransfer
import com.wisp.core.policy.ProfilePolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PolicyTransferTest {
    private val sourceConfig = WispConfig(
        id = "p_old",
        name = "旧手机主力订阅",
        nodes = listOf(
            Node(id = "n_jp_old", name = "日本 02", type = "vless", server = "secret.example.com", port = 443, params = NodeParams(uuid = "super-secret-uuid")),
            Node(id = "n_hk_shared", name = "香港 01", type = "ss", server = "hk.secret.com", port = 8388, params = NodeParams(password = "secret-password")),
        ),
        groups = listOf(
            Group(id = "g_default", name = "默认代理", type = GroupType.SELECT, members = listOf("n_jp_old", "n_hk_shared")),
        ),
        defaultProxy = "g_default",
    )

    // New phone has a node with the EXACT SAME display name "日本 02", but a DIFFERENT ID!
    // Must NEVER auto-match by display name!
    private val newPhoneConfig = WispConfig(
        id = "p_new",
        name = "新手机订阅",
        nodes = listOf(
            Node(id = "n_jp_new", name = "日本 02", type = "vless", server = "other.example.com", port = 443),
            Node(id = "n_hk_shared", name = "香港 01", type = "ss", server = "hk.other.com", port = 8388),
        ),
        groups = listOf(
            Group(id = "g_new", name = "默认代理", type = GroupType.SELECT, members = listOf("n_jp_new", "n_hk_shared")),
        ),
        defaultProxy = "g_new",
    )

    @Test
    fun exportExcludesCredentialsPreservesHintsAndRoundTripsCleanly() {
        val global = ProfilePolicy(
            personalRules = listOf(
                PersonalRule("r1", RuleTypes.DOMAIN_SUFFIX, "work.internal", Targets.DIRECT, enabled = true),
                PersonalRule("r2", RuleTypes.DOMAIN, "paused.org", Targets.REJECT, enabled = false),
                // Defensive: illegal global node binding must be stripped on export.
                PersonalRule("r_bad", RuleTypes.DOMAIN, "bad.org", PolicyTargets.node("n_jp_old")),
            ),
            appPolicies = mapOf(
                "com.netease.uuremote" to Targets.DIRECT,
            ),
        )
        val profile = ProfilePolicy(
            personalRules = listOf(
                PersonalRule("p1", RuleTypes.DOMAIN, "claude.ai", PolicyTargets.node("n_jp_old"), enabled = true),
            ),
            appPolicies = mapOf(
                "com.tencent.mm" to APP_FOLLOW,
            ),
        )
        val ads = AdSettings(enabled = true, allowDomains = listOf("ok.ads.com"), blockDomains = listOf("track.bad.com"))

        // Default export omits profile section
        val globalOnly = PolicyTransfer.exportBackup(
            globalPolicy = global,
            adSettings = ads,
            profilePolicy = profile,
            profileConfig = sourceConfig,
            appLabels = mapOf("com.netease.uuremote" to "UU 远程"),
            includeProfile = false,
            exportedAtMs = 1700000000000L,
            appVersion = "0.9.0",
        )
        assertNull(globalOnly.profileSection)
        assertEquals(2, globalOnly.globalRules.orEmpty().size)
        assertEquals("UU 远程", globalOnly.globalApps.orEmpty().single().appLabelHint)

        // Export with profile section includes read-only target hints, ZERO credentials or server addresses!
        val withProfile = PolicyTransfer.exportBackup(
            globalPolicy = global,
            adSettings = ads,
            profilePolicy = profile,
            profileConfig = sourceConfig,
            appLabels = mapOf("com.netease.uuremote" to "UU 远程", "com.tencent.mm" to "微信"),
            includeProfile = true,
            exportedAtMs = 1700000000000L,
            appVersion = "0.9.0",
        )
        val json = PolicyTransfer.encode(withProfile)
        assertFalse(json.contains("super-secret-uuid"))
        assertFalse(json.contains("secret-password"))
        assertFalse(json.contains("secret.example.com"))
        assertTrue(json.contains("日本 02"))
        assertTrue(json.contains("UU 远程"))

        val parsed = assertIs<PolicyParseResult.Ok>(PolicyTransfer.parse(json)).backup
        assertEquals(withProfile, parsed)
    }

    @Test
    fun parseRejectsInvalidFormatProfileConfigFutureVersionAndOversizedPayloads() {
        assertIs<PolicyParseResult.Error>(PolicyTransfer.parse(""))
        assertIs<PolicyParseResult.Error>(PolicyTransfer.parse("not json"))

        // Clash YAML / URI
        val clashErr = assertIs<PolicyParseResult.Error>(PolicyTransfer.parse("proxies:\n  - name: a"))
        assertTrue(clashErr.message.contains("配置"))

        // Wisp profile JSON
        val profileErr = assertIs<PolicyParseResult.Error>(PolicyTransfer.parse("""{"id":"p1","nodes":[]}"""))
        assertTrue(profileErr.message.contains("节点配置文件"))

        // Future version
        val futureErr = assertIs<PolicyParseResult.Error>(PolicyTransfer.parse("""{"format":"wisp-policy","version":99}"""))
        assertTrue(futureErr.message.contains("v99"))

        // Unknown format
        assertIs<PolicyParseResult.Error>(PolicyTransfer.parse("""{"format":"other","version":1}"""))
    }

    @Test
    fun plannerSeparatesReadyDuplicatesConflictsMissingTargetsAndUninstalledAppsWithoutNameGuessing() {
        val backup = PolicyBackup(
            globalRules = listOf(
                PolicyBackupRule(RuleTypes.DOMAIN_SUFFIX, "work.internal", Targets.DIRECT, enabled = true), // exact dup
                PolicyBackupRule(RuleTypes.DOMAIN, "news.example.com", Targets.DIRECT, enabled = true), // conflict (local PROXY)
                PolicyBackupRule(RuleTypes.IP_CIDR, "10.9.0.0/16", Targets.DIRECT, enabled = false), // ready
                PolicyBackupRule(RuleTypes.DOMAIN, "bad host name", Targets.DIRECT), // invalid -> skipped
            ),
            globalApps = listOf(
                PolicyBackupApp("com.installed.same", Targets.DIRECT, appLabelHint = "已装同策略"), // dup
                PolicyBackupApp("com.installed.diff", PolicyTargets.PROXY, appLabelHint = "已装冲突"), // conflict
                PolicyBackupApp("com.installed.new", Targets.DIRECT, appLabelHint = "已装新增"), // ready
                PolicyBackupApp("com.not.installed", Targets.DIRECT, appLabelHint = "UU 远程"), // uninstalled
            ),
            profileSection = PolicyBackupProfileSection(
                profileNameHint = "旧手机主力订阅",
                personalRules = listOf(
                    // Exact ID n_hk_shared exists -> ready!
                    PolicyBackupRule(RuleTypes.DOMAIN, "hk.site", PolicyTargets.node("n_hk_shared"), targetHint = "香港 01"),
                    // Old ID n_jp_old does NOT exist even though "日本 02" name exists -> MUST be missing target!
                    PolicyBackupRule(RuleTypes.DOMAIN, "claude.ai", PolicyTargets.node("n_jp_old"), targetHint = "日本 02"),
                ),
                appPolicies = listOf(
                    PolicyBackupApp("com.installed.new", APP_FOLLOW, appLabelHint = "已装新增"),
                ),
            ),
            adSettings = AdSettings(enabled = true, allowDomains = listOf("a.com", "new-allow.com"), blockDomains = listOf("b.com")),
        )

        val localGlobal = ProfilePolicy(
            personalRules = listOf(
                PersonalRule("loc1", RuleTypes.DOMAIN_SUFFIX, "work.internal", Targets.DIRECT, enabled = true),
                PersonalRule("loc2", RuleTypes.DOMAIN, "news.example.com", PolicyTargets.PROXY, enabled = true),
            ),
            appPolicies = mapOf(
                "com.installed.same" to Targets.DIRECT,
                "com.installed.diff" to Targets.DIRECT,
            ),
        )
        val localAds = AdSettings(enabled = false, allowDomains = listOf("a.com"), blockDomains = emptyList())
        val installed = setOf("com.installed.same", "com.installed.diff", "com.installed.new")

        val plan = PolicyTransfer.planImport(
            backup = backup,
            currentGlobal = localGlobal,
            currentProfile = ProfilePolicy(),
            currentAdSettings = localAds,
            targetConfig = newPhoneConfig,
            installedPackages = installed,
            appRoutingSupported = true,
            mode = PolicyImportMode.MERGE,
        )

        assertEquals(1, plan.skippedInvalidCount)
        assertEquals(3, plan.duplicateCount) // 1 global rule + 1 global app + 1 ad domain ("a.com")
        assertEquals(2, plan.readyRules.size) // 10.9.0.0/16 + hk.site
        assertEquals(2, plan.readyApps.size) // global com.installed.new + profile APP_FOLLOW
        assertEquals(3, plan.conflicts.size) // news.example.com + com.installed.diff + ad-enabled
        assertEquals(1, plan.missingTargets.size)
        val missing = plan.missingTargets.single()
        assertEquals("claude.ai", missing.title)
        assertEquals("日本 02", missing.targetHint)
        assertTrue(missing.allowProfileRepick)
        assertEquals(1, plan.uninstalledApps.size)
        assertEquals("UU 远程", plan.uninstalledApps.single().appLabelHint)

        // Apply with defaults (KEEP_LOCAL, Skip missing target, skip uninstalled apps):
        var seq = 0
        val defaultApp = PolicyTransfer.applyPlan(
            plan = plan,
            currentGlobal = localGlobal,
            currentProfile = ProfilePolicy(),
            currentAdSettings = localAds,
            decisions = PolicyImportDecisions(),
            idFactory = { "gen_${++seq}" },
        )
        // Conflicts kept local
        assertEquals(PolicyTargets.PROXY, defaultApp.nextGlobal.personalRules.first { it.value == "news.example.com" }.target)
        assertEquals(Targets.DIRECT, defaultApp.nextGlobal.appPolicies["com.installed.diff"])
        assertFalse(defaultApp.nextAdSettings.enabled)
        // New ad domains still merged!
        assertEquals(listOf("b.com"), defaultApp.nextAdSettings.blockDomains)
        assertEquals(listOf("a.com", "new-allow.com"), defaultApp.nextAdSettings.allowDomains)
        // Ready rule preserved disabled state & priority
        val cidrRule = defaultApp.nextGlobal.personalRules.first { it.value == "10.9.0.0/16" }
        assertFalse(cidrRule.enabled)
        // Missing target & uninstalled skipped
        assertTrue(defaultApp.nextProfile!!.personalRules.none { it.value == "claude.ai" })
        assertFalse("com.not.installed" in defaultApp.nextGlobal.appPolicies)

        // Apply with USE_BACKUP, Repick missing target to n_jp_new, and keepUninstalledApps = true:
        val fullApp = PolicyTransfer.applyPlan(
            plan = plan,
            currentGlobal = localGlobal,
            currentProfile = ProfilePolicy(),
            currentAdSettings = localAds,
            decisions = PolicyImportDecisions(
                defaultConflict = ConflictResolution.USE_BACKUP,
                missingTargetOverrides = mapOf(missing.id to MissingTargetResolution.Repick(PolicyTargets.node("n_jp_new"))),
                keepUninstalledApps = true,
            ),
            idFactory = { "gen_${++seq}" },
        )
        assertEquals(Targets.DIRECT, fullApp.nextGlobal.personalRules.first { it.value == "news.example.com" }.target)
        assertEquals(PolicyTargets.PROXY, fullApp.nextGlobal.appPolicies["com.installed.diff"])
        assertTrue(fullApp.nextAdSettings.enabled)
        assertEquals(PolicyTargets.node("n_jp_new"), fullApp.nextProfile!!.personalRules.first { it.value == "claude.ai" }.target)
        assertEquals(Targets.DIRECT, fullApp.nextGlobal.appPolicies["com.not.installed"])
        assertEquals(1, fullApp.summary.keptUninstalledApps)
        assertFalse("com.not.installed" in fullApp.newlyAssignedInstalledPackages)
        assertTrue("com.installed.new" in fullApp.newlyAssignedInstalledPackages)
    }

    @Test
    fun replaceModeReplacesOnlyPresentSectionsAndPreservesPriorityOrderEvenWithRepickedTargets() {
        val backup = PolicyBackup(
            globalRules = listOf(
                PolicyBackupRule(RuleTypes.DOMAIN, "first.example.com", Targets.DIRECT),
                PolicyBackupRule(RuleTypes.DOMAIN_SUFFIX, "example.com", PolicyTargets.PROXY),
            ),
            globalApps = emptyList(),
            profileSection = PolicyBackupProfileSection(
                profileNameHint = "旧订阅",
                personalRules = listOf(
                    // Index 0 has missing node target, index 1 is ready broad suffix -> repicking index 0 MUST keep it above index 1!
                    PolicyBackupRule(RuleTypes.DOMAIN, "api.claude.ai", PolicyTargets.node("n_jp_old"), targetHint = "日本 02"),
                    PolicyBackupRule(RuleTypes.DOMAIN_SUFFIX, "claude.ai", Targets.DIRECT),
                ),
            ),
            adSettings = AdSettings(enabled = false, allowDomains = emptyList(), blockDomains = listOf("only.ad.com")),
        )
        val localGlobal = ProfilePolicy(
            personalRules = listOf(PersonalRule("old", RuleTypes.DOMAIN, "stale.example.com", Targets.REJECT)),
            appPolicies = mapOf("com.old.app" to Targets.DIRECT),
        )
        val localProfile = ProfilePolicy(
            personalRules = listOf(PersonalRule("keep", RuleTypes.DOMAIN, "keep.local.com", PolicyTargets.node("n_hk_shared"))),
        )

        val plan = PolicyTransfer.planImport(
            backup = backup,
            currentGlobal = localGlobal,
            currentProfile = localProfile,
            currentAdSettings = AdSettings(enabled = true, blockDomains = listOf("old.ad.com")),
            targetConfig = newPhoneConfig,
            installedPackages = emptySet(),
            appRoutingSupported = true,
            mode = PolicyImportMode.REPLACE,
        )
        val missingId = plan.missingTargets.single().id
        var seq = 0
        val applied = PolicyTransfer.applyPlan(
            plan = plan,
            currentGlobal = localGlobal,
            currentProfile = localProfile,
            currentAdSettings = AdSettings(enabled = true, blockDomains = listOf("old.ad.com")),
            decisions = PolicyImportDecisions(
                missingTargetOverrides = mapOf(missingId to MissingTargetResolution.Repick(PolicyTargets.node("n_jp_new"))),
            ),
            idFactory = { "r_${++seq}" },
        )
        assertEquals(listOf("first.example.com", "example.com"), applied.nextGlobal.personalRules.map { it.value })
        assertEquals(listOf("api.claude.ai", "claude.ai"), applied.nextProfile!!.personalRules.map { it.value })
        assertTrue(applied.nextGlobal.appPolicies.isEmpty())
        assertTrue("com.old.app" in applied.affectedPackages)
        assertFalse(applied.nextAdSettings.enabled)
        assertEquals(listOf("only.ad.com"), applied.nextAdSettings.blockDomains)

        // When profileSection is absent in REPLACE mode, existing localProfile is left untouched (nextProfile == null).
        val noProfBackup = backup.copy(profileSection = null)
        val noProfPlan = PolicyTransfer.planImport(
            noProfBackup, localGlobal, localProfile, AdSettings(), newPhoneConfig, emptySet(), true, PolicyImportMode.REPLACE,
        )
        val noProfApplied = PolicyTransfer.applyPlan(
            noProfPlan, localGlobal, localProfile, AdSettings(), PolicyImportDecisions(), { "x_${++seq}" },
        )
        assertNull(noProfApplied.nextProfile)
    }

    @Test
    fun importBeforeAnyProfileExistsStillRestoresGlobalAndFlagsProfileSection() {
        val backup = PolicyBackup(
            globalRules = listOf(PolicyBackupRule(RuleTypes.DOMAIN, "ok.dev", Targets.DIRECT)),
            profileSection = PolicyBackupProfileSection(
                profileNameHint = "主力",
                personalRules = listOf(PolicyBackupRule(RuleTypes.DOMAIN, "p.dev", PolicyTargets.PROXY)),
            ),
        )
        val plan = PolicyTransfer.planImport(
            backup = backup,
            currentGlobal = ProfilePolicy(),
            currentProfile = null,
            currentAdSettings = AdSettings(),
            targetConfig = null,
            installedPackages = emptySet(),
            appRoutingSupported = true,
            mode = PolicyImportMode.MERGE,
        )
        assertTrue(plan.skippedProfileBecauseNoConfig)
        assertEquals(1, plan.readyRules.size)
        val applied = PolicyTransfer.applyPlan(
            plan, ProfilePolicy(), null, AdSettings(), PolicyImportDecisions(), { "id1" },
        )
        assertEquals(1, applied.nextGlobal.personalRules.size)
        assertNull(applied.nextProfile)
    }


    private fun restore(
        backup: PolicyBackup, local: ProfilePolicy = ProfilePolicy(), profile: ProfilePolicy = ProfilePolicy(),
        mode: PolicyImportMode = PolicyImportMode.MERGE, decisions: PolicyImportDecisions = PolicyImportDecisions(),
        supported: Boolean = true,
    ): PolicyImportApplication {
        val plan = PolicyTransfer.planImport(backup, local, profile, AdSettings(), newPhoneConfig, emptySet(), supported, mode)
        var n = 0
        return PolicyTransfer.applyPlan(plan, local, profile, AdSettings(), decisions) { "added_${++n}" }
    }

    @Test
    fun fallbackDisplayNamesDoNotExportServerAddressesOrCredentials() {
        val node = sourceConfig.nodes.first()
        val config = sourceConfig.copy(name = "https://sub.example.org/?token=private", nodes = listOf(
            node.copy(name = "${node.server}:${node.port}"),
            sourceConfig.nodes.last().copy(name = "香港 secret-password"),
        ))
        val policy = ProfilePolicy(appPolicies = config.nodes.associate { "org.example.${it.id}" to PolicyTargets.node(it.id) })
        val json = PolicyTransfer.encode(PolicyTransfer.exportBackup(ProfilePolicy(), AdSettings(), policy, config, includeProfile = true))
        assertFalse(json.contains(node.server))
        assertFalse(json.contains("token=private"))
        assertFalse(json.contains("secret-password"))
    }

    @Test
    fun missingSectionIsNotAnInstructionToClearData() {
        val old = ProfilePolicy(listOf(PersonalRule("old", RuleTypes.DOMAIN, "keep.org", Targets.DIRECT)), mapOf("com.example.old" to Targets.REJECT))
        val json = """{"format":"wisp-policy","version":1,"profileSection":{"personalRules":[]}}"""
        val backup = assertIs<PolicyParseResult.Ok>(PolicyTransfer.parse(json)).backup
        val result = restore(backup, old, old, PolicyImportMode.REPLACE)
        assertEquals(old, result.nextGlobal)
        assertEquals(old.appPolicies, result.nextProfile!!.appPolicies)
        assertTrue(result.nextProfile!!.personalRules.isEmpty())
    }

    @Test
    fun headerAloneAndOverLimitWhitespaceAreNotRestorableFiles() {
        assertIs<PolicyParseResult.Error>(PolicyTransfer.parse("""{"format":"wisp-policy","version":1}"""))
        val raw = """{"format":"wisp-policy","version":1,"globalRules":[]}"""
        assertIs<PolicyParseResult.Error>(PolicyTransfer.parse(raw + " ".repeat(PolicyTransfer.MAX_IMPORT_BYTES)))
    }

    @Test
    fun unsupportedAppRoutingDoesNotResetStoredExceptionsDuringReplace() {
        val old = ProfilePolicy(appPolicies = mapOf("org.example.old" to Targets.DIRECT))
        val incoming = PolicyBackup(globalApps = listOf(PolicyBackupApp("org.example.new", Targets.REJECT)))
        assertEquals(old, restore(incoming, old, mode = PolicyImportMode.REPLACE, supported = false).nextGlobal)
    }

    @Test
    fun mergeRetainsBackupExceptionAheadOfExistingBroadRule() {
        val old = ProfilePolicy(listOf(PersonalRule("old", RuleTypes.DOMAIN_SUFFIX, "example.org", Targets.REJECT)))
        for (target in listOf(PolicyTargets.PROXY, Targets.REJECT)) {
            val backup = PolicyBackup(globalRules = listOf(
                PolicyBackupRule(RuleTypes.DOMAIN, "api.example.org", Targets.DIRECT),
                PolicyBackupRule(RuleTypes.DOMAIN_SUFFIX, "example.org", target),
            ))
            val result = restore(backup, old, decisions = PolicyImportDecisions(defaultConflict = ConflictResolution.USE_BACKUP))
            assertEquals(listOf("api.example.org", "example.org"), result.nextGlobal.personalRules.map { it.value })
            assertEquals("old", result.nextGlobal.personalRules.last().id)
            assertEquals(target, result.nextGlobal.personalRules.last().target)
        }
    }

    @Test
    fun pausedRuleDoesNotSuppressActiveRuleAtTheSameAddress() {
        val backup = PolicyBackup(globalRules = listOf(
            PolicyBackupRule(RuleTypes.DOMAIN, "api.example.org", Targets.REJECT, enabled = false),
            PolicyBackupRule(RuleTypes.DOMAIN, "api.example.org", Targets.DIRECT),
        ))
        for (mode in PolicyImportMode.entries) {
            val restored = restore(backup, mode = mode).nextGlobal
            assertEquals(listOf(false, true), restored.personalRules.map { it.enabled })
            assertEquals(restored, restore(backup, restored).nextGlobal)
        }
    }

    @Test
    fun repickingLostNodeDoesNotOverrideKeepLocal() {
        val local = ProfilePolicy(listOf(PersonalRule("old", RuleTypes.DOMAIN, "keep.org", Targets.DIRECT)))
        val section = PolicyBackupProfileSection(personalRules = listOf(PolicyBackupRule(RuleTypes.DOMAIN, "keep.org", "NODE:n_gone")))
        val backup = PolicyBackup(profileSection = section)
        val decisions = PolicyImportDecisions(defaultMissingTarget = MissingTargetResolution.UseDefaultProxy)
        assertEquals(local, restore(backup, profile = local, decisions = decisions).nextProfile)
        val change = decisions.copy(defaultConflict = ConflictResolution.USE_BACKUP)
        assertEquals(PolicyTargets.PROXY, restore(backup, profile = local, decisions = change).nextProfile!!.personalRules.single().target)
    }

    @Test
    fun uninstalledAppWithMissingNodeIsShownForBothDecisions() {
        val app = PolicyBackupApp("org.example.later", "NODE:n_gone")
        val backup = PolicyBackup(profileSection = PolicyBackupProfileSection(appPolicies = listOf(app)))
        val plan = PolicyTransfer.planImport(backup, ProfilePolicy(), ProfilePolicy(), AdSettings(), newPhoneConfig, emptySet(), true, PolicyImportMode.MERGE)
        assertEquals(app.packageName, plan.uninstalledApps.single().packageName)
        assertEquals(app.packageName, plan.missingTargets.single().app?.packageName)
        val keep = PolicyImportDecisions(keepUninstalledApps = true)
        assertTrue(restore(backup, decisions = keep).nextProfile!!.appPolicies.isEmpty())
        val resolve = keep.copy(defaultMissingTarget = MissingTargetResolution.UseDefaultProxy)
        val result = restore(backup, decisions = resolve)
        assertEquals(mapOf(app.packageName to PolicyTargets.PROXY), result.nextProfile!!.appPolicies)
        assertEquals(1, result.summary.appliedApps)
    }


    @Test
    fun exportNeverProducesAnOversizedUnrestorableFile() {
        val rules = List(2000) { i -> PolicyBackupRule(RuleTypes.DOMAIN_KEYWORD, "a".repeat(430) + i, Targets.DIRECT) }
        val backup = PolicyBackup(globalRules = rules)
        val compact = PolicyTransfer.encode(backup)
        assertTrue(compact.toByteArray().size <= PolicyTransfer.MAX_IMPORT_BYTES)
        assertEquals(backup, assertIs<PolicyParseResult.Ok>(PolicyTransfer.parse(compact)).backup)
        assertFailsWith<IllegalArgumentException> { PolicyTransfer.encode(backup.copy(globalRules = rules + rules.first())) }
        val big = rules.first().copy(value = "大".repeat(PolicyTransfer.MAX_IMPORT_BYTES / 2))
        assertFailsWith<IllegalArgumentException> { PolicyTransfer.encode(PolicyBackup(globalRules = listOf(big))) }
    }

    @Test
    fun mergingPausedVariantBeforeAnExistingExactMatchDoesNotDuplicateTheActiveRule() {
        val active = PersonalRule("active", RuleTypes.DOMAIN, "example.org", Targets.DIRECT)
        val backup = PolicyBackup(globalRules = listOf(
            PolicyBackupRule(active.type, active.value, Targets.REJECT, enabled = false),
            PolicyBackupRule(active.type, active.value, active.target),
        ))
        val result = restore(backup, ProfilePolicy(listOf(active))).nextGlobal.personalRules
        assertEquals(listOf(false, true), result.map { it.enabled })
        assertEquals(active, result.last())
    }

    @Test
    fun explicitRemovalCountsDeletionsAndDoesNotReplaceUnselectedAds() {
        val old = ProfilePolicy(listOf(PersonalRule("r", RuleTypes.DOMAIN, "keep.org", Targets.DIRECT)), mapOf("com.local" to Targets.DIRECT))
        val backup = PolicyBackup(globalApps = emptyList(), adSettings = AdSettings(enabled = true))
        val result = restore(backup, old, mode = PolicyImportMode.REPLACE, decisions = PolicyImportDecisions(includeAdSettings = false))
        assertEquals(1, result.summary.removedItems)
        assertEquals(old.personalRules, result.nextGlobal.personalRules)
        assertEquals(AdSettings(), result.nextAdSettings)
        assertEquals(setOf("com.local"), result.affectedPackages)
    }
}
