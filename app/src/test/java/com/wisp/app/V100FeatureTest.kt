package com.wisp.app

import com.wisp.app.data.CustomRuleSetService
import com.wisp.app.data.PolicyState
import com.wisp.app.data.PolicyStore
import com.wisp.app.data.ProfileSummary
import com.wisp.app.feature.profiles.ImportDuplicateMatcher
import com.wisp.app.feature.profiles.ImportRecognizer
import com.wisp.app.feature.profiles.PreviewPlan
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.ConnectionHealth
import com.wisp.app.service.PauseDurations
import com.wisp.app.service.RunState
import com.wisp.app.service.connectionHealth
import com.wisp.app.service.network.RecoveryPhase
import com.wisp.app.service.network.RecoveryUiState
import com.wisp.app.service.policy.PolicyTransactionCoordinator
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.CustomRuleSet
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyImportDecisions
import com.wisp.core.policy.PolicyImportMode
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.PolicyTransfer
import com.wisp.core.policy.ProfilePolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class V100FeatureTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun importRecognizerDetectsPolicyBackupAndSubscriptions() {
        val backup = PolicyTransfer.exportBackup(
            globalPolicy = ProfilePolicy(
                personalRules = listOf(PersonalRule("r1", RuleTypes.DOMAIN_SUFFIX, "example.com", Targets.DIRECT)),
                appPolicies = mapOf("com.tencent.mm" to Targets.DIRECT),
            ),
            adSettings = AdSettings(enabled = true),
            profilePolicy = null,
            profileConfig = null,
            includeProfile = false,
            appVersion = "1.0.0",
        )
        val json = PolicyTransfer.encode(backup)
        val plan = ImportRecognizer.plan("系统分享", json)
        val policyPlan = assertIs<PreviewPlan.PolicyBackupPlan>(plan)
        assertEquals("个人策略备份", policyPlan.typeTitle)
        assertEquals(1, policyPlan.backup.globalRules?.size)

        val sub = ImportRecognizer.plan("剪贴板", "https://sub.example.com/api/v1/client?token=secret123")
        val subPlan = assertIs<PreviewPlan.Subscription>(sub)
        assertEquals("sub.example.com", subPlan.typeTitle)
        assertTrue(!subPlan.summary.contains("secret123"), "Subscription summary must never leak token")

        val invalid = ImportRecognizer.plan("剪贴板", "hello random text")
        assertIs<PreviewPlan.Invalid>(invalid)
    }

    @Test
    fun duplicateMatcherHandlesCanonicalUrlsAndNodeFingerprints() {
        val existing = listOf(
            ProfileSummary(
                id = "p_sub", name = "主力订阅", updatedAt = "2026-12-25T00:00:00Z",
                sourceKind = "clash", revision = "rev1",
                sourceUrl = "https://Sub.Example.com:443/feed?token=abc#frag",
            ),
        )
        val matched = ImportDuplicateMatcher.findSubscriptionDuplicate("https://sub.example.com/feed?token=abc", existing)
        assertEquals("p_sub", matched?.id)
        val diffToken = ImportDuplicateMatcher.findSubscriptionDuplicate("https://sub.example.com/feed?token=xyz", existing)
        assertNull(diffToken)

        val linkA = "ss://YWVzLTI1Ni1nY206cGFzcw==@10.0.0.1:8388#NodeOne"
        val linkSameParamsDiffName = "ss://YWVzLTI1Ni1nY206cGFzcw==@10.0.0.1:8388#RenamedNode"
        val fpA = ImportDuplicateMatcher.nodeFingerprintSet(linkA)
        val fpB = ImportDuplicateMatcher.nodeFingerprintSet(linkSameParamsDiffName)
        assertEquals(fpA, fpB)
        assertTrue(fpA.isNotEmpty())
    }

    @Test
    fun connectionHealthAndPauseFormattersAreHonest() {
        val healthy = RunState(
            phase = ConnPhase.CONNECTED, mode = ProxyMode.RULE, activeMode = ProxyMode.RULE,
            recovery = RecoveryUiState(phase = RecoveryPhase.IDLE),
        )
        assertEquals(ConnectionHealth.HEALTHY, healthy.connectionHealth())

        val waiting = healthy.copy(recovery = RecoveryUiState(phase = RecoveryPhase.WAITING_NETWORK))
        assertEquals(ConnectionHealth.WAITING_NETWORK, waiting.connectionHealth())

        val unconfirmed = healthy.copy(recovery = RecoveryUiState(phase = RecoveryPhase.UNCONFIRMED))
        assertEquals(ConnectionHealth.UNCONFIRMED, unconfirmed.connectionHealth())
        val checking = healthy.copy(recovery = RecoveryUiState(phase = RecoveryPhase.CONFIRMING))
        assertEquals(ConnectionHealth.CHECKING, checking.connectionHealth())

        val failed = healthy.copy(recovery = RecoveryUiState(phase = RecoveryPhase.FAILED))
        assertEquals(ConnectionHealth.RECOVERY_FAILED, failed.connectionHealth())

        val direct = failed.copy(mode = ProxyMode.DIRECT, activeMode = ProxyMode.DIRECT)
        assertEquals(ConnectionHealth.HEALTHY, direct.connectionHealth())

        assertEquals("5 分钟", PauseDurations.formatRemaining(PauseDurations.MIN_5_MS))
        assertEquals("4 分 30 秒", PauseDurations.formatRemaining(270_000L))
        assertEquals("15 秒", PauseDurations.formatRemaining(15_000L))
    }

    @Test
    fun customRuleSetServiceValidatesCachesAndFallsBackOnFailure(): Unit = runBlocking {
        assertEquals("srs" to "", CustomRuleSetService.inferFormatAndBehavior("https://example.com/a.srs?v=1"))
        assertEquals("yaml" to "classical", CustomRuleSetService.inferFormatAndBehavior("https://example.com/a.yaml"))
        assertEquals("text" to "domain", CustomRuleSetService.inferFormatAndBehavior("https://example.com/a.txt"))

        var serverBody: ByteArray? = "+.example.com\n+.test.org\n".toByteArray()
        var now = 1_700_000_000_000L
        val svc = CustomRuleSetService(tmp.root, fetchBytes = { serverBody }, clock = { now })

        val initial = CustomRuleSet(
            id = "crs_1", name = "测试域名", url = "https://example.com/list.txt",
            format = "text", behavior = "domain", target = Targets.DIRECT,
        )
        val first = svc.fetchAndCache(initial)
        val updated = assertIs<CustomRuleSetService.FetchOutcome.Updated>(first).updated
        assertEquals(2, updated.entryCount)
        assertNotNull(updated.cachePath)
        assertNotNull(updated.sha256)
        assertNull(updated.lastError)

        val blobs = svc.readVerifiedBlobs(listOf(updated))
        assertTrue("crs_1" in blobs.source)

        // Simulate upstream outage: verified cache is kept and lastError is recorded.
        serverBody = null
        now += 60_000L
        val fallback = svc.fetchAndCache(updated)
        val kept = assertIs<CustomRuleSetService.FetchOutcome.KeptCache>(fallback).updated
        assertEquals(updated.cachePath, kept.cachePath)
        assertEquals(updated.sha256, kept.sha256)
        assertNotNull(kept.lastError)
        assertNotNull(svc.readVerified(kept))

        // Invalid SRS magic fails cleanly when no prior cache exists.
        serverBody = "not-a-valid-srs-file".toByteArray()
        val badSrs = CustomRuleSet(
            id = "crs_bad", name = "坏文件", url = "https://example.com/bad.srs",
            format = "srs", target = PolicyTargets.PROXY,
        )
        assertIs<CustomRuleSetService.FetchOutcome.Failed>(svc.fetchAndCache(badSrs))
    }

    @Test
    fun policyCoordinatorManagesCustomRuleSetsAndPreservesThemAcrossPolicyImport(): Unit = runBlocking {
        val store = PolicyStore(tmp.root)
        store.initialize()
        val cfg = WispConfig(
            id = "p1", name = "Test",
            nodes = listOf(Node(id = "n1", name = "N1", type = NodeTypes.SHADOWSOCKS, server = "1.1.1.1", port = 443, params = NodeParams(method = "aes-256-gcm", password = "p"))),
            groups = listOf(Group(id = "g1", name = "G1", type = GroupType.SELECT, members = listOf("n1"))),
            defaultProxy = "g1",
        )
        val coordinator = PolicyTransactionCoordinator(
            policyStore = store,
            host = object : PolicyTransactionCoordinator.Host {
                override fun activeContext(): PolicyTransactionCoordinator.ActiveContext? = null
                override fun canAssignApp(packageName: String): Boolean = true
                override fun isCurrent(profileId: String): Boolean = profileId == "p1"
                override suspend fun loadConfig(profileId: String): WispConfig? = if (profileId == "p1") cfg else null
                override suspend fun applyCandidate(
                    epoch: Long, profileId: String, affectedPackages: Set<String>,
                    candidateState: PolicyState, commit: suspend () -> Unit,
                ): Int? = null
                override fun log(message: String, isWarning: Boolean) {}
            },
            owner = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )

        val rs = CustomRuleSet(
            id = "crs_a", name = "A", url = "https://example.com/a.srs",
            format = "srs", target = Targets.DIRECT,
        )
        assertTrue(coordinator.upsertCustomRuleSet("p1", rs).ok)
        assertEquals(1, store.customRuleSets().size)

        assertTrue(coordinator.toggleCustomRuleSet("crs_a").ok)
        assertEquals(false, store.customRuleSets().single().enabled)

        // Importing a policy backup must NOT wipe existing custom rule-sets!
        val backup = PolicyTransfer.exportBackup(
            globalPolicy = ProfilePolicy(personalRules = listOf(PersonalRule("r1", RuleTypes.DOMAIN, "a.com", Targets.DIRECT))),
            adSettings = AdSettings(enabled = true),
            profilePolicy = null,
            profileConfig = null,
            includeProfile = false,
        )
        val snap = store.current()
        val plan = PolicyTransfer.planImport(
            backup = backup, currentGlobal = snap.global, currentProfile = null,
            currentAdSettings = snap.adSettings, targetConfig = cfg,
            installedPackages = emptySet(), appRoutingSupported = true, mode = PolicyImportMode.REPLACE,
        )
        val imp = coordinator.importPolicy(plan, PolicyImportDecisions(), snap, cfg)
        assertTrue(imp.ok)
        assertEquals(1, store.customRuleSets().size, "Policy import must preserve customRuleSets")

        assertTrue(coordinator.deleteCustomRuleSet("crs_a").ok)
        assertTrue(store.customRuleSets().isEmpty())
    }
}
