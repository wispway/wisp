package com.wisp.app

import com.wisp.app.corebridge.CoreConnection
import com.wisp.app.data.AppSettings
import com.wisp.app.data.SettingsResolver
import com.wisp.app.data.ConnectionStore
import com.wisp.app.data.PolicyStore
import com.wisp.app.feature.connections.AppBucketKind
import com.wisp.app.feature.connections.HitLayer
import com.wisp.app.feature.connections.RoutingIssueAction
import com.wisp.app.feature.connections.aggregateConnectionsByApp
import com.wisp.app.feature.connections.filterAppGroups
import com.wisp.app.feature.connections.stabilizeAppGroups
import com.wisp.app.feature.connections.summarizeExits
import com.wisp.app.feature.connections.translateRuleReason
import com.wisp.app.feature.connections.verifyAppRouting
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.ConnectionUi
import com.wisp.app.service.policy.AppPolicyCoordinator
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.PerAppMode
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.RuleSet
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyEngine
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.Scheme
import com.wisp.core.policy.TemporaryRules
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit coverage for v0.7.0 per-app aggregation, rule translation, verification and coordinator (CONTRACT §14). */
class AppRoutingTest {
    private val config = WispConfig(
        id = "p_main",
        name = "主力订阅",
        nodes = listOf(
            Node(id = "n_hk", name = "香港 01"),
            Node(id = "n_jp", name = "日本 02"),
        ),
        groups = listOf(
            Group(id = "g_default", name = "默认代理", type = GroupType.SELECT, members = listOf("n_hk", "n_jp")),
        ),
        defaultProxy = "g_default",
        ruleSets = listOf(RuleSet(id = "rs_stream", name = "流媒体规则")),
    )

    private fun coreConn(
        id: String,
        dest: String = "api.example.com:443",
        pkgs: List<String> = listOf("com.app.a"),
        outbound: String = "n_jp",
        chain: List<String> = listOf("g_default", outbound),
        rule: String = "",
        createdAtMs: Long = 10_000L,
        closedAtMs: Long = 0L,
    ) = CoreConnection(
        id = id, inbound = "tun-in", inboundType = "tun", network = "tcp", protocol = "tls",
        source = "172.19.0.1:50000", destination = dest, domain = dest.substringBefore(':'),
        rule = rule, outbound = outbound, outboundType = "shadowsocks", chain = chain,
        upload = 100, download = 200, createdAtMs = createdAtMs, packageNames = pkgs, closedAtMs = closedAtMs,
    )

    private fun uiConn(
        id: String,
        dest: String = "api.example.com:443",
        pkgs: List<String> = listOf("com.app.a"),
        outbound: String = "n_jp",
        chain: List<String> = listOf("g_default", outbound),
        rule: String = "",
        createdAtMs: Long = 10_000L,
        closedAtMs: Long = 0L,
        gen: Int = 0,
    ) = ConnectionUi(
        id = id, destination = dest, network = "tcp", protocol = "tls",
        rule = rule, outbound = outbound, chain = chain,
        upload = 100, download = 200, createdAtMs = createdAtMs,
        packageNames = pkgs, domain = dest.substringBefore(':'),
        destinationAddress = dest, source = "172.19.0.1:50000",
        closedAtMs = closedAtMs, sessionGeneration = gen,
    )

    // ---------------------------------------------------------------- ConnectionStore memory & generation

    @Test
    fun storeKeepsFullActiveForAggregationTracksRecentClosedAndAdvancesGenerationOnSoftReload() {
        var now = 100_000L
        val store = ConnectionStore { now }

        // 230 active connections: display caps at 200, allActive keeps full 230 for accurate per-app counts.
        val bulk = (1..230).map { coreConn("c$it", createdAtMs = now + it) }
        store.update(bulk)
        assertEquals(230, store.total.value)
        assertEquals(200, store.connections.value.size)
        assertEquals(230, store.allActive.value.size)
        assertEquals(0, store.recentClosed.value.size)

        // Reset session, then verify short-lived closed capture + soft-reload generation transition.
        store.clear()
        now += 1_000L
        val shortClosed = coreConn("short1", pkgs = listOf("com.netease.uuremote"), outbound = "direct", chain = listOf("direct"), createdAtMs = now - 200, closedAtMs = now - 50)
        store.update(listOf(coreConn("long1", createdAtMs = now - 500), shortClosed))
        assertEquals(1, store.total.value)
        assertTrue(store.recentClosed.value.any { it.id == "short1" && it.sessionGeneration == 0 })

        // Soft reload demotes active into recentClosed and advances generation to 1.
        now += 1_000L
        val newGen = store.demoteActiveForSoftReload()
        assertEquals(1, newGen)
        assertEquals(0, store.total.value)
        assertTrue(store.recentClosed.value.any { it.id == "long1" && it.sessionGeneration == 0 })

        // Post-reload connection gets generation 1.
        now += 500L
        store.update(listOf(coreConn("post1", outbound = "direct", chain = listOf("direct"), createdAtMs = now)))
        assertEquals(1, store.allActive.value.single().sessionGeneration)

        // Aging past RECENT_WINDOW_MS evicts closed items; clear wipes everything and resets generation.
        now += ConnectionStore.RECENT_WINDOW_MS + 1_000L
        store.update(listOf(coreConn("post1", outbound = "direct", chain = listOf("direct"), createdAtMs = now - 1000)))
        assertTrue(store.recentClosed.value.isEmpty())

        store.clear()
        assertEquals(0, store.generation)
        assertEquals(0, store.total.value)
        assertTrue(store.allActive.value.isEmpty())
        assertTrue(store.recentClosed.value.isEmpty())
    }

    // ---------------------------------------------------------------- Rule translation

    @Test
    fun translatesKernelRulesIntoHumanReasonsAcrossAllLayers() {
        val temp = TemporaryRules.create("te1", config.id, "temp.example.com", Targets.DIRECT, 1000L, null, "s1")!!
        val policy = ProfilePolicy(
            personalRules = listOf(PersonalRule("pr1", RuleTypes.DOMAIN_SUFFIX, "corp.internal", Targets.DIRECT)),
            appPolicies = mapOf("com.custom.app" to Targets.DIRECT),
        )
        val effective = PolicyEngine.build(
            config = config,
            scheme = Scheme.SMART,
            policy = policy,
            adSettings = AdSettings(enabled = true),
            temporaryRules = listOf(temp),
        )

        val domDomestic = translateRuleReason(uiConn("1", rule = "rule_set=policy-domestic-domains => direct"), config, effective, ProxyMode.RULE)
        assertEquals("智能分流 · 国内域名", domDomestic.summary)
        assertEquals(HitLayer.SCHEME_OR_ORIGINAL, domDomestic.layer)

        val ipDomestic = translateRuleReason(uiConn("2", rule = "rule_set=[policy-domestic-ips]"), config, effective, ProxyMode.RULE)
        assertEquals("智能分流 · 国内 IP", ipDomestic.summary)

        val ad = translateRuleReason(uiConn("3", rule = "(rule_set=policy-ad-block && !rule_set=policy-ad-allow)"), config, effective, ProxyMode.RULE)
        assertEquals(HitLayer.AD, ad.layer)

        val appOverride = translateRuleReason(uiConn("4", rule = "package_name=com.custom.app => direct"), config, effective, ProxyMode.RULE)
        assertEquals("应用分流", appOverride.summary)
        assertEquals(HitLayer.APP_POLICY, appOverride.layer)

        val smartApp = translateRuleReason(uiConn("5", rule = "package_name=[com.netease.uuremote]"), config, effective, ProxyMode.RULE)
        assertEquals("智能分流 · 内置直连", smartApp.summary)
        assertEquals(HitLayer.SMART_APP, smartApp.layer)

        val tempHit = translateRuleReason(uiConn("6", rule = "domain=temp.example.com"), config, effective, ProxyMode.RULE)
        assertEquals(HitLayer.TEMPORARY, tempHit.layer)
        assertTrue(tempHit.summary.contains("临时例外"))

        val personalHit = translateRuleReason(uiConn("7", rule = "domain_suffix=corp.internal => direct"), config, effective, ProxyMode.RULE)
        assertEquals(HitLayer.PERSONAL, personalHit.layer)
        assertTrue(personalHit.summary.contains("个人规则"))

        val ruleSetHit = translateRuleReason(uiConn("8", rule = "rule_set=rs_stream"), config, effective, ProxyMode.RULE)
        assertEquals("规则集 · 流媒体规则", ruleSetHit.summary)

        val smartFallback = translateRuleReason(uiConn("9", rule = "final"), config, effective, ProxyMode.RULE)
        assertEquals("智能分流 · 兜底", smartFallback.summary)
        assertEquals(HitLayer.FINAL_FALLBACK, smartFallback.layer)

        val globalMode = translateRuleReason(uiConn("10", rule = ""), config, null, ProxyMode.GLOBAL)
        assertEquals("全局模式", globalMode.summary)
        assertEquals(HitLayer.GLOBAL, globalMode.layer)
    }

    // ---------------------------------------------------------------- Aggregation & stability

    @Test
    fun aggregatesByUniquePackageDisambiguatesSameNamesAndIsolatesSharedAndUnknown() {
        val active = listOf(
            uiConn("1", pkgs = listOf("com.wechat.main"), outbound = "direct", chain = listOf("direct")),
            uiConn("2", pkgs = listOf("com.wechat.clone"), outbound = "n_hk", chain = listOf("g_default", "n_hk")),
            uiConn("3", pkgs = listOf("com.chrome"), outbound = "direct", chain = listOf("direct")),
            uiConn("4", pkgs = listOf("com.chrome"), outbound = "n_jp", chain = listOf("g_default", "n_jp")),
            uiConn("5", pkgs = listOf("com.sys.a", "com.sys.b"), outbound = "direct", chain = listOf("direct")),
            uiConn("6", pkgs = emptyList(), outbound = "unknown_tag", chain = emptyList()),
        )
        val labels = mapOf(
            "com.wechat.main" to "微信",
            "com.wechat.clone" to "微信", // duplicate display name, distinct package
            "com.chrome" to "Chrome",
        )
        val groups = aggregateConnectionsByApp(active, emptyList(), config, labels, mapOf("com.wechat.clone" to PolicyTargets.node("n_hk")))

        val mainWechat = groups.single { it.packageName == "com.wechat.main" }
        val cloneWechat = groups.single { it.packageName == "com.wechat.clone" }
        assertTrue(mainWechat.showPackageDisambiguator)
        assertTrue(cloneWechat.showPackageDisambiguator)
        assertEquals("直连", mainWechat.exitSummary.label)
        assertEquals("香港 01", cloneWechat.exitSummary.label)

        val chrome = groups.single { it.packageName == "com.chrome" }
        assertFalse(chrome.showPackageDisambiguator)
        assertTrue(chrome.exitSummary.isMixed)
        assertEquals("混合", chrome.exitSummary.label)
        assertTrue(chrome.exitSummary.distinctExits.any { it.label == "直连" } && chrome.exitSummary.distinctExits.any { it.label == "日本 02" })

        val shared = groups.single { it.kind == AppBucketKind.SHARED }
        val unknown = groups.single { it.kind == AppBucketKind.UNKNOWN }
        assertFalse(shared.editable)
        assertFalse(unknown.editable)
        assertTrue(unknown.exitSummary.hasUnknown)
        assertEquals("未知", unknown.exitSummary.label)

        // Multiple distinct exits summarize cleanly as "混合" (individual flows show exact exit in detail)
        val three = summarizeExits(
            listOf(
                uiConn("a", outbound = "direct", chain = listOf("direct")),
                uiConn("b", outbound = "n_hk", chain = listOf("n_hk")),
                uiConn("c", outbound = "n_jp", chain = listOf("n_jp")),
            ),
            config,
        )
        assertTrue(three.isMixed)
        assertEquals("混合", three.label)

        // Post-change aggregation uses generation watermark so pre-change flows do not pollute the list summary.
        val preFlow = uiConn("pre", pkgs = listOf("com.uu"), outbound = "n_jp", chain = listOf("g_default", "n_jp"), closedAtMs = 9_000L, gen = 0)
        val waitingList = aggregateConnectionsByApp(
            emptyList(), listOf(preFlow), config, mapOf("com.uu" to "UU 远程"),
            mapOf("com.uu" to Targets.DIRECT), mapOf("com.uu" to 1),
        )
        assertEquals("等待新连接", waitingList.single().exitSummary.label)

        val postFlow = uiConn("post", pkgs = listOf("com.uu"), outbound = "direct", chain = listOf("direct"), closedAtMs = 11_000L, gen = 1)
        val afterList = aggregateConnectionsByApp(
            emptyList(), listOf(preFlow, postFlow), config, mapOf("com.uu" to "UU 远程"),
            mapOf("com.uu" to Targets.DIRECT), mapOf("com.uu" to 1),
        )
        assertEquals("直连", afterList.single().exitSummary.label)
        assertEquals(1, afterList.single().recentCount)
    }

    @Test
    fun stabilizeOrderPreventsRowJumpingWhenCountsFluctuateAndFilterPreservesOrder() {
        val t1 = listOf(
            uiConn("1", pkgs = listOf("com.a"), outbound = "direct", chain = listOf("direct")),
            uiConn("2", pkgs = listOf("com.a"), outbound = "direct", chain = listOf("direct")),
            uiConn("3", pkgs = listOf("com.b"), outbound = "n_hk", chain = listOf("n_hk")),
        )
        val g1 = aggregateConnectionsByApp(t1, emptyList(), config, mapOf("com.a" to "Alpha", "com.b" to "Beta"), emptyMap())
        val (ordered1, seen1) = stabilizeAppGroups(g1, emptyList())
        assertEquals(listOf("com.a", "com.b"), ordered1.map { it.packageName })

        // Next tick: Beta temporarily has more connections than Alpha, yet Alpha keeps its slot.
        val t2 = listOf(
            uiConn("1", pkgs = listOf("com.a"), outbound = "direct", chain = listOf("direct")),
            uiConn("3", pkgs = listOf("com.b"), outbound = "n_hk", chain = listOf("n_hk")),
            uiConn("4", pkgs = listOf("com.b"), outbound = "n_hk", chain = listOf("n_hk")),
            uiConn("5", pkgs = listOf("com.b"), outbound = "n_hk", chain = listOf("n_hk")),
        )
        val g2 = aggregateConnectionsByApp(t2, emptyList(), config, mapOf("com.a" to "Alpha", "com.b" to "Beta"), emptyMap())
        val (ordered2, _) = stabilizeAppGroups(g2, seen1)
        assertEquals(listOf("com.a", "com.b"), ordered2.map { it.packageName })

        // Filter by exit kind 1 (proxy) returns only Beta; clearing returns both.
        val proxyOnly = filterAppGroups(ordered2, "", 1, config)
        assertEquals(listOf("com.b"), proxyOnly.map { it.packageName })
        assertEquals(2, filterAppGroups(ordered2, "", 0, config).size)
    }

    // ---------------------------------------------------------------- Verification state machine

    @Test
    fun verificationIsSilentWhenHealthyAndSeparatesPreAndPostChangeConnections() {
        val pkg = "com.netease.uuremote"
        val applied = PolicyEngine.build(
            config = config,
            scheme = Scheme.SMART,
            policy = ProfilePolicy(appPolicies = mapOf(pkg to Targets.DIRECT)),
        )
        val eff = EffectiveSettings(perAppMode = PerAppMode.ALL, appRoutingSupported = true)

        // Immediately after soft reload (gen=1): only old gen=0 proxy flow exists -> awaiting new connections, no fake success.
        val oldFlow = uiConn("old", pkgs = listOf(pkg), outbound = "n_jp", chain = listOf("g_default", "n_jp"), closedAtMs = 9_000L, gen = 0)
        val waiting = verifyAppRouting(
            packageName = pkg, config = config, configuredRaw = Targets.DIRECT, scheme = Scheme.SMART,
            targetProfileId = config.id, runningProfileId = config.id, phase = ConnPhase.CONNECTED,
            activeMode = ProxyMode.RULE, selectedMode = ProxyMode.RULE, appliedPolicy = applied,
            appliedEffective = eff, desiredEffective = eff, policyDirty = false, appRoutingSupported = true,
            appConnections = listOf(oldFlow), appliedGen = 1,
        )
        assertNull(waiting.issue)
        assertTrue(waiting.awaitingNewConnections)
        assertEquals(1, waiting.preChangeConnections.size)
        assertTrue(waiting.postChangeConnections.isEmpty())

        // New post-change flow arrives via direct -> verified, completely quiet (issue == null).
        val newFlow = uiConn("new", pkgs = listOf(pkg), outbound = "direct", chain = listOf("direct"), rule = "package_name=$pkg", gen = 1)
        val verified = verifyAppRouting(
            packageName = pkg, config = config, configuredRaw = Targets.DIRECT, scheme = Scheme.SMART,
            targetProfileId = config.id, runningProfileId = config.id, phase = ConnPhase.CONNECTED,
            activeMode = ProxyMode.RULE, selectedMode = ProxyMode.RULE, appliedPolicy = applied,
            appliedEffective = eff, desiredEffective = eff, policyDirty = false, appRoutingSupported = true,
            appConnections = listOf(oldFlow, newFlow), appliedGen = 1,
        )
        assertNull(verified.issue)
        assertFalse(verified.awaitingNewConnections)
        assertEquals("直连", verified.newExitSummary.label)
    }

    @Test
    fun verificationSurfacesGlobalScopeDirtyFallbackAndHigherPriorityRuleOverrides() {
        val pkg = "com.demo.app"
        val effAll = EffectiveSettings(perAppMode = PerAppMode.ALL, appRoutingSupported = true)
        val effExcluded = EffectiveSettings(perAppMode = PerAppMode.DISALLOW, disallowPackages = listOf(pkg), appRoutingSupported = true)

        // 1. Global mode -> explicit reason + switch-to-rule action.
        val globalCheck = verifyAppRouting(
            packageName = pkg, config = config, configuredRaw = Targets.DIRECT, scheme = Scheme.SMART,
            targetProfileId = config.id, runningProfileId = config.id, phase = ConnPhase.CONNECTED,
            activeMode = ProxyMode.GLOBAL, selectedMode = ProxyMode.GLOBAL, appliedPolicy = null,
            appliedEffective = effAll, desiredEffective = effAll, policyDirty = false, appRoutingSupported = true,
            appConnections = emptyList(), appliedGen = null,
        )
        assertEquals(RoutingIssueAction.SWITCH_TO_RULE_MODE, globalCheck.issue?.action)

        // 2. Outside VPN scope with proxy override -> open VPN scope action.
        val outOfScope = verifyAppRouting(
            packageName = pkg, config = config, configuredRaw = PolicyTargets.node("n_hk"), scheme = Scheme.SMART,
            targetProfileId = config.id, runningProfileId = config.id, phase = ConnPhase.CONNECTED,
            activeMode = ProxyMode.RULE, selectedMode = ProxyMode.RULE, appliedPolicy = PolicyEngine.build(config, Scheme.SMART),
            appliedEffective = effExcluded, desiredEffective = effExcluded, policyDirty = false, appRoutingSupported = true,
            appConnections = emptyList(), appliedGen = null,
        )
        assertFalse(outOfScope.inVpnScope)
        assertEquals(RoutingIssueAction.OPEN_VPN_SCOPE, outOfScope.issue?.action)

        // 3. Saved in store but not yet applied to running kernel -> reload action.
        val dirtyCheck = verifyAppRouting(
            packageName = pkg, config = config, configuredRaw = Targets.DIRECT, scheme = Scheme.SMART,
            targetProfileId = config.id, runningProfileId = config.id, phase = ConnPhase.CONNECTED,
            activeMode = ProxyMode.RULE, selectedMode = ProxyMode.RULE, appliedPolicy = PolicyEngine.build(config, Scheme.SMART),
            appliedEffective = effAll, desiredEffective = effAll, policyDirty = true, appRoutingSupported = true,
            appConnections = emptyList(), appliedGen = null,
        )
        assertEquals(RoutingIssueAction.RELOAD_POLICY, dirtyCheck.issue?.action)

        // 4. Target node removed after subscription update -> fallback detected + repick action.
        val missingPolicy = PolicyEngine.build(
            config = config, scheme = Scheme.SMART,
            policy = ProfilePolicy(appPolicies = mapOf(pkg to PolicyTargets.node("n_deleted"))),
        )
        val fallbackCheck = verifyAppRouting(
            packageName = pkg, config = config, configuredRaw = PolicyTargets.node("n_deleted"), scheme = Scheme.SMART,
            targetProfileId = config.id, runningProfileId = config.id, phase = ConnPhase.CONNECTED,
            activeMode = ProxyMode.RULE, selectedMode = ProxyMode.RULE, appliedPolicy = missingPolicy,
            appliedEffective = effAll, desiredEffective = effAll, policyDirty = false, appRoutingSupported = true,
            appConnections = emptyList(), appliedGen = null,
        )
        assertEquals(RoutingIssueAction.REPICK_TARGET, fallbackCheck.issue?.action)

        // 5. Higher-priority personal rule captures a post-change connection of a DIRECT app -> names the rule!
        val personalOverridePolicy = PolicyEngine.build(
            config = config,
            scheme = Scheme.SMART,
            policy = ProfilePolicy(
                personalRules = listOf(PersonalRule("pr1", RuleTypes.DOMAIN_SUFFIX, "googleapis.com", PolicyTargets.PROXY)),
                appPolicies = mapOf(pkg to Targets.DIRECT),
            ),
        )
        val hijackedFlow = uiConn(
            "hijacked", dest = "fonts.googleapis.com:443", pkgs = listOf(pkg),
            outbound = "n_jp", chain = listOf("g_default", "n_jp"),
            rule = "domain_suffix=googleapis.com => g_default", gen = 1,
        )
        val overrideCheck = verifyAppRouting(
            packageName = pkg, config = config, configuredRaw = Targets.DIRECT, scheme = Scheme.SMART,
            targetProfileId = config.id, runningProfileId = config.id, phase = ConnPhase.CONNECTED,
            activeMode = ProxyMode.RULE, selectedMode = ProxyMode.RULE, appliedPolicy = personalOverridePolicy,
            appliedEffective = effAll, desiredEffective = effAll, policyDirty = false, appRoutingSupported = true,
            appConnections = listOf(hijackedFlow), appliedGen = 1,
        )
        assertNotNull(overrideCheck.issue)
        assertTrue(overrideCheck.issue!!.reason.contains("个人规则"))
        assertTrue(overrideCheck.issue!!.reason.contains("googleapis.com"))
    }

    // ---------------------------------------------------------------- AppPolicyCoordinator transaction

    private class FakeHost(
        var ctx: AppPolicyCoordinator.ActiveContext? = AppPolicyCoordinator.ActiveContext(1L, "p_main", true),
        var cfg: WispConfig? = null,
        var mode: String = "ok", // ok | no_commit_fail | fail_after_commit
    ) : AppPolicyCoordinator.Host {
        var gen = 0
        var beforeCommit: suspend () -> Unit = {}
        val appliedPolicies = mutableListOf<ProfilePolicy>()

        var installed = true
        override fun canAssign(packageName: String) = installed
        override fun isCurrent(profileId: String) = ctx?.profileId == profileId
        override fun activeContext(): AppPolicyCoordinator.ActiveContext? = ctx
        override suspend fun loadConfig(profileId: String): WispConfig? = cfg?.takeIf { it.id == profileId }
        override suspend fun applyCandidate(
            epoch: Long,
            profileId: String,
            affectedPackages: Set<String>,
            candidatePolicy: ProfilePolicy,
            commit: suspend () -> Unit,
        ): Int? {
            appliedPolicies += candidatePolicy
            if (mode == "no_commit_fail") return null
            beforeCommit()
            commit()
            if (mode == "fail_after_commit") return null
            return ++gen
        }

        override fun log(message: String, isWarning: Boolean) = Unit
    }

    @Test
    fun coordinatorValidatesTargetsAppliesAtomicallyRollsBackOnFailureAndRespectsOfflineMode() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("wisp-app-policy-test").toFile()
        try {
            val store = PolicyStore(dir).apply { initialize() }
            val host = FakeHost(cfg = config)
            val coord = AppPolicyCoordinator(store, host, this)

            // Rejects missing profile or vanished node without touching store or kernel.
            assertFalse(coord.setAppPolicy("p_missing", "com.demo", Targets.DIRECT).ok)
            assertFalse(coord.setAppPolicy(config.id, "com.demo", PolicyTargets.node("n_gone")).ok)
            assertEquals(0, host.appliedPolicies.size)
            assertTrue(store.policyFor(config.id).appPolicies.isEmpty())

            // Kernel rejects before commit -> store untouched.
            host.mode = "no_commit_fail"
            assertFalse(coord.setAppPolicy(config.id, "com.demo", Targets.DIRECT).ok)
            assertTrue(store.policyFor(config.id).appPolicies.isEmpty())

            // Kernel fails after commit -> rollback restores previous policy.
            host.mode = "ok"
            val first = coord.setAppPolicy(config.id, "com.demo", Targets.DIRECT)
            assertTrue(first.ok && first.appliedLive && first.appliedGeneration == 1)
            assertEquals(Targets.DIRECT, store.policyFor(config.id).appPolicies["com.demo"])

            host.mode = "fail_after_commit"
            val failedSwitch = coord.setAppPolicy(config.id, "com.demo", PolicyTargets.node("n_hk"))
            assertFalse(failedSwitch.ok)
            assertEquals(Targets.DIRECT, store.policyFor(config.id).appPolicies["com.demo"])

            // Global mode or disconnected: persists without invoking kernel reload (never starts VPN / switches mode).
            host.mode = "ok"
            host.ctx = AppPolicyCoordinator.ActiveContext(1L, config.id, isRuleMode = false)
            val beforeReloads = host.appliedPolicies.size
            val inGlobal = coord.setAppPolicy(config.id, "com.other", PolicyTargets.node("n_jp"))
            assertTrue(inGlobal.ok && !inGlobal.appliedLive)
            assertEquals(beforeReloads, host.appliedPolicies.size)
            assertEquals(PolicyTargets.node("n_jp"), store.policyFor(config.id).appPolicies["com.other"])

            // Live RULE mode resetAll clears all exceptions atomically, and rolls back if reload fails.
            host.ctx = AppPolicyCoordinator.ActiveContext(1L, config.id, isRuleMode = true)
            host.mode = "fail_after_commit"
            assertFalse(coord.resetAll(config.id).ok)
            assertEquals(2, store.policyFor(config.id).appPolicies.size)

            host.mode = "ok"
            val reset = coord.resetAll(config.id)
            assertTrue(reset.ok && reset.appliedLive)
            assertTrue(store.policyFor(config.id).appPolicies.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun coordinatorSerializesConcurrentUpdates() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("wisp-app-policy-serial").toFile()
        try {
            val store = PolicyStore(dir).apply { initialize() }
            val host = FakeHost(cfg = config)
            val coord = AppPolicyCoordinator(store, host, this)

            val entered = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            host.beforeCommit = {
                entered.complete(Unit)
                resume.await()
            }
            val first = async { coord.setAppPolicy(config.id, "com.a", Targets.DIRECT) }
            entered.await()
            host.beforeCommit = {}
            val second = async { coord.setAppPolicy(config.id, "com.b", PolicyTargets.node("n_hk")) }
            resume.complete(Unit)

            assertTrue(first.await().ok)
            assertTrue(second.await().ok)
            assertEquals(
                mapOf("com.a" to Targets.DIRECT, "com.b" to PolicyTargets.node("n_hk")),
                store.policyFor(config.id).appPolicies,
            )
        } finally {
            dir.deleteRecursively()
        }
    }


    @Test
    fun repeatedClosedSnapshotsNeverConfirmANewPolicyEvenAfterTwoReloads() {
        val store = ConnectionStore { 12_000L }
        val one = coreConn("old", createdAtMs = 10_000L)
        val closed = coreConn("short", closedAtMs = 11_000L)
        store.update(listOf(one, closed))
        store.demoteActiveForSoftReload()
        store.update(listOf(one.copy(closedAtMs = 12_000L), closed))
        store.demoteActiveForSoftReload()
        store.update(listOf(closed, one.copy(closedAtMs = 12_000L), coreConn("fresh", createdAtMs = 12_000L)))
        assertEquals(listOf(0, 0), store.recentClosed.value.map { it.sessionGeneration })
        assertEquals(2, store.allActive.value.single().sessionGeneration)
    }

    @Test
    fun unknownDoesNotCountAsASecondExit() {
        val exits = summarizeExits(listOf(uiConn("a"), uiConn("b", outbound = "", chain = emptyList())), config)
        assertTrue(exits.hasUnknown)
        assertFalse(exits.isMixed)
        assertTrue(exits.label.contains("日本 02"))
    }

    @Test
    fun sameLabelDoesNotMergeDifferentExitIds() {
        val cfg = config.copy(nodes = config.nodes.map { it.copy(name = "线路") })
        val exits = summarizeExits(listOf(uiConn("a"), uiConn("b", outbound = "n_hk")), cfg)
        assertTrue(exits.isMixed)
        assertEquals("混合", exits.label)
    }

    @Test
    fun filterCannotCombineEvidenceFromTwoFlowsOrFromBeforeEdit() {
        val pkg = "com.app.a"
        val active = listOf(uiConn("a", dest = "now.org", gen = 1), uiConn("b", dest = "other.org", outbound = "direct", gen = 1))
        val recent = listOf(uiConn("old", dest = "old.org", outbound = "direct", closedAtMs = 11_000))
        val groups = aggregateConnectionsByApp(active, recent, config, emptyMap(), emptyMap(), mapOf(pkg to 1))
        assertTrue(filterAppGroups(groups, "now.org", 2, config).isEmpty())
        assertTrue(filterAppGroups(groups, "old.org", 2, config).isEmpty())
        assertEquals(1, filterAppGroups(groups, "other.org", 2, config).size)
        val switched = aggregateConnectionsByApp(active.take(1), recent, config, emptyMap(), emptyMap(), mapOf(pkg to 1))
        assertTrue(filterAppGroups(switched, "", 2, config).isEmpty())
    }

    @Test
    fun stalePolicyCommitIsRefusedWhenTargetChangesDuringApply() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("wisp-stale-policy").toFile()
        try {
            val store = PolicyStore(dir).apply { initialize() }
            val host = FakeHost(cfg = config)
            val coordinator = AppPolicyCoordinator(store, host, this)
            host.beforeCommit = { host.cfg = config.copy(nodes = config.nodes.drop(1)) }
            val res = coordinator.setAppPolicy(config.id, "com.demo", PolicyTargets.node("n_hk"))
            assertFalse(res.ok)
            assertTrue(store.policyFor(config.id).appPolicies.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun failedCommitNeverRollsBackUnrelatedChanges() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("wisp-overlap-policy").toFile()
        try {
            val store = PolicyStore(dir).apply { initialize() }
            val host = FakeHost(cfg = config, mode = "fail_after_commit")
            val coordinator = AppPolicyCoordinator(store, host, this)
            host.beforeCommit = { store.setAppPolicy(config.id, "com.another", Targets.DIRECT) }
            assertFalse(coordinator.setAppPolicy(config.id, "com.demo", PolicyTargets.node("n_hk")).ok)
            assertEquals(mapOf("com.another" to Targets.DIRECT), store.policyFor(config.id).appPolicies)
        } finally {
            dir.deleteRecursively()
        }
    }


    @Test
    fun idleWindowExpiresAndReusedIdIsANewFlow() {
        val store = ConnectionStore { 12_000L }
        store.update(listOf(coreConn("a")))
        store.demoteActiveForSoftReload()
        store.update(listOf(coreConn("a", createdAtMs = 12_001L)))
        assertEquals(1, store.allActive.value.single().sessionGeneration)
        assertEquals(0, store.recentClosed.value.single().sessionGeneration)
        store.expireRecent(12_001L + ConnectionStore.RECENT_WINDOW_MS)
        assertTrue(store.recentClosed.value.isEmpty())
        assertEquals(1, store.total.value)
    }

    @Test
    fun excludeOneNeverActivatesDormantExclusionsOrAnEmptyAllowlist() {
        val settings = AppSettings(allowPackages = setOf("a", "removed"), disallowPackages = setOf("b"))
        fun exclude(mode: PerAppMode) = SettingsResolver.excludingApp(settings.copy(perAppMode = mode), "a") { it != "removed" }
        assertEquals(setOf("a"), exclude(PerAppMode.ALL)?.disallowPackages)
        assertEquals(setOf("a", "b"), exclude(PerAppMode.DISALLOW)?.disallowPackages)
        assertNull(exclude(PerAppMode.ALLOW))
        val valid = SettingsResolver.excludingApp(settings.copy(perAppMode = PerAppMode.ALLOW), "a") { true }
        assertEquals(setOf("removed"), valid?.allowPackages)
    }

    @Test
    fun closingSheetDoesNotCancelConfirmedApply() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("wisp-dismiss").toFile()
        try {
            val store = PolicyStore(dir).apply { initialize() }
            val host = FakeHost(cfg = config)
            val coordinator = AppPolicyCoordinator(store, host, this)
            val entered = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            host.beforeCommit = { entered.complete(Unit); resume.await() }
            val caller = async { coordinator.setAppPolicy(config.id, "com.demo", Targets.DIRECT) }
            entered.await()
            caller.cancel()
            resume.complete(Unit)
            host.beforeCommit = {}
            assertTrue(coordinator.setAppPolicy(config.id, "com.other", Targets.DIRECT).ok)
            assertEquals(Targets.DIRECT, store.policyFor(config.id).appPolicies["com.demo"])
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun staleSourceOrMissingPackageCannotApplyButUninstalledOverrideCanBeCleared() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("wisp-source").toFile()
        try {
            val store = PolicyStore(dir).apply { initialize() }
            val host = FakeHost(cfg = config)
            val coordinator = AppPolicyCoordinator(store, host, this)
            assertFalse(coordinator.setAppPolicy(config.id, "com.demo", Targets.DIRECT, config.copy(nodes = emptyList())).ok)
            host.ctx = AppPolicyCoordinator.ActiveContext(2L, "other", true)
            assertFalse(coordinator.setAppPolicy(config.id, "com.demo", Targets.DIRECT, requireCurrent = true).ok)
            assertTrue(coordinator.setAppPolicy(config.id, "com.demo", Targets.DIRECT).ok)
            host.installed = false
            assertFalse(coordinator.setAppPolicy(config.id, "com.demo", PolicyTargets.PROXY).ok)
            assertTrue(coordinator.setAppPolicy(config.id, "com.demo", null).ok)
            assertTrue(store.policyFor(config.id).appPolicies.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }


    @Test
    fun endingAFlowDoesNotReorderAppsAndLeavingWindowForgetsRank() {
        val a = uiConn("a", pkgs = listOf("com.a"))
        val b = uiConn("b", pkgs = listOf("com.b"))
        val old = listOf("app:com.a", "app:com.b", "app:expired")
        val groups = aggregateConnectionsByApp(listOf(b), listOf(a.copy(closedAtMs = 11_000)), config, emptyMap(), emptyMap())
        val (ordered, next) = stabilizeAppGroups(groups, old)
        assertEquals(old.take(2), next)
        assertEquals(listOf("com.a", "com.b"), ordered.map { it.packageName })
    }

    @Test
    fun sharedNodeMembershipDoesNotProveTheExpectedGroupWasUsed() {
        val pkg = "com.app.a"
        val cfg = config.copy(groups = config.groups + config.groups.first().copy(id = "g_other", name = "其他"))
        val target = PolicyTargets.group("g_default")
        val applied = PolicyEngine.build(cfg, Scheme.SMART, policy = ProfilePolicy(appPolicies = mapOf(pkg to target)))
        fun result(group: String) = verifyAppRouting(
            packageName = pkg, config = cfg, configuredRaw = target, scheme = Scheme.SMART,
            targetProfileId = cfg.id, runningProfileId = cfg.id, phase = ConnPhase.CONNECTED,
            activeMode = ProxyMode.RULE, selectedMode = ProxyMode.RULE, appliedPolicy = applied,
            appliedEffective = EffectiveSettings(), desiredEffective = null, policyDirty = false, appRoutingSupported = true,
            appConnections = listOf(uiConn("a", chain = listOf(group, "n_jp"))), appliedGen = null,
        )
        assertNull(result("g_default").issue)
        assertNotNull(result("g_other").issue)
    }

    @Test
    fun ruleReloadExcludesOldExitsEvenWithoutAnAppOverride() {
        val recent = listOf(uiConn("before", closedAtMs = 11_000, gen = 1))
        val groups = aggregateConnectionsByApp(emptyList(), recent, config, emptyMap(), emptyMap(), rulesAppliedGen = 2)
        assertTrue(groups.single().recentConnections.isEmpty())
        assertEquals("等待新连接", groups.single().exitSummary.label)
        val state = com.wisp.app.service.RunState(rulesAppliedGen = 2, appPolicyAppliedGen = mapOf("chat" to 3))
        assertEquals(3, state.policyGeneration("chat"))
        assertEquals(2, state.policyGeneration("other"))
        assertEquals(2, state.policyGeneration(null))
    }
}
