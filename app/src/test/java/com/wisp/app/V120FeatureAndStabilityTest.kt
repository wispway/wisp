package com.wisp.app

import com.wisp.app.data.LastSessionSummary
import com.wisp.app.data.NodePref
import com.wisp.app.data.NodePrefsStore
import com.wisp.app.data.SettingsResolver
import com.wisp.app.data.UsageStore
import com.wisp.app.data.UsageAmount
import com.wisp.app.data.UsageTracker
import com.wisp.app.feature.connections.AppInspectionCollector
import com.wisp.app.feature.proxy.displayGroups
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.ConnectionUi
import com.wisp.app.service.RunState
import com.wisp.app.service.network.RecoveryPhase
import com.wisp.app.service.network.RecoveryUiState
import com.wisp.app.widget.WidgetDotTone
import com.wisp.app.widget.WidgetPresentation
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.WispConfig
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.2.0 regression suite covering:
 * - Subscription update node-parameter preservation & missing active node notice
 * - In-memory App Inspector aggregation and Before/After routing comparison
 * - Small & Medium home-screen widget presentation states
 * - Last Session summary persistence across reload and date rollover
 */
class V120FeatureAndStabilityTest {

    private fun ssNode(id: String, name: String, server: String, port: Int = 8388, password: String = "secret") =
        Node(
            id = id,
            name = name,
            type = "shadowsocks",
            server = server,
            port = port,
            params = NodeParams(method = "aes-128-gcm", password = password),
        )

    private fun cfg(nodes: List<Node>, groupId: String = "g_main") = WispConfig(
        id = "p_sub",
        name = "主力订阅",
        nodes = nodes,
        groups = listOf(Group(id = groupId, name = "默认代理", type = GroupType.SELECT, members = nodes.map { it.id })),
        defaultProxy = groupId,
    )

    @Test
    fun sameNamedGroupsRemainDistinguishableWithoutChangingRoutingIds() {
        val base = cfg(listOf(ssNode("a", "A", "a.example.com")))
        val first = base.groups.single().copy(name = "节点选择")
        val duplicate = first.copy(id = "g_imported")
        val shown = displayGroups(base.copy(groups = listOf(first, duplicate)))
        assertEquals(listOf("默认代理", "节点选择"), shown.map { it.name })
        assertEquals(listOf(first.id, duplicate.id), shown.map { it.id })
        assertEquals(duplicate, shown.last())
    }

    // ---------------------------------------------------------------- 1. Subscription Preservation

    @Test
    fun renamedNodeWithIdenticalParamsPreservesSelectionAndPrefsWithoutNotice() = runBlocking {
        val oldCfg = cfg(listOf(ssNode("old_hk", "香港 01", "hk1.example.com"), ssNode("old_jp", "日本 02", "jp2.example.com")))
        val newCfg = cfg(listOf(ssNode("new_hk_v2", "香港 IPLC 01", "hk1.example.com"), ssNode("old_jp", "日本 02", "jp2.example.com")))

        val res = SettingsResolver.cleanSelections(newCfg, mapOf("g_main" to "old_hk"), previousConfig = oldCfg)
        assertEquals(mapOf("g_main" to "new_hk_v2"), res.selections)
        assertEquals(mapOf("old_hk" to "new_hk_v2"), res.remappedNodeIds)
        assertNull(res.missingNodeNotice)
        assertTrue(res.warnings.isEmpty())

        // NodePrefsStore migrates favorite/pinned/alias seamlessly to the renamed node ID.
        val tmpDir = Files.createTempDirectory("wisp-prefs-migrate").toFile()
        try {
            val prefs = NodePrefsStore(tmpDir)
            prefs.initialize()
            prefs.setPref("p_sub", "old_hk", NodePref(alias = "主力香港", favorite = true, pinned = true))
            prefs.migrateNodeIds("p_sub", res.remappedNodeIds)
            assertTrue(prefs.pref("p_sub", "old_hk").isEmpty)
            val migrated = prefs.pref("p_sub", "new_hk_v2")
            assertEquals("主力香港", migrated.alias)
            assertTrue(migrated.favorite)
            assertTrue(migrated.pinned)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun ambiguousDuplicateParamsNeverGuessAndRemovedNodeProducesActionableNotice() {
        // Two nodes share exact parameters -> ambiguous, must NOT blindly guess.
        val oldCfg = cfg(listOf(ssNode("old_hk", "香港 01", "dup.example.com")))
        val dupNewCfg = cfg(listOf(ssNode("dup_a", "香港 A", "dup.example.com"), ssNode("dup_b", "香港 B", "dup.example.com")))
        val dupRes = SettingsResolver.cleanSelections(dupNewCfg, mapOf("g_main" to "old_hk"), previousConfig = oldCfg)
        assertTrue(dupRes.remappedNodeIds.isEmpty())
        assertTrue(dupRes.selections.isEmpty())
        assertNotNull(dupRes.missingNodeNotice)
        assertEquals("香港 01", dupRes.missingNodeNotice!!.lostNodeName)
        assertEquals("香港 A", dupRes.missingNodeNotice!!.fallbackLabel)

        // Genuinely removed active node produces clear missing-node notice.
        val shrunkNewCfg = cfg(listOf(ssNode("jp_only", "日本 01", "jp.example.com")))
        val lostRes = SettingsResolver.cleanSelections(shrunkNewCfg, mapOf("g_main" to "old_hk"), previousConfig = oldCfg)
        assertNotNull(lostRes.missingNodeNotice)
        assertEquals("香港 01", lostRes.missingNodeNotice!!.lostNodeName)
        assertEquals("日本 01", lostRes.missingNodeNotice!!.fallbackLabel)
    }

    @Test
    fun collapsingDuplicateNodesNeverTransfersPrefsOntoAnotherIdentity() {
        val first = ssNode("a", "A", "shared.example.com")
        val second = first.copy(id = "b", name = "B")
        val old = cfg(listOf(first, second))
        for (survivor in listOf(second, second.copy(id = "c"))) {
            val res = SettingsResolver.cleanSelections(cfg(listOf(survivor)), mapOf("g_main" to "a"), old)
            assertTrue(res.remappedNodeIds.isEmpty())
            assertNotNull(res.missingNodeNotice)
        }
    }

    @Test
    fun implicitDefaultOnlyReportsAnActualRemovalWithoutCreatingASelection() {
        val a = ssNode("a", "A", "a.example.com")
        val b = ssNode("b", "B", "b.example.com")
        val old = cfg(listOf(a, b))
        val removed = SettingsResolver.cleanSelections(cfg(listOf(b)), emptyMap(), old)
        assertEquals("A", removed.missingNodeNotice?.lostNodeName)
        assertEquals("B", removed.missingNodeNotice?.fallbackLabel)
        assertFalse(removed.changed)
        val reordered = SettingsResolver.cleanSelections(cfg(listOf(b, a)), emptyMap(), old)
        assertNull(reordered.missingNodeNotice)
        assertTrue(reordered.selections.isEmpty())
    }

    // ---------------------------------------------------------------- 2. App Inspector

    private fun uiConn(
        id: String,
        pkg: List<String>,
        domain: String,
        outbound: String,
        rule: String = "final",
        createdAtMs: Long = 2_000L,
        closedAtMs: Long = 0L,
        gen: Int = 0,
        down: Long = 1024L,
    ) = ConnectionUi(
        id = id,
        destination = "$domain:443",
        network = "tcp",
        protocol = "tls",
        rule = rule,
        outbound = outbound,
        chain = listOf(outbound),
        upload = 256L,
        download = down,
        createdAtMs = createdAtMs,
        packageNames = pkg,
        domain = domain,
        destinationAddress = "1.2.3.4:443",
        source = "172.19.0.1:45678",
        closedAtMs = closedAtMs,
        sessionGeneration = gen,
    )

    @Test
    fun inspectorSeparatesIpv6TargetsAndRetiresMissingConnections() {
        val collector = AppInspectionCollector("com.example.test", 1000L)
        val first = uiConn("a", listOf("com.example.test"), "", "direct").copy(destination = "[2001:db8::1]:443")
        val second = first.copy(id = "b", destination = "[2001:db8::2]:443")
        collector.ingest(listOf(first, second), emptyList())
        collector.ingest(listOf(second), emptyList())
        val report = collector.buildReport(null, null, ProxyMode.RULE)
        assertEquals(2, report.beforeTargets.size)
        assertEquals(listOf("b"), report.activeOldConnectionIds)
        assertEquals(second, report.activeOldConnections.single())
        collector.markPolicyAdjusted(1)
        val waiting = collector.buildReport(null, null, ProxyMode.RULE)
        assertTrue(waiting.displayBreakdown.isEmpty)
        assertEquals(2, waiting.beforeBreakdown.totalRequests)
    }

    @Test
    fun pausedInspectorSkipsClosedTrafficFromPauseAndCapsRetainedHistory() {
        val collector = AppInspectionCollector("com.example.test", 1000L)
        val closed = uiConn("a", listOf("com.example.test"), "a.test", "direct", closedAtMs = 2200L)
        collector.ingest(emptyList(), listOf(closed), sinceMs = 2300L)
        assertTrue(collector.buildReport(null, null, ProxyMode.RULE).overall.isEmpty)
        val rows = List(1200) { closed.copy(id = "$it", createdAtMs = 3000L + it, closedAtMs = 4000L + it) }
        collector.ingest(listOf(closed.copy(id = "live", closedAtMs = 0)), rows.asReversed())
        val report = collector.buildReport(null, null, ProxyMode.RULE)
        assertEquals(AppInspectionCollector.MAX_FLOWS, report.overall.totalRequests)
        assertEquals(listOf("live"), report.activeOldConnectionIds)
    }

    @Test
    fun appInspectorAggregatesOnlyTargetAppAndComparesBeforeVsAfterAdjustment() {
        val config = cfg(listOf(ssNode("n_jp", "日本 02", "jp.example.com")))
        val collector = AppInspectionCollector(packageName = "com.netease.uuremote", startedAtMs = 1_500L)

        // Before adjustment: UU Remote went through Japan proxy; other apps & old closed flows must be ignored.
        collector.ingest(
            allActive = listOf(
                uiConn("c1", listOf("com.netease.uuremote"), "relay.uu.163.com", "n_jp", "final", createdAtMs = 2_000L, gen = 0),
                uiConn("c2", listOf("com.netease.uuremote"), "relay.uu.163.com", "n_jp", "final", createdAtMs = 2_100L, gen = 0),
                uiConn("other", listOf("com.other.app"), "ads.other.com", "n_jp", "final", createdAtMs = 2_200L, gen = 0),
                uiConn("shared", listOf("com.netease.uuremote", "com.sys.uid"), "shared.example", "n_jp", "final", createdAtMs = 2_300L, gen = 0),
            ),
            recentClosed = listOf(
                // Closed before observation started -> must be ignored!
                uiConn("old_closed", listOf("com.netease.uuremote"), "old.uu.163.com", "n_jp", "final", createdAtMs = 500L, closedAtMs = 900L, gen = 0),
            ),
        )

        val beforeReport = collector.buildReport(config, null, ProxyMode.RULE)
        assertFalse(beforeReport.hasAdjustment)
        assertEquals(2, beforeReport.overall.totalRequests)
        assertEquals(2, beforeReport.overall.proxyCount)
        assertEquals(0, beforeReport.overall.directCount)
        assertEquals(1, beforeReport.beforeTargets.size)
        assertEquals("relay.uu.163.com", beforeReport.beforeTargets.single().host)
        assertEquals(listOf("c1", "c2"), beforeReport.activeOldConnectionIds)

        // User switches UU Remote to DIRECT -> generation advances to 1, new flows hit DIRECT!
        collector.markPolicyAdjusted(newGeneration = 1)
        collector.ingest(
            allActive = listOf(
                uiConn("c1", listOf("com.netease.uuremote"), "relay.uu.163.com", "n_jp", "final", createdAtMs = 2_000L, gen = 0),
                uiConn("c3", listOf("com.netease.uuremote"), "relay.uu.163.com", "direct", "package_name=[com.netease.uuremote]", createdAtMs = 3_000L, gen = 1),
            ),
            recentClosed = listOf(
                uiConn("c2", listOf("com.netease.uuremote"), "relay.uu.163.com", "n_jp", "final", createdAtMs = 2_100L, closedAtMs = 2_900L, gen = 0),
            ),
        )

        val afterReport = collector.buildReport(config, null, ProxyMode.RULE)
        assertTrue(afterReport.hasAdjustment)
        assertEquals(2, afterReport.beforeBreakdown.proxyCount)
        assertEquals(1, afterReport.afterBreakdown.directCount)
        assertEquals(0, afterReport.afterBreakdown.proxyCount)
        assertEquals("直连", afterReport.afterTargets.single().exitSummary.label)
        assertEquals(listOf("c1"), afterReport.activeOldConnectionIds)

        collector.clear()
        val cleared = collector.buildReport(config, null, ProxyMode.RULE)
        assertTrue(cleared.overall.isEmpty)
        assertFalse(cleared.hasAdjustment)
    }

    // ---------------------------------------------------------------- 3. Widget Presentation

    @Test
    fun widgetPresentationDistinguishesHealthyUnconfirmedPausedAndStoppedHonestly() {
        val stopped = WidgetPresentation.build(
            state = RunState(phase = ConnPhase.DISCONNECTED, mode = ProxyMode.RULE),
            profileName = "主力订阅",
            activeNodeName = "香港 01",
            downBytesPerSec = null,
            upBytesPerSec = null,
            today = UsageAmount(up = 12, down = 35),
        )
        assertEquals("今日 ↓ 35 B", stopped.downRateText)
        assertEquals("今日 ↑ 12 B", stopped.upRateText)
        assertFalse(stopped.needsSetup)
        val initial = WidgetPresentation.build(RunState(), null, null, null, null)
        assertTrue(initial.needsSetup)
        assertEquals("打开应用", initial.toggleLabel)
        assertTrue(WidgetPresentation.build(RunState(), "订阅", null, null, null, consentRequired = true).needsSetup)
        assertEquals("未连接", stopped.statusText)
        assertEquals(WidgetDotTone.MUTED, stopped.dotTone)
        assertEquals("启动", stopped.toggleLabel)
        assertFalse(stopped.toggleActive)

        val running = WidgetPresentation.build(
            state = RunState(phase = ConnPhase.CONNECTED, mode = ProxyMode.RULE, activeMode = ProxyMode.RULE),
            profileName = "主力订阅",
            activeNodeName = "香港 01",
            downBytesPerSec = 512 * 1024L,
            upBytesPerSec = 64 * 1024L,
        )
        assertEquals("运行中", running.statusText)
        assertEquals(WidgetDotTone.EMERALD, running.dotTone)
        assertEquals("断开", running.toggleLabel)
        assertTrue(running.downRateText.startsWith("↓ "))
        assertTrue(running.upRateText.startsWith("↑ "))
        assertEquals("规则模式", running.modeLabel)
        assertEquals("暂停 15 分", running.pauseLabel)

        val unconfirmed = WidgetPresentation.build(
            state = RunState(
                phase = ConnPhase.CONNECTED,
                mode = ProxyMode.RULE,
                activeMode = ProxyMode.RULE,
                recovery = RecoveryUiState(phase = RecoveryPhase.UNCONFIRMED),
            ),
            profileName = "主力订阅",
            activeNodeName = "香港 01",
            downBytesPerSec = 0L,
            upBytesPerSec = 0L,
        )
        assertEquals("待确认", unconfirmed.statusText)
        assertEquals(WidgetDotTone.AMBER, unconfirmed.dotTone)

        val paused = WidgetPresentation.build(
            state = RunState(phase = ConnPhase.DISCONNECTED, pausedUntilMs = 100_000L + 10 * 60_000L),
            profileName = "主力订阅",
            activeNodeName = "香港 01",
            downBytesPerSec = null,
            upBytesPerSec = null,
        )
        assertEquals("已暂停", paused.statusText)
        assertEquals(WidgetDotTone.AMBER, paused.dotTone)
        assertEquals("立即恢复", paused.toggleLabel)
        assertEquals("取消暂停", paused.pauseLabel)
        assertTrue(paused.subtitleText.matches(Regex("[0-9]{2}:[0-9]{2} 自动恢复")))
    }

    @Test
    fun reloadRebasesTrafficCountersButOnlyDisconnectResetsTheSession() {
        val tracker = UsageTracker()
        fun sample(up: Long, down: Long) = tracker.observe(true, up, down, 1000L) { _, _, _ -> }
        sample(0, 0)
        sample(45, 90)
        tracker.observeConnections(23)
        tracker.rebase()
        sample(10, 10)
        sample(60, 40)
        tracker.observeConnections(8)
        assertEquals(95L, tracker.sessionUp)
        assertEquals(120L, tracker.sessionDown)
        assertEquals(23, tracker.peakConnections)
        tracker.endSession()
        assertEquals(0L, tracker.sessionUp + tracker.sessionDown)
        assertEquals(0, tracker.peakConnections)
    }

    // ---------------------------------------------------------------- 4. Last Session Persistence

    @Test
    fun lastSessionSummaryPersistsAcrossReloadAndDateRollover() = runBlocking {
        val dir = Files.createTempDirectory("wisp-last-session").toFile()
        try {
            val store = UsageStore(dir)
            store.initialize()
            val summary = LastSessionSummary(
                profileName = "主力订阅",
                startedAtMs = 1_000_000L,
                endedAtMs = 1_600_000L,
                durationMs = 600_000L,
                upBytes = 12_000L,
                downBytes = 240_000L,
                peakConnections = 18,
            )
            store.recordLastSession(summary)
            store.flush()

            val reloaded = UsageStore(dir)
            reloaded.initialize()
            val snap = reloaded.snapshot(nowMs = System.currentTimeMillis() + 5L * 86_400_000L)
            assertNotNull(snap.lastSession)
            assertEquals("主力订阅", snap.lastSession!!.profileName)
            assertEquals(600_000L, snap.lastSession!!.durationMs)
            assertEquals(252_000L, snap.lastSession!!.totalBytes)
            assertEquals(18, snap.lastSession!!.peakConnections)
        } finally {
            dir.deleteRecursively()
        }
    }
}
