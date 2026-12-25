package com.wisp.app

import com.wisp.app.data.AppFlowSample
import com.wisp.app.data.AppSettings
import com.wisp.app.data.AppTrafficTotals
import com.wisp.app.data.AppUsageData
import com.wisp.app.data.AppUsagePeriods
import com.wisp.app.data.AppUsageStore
import com.wisp.app.data.AppUsageTracker
import com.wisp.app.data.NetworkScene
import com.wisp.app.data.NetworkSceneResolver
import com.wisp.app.data.NetworkSceneState
import com.wisp.app.data.NetworkSceneStore
import com.wisp.app.data.SceneTrigger
import com.wisp.app.data.UsageAmount
import com.wisp.app.data.UsagePeriod
import com.wisp.app.data.buildPeriodAppUsageReport
import com.wisp.app.data.nodeParamHash
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.RunState
import com.wisp.app.service.network.NetworkRecoveryCoordinator
import com.wisp.app.service.network.SessionRouting
import com.wisp.app.service.network.withRouting
import com.wisp.app.service.network.NetworkSnapshot
import com.wisp.app.service.network.NetworkTransport
import com.wisp.app.shortcut.WispShortcuts
import com.wisp.core.compile.Compiler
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
import com.wisp.core.policy.PolicyEngine
import com.wisp.core.policy.PolicyLayer
import com.wisp.core.policy.PolicyQuery
import com.wisp.core.policy.PolicyQueryInput
import com.wisp.core.policy.PolicyTargetKind
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.Scheme
import com.wisp.core.policy.TemporaryRules
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId
import kotlin.io.path.createTempDirectory

/**
 * v1.3.0 regression suite:
 * 1. Network scene priority, SSID fallback, node rename preservation via paramHash, missing-node fallback, manual override
 * 2. Per-app traffic stats delta tracking, shared-UID honesty, unattributed surplus bucket & calendar rollover
 * 3. Temporary per-app routing policy precedence over permanent rules & scene overrides, compilation & expiry
 * 4. Dynamic Android launcher shortcut presentation across disconnected / connected / paused states
 */
class V130AutomationStatsAndShortcutsTest {

    private fun ssNode(id: String, name: String, port: Int) = Node(
        id = id,
        name = name,
        type = NodeTypes.SHADOWSOCKS,
        server = "1.2.3.4",
        port = port,
        params = NodeParams(method = "aes-128-gcm", password = "secret"),
    )

    private fun sampleConfig(nodes: List<Node>): WispConfig = WispConfig(
        id = "p1",
        name = "日常配置",
        nodes = nodes,
        groups = listOf(
            Group(id = "g_default", name = "节点选择", type = GroupType.SELECT, members = nodes.map { it.id }),
            Group(id = "g_office", name = "办公专线", type = GroupType.SELECT, members = listOf(nodes.first().id)),
        ),
        defaultProxy = "g_default",
    )

    @Test
    fun networkScenePriorityAndGracefulFallback() {
        val n1 = ssNode("n1", "香港 01", 10801)
        val n2 = ssNode("n2", "日本 02", 10802)
        val cfg = sampleConfig(listOf(n1, n2))

        val scenes = NetworkSceneState(
            enabled = true,
            scenes = listOf(
                NetworkScene(
                    id = "s_home",
                    name = "家庭 Wi-Fi",
                    trigger = SceneTrigger.WIFI_SSID,
                    ssid = "MyHome",
                    scheme = Scheme.SMART,
                    targetOutbound = "NODE:n2",
                    targetNodeParamHash = nodeParamHash(n2),
                    targetLabel = "日本 02",
                ),
                NetworkScene(
                    id = "s_wifi",
                    name = "任意 Wi-Fi",
                    trigger = SceneTrigger.ANY_WIFI,
                    scheme = Scheme.ORIGINAL,
                ),
                NetworkScene(
                    id = "s_cell",
                    name = "移动数据",
                    trigger = SceneTrigger.CELLULAR,
                    scheme = Scheme.SMART,
                    targetOutbound = "NODE:n1",
                    targetNodeParamHash = nodeParamHash(n1),
                    targetLabel = "香港 01",
                ),
                NetworkScene(
                    id = "s_other",
                    name = "其他网络",
                    trigger = SceneTrigger.OTHER,
                    scheme = Scheme.ORIGINAL,
                ),
            ),
        )

        // Exact SSID matches home scene and picks n2
        val homeNet = NetworkSnapshot("1@wlan0", NetworkTransport.WIFI, connected = true, validated = true, ssid = "MyHome")
        val homePlan = NetworkSceneResolver.resolve(scenes, homeNet, cfg, Scheme.ORIGINAL, ProxyMode.RULE)
        assertEquals("s_home", homePlan.sceneId)
        assertEquals(Scheme.SMART, homePlan.effectiveScheme)
        assertEquals("g_default" to "n2", homePlan.selectionOverride)
        assertNull(homePlan.fallbackNotice)

        // Unknown SSID (no location permission) gracefully falls back to ANY_WIFI, never CELLULAR
        val unknownWifi = NetworkSnapshot("2@wlan0", NetworkTransport.WIFI, connected = true, validated = true, ssid = null)
        val wifiPlan = NetworkSceneResolver.resolve(scenes, unknownWifi, cfg, Scheme.SMART, ProxyMode.RULE)
        assertEquals("s_wifi", wifiPlan.sceneId)
        assertEquals(Scheme.ORIGINAL, wifiPlan.effectiveScheme)

        // Subscription renames n2 -> n2_renamed with same params: paramHash preserves binding!
        val renamedN2 = n2.copy(id = "n2_renamed", name = "日本 02 极速")
        val renamedCfg = sampleConfig(listOf(n1, renamedN2))
        val renamedPlan = NetworkSceneResolver.resolve(scenes, homeNet, renamedCfg, Scheme.ORIGINAL, ProxyMode.RULE)
        assertEquals("g_default" to "n2_renamed", renamedPlan.selectionOverride)
        assertNull(renamedPlan.fallbackNotice)

        // Bound node genuinely removed: falls back cleanly with notice, never crashes
        val missingCfg = sampleConfig(listOf(n1))
        val missingPlan = NetworkSceneResolver.resolve(scenes, homeNet, missingCfg, Scheme.ORIGINAL, ProxyMode.RULE)
        assertNull(missingPlan.selectionOverride)
        assertNotNull(missingPlan.fallbackNotice)
        assertTrue(missingPlan.fallbackNotice!!.contains("日本 02"))

        // Manual override suppresses scene automation on current network
        val overridden = NetworkSceneResolver.resolve(scenes, homeNet, cfg, Scheme.ORIGINAL, ProxyMode.RULE, manualOverrideActive = true)
        assertNull(overridden.sceneId)
        assertEquals(Scheme.ORIGINAL, overridden.effectiveScheme)
    }

    @Test
    fun legacyAutoSchemeMigratesCleanlyIntoNetworkSceneStore() = runBlocking {
        val dir = createTempDirectory("wisp-scene-test").toFile()
        try {
            val legacy = AppSettings(
                networkAutoScheme = true,
                wifiSchemeMap = mapOf("Office5G" to Scheme.ORIGINAL),
                cellularScheme = Scheme.SMART,
            )
            val store = NetworkSceneStore(dir)
            store.initialize(legacy)
            val state = store.current()
            assertTrue(state.enabled)
            assertEquals(2, state.scenes.size)
            assertTrue(state.scenes.any { it.trigger == SceneTrigger.WIFI_SSID && it.ssid == "Office5G" && it.scheme == Scheme.ORIGINAL })
            assertTrue(state.scenes.any { it.trigger == SceneTrigger.CELLULAR && it.scheme == Scheme.SMART })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun appUsageTrackerCountsExactDeltasAndReportsUnattributedHonestly() = runBlocking {
        val tracker = AppUsageTracker()
        // Tick 1: Chrome proxy 1000/4000, WeChat direct 200/800, shared UID (packageName = null) 500/1500
        val d1 = tracker.observe(
            listOf(
                AppFlowSample("c1@100", "com.android.chrome", isDirect = false, isReject = false, upload = 1000, download = 4000, closed = false),
                AppFlowSample("c2@100", "com.tencent.mm", isDirect = true, isReject = false, upload = 200, download = 800, closed = false),
                AppFlowSample("c3@100", null, isDirect = false, isReject = false, upload = 500, download = 1500, closed = false),
            ),
        )
        assertEquals(2, d1.size)
        assertEquals(AppTrafficTotals(proxyUp = 1000, proxyDown = 4000), d1["com.android.chrome"])
        assertEquals(AppTrafficTotals(directUp = 200, directDown = 800), d1["com.tencent.mm"])

        // Tick 2: Chrome grows by +500/+2000 and closes; rejected traffic is ignored
        val d2 = tracker.observe(
            listOf(
                AppFlowSample("c1@100", "com.android.chrome", isDirect = false, isReject = false, upload = 1500, download = 6000, closed = true),
                AppFlowSample("c4@200", "com.ads.app", isDirect = false, isReject = true, upload = 999, download = 999, closed = true),
            ),
        )
        assertEquals(1, d2.size)
        assertEquals(AppTrafficTotals(proxyUp = 500, proxyDown = 2000), d2["com.android.chrome"])

        // Persist & build honest period report against total kernel device counters (including screen-off surplus)
        val dir = createTempDirectory("wisp-app-usage").toFile()
        try {
            val zone = ZoneId.of("Asia/Shanghai")
            val now = System.currentTimeMillis()
            val store = AppUsageStore(dir, zone)
            store.initialize()
            store.recordBatch(d1, now)
            store.recordBatch(d2, now)
            store.flush()

            val reloaded = AppUsageStore(dir, zone)
            reloaded.initialize()
            val snap = reloaded.snapshot(now)
            val deviceTotal = UsageAmount(up = 3_000L, down = 10_000L) // includes 1300 up / 3200 down unattributed
            val report = buildPeriodAppUsageReport(UsagePeriod.DAY, deviceTotal, snap.day)
            assertEquals(7_500L, report.attributedProxyBytes)
            assertEquals(1_000L, report.attributedDirectBytes)
            assertEquals(1_300L, report.unattributedUp)
            assertEquals(3_200L, report.unattributedDown)
            assertEquals(4_500L, report.unattributedTotal)
            assertEquals("com.android.chrome", report.rows.first().packageName)

            // Calendar rollover drops old day bucket while keeping week/month if same week
            val nextWeek = now + 8L * 86_400_000L
            val rolled = AppUsagePeriods.normalize(snap, nextWeek, zone)
            assertTrue(rolled.day.isEmpty())
            assertTrue(rolled.week.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun temporaryAppPolicyOverridesPermanentAndSceneRulesAndCompiles() {
        val cfg = sampleConfig(listOf(ssNode("n1", "香港 01", 10801)))
        val permanent = ProfilePolicy(appPolicies = mapOf("com.netease.uuremote" to PolicyTargets.PROXY))
        val sceneApps = mapOf("com.netease.uuremote" to PolicyTargets.PROXY)
        val now = 10_000L
        val tempDirect = TemporaryRules.createForApp(
            id = "ta_1",
            profileId = cfg.id,
            packageName = "com.netease.uuremote",
            target = Targets.DIRECT,
            nowMs = now,
            expiresAtMs = now + 15 * 60_000L,
            sessionId = "vpn-1",
        )
        assertNotNull(tempDirect)
        assertEquals(RuleTypes.PACKAGE_NAME, tempDirect!!.type)
        assertTrue(tempDirect.isAppRule)
        assertNull(TemporaryRules.toPersonalRule(tempDirect, "pr_1"))

        val eff = PolicyEngine.build(
            config = cfg,
            scheme = Scheme.SMART,
            policy = permanent,
            temporaryRules = listOf(tempDirect),
            sceneAppOverrides = sceneApps,
            sceneName = "公司 Wi-Fi",
        )
        assertEquals(PolicyLayer.TEMPORARY, eff.entries.first().layer)
        val q = PolicyQuery.evaluate(
            config = cfg,
            mode = ProxyMode.RULE,
            scheme = Scheme.SMART,
            policy = permanent,
            adSettings = AdSettings(),
            settings = EffectiveSettings(appRoutingSupported = true),
            input = PolicyQueryInput("uu.163.com", appPackage = "com.netease.uuremote"),
            temporaryRules = listOf(tempDirect),
            sceneAppOverrides = sceneApps,
            sceneName = "公司 Wi-Fi",
        )
        assertEquals(PolicyTargetKind.DIRECT, q.target?.kind)
        assertTrue(q.source.contains("临时应用策略"))

        // Compiles cleanly into sing-box package_name rule
        val compiled = Compiler.compile(
            config = cfg,
            mode = ProxyMode.RULE,
            settings = EffectiveSettings(appRoutingSupported = true),
            policy = permanent,
            temporaryRules = listOf(tempDirect),
            sceneAppOverrides = sceneApps,
            sceneName = "公司 Wi-Fi",
        )
        assertTrue(compiled.configJson.contains("\"package_name\"") && compiled.configJson.contains("\"com.netease.uuremote\""))

        // Expired temp rule drops cleanly so scene override takes over
        val activeAfterExpiry = TemporaryRules.activeFor(listOf(tempDirect), cfg.id, "vpn-1", now + 16 * 60_000L)
        assertTrue(activeAfterExpiry.isEmpty())
    }

    @Test
    fun launcherShortcutsAdaptDynamicallyToConnectionState() {
        val offline = WispShortcuts.buildSpecs(RunState(phase = ConnPhase.DISCONNECTED))
        assertEquals(4, offline.size)
        assertEquals("启动代理", offline[0].shortLabel)
        assertEquals("暂停 15 分", offline[1].shortLabel)
        assertEquals("切换节点", offline[2].shortLabel)
        assertEquals("连通性测试", offline[3].shortLabel)

        val online = WispShortcuts.buildSpecs(RunState(phase = ConnPhase.CONNECTED))
        assertEquals("断开代理", online[0].shortLabel)
        assertEquals("暂停 15 分", online[1].shortLabel)

        val paused = WispShortcuts.buildSpecs(RunState(phase = ConnPhase.DISCONNECTED, pausedUntilMs = 999_999L))
        assertEquals("启动代理", paused[0].shortLabel)
        assertEquals("立即恢复", paused[1].shortLabel)
    }

    @Test fun sceneSelectionsFollowOnlyReachablePathsAndRestoreAfterDisable() {
        val cfg = sampleConfig(listOf(ssNode("a", "A", 1001), ssNode("b", "B", 1002))).copy(
            groups = listOf(
                Group("other", "独立组", GroupType.SELECT, listOf("b")),
                Group("g_default", "默认", GroupType.SELECT, listOf("a", "nested")),
                Group("nested", "嵌套", GroupType.SELECT, listOf("a", "b")),
            ),
        )
        val wifi = NetworkSnapshot("home", NetworkTransport.WIFI, true, true)
        val saved = mapOf("g_default" to "a")
        val scene = NetworkScene(id = "wifi", name = "家", targetOutbound = "NODE:b")
        fun resolve(target: String?, enabled: Boolean = true) = SessionRouting.resolve(
            NetworkSceneState(enabled, listOf(scene.copy(targetOutbound = target))), wifi, cfg, Scheme.SMART, ProxyMode.RULE, saved,
        )
        val route = resolve("NODE:b")
        assertEquals(mapOf("g_default" to "nested", "nested" to "b"), route.selections)
        assertTrue(route.pins("g_default") && route.pins("nested"))
        assertFalse(route.pins("other"))
        val off = resolve("NODE:b", enabled = false)
        assertTrue(route.needsReload(off, cfg))
        assertEquals(saved, off.selections)
        assertFalse(off.needsReload(resolve("NODE:a"), cfg))
        assertFalse(off.needsReload(resolve(null), cfg))
        val missing = resolve("GROUP:other")
        assertNotNull(missing.plan.fallbackNotice)
        assertEquals(saved, missing.selections)
    }

    @Test fun manualSceneChangesAreScopedToNetworkAndNeverBecomeDefaults() {
        val cfg = sampleConfig(listOf(ssNode("a", "A", 1001), ssNode("b", "B", 1002)))
        val wifi = NetworkSnapshot("1", NetworkTransport.WIFI, true, true)
        val scene = NetworkScene(id = "s", name = "自动", mode = AppSettings.MODE_GLOBAL,
            targetOutbound = "NODE:b", scheme = Scheme.ORIGINAL, appOverrides = mapOf("org.test" to Targets.DIRECT))
        val scenes = NetworkSceneState(true, listOf(scene))
        fun resolve(net: NetworkSnapshot, previous: SessionRouting? = null, state: NetworkSceneState = scenes) =
            SessionRouting.resolve(state, net, cfg, Scheme.SMART, ProxyMode.RULE, emptyMap(), previous)
        val start = resolve(wifi)
        assertEquals(ProxyMode.GLOBAL, start.mode)
        val ui = RunState(mode = ProxyMode.RULE).withRouting(start)
        assertEquals(ProxyMode.GLOBAL, ui.activeMode)
        assertEquals(ProxyMode.RULE, ui.mode)
        val manual = start.withMode(ProxyMode.RULE).withScheme(Scheme.PROXY_ONLY).select("g_default", "a", manual = true)
        assertTrue(manual.baseSelections.isEmpty())
        assertTrue(ui.withRouting(manual).activeSceneOverridden)
        assertEquals(manual, resolve(wifi, manual))
        assertEquals(scene.appOverrides, manual.plan.appOverrides)
        assertTrue(manual.needsReload(resolve(wifi), cfg))
        val other = resolve(wifi.copy(networkId = "2"), manual)
        assertFalse(other.overridden)
        assertEquals(ProxyMode.GLOBAL, other.mode)
        assertEquals("b", other.selections["g_default"])
        val off = resolve(wifi, manual, scenes.copy(enabled = false))
        assertEquals(Scheme.SMART, off.scheme)
        assertFalse(off.overridden)
        assertTrue(off.selections.isEmpty() && off.plan.appOverrides.isEmpty())
        assertNull(ui.withRouting(off).activeSceneId)
    }

    @Test fun recoveryRepairsTheLiveSceneInsteadOfReapplyingLegacyWifiRules() {
        val session = NetworkRecoveryCoordinator.ActiveRecoverySession(
            1, "p1", ProxyMode.RULE, Scheme.SMART, Scheme.PROXY_ONLY, "node", scenesManaged = true,
        )
        val wifi = NetworkSnapshot("home", NetworkTransport.WIFI, true, true, ssid = "home")
        val legacy = AppSettings(networkAutoScheme = true, wifiSchemeMap = mapOf("home" to Scheme.ORIGINAL))
        assertEquals(Scheme.PROXY_ONLY, session.targetScheme(wifi, legacy, false))
        assertEquals(Scheme.PROXY_ONLY, session.targetScheme(wifi, AppSettings(), true))
        assertEquals(Scheme.ORIGINAL, session.copy(scenesManaged = false).targetScheme(wifi, legacy, false))
    }

    @Test fun closedFlowReplaysStaleCountersAndClearNeverRebillOldBytes() {
        val tracker = AppUsageTracker()
        val sample = AppFlowSample("flow@100", "example.app", false, false, 10, 100, false)
        fun bytes(vararg flows: AppFlowSample) = tracker.observe(flows.toList())["example.app"]?.total ?: 0L
        assertEquals(110L, bytes(sample))
        assertEquals(0L, bytes(sample.copy(download = 50)))
        val closed = sample.copy(download = 120, closed = true)
        assertEquals(20L, bytes(closed, closed))
        assertEquals(0L, bytes(closed))
        tracker.clearUsage(200)
        assertEquals(0L, bytes(closed, sample.copy(key = "old@90")))
        assertEquals(7L, bytes(sample.copy(key = "old@90", upload = 17)))
        assertEquals(110L, bytes(sample.copy(key = "flow@201")))
        tracker.resetSession()
        assertEquals(130L, bytes(closed))
    }

    @Test fun reportsReconcileUpAndDownWhenSnapshotsArriveAtDifferentTimes() {
        val report = buildPeriodAppUsageReport(UsagePeriod.DAY, UsageAmount(20, 90),
            mapOf("example.app" to AppTrafficTotals(proxyUp = 30, proxyDown = 50)))
        assertEquals(120L, report.displayTotal)
        assertEquals(report.displayTotal, report.attributedTotal + report.unattributedTotal)
        assertEquals(80f / 120f, report.rows.single().shareOfTotal, 0.00001f)
    }

    @Test fun subscriptionRemapsNeverRetargetAnotherProfilesScene() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("scene-profile").toFile()
        try {
            val store = NetworkSceneStore(dir)
            store.initialize()
            val cfg = sampleConfig(listOf(ssNode("shared", "Different", 1001)))
            val scene = NetworkScene(id = "home", name = "家", targetProfileId = "p2", targetOutbound = "NODE:shared")
            assertTrue(store.upsert(scene, enableOnSave = true))
            store.migrateNodeIds("p1", mapOf("shared" to "renamed"))
            val state = NetworkSceneStore(dir).apply { initialize() }.current()
            assertTrue(state.enabled)
            assertEquals(scene, state.scenes.single())
            val net = NetworkSnapshot("wifi", NetworkTransport.WIFI, true, true)
            val plan = NetworkSceneResolver.resolve(state, net, cfg, Scheme.SMART, ProxyMode.RULE)
            assertNull(plan.selectionOverride)
            assertNotNull(plan.fallbackNotice)
            store.migrateNodeIds("p2", mapOf("shared" to "new"))
            assertEquals("NODE:new", store.current().scenes.single().targetOutbound)
        } finally {
            dir.deleteRecursively()
        }
    }
}
