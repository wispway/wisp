package com.wisp.app

import com.wisp.app.data.PolicyState
import com.wisp.app.data.PolicyStore
import com.wisp.app.service.policy.PolicyTransactionCoordinator
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.ConflictResolution
import com.wisp.core.policy.MissingTargetResolution
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyBackup
import com.wisp.core.policy.PolicyBackupApp
import com.wisp.core.policy.PolicyBackupProfileSection
import com.wisp.core.policy.PolicyBackupRule
import com.wisp.core.policy.PolicyImportDecisions
import com.wisp.core.policy.PolicyImportMode
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.PolicyTransfer
import com.wisp.core.policy.ProfilePolicy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit coverage for v0.9.0 transactional personal policy import, CAS checks, and rollback. */
class PolicyImportCoordinatorTest {
    private val config = WispConfig(
        id = "p_new",
        name = "新手机主力订阅",
        nodes = listOf(
            Node(id = "n_hk", name = "香港 01"),
            Node(id = "n_jp", name = "日本 02"),
        ),
        groups = listOf(
            Group(id = "g_default", name = "默认代理", type = GroupType.SELECT, members = listOf("n_hk", "n_jp")),
        ),
        defaultProxy = "g_default",
    )

    private class FakeHost(
        val configs: MutableMap<String, WispConfig> = mutableMapOf(),
        var ctx: PolicyTransactionCoordinator.ActiveContext? = null,
        var mode: String = "ok", // ok | fail_before | fail_after
        val installed: MutableSet<String> = mutableSetOf("com.app.installed"),
    ) : PolicyTransactionCoordinator.Host {
        var applyCount = 0
        var gen = 0
        var beforeCommit: suspend () -> Unit = {}

        override fun activeContext() = ctx
        override fun canAssignApp(packageName: String) = packageName in installed
        override fun isCurrent(profileId: String) = ctx?.profileId == profileId
        override suspend fun loadConfig(profileId: String) = configs[profileId]
        override suspend fun applyCandidate(
            epoch: Long,
            profileId: String,
            affectedPackages: Set<String>,
            candidateState: PolicyState,
            commit: suspend () -> Unit,
        ): Int? {
            applyCount++
            if (mode == "fail_before") return null
            beforeCommit()
            commit()
            if (mode == "fail_after") return null
            return ++gen
        }

        override fun log(message: String, isWarning: Boolean) = Unit
    }

    private fun sampleBackup() = PolicyBackup(
        globalRules = listOf(
            PolicyBackupRule(RuleTypes.DOMAIN_SUFFIX, "work.internal", Targets.DIRECT),
        ),
        globalApps = listOf(
            PolicyBackupApp("com.app.installed", Targets.DIRECT, appLabelHint = "已装应用"),
            PolicyBackupApp("com.app.pending", Targets.DIRECT, appLabelHint = "未装应用"),
        ),
        profileSection = PolicyBackupProfileSection(
            profileNameHint = "旧订阅",
            personalRules = listOf(
                PolicyBackupRule(RuleTypes.DOMAIN, "claude.ai", PolicyTargets.node("n_old_gone"), targetHint = "旧日本"),
            ),
        ),
        adSettings = AdSettings(enabled = true, blockDomains = listOf("ads.test.com")),
    )

    @Test
    fun offlineImportBeforeAnyProfileRestoresGlobalAndAdWithoutTouchingVpn() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("wisp-import-offline").toFile()
        try {
            val store = PolicyStore(dir).apply { initialize() }
            val host = FakeHost(ctx = null)
            val coord = PolicyTransactionCoordinator(store, host, this)
            val original = store.current()

            val plan = PolicyTransfer.planImport(
                backup = sampleBackup(),
                currentGlobal = original.global,
                currentProfile = null,
                currentAdSettings = original.adSettings,
                targetConfig = null,
                installedPackages = host.installed,
                appRoutingSupported = true,
                mode = PolicyImportMode.MERGE,
            )
            val res = coord.importPolicy(
                plan = plan,
                decisions = PolicyImportDecisions(
                    defaultConflict = ConflictResolution.USE_BACKUP,
                    keepUninstalledApps = true,
                ),
                original = original,
                shownConfig = null,
            )
            assertTrue(res.ok)
            assertFalse(res.appliedLive)
            assertEquals(0, host.applyCount)
            assertEquals(1, store.globalPolicy().personalRules.size)
            assertEquals(Targets.DIRECT, store.globalPolicy().appPolicies["com.app.installed"])
            assertEquals(Targets.DIRECT, store.globalPolicy().appPolicies["com.app.pending"])
            assertTrue(store.adSettings().enabled)
            assertEquals(listOf("ads.test.com"), store.adSettings().blockDomains)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun liveImportAppliesInOneReloadRejectsStaleSnapshotsAndRollsBackOnKernelFailure() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("wisp-import-live").toFile()
        try {
            val store = PolicyStore(dir).apply { initialize() }
            val host = FakeHost(
                configs = mutableMapOf(config.id to config),
                ctx = PolicyTransactionCoordinator.ActiveContext(1L, config.id, isRuleMode = true),
            )
            val coord = PolicyTransactionCoordinator(store, host, this)

            val original = store.current()
            val plan = PolicyTransfer.planImport(
                backup = sampleBackup(),
                currentGlobal = original.global,
                currentProfile = original.policyFor(config.id),
                currentAdSettings = original.adSettings,
                targetConfig = config,
                installedPackages = host.installed,
                appRoutingSupported = true,
                mode = PolicyImportMode.MERGE,
            )
            val missingId = plan.missingTargets.single().id

            // 1. Kernel rejects after commit -> full rollback preserves empty original state!
            host.mode = "fail_after"
            val failed = coord.importPolicy(
                plan = plan,
                decisions = PolicyImportDecisions(
                    defaultConflict = ConflictResolution.USE_BACKUP,
                    missingTargetOverrides = mapOf(missingId to MissingTargetResolution.Repick(PolicyTargets.node("n_jp"))),
                ),
                original = original,
                shownConfig = config,
            )
            assertFalse(failed.ok)
            assertEquals(original, store.current())

            // 2. Kernel succeeds -> ONE single reload applies global, repicked profile rule, and ad settings!
            host.mode = "ok"
            val beforeReloads = host.applyCount
            val okRes = coord.importPolicy(
                plan = plan,
                decisions = PolicyImportDecisions(
                    defaultConflict = ConflictResolution.USE_BACKUP,
                    missingTargetOverrides = mapOf(missingId to MissingTargetResolution.Repick(PolicyTargets.node("n_jp"))),
                    keepUninstalledApps = false,
                ),
                original = original,
                shownConfig = config,
            )
            assertTrue(okRes.ok && okRes.appliedLive)
            assertEquals(beforeReloads + 1, host.applyCount)
            assertNotNull(okRes.summary)
            assertEquals(PolicyTargets.node("n_jp"), store.policyFor(config.id).personalRules.single().target)
            assertEquals(Targets.DIRECT, store.globalPolicy().appPolicies["com.app.installed"])
            assertFalse("com.app.pending" in store.globalPolicy().appPolicies)

            // 3. Stale original snapshot is rejected cleanly without touching store or kernel.
            val staleRes = coord.importPolicy(
                plan = plan,
                decisions = PolicyImportDecisions(),
                original = original, // stale now!
                shownConfig = config,
            )
            assertFalse(staleRes.ok)
            assertTrue(staleRes.message!!.contains("变化"))

            // 4. Stale config (node disappeared during preview) is rejected cleanly.
            val freshSnap = store.current()
            val freshPlan = PolicyTransfer.planImport(
                backup = sampleBackup(),
                currentGlobal = freshSnap.global,
                currentProfile = freshSnap.policyFor(config.id),
                currentAdSettings = freshSnap.adSettings,
                targetConfig = config,
                installedPackages = host.installed,
                appRoutingSupported = true,
                mode = PolicyImportMode.REPLACE,
            )
            host.configs[config.id] = config.copy(nodes = listOf(Node(id = "n_hk", name = "香港 01")))
            val staleCfgRes = coord.importPolicy(
                plan = freshPlan,
                decisions = PolicyImportDecisions(
                    missingTargetOverrides = mapOf(
                        freshPlan.missingTargets.single().id to MissingTargetResolution.Repick(PolicyTargets.node("n_jp")),
                    ),
                ),
                original = freshSnap,
                shownConfig = config,
            )
            assertFalse(staleCfgRes.ok)
            assertTrue(staleCfgRes.message!!.contains("配置"))
        } finally {
            dir.deleteRecursively()
        }
    }


    @Test
    fun invalidReplacementOrDisappearingAppCannotEraseExistingPolicy() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("wisp-import-replace").toFile()
        try {
            val store = PolicyStore(dir).apply { initialize() }
            val seeded = PolicyState(global = ProfilePolicy(appPolicies = mapOf("com.local.old" to Targets.REJECT)))
            assertTrue(store.replaceState(store.current(), seeded))
            val host = FakeHost(mutableMapOf(config.id to config), PolicyTransactionCoordinator.ActiveContext(1L, config.id, true))
            val coord = PolicyTransactionCoordinator(store, host, this)
            fun plan(backup: PolicyBackup) = PolicyTransfer.planImport(
                backup, seeded.global, ProfilePolicy(), seeded.adSettings, config, host.installed, true, PolicyImportMode.REPLACE,
            )
            val invalid = PolicyBackup(globalApps = listOf(PolicyBackupApp("not a package", Targets.DIRECT)))
            assertFalse(coord.importPolicy(plan(invalid), PolicyImportDecisions(), seeded, config).ok)
            assertEquals(0, host.applyCount)
            val valid = PolicyBackup(globalApps = listOf(PolicyBackupApp("com.app.installed", Targets.DIRECT)))
            host.beforeCommit = { host.installed.clear() }
            assertFalse(coord.importPolicy(plan(valid), PolicyImportDecisions(), seeded, config).ok)
            assertEquals(1, host.applyCount)
            assertEquals(seeded, PolicyStore(dir).apply { initialize() }.current())
            assertEquals(seeded, store.current())
        } finally {
            dir.deleteRecursively()
        }
    }
}
