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
import com.wisp.core.policy.PersonalRule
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
            targetOutbound = PolicyTargets.node("n_hk1_renamed"),
            allowLan = true,
            appOverrides = mapOf("com.netease.uu" to Targets.DIRECT),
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
        assertEquals(Targets.DIRECT, preview.sceneAppOverrides["com.netease.uu"])
        assertEquals("家庭 Wi-Fi · 香港 IEPL 01 · 含待更新", preview.heroSubtitle)
        assertEquals("下次连接（家庭 Wi-Fi · 待更新订阅）", preview.contextLabel)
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
            directProbe = { directCalled = true; ProbeOutcome.Failed("should not run") },
            proxyProbe = { _, _ -> proxyCalled = true; ProbeOutcome.Failed("should not run") },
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
            directProbe = { directCalled = true; ProbeOutcome.Ok(ProbeHttpResponse(200, emptyMap(), "", 12)) },
            proxyProbe = { _, _ -> proxyCalled = true; ProbeOutcome.Failed("should not run") },
        )!!
        assertTrue(directCalled)
        assertFalse(proxyCalled)
        assertEquals(SiteStepStatus.OK, localDirect.dnsStep.status)
        assertTrue(localDirect.dnsStep.summary.contains("本地 Host"))
        assertEquals(SiteStepStatus.OK, localDirect.overallStatus)

        // 3. PROXY rule resolves nested group chain (默认代理 -> 香港自动 -> 香港 02) & uses STRICTLY proxyProbe
        directCalled = false
        var probedNodeId: String? = null
        var recorded: Triple<String, Boolean, Int?>? = null
        val proxied403 = SiteDiagnostics.diagnose(
            rawHost = "https://claude.ai/new",
            ctx = baseCtx,
            directProbe = { directCalled = true; ProbeOutcome.Ok(ProbeHttpResponse(200, emptyMap(), "", 10)) },
            proxyProbe = { nodeId, _ ->
                probedNodeId = nodeId
                ProbeOutcome.Ok(ProbeHttpResponse(403, emptyMap(), "", 142))
            },
            onProxyMeasured = { _, nid, ok, ms -> recorded = Triple(nid, ok, ms) },
        )!!
        assertFalse("Proxy diagnosis must never leak to directProbe", directCalled)
        assertEquals("n_hk2", probedNodeId)
        assertEquals(listOf("默认代理", "香港自动", "香港 02"), proxied403.resolvedPath)
        assertEquals(SiteStepStatus.WARN, proxied403.overallStatus)
        assertTrue(proxied403.headline.contains("限制访问"))
        assertEquals(Triple("n_hk2", true, 142), recorded)

        // 4. Disconnected PROXY prediction skips probe honestly (never fakes direct probe)
        var disconnectedProbeCalled = false
        val offline = SiteDiagnostics.diagnose(
            rawHost = "claude.ai",
            ctx = baseCtx.copy(liveSession = false, contextLabel = "下次连接", kernelGroups = emptyList(), selections = mapOf("g_main" to "n_hk1")),
            dnsResolver = { SiteDnsResult(listOf("104.18.1.1"), 18) },
            directProbe = { disconnectedProbeCalled = true; ProbeOutcome.Failed("no") },
            proxyProbe = { _, _ -> disconnectedProbeCalled = true; ProbeOutcome.Failed("no") },
        )!!
        assertFalse(disconnectedProbeCalled)
        assertEquals(SiteStepStatus.INFO, offline.probeStep.status)
        assertEquals("n_hk1", offline.resolvedNodeId)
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
            preferredFallback = { lost, candidates, cfg -> quality.pickBestFallback("p1", lost, candidates, cfg) },
        )
        assertEquals("n_hk2", sel.selections["g_main"])
        assertNotNull(sel.missingNodeNotice)
        assertEquals("香港 01", sel.missingNodeNotice?.lostNodeName)
        assertEquals("香港 02", sel.missingNodeNotice?.fallbackLabel)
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
}
