package com.wisp.app

import com.wisp.app.corebridge.CoreGroup
import com.wisp.app.data.AppSettings
import com.wisp.app.data.NetworkScene
import com.wisp.app.data.NetworkSceneState
import com.wisp.app.data.NodePref
import com.wisp.app.data.NodeQualityStore
import com.wisp.app.data.NodeRegionClassifier
import com.wisp.app.data.NodeStability
import com.wisp.app.data.PolicyStore
import com.wisp.app.data.ProbeHttpResponse
import com.wisp.app.data.ProbeOutcome
import com.wisp.app.data.SceneTrigger
import com.wisp.app.data.SettingsResolver
import com.wisp.app.data.SiteDiagnosisContext
import com.wisp.app.data.SiteDiagnostics
import com.wisp.app.data.SiteDnsResult
import com.wisp.app.data.SiteStepStatus
import com.wisp.app.data.SpeedState
import com.wisp.app.service.network.NetworkSnapshot
import com.wisp.app.service.network.NetworkTransport
import com.wisp.app.service.network.SessionRouting
import com.wisp.core.compile.EffectiveSettings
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
import com.wisp.core.policy.ChainHop
import com.wisp.core.policy.ChainHopKind
import com.wisp.core.policy.CustomGroupResolution
import com.wisp.core.policy.CustomNodeRef
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.ProxyChainDef
import com.wisp.core.policy.ProxyChainResolver
import com.wisp.core.policy.RuleConditionGroup
import com.wisp.core.policy.RulePredicate
import com.wisp.core.policy.RulePredicateKind
import com.wisp.core.policy.PolicyTargetKind
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.Scheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class V150TrustAndDiagnosticsTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    private fun sampleNode(id: String, name: String, server: String, port: Int = 443) = Node(
        id = id,
        name = name,
        type = NodeTypes.SHADOWSOCKS,
        server = server,
        port = port,
        params = NodeParams(method = "aes-256-gcm", password = "pass-$server"),
    )

    private fun sampleConfig(
        id: String = "p1",
        nodes: List<Node> = listOf(
            sampleNode("n_us", "美国 01", "us1.example.com"),
            sampleNode("n_hk1", "香港 01", "hk1.example.com"),
            sampleNode("n_hk2", "香港 02", "hk2.example.com"),
            sampleNode("n_jp", "日本 01", "jp1.example.com"),
        ),
    ): WispConfig = WispConfig(
        id = id,
        name = "主力订阅",
        nodes = nodes,
        groups = listOf(
            Group(id = "g_auto", name = "香港自动", type = GroupType.URL_TEST, members = nodes.filter { it.name.contains("香港") }.map { it.id }),
            Group(id = "g_main", name = "默认代理", type = GroupType.SELECT, members = listOf("g_auto") + nodes.map { it.id }),
        ),
        defaultProxy = "g_main",
    )

    @Test
    fun nextLaunchPreview_incorporatesMatchedSceneAndPendingUpdate() {
        val current = sampleConfig()
        val pendingNodes = listOf(
            sampleNode("n_us_new", "美国 01", "us1.example.com"),
            sampleNode("n_hk1_renamed", "香港 IEPL 01", "hk1.example.com"), // same params as n_hk1
            sampleNode("n_hk2_new", "香港 02", "hk2.example.com"),
        )
        val pending = sampleConfig(nodes = pendingNodes)

        val scene = NetworkScene(
            id = "s_home",
            name = "家庭 Wi-Fi",
            trigger = SceneTrigger.WIFI_SSID,
            ssid = "Home5G",
            mode = AppSettings.MODE_GLOBAL,
            scheme = Scheme.SMART,
            targetProfileId = "p1",
            targetOutbound = PolicyTargets.node("n_hk1"),
            allowLan = true,
            appOverrides = mapOf("com.netease.uu" to PolicyTargets.node("n_hk2")),
        )
        val scenes = NetworkSceneState(enabled = true, scenes = listOf(scene))
        val network = NetworkSnapshot(
            networkId = "net-1",
            transport = NetworkTransport.WIFI,
            connected = true,
            validated = true,
            ssid = "Home5G",
        )
        val settings = AppSettings(
            mode = AppSettings.MODE_DIRECT,
            lastProxyMode = AppSettings.MODE_RULE,
            allowLan = false,
            savedSelections = mapOf("p1" to mapOf("g_main" to "n_hk1")),
        )

        val preview = SessionRouting.resolveNextLaunch(
            profileId = "p1",
            profileName = "主力订阅",
            currentConfig = current,
            savedScheme = Scheme.ORIGINAL,
            settings = settings,
            scenes = scenes,
            network = network,
            pendingConfig = pending,
        )

        assertTrue(preview.usesPendingUpdate)
        assertEquals("家庭 Wi-Fi", preview.sceneName)
        assertEquals(ProxyMode.GLOBAL, preview.mode)
        assertTrue(preview.effectiveSettings.allowLan)
        assertEquals("n_hk1_renamed", preview.resolvedNodeId)
        assertEquals("香港 IEPL 01", preview.resolvedNodeName)
        assertNull(preview.fallbackNotice)
        assertEquals(PolicyTargets.node("n_hk2_new"), preview.sceneAppOverrides["com.netease.uu"])
        assertEquals(PolicyTargets.node("n_hk1"), scene.targetOutbound)
        assertEquals("家庭 Wi-Fi  香港 IEPL 01  含待更新", preview.heroSubtitle)
        assertEquals("下次连接  家庭 Wi-Fi  待更新订阅", preview.contextLabel)
    }

    @Test
    fun siteDiagnostics_evaluatesRouteChainDnsAndStrictProxyProbe() = runBlocking {
        assertEquals("claude.ai", SiteDiagnostics.normalizeHost("https://Claude.AI:443/chat?id=1"))
        assertNull(SiteDiagnostics.normalizeHost("not a host"))

        val config = sampleConfig()
        val kernelGroups = listOf(
            CoreGroup(tag = "g_main", type = "selector", selectable = true, selected = "g_auto", isExpand = true, items = emptyList()),
            CoreGroup(tag = "g_auto", type = "urltest", selectable = false, selected = "n_hk2", isExpand = true, items = emptyList()),
        )
        val baseCtx = SiteDiagnosisContext(
            profileId = "p1",
            config = config,
            liveSession = true,
            contextLabel = "当前连接",
            mode = ProxyMode.RULE,
            scheme = Scheme.SMART,
            policy = ProfilePolicy(
                personalRules = listOf(
                    PersonalRule("r_block", RuleTypes.DOMAIN, "ads.bad.test", Targets.REJECT, enabled = true),
                    PersonalRule("r_direct", RuleTypes.DOMAIN, "nas.home", Targets.DIRECT, enabled = true),
                ),
            ),
            globalPolicy = ProfilePolicy(),
            adSettings = AdSettings(enabled = false),
            customRuleSets = emptyList(),
            temporaryRules = emptyList(),
            sceneAppOverrides = emptyMap(),
            sceneName = null,
            effectiveSettings = EffectiveSettings(customHosts = mapOf("nas.home" to "192.168.1.10")),
            appliedPolicy = null,
            selections = mapOf("g_main" to "g_auto"),
            kernelGroups = kernelGroups,
        )

        // 1. REJECT rule short-circuits DNS & probe cleanly
        var directCalled = false
        var proxyCalled = false
        val rejected = SiteDiagnostics.diagnose(
            rawHost = "ads.bad.test",
            ctx = baseCtx,
            directProbe = { _, _ -> directCalled = true; ProbeOutcome.Failed("should not run") },
            proxyProbe = { _, _, _ -> proxyCalled = true; ProbeOutcome.Failed("should not run") },
        )!!
        assertEquals(PolicyTargetKind.REJECT, rejected.target?.kind)
        assertFalse(directCalled)
        assertFalse(proxyCalled)
        assertTrue(rejected.headline.contains("拦截"))

        // 2. Local Host mapping + DIRECT hits 0ms local host DNS & directProbe
        val localDirect = SiteDiagnostics.diagnose(
            rawHost = "nas.home",
            ctx = baseCtx,
            dnsResolver = { error("local host should short-circuit system DNS") },
            directProbe = { url, ip ->
                directCalled = true
                assertEquals("https://nas.home/", url)
                assertEquals("192.168.1.10", ip)
                ProbeOutcome.Ok(ProbeHttpResponse(200, emptyMap(), "", 12))
            },
            proxyProbe = { _, _, _ -> proxyCalled = true; ProbeOutcome.Failed("should not run") },
        )!!
        assertTrue(directCalled)
        assertFalse(proxyCalled)
        assertEquals(SiteStepStatus.OK, localDirect.dnsStep.status)
        assertTrue(localDirect.dnsStep.summary.contains("本地 Host"))
        assertEquals(SiteStepStatus.OK, localDirect.overallStatus)

        // 3. PROXY rule resolves nested group chain (默认代理 -> 香港自动 -> 香港 02) & uses STRICTLY proxyProbe
        directCalled = false
        var probedNodeId: String? = null
        val proxied403 = SiteDiagnostics.diagnose(
            rawHost = "https://claude.ai/new",
            ctx = baseCtx,
            directProbe = { _, _ -> directCalled = true; ProbeOutcome.Ok(ProbeHttpResponse(200, emptyMap(), "", 10)) },
            proxyProbe = { nodeId, _, ip ->
                assertNull(ip)
                probedNodeId = nodeId
                ProbeOutcome.Ok(ProbeHttpResponse(403, emptyMap(), "", 142))
            },
        )!!
        assertFalse("Proxy diagnosis must never leak to directProbe", directCalled)
        assertEquals("n_hk2", probedNodeId)
        assertEquals(listOf("默认代理", "香港自动", "香港 02"), proxied403.resolvedPath)
        assertEquals(SiteStepStatus.WARN, proxied403.overallStatus)
        assertTrue(proxied403.headline.contains("限制访问"))
        assertEquals(142, proxied403.proxyLatencyMs)
        assertEquals(SiteStepStatus.INFO, proxied403.dnsStep.status)

        // 4. Disconnected PROXY prediction skips probe honestly (never fakes direct probe)
        var disconnectedProbeCalled = false
        val offline = SiteDiagnostics.diagnose(
            rawHost = "claude.ai",
            ctx = baseCtx.copy(liveSession = false, contextLabel = "下次连接", kernelGroups = emptyList(), selections = mapOf("g_main" to "n_hk1")),
            dnsResolver = { error("offline proxy prediction must not resolve locally") },
            directProbe = { _, _ -> disconnectedProbeCalled = true; ProbeOutcome.Failed("no") },
            proxyProbe = { _, _, _ -> disconnectedProbeCalled = true; ProbeOutcome.Failed("no") },
        )!!
        assertFalse(disconnectedProbeCalled)
        assertEquals(SiteStepStatus.INFO, offline.probeStep.status)
        assertEquals("n_hk1", offline.resolvedNodeId)
    }

    @Test
    fun implicitDefaultFallbackUsesTheNodeAdvertisedInPreview() {
        val base = sampleConfig()
        val prev = base.copy(groups = listOf(base.groups.last().copy(members = listOf("n_hk1", "n_us", "n_hk2"))))
        val next = prev.copy(nodes = prev.nodes.filterNot { it.id == "n_hk1" },
            groups = listOf(prev.groups.single().copy(members = listOf("n_us", "n_hk2"))))
        val preview = SessionRouting.resolveNextLaunch(
            "p1", "主力订阅", prev, Scheme.SMART, AppSettings(), NetworkSceneState(), null, next,
            preferredFallback = { _, _, _, _ -> "n_hk2" },
        )
        assertEquals("香港 02", preview.missingNodeNotice?.fallbackLabel)
        assertEquals("n_hk2", preview.resolvedNodeId)
    }

    private fun diagnosisContext() = SiteDiagnosisContext(
        profileId = "p1", config = sampleConfig(), liveSession = true, contextLabel = "当前连接",
        mode = ProxyMode.RULE, scheme = Scheme.SMART, policy = ProfilePolicy(), globalPolicy = ProfilePolicy(),
        adSettings = AdSettings(enabled = false), customRuleSets = emptyList(), temporaryRules = emptyList(),
        sceneAppOverrides = emptyMap(), sceneName = null, effectiveSettings = EffectiveSettings(fakeIp = true),
        appliedPolicy = null, selections = emptyMap(), kernelGroups = emptyList(),
    )

    @Test
    fun mappedProxyKeepsHostnameAndSiteFailureDoesNotPenalizeNode() = runBlocking {
        val ctx = diagnosisContext().copy(
            mode = ProxyMode.GLOBAL, selections = mapOf("g_main" to "n_us"),
            effectiveSettings = EffectiveSettings(customHosts = mapOf("work.test" to "2001:db8::10")),
        )
        val report = SiteDiagnostics.diagnose(
            "work.test", ctx, dnsResolver = { error("no DNS") }, directProbe = { _, _ -> error("no direct") },
            proxyProbe = { nodeId, url, ip ->
                assertEquals("n_us", nodeId)
                assertEquals("https://work.test/", url)
                assertEquals("2001:db8::10", ip)
                ProbeOutcome.Failed("certificate expired")
            },
        )!!
        assertNull(report.proxyLatencyMs)
        assertFalse(report.canEditRule)
        assertEquals(SiteStepStatus.FAIL, report.overallStatus)
    }

    @Test
    fun httpsProbeIgnoresPort80ExceptionAndUsesTheDisplayedDirectAddress() = runBlocking {
        val ctx = diagnosisContext().copy(
            temporaryRules = listOf(com.wisp.core.policy.TemporaryException(
                "port", "p1", RuleTypes.DOMAIN, "work.test", Targets.REJECT, port = 80, sessionId = "vpn",
            )),
            policy = ProfilePolicy(personalRules = listOf(PersonalRule("rule", RuleTypes.DOMAIN, "work.test", Targets.DIRECT))),
        )
        val report = SiteDiagnostics.diagnose(
            "work.test", ctx, dnsResolver = { SiteDnsResult(listOf("192.0.2.20", "192.0.2.21"), 7) },
            directProbe = { _, ip ->
                assertEquals("192.0.2.20", ip)
                ProbeOutcome.Ok(ProbeHttpResponse(200, emptyMap(), "", 22))
            }, proxyProbe = { _, _, _ -> error("no proxy") },
        )!!
        assertTrue(report.isDirect)
        assertEquals(SiteStepStatus.OK, report.overallStatus)
    }

    @Test
    fun rejectsMalformedHostPortsAndIpv6Suffixes() {
        assertNull(SiteDiagnostics.normalizeHost("https://example.org:not-a-port/"))
        assertNull(SiteDiagnostics.normalizeHost("[::1]unexpected"))
        assertNull(SiteDiagnostics.normalizeHost("example.org:70000"))
        assertEquals("2001:db8::1", SiteDiagnostics.normalizeHost("https://[2001:db8::1]:443/"))
    }

    @Test
    fun virtualIpShowsQueryErrorInsteadOfGuessingAnOutbound() = runBlocking {
        val result = SiteDiagnostics.diagnose(
            "198.18.1.1", diagnosisContext(), dnsResolver = { error("no DNS") },
            directProbe = { _, _ -> error("no direct") }, proxyProbe = { _, _, _ -> error("no proxy") },
        )!!
        assertTrue(result.headline.contains("虚拟 IP"))
        assertEquals(SiteStepStatus.INFO, result.probeStep.status)
    }

    @Test
    fun unresolvedAutoGroupNamedDirectNeverRunsADirectTest() = runBlocking {
        val base = sampleConfig()
        val config = base.copy(groups = base.groups.map { if (it.id == "g_auto") it.copy(name = "直连") else it })
        val result = SiteDiagnostics.diagnose(
            "work.test", diagnosisContext().copy(mode = ProxyMode.GLOBAL, config = config),
            dnsResolver = { error("no local lookup") }, directProbe = { _, _ -> error("no direct") },
            proxyProbe = { _, _, _ -> error("no selected node") },
        )!!
        assertEquals(SiteStepStatus.WARN, result.probeStep.status)
    }

    @Test
    fun nodeQualityStore_slidingWindowStabilityFallbackAndMigration() = runBlocking {
        var now = 1_700_000_000_000L
        val store = NodeQualityStore(tempDir.newFolder("quality"), clock = { now })
        store.initialize()

        // Record stale sample (> 14 days ago) + fresh stable samples for hk2
        store.record("p1", "n_hk2", ok = false, latencyMs = null, atMs = now - NodeQualityStore.WINDOW_MS - 1_000L)
        store.record("p1", "n_hk2", ok = true, latencyMs = 95, atMs = now - 30_000L)
        store.record("p1", "n_hk2", ok = true, latencyMs = 115, atMs = now - 20_000L)
        store.record("p1", "n_hk2", ok = true, latencyMs = 105, atMs = now - 10_000L)

        // Record 3 consecutive failures for hk1 -> POOR
        store.record("p1", "n_hk1", ok = false, atMs = now - 30_000L)
        store.record("p1", "n_hk1", ok = false, atMs = now - 20_000L)
        store.record("p1", "n_hk1", ok = false, atMs = now - 10_000L)

        val hk2 = store.summary("p1", "n_hk2", now)
        assertEquals(3, hk2.sampleCount)
        assertEquals(105, hk2.medianLatencyMs)
        assertEquals(NodeStability.STABLE, hk2.stability)
        assertNull(hk2.warningLabel)

        val hk1 = store.summary("p1", "n_hk1", now)
        assertEquals(NodeStability.POOR, hk1.stability)
        assertEquals("近期不可用", hk1.warningLabel)

        // Smart fallback when lost node is HK should pick healthy same-region n_hk2 over n_us
        val cfg = sampleConfig()
        val lostHk = sampleNode("n_hk_lost", "香港 03", "hk3.example.com")
        val pick = store.pickBestFallback("p1", lostHk, listOf("n_us", "n_hk1", "n_hk2", "n_jp"), cfg, now)
        assertEquals("n_hk2", pick)

        // Migrate node IDs and verify persistence across reload
        assertTrue(store.migrateNodeIds("p1", mapOf("n_hk2" to "n_hk2_v2")))
        val reloaded = NodeQualityStore(store.let { tempDir.root.resolve("quality") }, clock = { now })
        reloaded.initialize()
        val migrated = reloaded.summary("p1", "n_hk2_v2", now)
        assertEquals(3, migrated.sampleCount)
        assertEquals(105, migrated.medianLatencyMs)
    }

    @Test
    fun subscriptionUpdateGuard_migratesPolicyTargetsAndPicksSmartFallback() = runBlocking {
        val policyStore = PolicyStore(tempDir.newFolder("policy"))
        policyStore.initialize()
        policyStore.upsertPersonalRule(
            "p1",
            PersonalRule("r1", RuleTypes.DOMAIN, "work.example.com", PolicyTargets.node("n_hk1")),
        )
        policyStore.setAppPolicy("p1", "com.example.chat", PolicyTargets.node("n_hk1"))

        assertTrue(policyStore.migrateNodeIds("p1", mapOf("n_hk1" to "n_hk1_v2")))
        val updatedPolicy = policyStore.policyFor("p1")
        assertEquals(PolicyTargets.node("n_hk1_v2"), updatedPolicy.personalRules.single().target)
        assertEquals(PolicyTargets.node("n_hk1_v2"), updatedPolicy.appPolicies["com.example.chat"])

        // When selected node n_hk1 truly disappears, cleanSelections with quality/region fallback picks n_hk2
        val quality = NodeQualityStore(tempDir.newFolder("q2"))
        quality.initialize()
        quality.record("p1", "n_hk2", ok = true, latencyMs = 88)

        val prev = sampleConfig()
        val next = sampleConfig(nodes = prev.nodes.filterNot { it.id == "n_hk1" })
        val sel = SettingsResolver.cleanSelections(
            config = next,
            saved = mapOf("g_main" to "n_hk1"),
            previousConfig = prev,
            preferredFallback = { lost, candidates, cfg, remap ->
                quality.pickBestFallback("p1", lost, candidates, cfg, remappedNodeIds = remap)
            },
        )
        assertEquals("n_hk2", sel.selections["g_main"])
        assertNotNull(sel.missingNodeNotice)
        assertEquals("香港 01", sel.missingNodeNotice?.lostNodeName)
        assertEquals("香港 02", sel.missingNodeNotice?.fallbackLabel)
    }

    @Test
    fun simultaneousRemovalAndRenameUsesQualityBeforePromotion() = runBlocking {
        val quality = NodeQualityStore(tempDir.newFolder("mixed"))
        repeat(3) { quality.record("p1", "n_hk2", ok = false) }
        quality.record("p1", "n_us", ok = true, latencyMs = 60)
        val old = sampleConfig()
        val next = sampleConfig(nodes = old.nodes.filterNot { it.id == "n_hk1" }.map {
            if (it.id == "n_hk2") it.copy(id = "n_hk2_v2") else it
        })
        val preview = SessionRouting.resolveNextLaunch(
            "p1", "主力订阅", old, Scheme.SMART,
            AppSettings(savedSelections = mapOf("p1" to mapOf("g_main" to "n_hk1"))),
            NetworkSceneState(), null, next,
            preferredFallback = { lost, candidates, cfg, remap ->
                quality.pickBestFallback("p1", lost, candidates, cfg, remappedNodeIds = remap)
            },
        )
        assertEquals("n_us", preview.resolvedNodeId)
        assertEquals(NodeStability.POOR, quality.summary("p1", "n_hk2").stability)
        assertEquals(0, quality.summary("p1", "n_hk2_v2").sampleCount)
    }

    @Test
    fun nodeRegionClassifier_incorporatesQualityInLatencySort() = runBlocking {
        val quality = NodeQualityStore(tempDir.newFolder("q3"))
        quality.initialize()
        quality.record("p1", "n_hk1", ok = false)
        quality.record("p1", "n_hk1", ok = false)
        quality.record("p1", "n_hk1", ok = false)
        quality.record("p1", "n_hk2", ok = true, latencyMs = 120)
        quality.record("p1", "n_jp", ok = true, latencyMs = 70)

        val cfg = sampleConfig()
        val sorted = NodeRegionClassifier.filterAndSort(
            nodes = cfg.nodes,
            filterKey = NodeRegionClassifier.FILTER_ALL,
            prefsById = mapOf("n_us" to NodePref(pinned = true)),
            speedById = mapOf("n_hk1" to SpeedState.Success(50, 1L)),
            sortByLatency = true,
            hideUnreachable = false,
            qualityById = quality.summariesFor("p1"),
        )
        // Pinned n_us first, then live-ok POOR n_hk1 (tier 1), then historically stable n_jp (70ms) before n_hk2 (120ms)
        assertEquals(listOf("n_us", "n_hk1", "n_jp", "n_hk2"), sorted.map { it.id })
    }

    @Test
    fun httpsDiagnosisUsesTcpTlsAndChecksBothHopsOfTheLiveChain() = runBlocking {
        val cfg = sampleConfig()
        val def = ProxyChainDef("pc_test", "Test", ChainHop(ChainHopKind.PROFILE_GROUP, groupId = "g_auto", profileId = cfg.id),
            ChainHop(node = CustomNodeRef(cfg.id, "n_us")))
        val chains = ProxyChainResolver.resolve(cfg.id, cfg, listOf(def), CustomGroupResolution(), emptyMap())
        val condition = RuleConditionGroup(predicates = listOf(RulePredicate(RulePredicateKind.NETWORK, "tcp"),
            RulePredicate(RulePredicateKind.PROTOCOL, "tls")))
        val ctx = diagnosisContext().copy(proxyChains = chains, policy = ProfilePolicy(listOf(
            PersonalRule("r_tls", RuleTypes.COMPOSITE, "TLS", def.policyTarget, composite = condition))),
            kernelGroups = listOf(CoreGroup("g_auto", GroupType.URL_TEST, false, "n_hk1", false, emptyList())))
        val result = SiteDiagnostics.diagnose("example.test", ctx, dnsResolver = { SiteDnsResult(emptyList(), 1) },
            directProbe = { _, _ -> error("no direct") }, proxyProbe = { _, _, _ ->
                ProbeOutcome.Ok(ProbeHttpResponse(200, emptyMap(), "", 20))
            })!!
        assertEquals(def.id, result.resolvedNodeId)
        assertTrue(result.topology!!.isLive)
        assertTrue(ctx.matchesRoute(result, ctx.kernelGroups))
        assertFalse(ctx.matchesRoute(result, listOf(ctx.kernelGroups.single().copy(selected = "n_hk2"))))
        assertFalse(ctx.topology(requireNotNull(result.target), emptyList()).isLive)
    }
}
