package com.wisp.app

import com.wisp.app.corebridge.CoreGroup
import com.wisp.app.data.ConnectivityUiState
import com.wisp.app.data.ProbeRanking
import com.wisp.app.service.MemberPick
import com.wisp.app.service.PickExecutor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import com.wisp.app.data.CrossProfileEntry
import com.wisp.app.data.NodePref
import com.wisp.app.data.NodePrefsState
import com.wisp.app.data.NodePickResult
import com.wisp.app.data.NodePickRouteKind
import com.wisp.app.data.NodeQuickPick
import com.wisp.app.data.ProbeNodeFilter
import com.wisp.app.data.ProbeNodeKey
import com.wisp.app.data.ProbeOrderFreezer
import com.wisp.app.data.ProbeSortMode
import com.wisp.app.data.SpeedState
import com.wisp.app.data.buildProbeCatalog
import com.wisp.app.data.nodeParamHash
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeQuickPickTest {
    private fun node(id: String, name: String = id, port: Int = 443) = Node(
        id = id, name = name, type = NodeTypes.SHADOWSOCKS,
        server = "10.0.0.1", port = port, params = NodeParams(method = "aes-128-gcm", password = "p"),
    )

    private fun sampleConfig(): WispConfig = WispConfig(
        id = "pA", name = "来源甲", defaultProxy = "def",
        nodes = listOf(
            node("n1", "香港 01", 1001), node("n2", "日本 02", 1002),
            node("n3", "美国 03", 1003), node("n4", "嵌套专用", 1004), node("n5", "自动专用", 1005),
        ),
        groups = listOf(
            Group(id = "def", name = "默认代理", type = GroupType.SELECT, members = listOf("n1", "n2", "auto", "nested")),
            Group(id = "auto", name = "自动优选", type = GroupType.URL_TEST, members = listOf("n3", "n5")),
            Group(id = "media", name = "流媒体", type = GroupType.SELECT, members = listOf("n3")),
            Group(id = "nested", name = "嵌套组", type = GroupType.SELECT, members = listOf("n4")),
        ),
    )

    private fun catalogOf(configs: List<WispConfig>) = buildProbeCatalog(
        configs.map { com.wisp.app.data.ProfileSummary(id = it.id, name = it.name, updatedAt = "2026-01-01", sourceKind = "share_links", nodes = it.nodes.size, revision = "r1") },
        configs.associateBy { it.id },
        1L,
    )

    @Test
    fun routeOnlyDirectDefaultSelectMembersAreQuickPickable() {
        val cfg = sampleConfig()
        assertEquals(NodePickRouteKind.DEFAULT_GROUP, NodeQuickPick.routeFor(cfg, "n1").kind)
        assertEquals("def", NodeQuickPick.routeFor(cfg, "n1").groupId)

        val other = NodeQuickPick.routeFor(cfg, "n3")
        assertEquals(NodePickRouteKind.OTHER_GROUP, other.kind)
        assertEquals("media", other.groupId)

        // n4 is a direct member of another SELECT group (nested), routed there explicitly.
        val otherSelect = NodeQuickPick.routeFor(cfg, "n4")
        assertEquals(NodePickRouteKind.OTHER_GROUP, otherSelect.kind)
        assertEquals("nested", otherSelect.groupId)

        // n5 is only in URL_TEST auto group and never direct in a SELECT group -> detail only.
        val autoOnly = NodeQuickPick.routeFor(cfg, "n5")
        assertEquals(NodePickRouteKind.DETAIL_ONLY, autoOnly.kind)
        assertNull(autoOnly.groupId)

        // Non-SELECT default group never routes to DEFAULT_GROUP.
        val autoDefault = cfg.copy(defaultProxy = "auto")
        assertNotEqualsDefault(NodeQuickPick.routeFor(autoDefault, "n3"))
    }

    private fun assertNotEqualsDefault(route: com.wisp.app.data.NodePickRoute) {
        assertTrue(route.kind != NodePickRouteKind.DEFAULT_GROUP)
    }

    @Test
    fun validateTargetRejectsParamChangeMemberRemovalAutoGroupAndMissingSource() {
        val cfg = sampleConfig()
        val n1 = cfg.nodes.first { it.id == "n1" }
        val hash = nodeParamHash(n1)
        assertNull(NodeQuickPick.validateTarget(cfg, "def", "n1", hash))

        // Parameter change during confirmation invalidates selection.
        val changed = cfg.copy(nodes = cfg.nodes.map { if (it.id == "n1") it.copy(port = 9999) else it })
        assertNotNull(NodeQuickPick.validateTarget(changed, "def", "n1", hash))
        assertTrue(NodeQuickPick.validateTarget(changed, "def", "n1", hash)!!.contains("参数已变更"))

        // Member removed during confirmation.
        val removedMember = cfg.copy(groups = cfg.groups.map { if (it.id == "def") it.copy(members = listOf("n2")) else it })
        assertNotNull(NodeQuickPick.validateTarget(removedMember, "def", "n1", hash))

        // Auto group or non-default select group cannot masquerade as default group.
        assertNotNull(NodeQuickPick.validateTarget(cfg, "auto", "n3", null))
        assertNull(NodeQuickPick.validateTarget(cfg, "media", "n3", null))

        // Alias-only change keeps paramHash and still validates.
        val aliased = cfg.copy(nodes = cfg.nodes.map { if (it.id == "n1") it.copy(name = "别名") else it })
        assertNull(NodeQuickPick.validateTarget(aliased, "def", "n1", hash))

        // Selecting an auto-group member entry from the default group is allowed (default proxy picker).
        assertNull(NodeQuickPick.validateTarget(cfg, "def", "auto", null))
        // Built-in direct member is allowed.
        val withDirect = cfg.copy(groups = cfg.groups.map { if (it.id == "def") it.copy(members = it.members + Targets.DIRECT) else it })
        assertNull(NodeQuickPick.validateTarget(withDirect, "def", Targets.DIRECT, null))

        // Unknown member id still in group.members but absent from nodes/groups is rejected.
        val ghost = cfg.copy(groups = cfg.groups.map { if (it.id == "def") it.copy(members = it.members + "ghost") else it })
        assertNotNull(NodeQuickPick.validateTarget(ghost, "def", "ghost", null))
    }

    @Test
    fun twoSourcesWithSameNodeIdAndNameNeverShareChoiceOrCheckmark() {
        val a = sampleConfig()
        val b = sampleConfig().copy(
            id = "pB", name = "来源乙", defaultProxy = "defB",
            nodes = listOf(node("n1", "香港 01", 2001), node("n2", "日本 02", 2002)),
            groups = listOf(
                Group(id = "defB", name = "默认代理", type = GroupType.SELECT, members = listOf("n2")),
                Group(id = "otherB", name = "备用", type = GroupType.SELECT, members = listOf("n1")),
            ),
        )
        val prefs = NodePrefsState(
            mapOf(
                "pA" to mapOf("n1" to NodePref(favorite = true, alias = "甲别名")),
                "pB" to mapOf("n1" to NodePref(favorite = true), "n2" to NodePref(favorite = true, pinned = true)),
            ),
        )
        val catalog = listOf(
            CrossProfileEntry("pA", "来源甲", a, isCurrent = true),
            CrossProfileEntry("pB", "来源乙", b, isCurrent = false),
        )
        val favs = NodeQuickPick.crossFavorites(catalog, prefs, currentProfileId = "pA")
        assertEquals(2, favs.size)
        assertTrue(favs.all { it.profileId == "pB" })
        // Pinned first within cross favorites.
        assertEquals("n2", favs[0].nodeId)
        assertEquals(NodePickRouteKind.DEFAULT_GROUP, favs[0].route.kind)
        assertEquals(NodePickRouteKind.OTHER_GROUP, favs[1].route.kind)
        assertEquals("otherB", favs[1].route.groupId)

        val hits = NodeQuickPick.search(catalog, prefs, "香港 01", currentProfileId = "pA")
        assertEquals(2, hits.size)
        assertEquals(2, hits.map { it.identityKey }.distinct().size)
        assertEquals(setOf("pA", "pB"), hits.map { it.profileId }.toSet())
        // Search by source name also matches and carries source labels.
        assertTrue(NodeQuickPick.search(catalog, prefs, "来源乙", "pA").all { it.profileName == "来源乙" })
    }

    @Test
    fun checkmarkReflectsManualDefaultChoiceOnlyNotAutoOrOtherGroups() {
        val cfg = sampleConfig()
        assertEquals("n1", NodeQuickPick.manualSelectedNodeId(cfg, emptyList(), emptyMap()))
        assertEquals("n2", NodeQuickPick.manualSelectedNodeId(cfg, emptyList(), mapOf("def" to "n2")))
        // Saved selection pointing to auto group yields null (auto pick is not a manual node checkmark).
        assertNull(NodeQuickPick.manualSelectedNodeId(cfg, emptyList(), mapOf("def" to "auto")))
        // Kernel groups only apply to current profile and only for the matching default tag.
        val kernel = listOf(CoreGroup(tag = "def", type = GroupType.SELECT, selectable = true, selected = "n2", isExpand = false, items = emptyList()))
        assertEquals("n2", NodeQuickPick.manualSelectedNodeId(cfg, kernel, mapOf("def" to "n1")))
        // Non-default select group choice never sets default checkmark.
        assertNull(NodeQuickPick.validateTarget(cfg, "media", "n3"))
        assertEquals("n1", NodeQuickPick.manualSelectedNodeId(cfg, emptyList(), mapOf("media" to "n3")))
    }

    @Test
    fun latencySortIsStablePutsFailuresLastAndFreezeKeepsRowsUnderFinger() {
        val cfg = sampleConfig()
        val cat = catalogOf(listOf(cfg))
        val src = cat.sources.single()
        val results = mapOf(
            src.entries[0].key to SpeedState.Failed,
            src.entries[1].key to SpeedState.Success(120, 1L),
            src.entries[2].key to SpeedState.Success(80, 1L),
            src.entries[3].key to SpeedState.Cancelled,
        )
        val sorted = NodeQuickPick.arrangeSourceEntries(src.entries, results, ProbeSortMode.LATENCY, ProbeNodeFilter.ALL)
        assertEquals(listOf("n3", "n2", "n1", "n4", "n5"), sorted.map { it.node.id })

        // Untested and failed share trailing bucket in original relative order.
        val partial = mapOf(src.entries[2].key to SpeedState.Success(50, 1L), src.entries[1].key to SpeedState.Failed)
        val partialSorted = NodeQuickPick.arrangeSourceEntries(src.entries, partial, ProbeSortMode.LATENCY, ProbeNodeFilter.ALL)
        assertEquals(listOf("n3", "n1", "n2", "n4", "n5"), partialSorted.map { it.node.id })

        // Frozen snapshot taken before run: later latencies and failures never reshuffle or drop rows,
        // even when filter is AVAILABLE.
        val frozen = NodeQuickPick.arrangeSourceEntries(src.entries, partial, ProbeSortMode.LATENCY, ProbeNodeFilter.ALL).map { it.key }
        assertEquals(listOf("n3", "n1", "n2", "n4", "n5"), frozen.map { it.nodeId })
        val midRunResults = mapOf(
            src.entries[0].key to SpeedState.Success(10, 2L),
            src.entries[1].key to SpeedState.Success(300, 2L),
            src.entries[2].key to SpeedState.Testing,
            src.entries[3].key to SpeedState.Failed,
        )
        val duringRun = NodeQuickPick.arrangeSourceEntries(
            src.entries, midRunResults, ProbeSortMode.LATENCY, ProbeNodeFilter.AVAILABLE, frozenOrder = frozen,
        )
        assertEquals(listOf("n3", "n1", "n2", "n4", "n5"), duringRun.map { it.node.id })

        // Once unfrozen, successes sort ascending and failed/cancelled land after them in stable order.
        val afterResults = midRunResults + (src.entries[2].key to SpeedState.Success(45, 3L))
        val afterRun = NodeQuickPick.arrangeSourceEntries(src.entries, afterResults, ProbeSortMode.LATENCY, ProbeNodeFilter.ALL, frozenOrder = null)
        assertEquals(listOf("n1", "n3", "n2", "n4", "n5"), afterRun.map { it.node.id })
        val failedCase = afterResults + (src.entries[2].key to SpeedState.Failed)
        val failedSorted = NodeQuickPick.arrangeSourceEntries(src.entries, failedCase, ProbeSortMode.LATENCY, ProbeNodeFilter.ALL, frozenOrder = null)
        assertEquals(listOf("n1", "n2", "n3", "n4", "n5"), failedSorted.map { it.node.id })
    }

    @Test
    fun probeOrderFreezerUsesLastIdleOrderAcrossRunningFrames() {
        val ka = ProbeNodeKey("pA", "n1", "h1")
        val kb = ProbeNodeKey("pA", "n2", "h2")
        val kc = ProbeNodeKey("pB", "n1", "h1")
        val idleOrder = mapOf("pA" to listOf(kb, ka), "pB" to listOf(kc))
        val clearedOrder = mapOf("pA" to listOf(ka, kb), "pB" to listOf(kc))

        val freezer = ProbeOrderFreezer()
        // Idle keeps unfrozen empty map and records last on-screen order.
        assertEquals(emptyMap<String, List<ProbeNodeKey>>(), freezer.orders(false, idleOrder))
        // Run start clears latencies (live order collapses to source order): snapshot must still be idle order.
        assertEquals(idleOrder, freezer.orders(true, clearedOrder))
        // Streaming results and live reorders never change the frozen snapshot, even for other sources' keys.
        assertEquals(idleOrder, freezer.orders(true, mapOf("pA" to listOf(ka), "pB" to listOf(kc))))
        // Unfreeze on completion, then next run freezes from the latest idle order.
        assertEquals(emptyMap<String, List<ProbeNodeKey>>(), freezer.orders(false, clearedOrder))
        assertEquals(clearedOrder, freezer.orders(true, idleOrder))
    }

    @Test
    fun filtersSelectOnlyAvailableOrFailedWithinSource() {
        val cfg = sampleConfig()
        val src = catalogOf(listOf(cfg)).sources.single()
        val results = mapOf(
            src.entries[0].key to SpeedState.Success(90, 1L),
            src.entries[1].key to SpeedState.Failed,
            src.entries[2].key to SpeedState.Testing,
        )
        assertEquals(5, NodeQuickPick.filterEntries(src.entries, results, ProbeNodeFilter.ALL).size)
        assertEquals(listOf("n1"), NodeQuickPick.filterEntries(src.entries, results, ProbeNodeFilter.AVAILABLE).map { it.node.id })
        assertEquals(listOf("n2"), NodeQuickPick.filterEntries(src.entries, results, ProbeNodeFilter.FAILED).map { it.node.id })
    }

    @Test
    fun pickResultFailureCarriesReasonForInlineDisplay() {
        val f: NodePickResult = NodePickResult.Failed("切换配置失败，仍使用原配置")
        assertTrue(f is NodePickResult.Failed && f.reason.contains("原配置"))
        assertFalse(NodePickResult.Success == f)
    }

    @Test
    fun crossSourceConfirmImpactTextAndQuickItemFilter() {
        val liveDirect = com.wisp.app.feature.proxy.crossPickImpactText(live = true, directMode = true)
        assertTrue(liveDirect.contains("规则与 DNS") && liveDirect.contains("现有连接") && liveDirect.contains("直连模式"))
        val offline = com.wisp.app.feature.proxy.crossPickImpactText(live = false, directMode = false)
        assertTrue(offline.contains("不会自动连接") && !offline.contains("规则与 DNS"))

        val a = sampleConfig().copy(id = "pA")
        val items = listOf(
            NodeQuickPick.buildItem("pA", "甲", "n1", a, emptyMap(), "pA")!!,
            NodeQuickPick.buildItem("pB", "乙", "n1", a.copy(id = "pB"), emptyMap(), "pA")!!,
        )
        val results = mapOf(
            items[0].let { com.wisp.app.data.ProbeNodeKey(it.profileId, it.nodeId, it.paramHash) } to SpeedState.Success(150, 1L),
            items[1].let { com.wisp.app.data.ProbeNodeKey(it.profileId, it.nodeId, it.paramHash) } to SpeedState.Failed,
        )
        assertEquals(
            listOf("pB"),
            NodeQuickPick.arrangeQuickItems(items, results, ProbeSortMode.SOURCE, ProbeNodeFilter.FAILED).map { it.profileId },
        )
        assertEquals(
            listOf("pA", "pB"),
            NodeQuickPick.arrangeQuickItems(items, results, ProbeSortMode.LATENCY, ProbeNodeFilter.ALL).map { it.profileId },
        )
        assertEquals(
            listOf("pA"),
            NodeQuickPick.arrangeQuickItems(items, results, ProbeSortMode.LATENCY, ProbeNodeFilter.AVAILABLE).map { it.profileId },
        )
    }

    @Test
    fun aGroupReusingTheOriginalNodeIdIsNotTheNodeTheUserChose() {
        val cfg = sampleConfig()
        val hash = nodeParamHash(cfg.nodes.first())
        val replaced = cfg.copy(
            nodes = cfg.nodes.drop(1),
            groups = cfg.groups + Group(id = "n1", name = "新组", type = GroupType.SELECT, members = listOf("n2")),
        )
        assertNotNull(NodeQuickPick.validateTarget(replaced, "def", "n1", hash))
        assertNull(NodeQuickPick.validateTarget(replaced, "def", "n1"))
    }

    @Test
    fun shortcutMustStillBeDefaultAndComeFromTheConfirmedSource() {
        val cfg = sampleConfig()
        val pick = MemberPick(cfg.id, "def", "n1", nodeParamHash(cfg.nodes.first()))
        assertNull(pick.invalidReason(cfg, cfg.id))
        assertNotNull(pick.invalidReason(cfg, "other"))
        assertNotNull(pick.invalidReason(cfg.copy(id = "other"), cfg.id))
        val moved = cfg.copy(defaultProxy = "media")
        assertNotNull(pick.invalidReason(moved, cfg.id))
        assertNull(pick.copy(requireDefault = false).invalidReason(moved, cfg.id))
        val confirmed = pick.copy(fromProfileId = "other")
        assertNull(confirmed.invalidReason(cfg, "other"))
        assertNotNull(confirmed.invalidReason(cfg, "third"))
    }

    @Test
    fun automaticMemberUsesKernelThenSavedThenFirstWithoutTwoChecks() {
        val cfg = sampleConfig()
        val kernel = listOf(CoreGroup("def", "select", true, "n2", false, emptyList()))
        val saved = mapOf("def" to "auto")
        assertEquals("n2", NodeQuickPick.selectedDefaultMember(cfg, kernel, saved))
        assertEquals("auto", NodeQuickPick.selectedDefaultMember(cfg, emptyList(), saved))
        assertNull(NodeQuickPick.manualSelectedNodeId(cfg, emptyList(), saved))
        assertEquals("n1", NodeQuickPick.selectedDefaultMember(cfg, emptyList(), emptyMap()))
    }

    @Test
    fun pinnedFavoritesWinBeforeLimitAndRemainVisibleDuringRetest() {
        val cfg = sampleConfig()
        val prefs = NodePrefsState(mapOf(cfg.id to mapOf(
            "n1" to NodePref(favorite = true), "n2" to NodePref(favorite = true, pinned = true),
        )))
        val items = NodeQuickPick.crossFavorites(listOf(CrossProfileEntry(cfg.id, cfg.name, cfg)), prefs, "other", 1)
        assertEquals("n2", items.single().nodeId)
        val key = ProbeNodeKey(cfg.id, "n2", items.single().paramHash)
        val ranking = ProbeRanking()
        fun visible(running: Boolean, result: SpeedState) = NodeQuickPick.arrangeQuickItems(
            items, ranking.results(ConnectivityUiState(results = mapOf(key to result), running = running)),
            ProbeSortMode.LATENCY, ProbeNodeFilter.AVAILABLE,
        )
        assertEquals(items, visible(false, SpeedState.Success(90, 1L)))
        assertEquals(items, visible(true, SpeedState.Testing))
        assertEquals(items, visible(true, SpeedState.Failed))
        assertTrue(visible(false, SpeedState.Failed).isEmpty())
    }

    @Test
    fun closingPickerDoesNotInterruptCommitOrQueueDuplicateSelection() = runTest {
        val executor = PickExecutor(this)
        val started = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        val done = CompletableDeferred<Unit>()
        val waiter = launch {
            executor.submit {
                started.complete(Unit)
                proceed.await()
                done.complete(Unit)
                NodePickResult.Success
            }
            error("dismissed sheet should not receive completion")
        }
        started.await()
        waiter.cancelAndJoin()
        assertTrue(executor.submit { error("duplicate") } is NodePickResult.Failed)
        proceed.complete(Unit)
        done.await()
        assertEquals(NodePickResult.Success, executor.submit { NodePickResult.Success })
    }
}
