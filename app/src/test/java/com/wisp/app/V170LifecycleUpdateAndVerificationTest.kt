package com.wisp.app

import com.wisp.app.data.AppUpdateClient
import com.wisp.app.data.AppUpdateLogic
import com.wisp.app.data.PolicyState
import com.wisp.app.data.PolicyStore
import com.wisp.app.data.UpdateCheckResult
import com.wisp.app.data.UpdateReleaseInfo
import com.wisp.app.service.ConnectionUi
import com.wisp.app.service.health.RoutingVerificationEvaluator
import com.wisp.app.service.health.RoutingVerificationWatch
import com.wisp.app.service.health.VerificationScopeKind
import com.wisp.app.service.health.VerificationStatus
import com.wisp.app.service.policy.PolicyTransactionCoordinator
import com.wisp.app.service.update.AppUpdateCoordinator
import com.wisp.app.service.update.UpdatePreferencePort
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.AttachedMissingPolicy
import com.wisp.core.policy.AttachedNodeRef
import com.wisp.core.policy.AttachedNodeResolver
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProfilePolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger

class V170LifecycleUpdateAndVerificationTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    private fun ssNode(id: String, name: String, server: String) = Node(
        id = id,
        name = name,
        type = NodeTypes.SHADOWSOCKS,
        server = server,
        port = 443,
        params = NodeParams(method = "aes-256-gcm", password = "pw-$server"),
    )

    // --------------------------------------------------------- 1. Server-ready & GitHub force-update parser

    @Test fun updateFeedAcceptsSyncedAndroidReleaseWithoutLosingIntegrityMetadata() {
        val endpoints = com.wisp.app.data.UpdateEndpointConfig().orderedUrls()
        assertEquals(com.wisp.app.data.WISP_GITHUB_LATEST_RELEASE_API, endpoints.first())
        assertTrue(endpoints.last().endsWith("/v1/releases/latest?platform=android"))
        assertEquals(1, com.wisp.app.data.UpdateEndpointConfig("https://custom.example/feed").orderedUrls().size)
        val sha = "a".repeat(64)
        val raw = """{
            "platform":"android","published":true,"versionName":"2.8.0","versionCode":20800,
            "releaseNotes":"Fixes <!-- wisp-min-version: 2.7.0 -->","createdAt":"2026-12-28T00:00:00Z",
            "assets":[{"name":"Wisp-arm64-v8a.apk","abi":"arm64-v8a","sizeBytes":12345,
                "downloadUrl":"https://github.com/example/release.apk","sha256":"$sha"}]
        }"""
        val info = checkNotNull(AppUpdateLogic.parseFeedResponse(raw))
        assertEquals("2.8.0", info.versionName)
        assertEquals("https://github.com/example/release.apk", info.apkUrl)
        assertEquals(12345L, info.apkSizeBytes)
        assertEquals(sha, info.inlineSha256)
        assertEquals("2.7.0", info.minSupportedVersion)
        assertTrue(info.notes.startsWith("Fixes"))
        assertNull(AppUpdateLogic.parseFeedResponse(raw.replace(sha, "bad")))
        assertNull(AppUpdateLogic.parseFeedResponse(raw.replace("android", "windows")))
        assertNull(AppUpdateLogic.parseFeedResponse(raw.replace("true", "false")))
    }

    @Test
    fun updateFeed_parsesServerManifestAndGitHubForceDirective() {
        val serverJson = """
            {
              "version": "1.8.0",
              "minSupportedVersion": "1.7.0",
              "title": "Wisp 1.8.0",
              "notes": ["新增场景联动", "修复稳定性问题"],
              "releaseUrl": "https://cdn.example.com/wisp/1.8.0",
              "packages": [
                {
                  "abi": "arm64-v8a",
                  "name": "Wisp-1.8.0-arm64-v8a.apk",
                  "url": "https://cdn.example.com/wisp/Wisp-1.8.0-arm64-v8a.apk",
                  "size": 39100000,
                  "sha256": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
                },
                {
                  "abi": "armeabi-v7a",
                  "name": "Wisp-1.8.0-armeabi-v7a.apk",
                  "url": "https://cdn.example.com/wisp/Wisp-1.8.0-armeabi-v7a.apk",
                  "size": 38900000,
                  "sha256": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
                }
              ]
            }
        """.trimIndent()
        val parsed = AppUpdateLogic.parseFeedResponse(serverJson, listOf("armeabi-v7a"))
        assertNotNull(parsed)
        assertEquals("1.8.0", parsed!!.versionName)
        assertEquals("Wisp-1.8.0-armeabi-v7a.apk", parsed.apkName)
        assertEquals("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", parsed.inlineSha256)
        assertEquals("1.7.0", parsed.minSupportedVersion)
        assertTrue(parsed.isForceRequiredFor("1.6.1"))
        assertFalse(parsed.isForceRequiredFor("1.7.0"))

        val ghJson = """
            {
              "tag_name": "v1.7.2",
              "name": "Wisp v1.7.2",
              "body": "- 修复重要安全问题\n<!-- wisp-min-version: 1.7.0 -->",
              "html_url": "https://github.com/wispway/wisp/releases/tag/v1.7.2",
              "assets": [
                {
                  "name": "Wisp-1.7.2-arm64-v8a.apk",
                  "browser_download_url": "https://github.com/wispway/wisp/releases/download/v1.7.2/Wisp-1.7.2-arm64-v8a.apk",
                  "size": 39000000,
                  "digest": "sha256:cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"
                }
              ]
            }
        """.trimIndent()
        val gh = AppUpdateLogic.parseFeedResponse(ghJson, listOf("arm64-v8a"))
        assertNotNull(gh)
        assertEquals("1.7.0", gh!!.minSupportedVersion)
        assertTrue(gh.isForceRequiredFor("1.6.1"))
        assertFalse(gh.isForceRequiredFor("1.7.0"))
        // Invisible HTML directive must never leak into user-visible dialog bullets!
        assertEquals(listOf("修复重要安全问题"), AppUpdateLogic.formatDisplayNotes(gh.notes))
    }

    // --------------------------------------------------------- 2. Active + Manual Update Coordinator

    private class MemoryUpdatePrefs : UpdatePreferencePort {
        var lastChecked: Long = 0L
        var dismissed: String? = null
        override suspend fun lastCheckedAtMs(): Long = lastChecked
        override suspend fun dismissedVersion(): String? = dismissed
        override suspend fun recordCheckedAt(atMs: Long) { lastChecked = atMs }
        override suspend fun setDismissedVersion(versionName: String) { dismissed = versionName }
    }

    private fun releaseInfo(version: String, minSupported: String? = null) = UpdateReleaseInfo(
        tag = "v$version",
        versionName = version,
        title = "Wisp v$version",
        notes = "- 更新亮点",
        htmlUrl = "https://github.com/wispway/wisp/releases/tag/v$version",
        publishedAt = "",
        apkName = "Wisp-$version-arm64-v8a.apk",
        apkUrl = "https://github.com/wispway/wisp/releases/download/v$version/Wisp-$version-arm64-v8a.apk",
        apkSizeBytes = 39_000_000L,
        checksumUrl = null,
        inlineSha256 = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        minSupportedVersion = minSupported,
    )

    @Test
    fun updateCoordinator_activeRespectsCooldownAndOncePerVersion_manualOverridesBoth_andForceIgnoresDismissal() = runBlocking {
        var now = 1_000_000L
        val prefs = MemoryUpdatePrefs()
        val calls = AtomicInteger(0)
        var nextResult: UpdateCheckResult = UpdateCheckResult.Available(releaseInfo("1.8.0"))
        val coord = AppUpdateCoordinator(
            scope = this,
            client = object : AppUpdateClient {
                override suspend fun checkLatest(currentVersion: String): UpdateCheckResult {
                    calls.incrementAndGet()
                    return nextResult
                }
            },
            prefs = prefs,
            currentVersion = "1.7.0",
            clockMs = { now },
            cooldownMs = 10_000L,
        )

        // 1. First active check prompts once
        coord.checkAutomatically()
        assertEquals(1, calls.get())
        assertEquals("1.8.0", coord.state.value.dialogRelease?.versionName)
        assertFalse(coord.state.value.forceDialog)

        // 2. Dismiss optional update -> persists dismissed version, keeps availableRelease for About screen
        coord.dismissDialog()
        assertNull(coord.state.value.dialogRelease)
        assertEquals("1.8.0", coord.state.value.availableRelease?.versionName)

        // 3. Within cooldown -> active check skips network completely
        now += 5_000L
        assertNull(coord.checkAutomatically())
        assertEquals(1, calls.get())

        // 4. After cooldown -> active check runs, sees same dismissed 1.8.0, does NOT annoy user with popup again!
        now += 20_000L
        coord.checkAutomatically()
        assertEquals(2, calls.get())
        assertNull(coord.state.value.dialogRelease)

        // 5. Manual check ignores cooldown AND dismissal -> opens dialog immediately
        coord.checkManually()
        kotlinx.coroutines.yield()
        assertEquals(3, calls.get())
        assertEquals("1.8.0", coord.state.value.dialogRelease?.versionName)

        // 6. Force update (minSupported = 1.7.5 > 1.7.0) -> opens non-dismissible dialog even if dismissed!
        coord.dismissDialog()
        now += 30_000L
        prefs.dismissed = "1.8.1"
        nextResult = UpdateCheckResult.Available(releaseInfo("1.8.1", minSupported = "1.7.5"))
        coord.checkAutomatically()
        assertEquals("1.8.1", coord.state.value.dialogRelease?.versionName)
        assertTrue(coord.state.value.forceDialog)
        coord.dismissDialog() // blocked while forceDialog == true
        assertNotNull(coord.state.value.dialogRelease)
    }

    @Test
    fun updateCoordinator_deduplicatesConcurrentActiveAndManualChecks() = runBlocking {
        val gate = CompletableDeferred<UpdateCheckResult>()
        val calls = AtomicInteger(0)
        val coord = AppUpdateCoordinator(
            scope = this,
            client = object : AppUpdateClient {
                override suspend fun checkLatest(currentVersion: String): UpdateCheckResult {
                    calls.incrementAndGet()
                    return gate.await()
                }
            },
            prefs = MemoryUpdatePrefs(),
            currentVersion = "1.7.0",
        )
        val activeJob = async { coord.checkAutomatically() }
        kotlinx.coroutines.yield()
        coord.checkManually()
        kotlinx.coroutines.yield()
        assertEquals(1, calls.get())
        gate.complete(UpdateCheckResult.UpToDate("1.7.0"))
        activeJob.await()
        kotlinx.coroutines.yield()
        assertTrue(coord.state.value.upToDate)
    }

    // --------------------------------------------------------- 3. Dual-track Post-Edit Verification Evaluator

    private fun conn(
        id: String,
        pkg: String,
        domain: String,
        outbound: String,
        gen: Int,
        active: Boolean = true,
    ) = ConnectionUi(
        id = id,
        destination = "$domain:443",
        network = "tcp",
        protocol = "tls",
        rule = "",
        outbound = outbound,
        chain = listOf(outbound),
        upload = 100,
        download = 200,
        createdAtMs = 1_000L,
        packageNames = listOf(pkg),
        domain = domain,
        closedAtMs = if (active) 0L else 2_000L,
        sessionGeneration = gen,
    )

    @Test
    fun domainVerificationUsesTheSavedMatchTypeAndRequiresKnownExit() {
        val tracker = com.wisp.app.service.health.RoutingVerificationTracker()
        fun status(type: String, host: String, outbound: String = "direct"): VerificationStatus {
            tracker.watchDomain("p1", "demo.test", Targets.DIRECT, "直连", 5, type)
            val fresh = conn("new", "demo", host, outbound, gen = 5, active = true)
            return RoutingVerificationEvaluator.evaluate(tracker.watch.value!!, listOf(fresh), emptyList(), null).status
        }
        assertEquals(VerificationStatus.WAITING, status(RuleTypes.DOMAIN, "cdn.demo.test"))
        assertEquals(VerificationStatus.WAITING, status(RuleTypes.DOMAIN, "demo.test", ""))
        assertEquals(VerificationStatus.VERIFIED, status(RuleTypes.DOMAIN, "DEMO.TEST."))
        assertEquals(VerificationStatus.VERIFIED, status(RuleTypes.DOMAIN_SUFFIX, "cdn.demo.test"))
        assertEquals(VerificationStatus.WAITING, status(RuleTypes.DOMAIN_SUFFIX, "otherdemo.test"))
    }

    @Test
    fun routingVerificationEvaluator_distinguishesWaitingStaleVerifiedAndMismatched() {
        val cfg = WispConfig(
            id = "p1",
            name = "主力",
            nodes = listOf(ssNode("hk1", "香港 01", "hk1.example.com")),
            groups = listOf(Group("g_main", "默认代理", GroupType.SELECT, listOf("hk1"))),
            defaultProxy = "g_main",
        )
        val watch = RoutingVerificationWatch(
            profileId = "p1",
            kind = VerificationScopeKind.APP,
            targetKey = "com.uu.remote",
            displayName = "UU 远程",
            expectedRawTarget = Targets.DIRECT,
            expectedLabel = "直连",
            appliedGen = 5,
        )

        // 1. Waiting when no connections exist yet
        val waiting = RoutingVerificationEvaluator.evaluate(watch, emptyList(), emptyList(), cfg)
        assertEquals(VerificationStatus.WAITING, waiting.status)

        // 2. Lingering pre-edit proxy connection + verified post-edit direct connection -> STALE_REMAINING
        val stale = conn("c_old", "com.uu.remote", "uu.163.com", "hk1", gen = 4, active = true)
        val freshOk = conn("c_new", "com.uu.remote", "uu.163.com", "direct", gen = 5, active = true)
        val staleRes = RoutingVerificationEvaluator.evaluate(watch, listOf(stale, freshOk), emptyList(), cfg)
        assertEquals(VerificationStatus.STALE_REMAINING, staleRes.status)
        assertEquals(1, staleRes.stalePreEdit.size)
        assertEquals("c_old", staleRes.stalePreEdit.single().id)
        assertEquals(1, staleRes.matchedNewCount)

        // 3. After closing stale connection -> VERIFIED
        val verified = RoutingVerificationEvaluator.evaluate(watch, listOf(freshOk), emptyList(), cfg)
        assertEquals(VerificationStatus.VERIFIED, verified.status)
        assertTrue(verified.stalePreEdit.isEmpty())

        // 4. Post-edit connection still going through hk1 -> MISMATCHED
        val freshWrong = conn("c_bad", "com.uu.remote", "uu.163.com", "hk1", gen = 6, active = true)
        val mismatched = RoutingVerificationEvaluator.evaluate(watch, listOf(freshWrong), emptyList(), cfg)
        assertEquals(VerificationStatus.MISMATCHED, mismatched.status)
        assertEquals(1, mismatched.mismatchedNewCount)
        assertEquals("香港 01", mismatched.actualMismatchExit)
    }

    // --------------------------------------------------------- 4. PolicyTransactionCoordinator Rebind & Migrate

    @Test
    fun policyCoordinator_rebindPreservesRulesAndMigrateRepointsCleanly() = runBlocking {
        val store = PolicyStore(tempDir.newFolder("policy"))
        store.initialize()
        val hostCfg = WispConfig(
            id = "p_main",
            name = "主力",
            nodes = listOf(ssNode("hk1", "香港 01", "hk1.example.com")),
            groups = listOf(Group("g_main", "默认代理", GroupType.SELECT, listOf("hk1"))),
            defaultProxy = "g_main",
        )
        val nodeA = ssNode("us_old", "旧独享", "old.example.com")
        val nodeB = ssNode("us_new", "新家宽", "new.example.com")
        val srcCfg = WispConfig(id = "p_src", name = "自建", nodes = listOf(nodeA, nodeB), groups = emptyList(), defaultProxy = "us_old")
        val initialRef = AttachedNodeRef(
            id = "ext_1",
            sourceProfileId = "p_src",
            sourceNodeId = nodeA.id,
            paramHash = AttachedNodeResolver.nodeParamHash(nodeA),
            cachedNodeName = nodeA.name,
            cachedSourceName = "自建",
        )
        store.replaceState(
            store.current(),
            PolicyState(
                profiles = mapOf(
                    "p_main" to ProfilePolicy(
                        attachedNodes = listOf(initialRef),
                        personalRules = listOf(PersonalRule("r1", RuleTypes.DOMAIN, "claude.ai", initialRef.policyTarget)),
                        appPolicies = mapOf("com.openai.chatgpt" to initialRef.policyTarget),
                    ),
                ),
            ),
        )

        val coord = PolicyTransactionCoordinator(
            policyStore = store,
            host = object : PolicyTransactionCoordinator.Host {
                override fun canAssignApp(packageName: String) = true
                override fun isCurrent(profileId: String) = true
                override fun activeContext(): PolicyTransactionCoordinator.ActiveContext? = null
                override suspend fun loadConfig(profileId: String) = hostCfg
                override suspend fun resolveAttached(profileId: String, refs: List<AttachedNodeRef>) =
                    AttachedNodeResolver.resolve(profileId, refs, mapOf("p_src" to srcCfg), mapOf("p_src" to "自建"))
                override suspend fun applyCandidate(
                    epoch: Long,
                    profileId: String,
                    affectedPackages: Set<String>,
                    candidateState: PolicyState,
                    commit: suspend () -> Unit,
                ): Int? = null
                override fun log(message: String, isWarning: Boolean) {}
            },
            owner = this,
            mutex = Mutex(),
        )

        // 1. Toggle fail-closed onMissing = REJECT
        val fcRes = coord.setAttachedMissingPolicy("p_main", "ext_1", AttachedMissingPolicy.REJECT, initialRef)
        assertTrue(fcRes.ok)
        val afterFc = store.current().policyFor("p_main").attachedNodes.single()
        assertEquals(AttachedMissingPolicy.REJECT, afterFc.onMissing)

        // 2. Lossless rebind from nodeA -> nodeB keeps refId, onMissing=REJECT, and all rules/apps untouched!
        val rebindRes = coord.rebindAttachedNode("p_main", "ext_1", "p_src", nodeB, "自建", afterFc)
        assertTrue(rebindRes.ok)
        val afterRebind = store.current().policyFor("p_main")
        assertEquals("ext_1", afterRebind.attachedNodes.single().id)
        assertEquals("us_new", afterRebind.attachedNodes.single().sourceNodeId)
        assertEquals(AttachedMissingPolicy.REJECT, afterRebind.attachedNodes.single().onMissing)
        assertEquals("NODE:ext:ext_1", afterRebind.personalRules.single().target)
        assertEquals("NODE:ext:ext_1", afterRebind.appPolicies["com.openai.chatgpt"])

        // 3. Migrate & remove repoints all rules & apps to defaultProxy atomically
        val migRes = coord.migrateAndRemoveAttachedNode("p_main", "ext_1", PolicyTargets.PROXY, afterRebind.attachedNodes.single())
        assertTrue(migRes.ok)
        val afterMig = store.current().policyFor("p_main")
        assertTrue(afterMig.attachedNodes.isEmpty())
        assertEquals(PolicyTargets.PROXY, afterMig.personalRules.single().target)
        assertEquals(PolicyTargets.PROXY, afterMig.appPolicies["com.openai.chatgpt"])
    }
}
