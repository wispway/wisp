package com.wisp.app

import com.wisp.app.corebridge.CoreGroup
import com.wisp.app.data.CrossProfileEntry
import com.wisp.app.data.CrossProfileSearch
import com.wisp.app.data.DefaultProxyResolver
import com.wisp.app.data.GroupStrategy
import com.wisp.app.data.NodeProbe
import com.wisp.app.data.NodeProbeClient
import com.wisp.app.data.TestTarget
import com.wisp.app.service.selection.GroupHealthPolicy
import com.wisp.app.service.selection.GroupSelectionCoordinator
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.ChainHop
import com.wisp.core.policy.ChainHopKind
import com.wisp.core.policy.CustomGroupDef
import com.wisp.core.policy.CustomGroupResolver
import com.wisp.core.policy.CustomGroupStrategy
import com.wisp.core.policy.CustomNodeFilter
import com.wisp.core.policy.CustomNodeRef
import com.wisp.core.policy.ProxyChainDef
import com.wisp.core.policy.ProxyChainResolver
import com.wisp.core.policy.SmartPreference
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GroupSelectionTest {
    private fun node(id: String, name: String = id, server: String = "1.2.3.4") = Node(id = id, name = name, type = "shadowsocks", server = server, port = 8388)

    private fun group(id: String, members: List<String>, type: String = GroupType.SELECT, name: String = id) =
        Group(id = id, name = name, type = type, members = members)

    private fun config(nodes: List<Node>, groups: List<Group>, defaultProxy: String = "g_main", id: String = "p1") =
        WispConfig(id = id, name = id, nodes = nodes, groups = groups, defaultProxy = defaultProxy)

    // ---------------- GroupHealthPolicy ----------------

    @Test
    fun consecutiveFailuresRequiredToMarkDownAndSuccessResetsStreak() {
        val policy = GroupHealthPolicy("g", listOf("a", "b"))
        // One failed round never marks a node down.
        policy.recordRound(mapOf("a" to null, "b" to 100))
        assertFalse(policy.snapshotHealth().getValue("a").down)
        val d1 = policy.decide(GroupStrategy(GroupStrategy.MODE_FALLBACK, listOf("a", "b")), currentSelectedNodeId = "a", nowMs = 0)
        assertEquals("a", d1.targetNodeId)

        // One success resets fail streak.
        policy.recordRound(mapOf("a" to 90, "b" to 100))
        policy.recordRound(mapOf("a" to null, "b" to 100))
        assertFalse(policy.snapshotHealth().getValue("a").down)

        // Second consecutive failure marks down and switches to b.
        policy.recordRound(mapOf("a" to null, "b" to 100))
        assertTrue(policy.snapshotHealth().getValue("a").down)
        val d2 = policy.decide(GroupStrategy(GroupStrategy.MODE_FALLBACK, listOf("a", "b")), currentSelectedNodeId = "a", nowMs = 0)
        assertEquals("b", d2.targetNodeId)
        assertTrue(d2.changed)
    }

    @Test
    fun fallbackSwitchbackWaitsForStableRecovery() {
        val policy = GroupHealthPolicy("g", listOf("a", "b"))
        val st = GroupStrategy(GroupStrategy.MODE_FALLBACK, listOf("a", "b"))
        policy.recordRound(mapOf("a" to null, "b" to 100))
        policy.recordRound(mapOf("a" to null, "b" to 100))
        assertEquals("b", policy.decide(st, "a", 0).targetNodeId)

        // Only 1 success for a: still Down, must not switch back prematurely.
        policy.recordRound(mapOf("a" to 80, "b" to 100))
        assertEquals("b", policy.decide(st, "b", 1).targetNodeId)
        // Second consecutive success: stable recovery -> switch back to higher priority a.
        policy.recordRound(mapOf("a" to 75, "b" to 100))
        assertEquals("a", policy.decide(st, "b", 2).targetNodeId)
    }

    @Test
    fun fallbackPriorityStoredByIdSurvivesRenameOrderAndNodeDeletion() {
        val priority = listOf("b", "a", "c")
        val policy = GroupHealthPolicy("g", listOf("a", "b", "c"))
        // Group order reordered (e.g. same display names or sorted differently): priority list governs.
        policy.updateMembers(listOf("c", "a", "b"))
        val st = GroupStrategy(GroupStrategy.MODE_FALLBACK, priority)
        policy.recordRound(mapOf("a" to 100, "b" to 100, "c" to 100))
        assertEquals("b", policy.decide(st, "a", 0).targetNodeId)

        // Node b deleted from group: b drops out of priority cleanly, next in priority is a.
        policy.updateMembers(listOf("c", "a"))
        policy.recordRound(mapOf("a" to 100, "c" to 100))
        assertEquals("a", policy.decide(st.copy(priorityIds = GroupStrategy.sanitizedPriority(st.priorityIds, listOf("c", "a"))), "a", 0).targetNodeId)
    }

    @Test
    fun fallbackAllDownKeepsCurrentSelectionNeverDirect() {
        val policy = GroupHealthPolicy("g", listOf("a", "b"))
        val st = GroupStrategy(GroupStrategy.MODE_FALLBACK, listOf("a", "b"))
        repeat(2) { policy.recordRound(mapOf("a" to null, "b" to null)) }
        val d = policy.decide(st, currentSelectedNodeId = "b", nowMs = 100)
        assertTrue(d.allDown)
        assertFalse(d.changed)
        assertEquals("b", d.targetNodeId) // never "DIRECT" or null fallback

        // Once one member recovers for 2 rounds, it is chosen out of all-down.
        policy.recordRound(mapOf("a" to null, "b" to 120))
        policy.recordRound(mapOf("a" to null, "b" to 110))
        val d2 = policy.decide(st, currentSelectedNodeId = "b", nowMs = 200)
        assertFalse(d2.allDown)
        assertEquals("b", d2.targetNodeId)
    }

    @Test
    fun autoToleranceCooldownAndImmediateLeaveFromDownNode() {
        val policy = GroupHealthPolicy("g", listOf("a", "b"), minAutoSwitchIntervalMs = 10_000L)
        val st = GroupStrategy(GroupStrategy.MODE_AUTO, toleranceMs = 80)
        policy.recordRound(mapOf("a" to 100, "b" to 170))
        assertEquals("a", policy.decide(st, currentSelectedNodeId = "a", nowMs = 0).targetNodeId)

        // Jitter within tolerance (50ms improvement < 80ms): keep current.
        policy.recordRound(mapOf("a" to 100, "b" to 120))
        assertEquals("a", policy.decide(st, currentSelectedNodeId = "a", nowMs = 1_000).targetNodeId)

        // EWMA moves toward 80ms on repeated 40ms readings; run two 20ms rounds to clear 80ms tolerance decisively.
        policy.recordRound(mapOf("a" to 150, "b" to 20))
        policy.recordRound(mapOf("a" to 150, "b" to 20))
        val switchNow = 5_000L
        val d = policy.decide(st, currentSelectedNodeId = "a", nowMs = switchNow)
        assertEquals("b", d.targetNodeId)
        assertTrue(d.changed)

        // Within cooldown, a's sudden better reading must NOT flip-flop back.
        policy.recordRound(mapOf("a" to 30, "b" to 20))
        assertEquals("b", policy.decide(st, currentSelectedNodeId = "b", nowMs = switchNow + 1_000).targetNodeId)

        // But if current node b becomes Down (2 failed rounds), leave it immediately ignoring cooldown.
        policy.recordRound(mapOf("a" to 30, "b" to null))
        policy.recordRound(mapOf("a" to 30, "b" to null))
        assertEquals("a", policy.decide(st, currentSelectedNodeId = "b", nowMs = switchNow + 2_000).targetNodeId)
    }

    // ---------------- GroupSelectionCoordinator ----------------

    private class FakeProbeClient : NodeProbeClient {
        val calls = mutableListOf<String>()
        var active = 0
        var maxActive = 0
        var delayMs = 250L
        val script = mutableMapOf<String, ArrayDeque<Int?>>()
        var hangProbe: Boolean = false

        override suspend fun testNode(nodeId: String, targets: List<TestTarget>, timeoutMs: Long): Int? {
            calls.add(nodeId)
            synchronized(this) {
                active++
                if (active > maxActive) maxActive = active
            }
            try {
                if (hangProbe) {
                    CompletableDeferred<Unit>().await()
                    return null
                }
                delay(delayMs)
                val q = script[nodeId]
                return if (q != null && q.isNotEmpty()) q.removeFirst() else 100
            } finally {
                synchronized(this) { active-- }
            }
        }
    }

    private class FakeGroupHost(var session: GroupSelectionCoordinator.GroupSession?) : GroupSelectionCoordinator.Host {
        val applied = mutableListOf<Triple<Long, String, String>>()
        val events = mutableListOf<String>()
        val kernelSelected = mutableMapOf<String, String>()

        override fun activeSession(): GroupSelectionCoordinator.GroupSession? = session?.let { s ->
            s.copy(kernelGroups = (s.config.groups + s.customGroups.groups.map { it.compiledGroup }).map { g ->
                CoreGroup(g.id, g.type, true, kernelSelected[g.id] ?: g.members.firstOrNull().orEmpty(), false, emptyList())
            })
        }

        override suspend fun applyRuntimeSelection(epoch: Long, groupId: String, nodeId: String): Boolean {
            if (session == null || session?.epoch != epoch) return false
            applied += Triple(epoch, groupId, nodeId)
            kernelSelected[groupId] = nodeId
            return true
        }

        override fun recordEvent(message: String, isWarning: Boolean) {
            events += message
        }
    }

    private fun TestScope.coordinatorHarness(
        config: WispConfig,
        strategies: Map<String, GroupStrategy>,
    ): Triple<FakeProbeClient, FakeGroupHost, GroupSelectionCoordinator> {
        val probe = FakeProbeClient()
        val host = FakeGroupHost(
            GroupSelectionCoordinator.GroupSession(1L, config.id, ProxyMode.RULE, config, emptyList(), emptyMap()),
        )
        val coord = GroupSelectionCoordinator(
            scope = backgroundScope,
            strategyProvider = { strategies },
            probe = probe,
            host = host,
            clock = { testScheduler.currentTime },
            roundIntervalMs = 10_000L,
            allDownBackoffMs = 25_000L,
            probeTimeoutMs = 2_000L,
            probeConcurrency = 2,
        )
        return Triple(probe, host, coord)
    }

    @Test
    fun manualStrategyAndSingleNodeGroupNeverProbeOrSwitch() = runTest {
        val cfg = config(
            nodes = listOf(node("a"), node("b"), node("solo")),
            groups = listOf(group("g2", listOf("a", "b")), group("g_solo", listOf("solo"))),
        )
        val strategies = mapOf(
            GroupStrategy.keyFor(cfg.id, "g2") to GroupStrategy.manual(),
            GroupStrategy.keyFor(cfg.id, "g_solo") to GroupStrategy(GroupStrategy.MODE_AUTO),
        )
        val (probe, host, coord) = coordinatorHarness(cfg, strategies)
        coord.start()
        coord.notifyStrategyChanged()
        advanceTimeBy(5_000); runCurrent()
        assertTrue(probe.calls.isEmpty())
        assertTrue(host.applied.isEmpty())
    }

    @Test
    fun coordinatorCapsProbeConcurrencyAtTwo() = runTest {
        val cfg = config(
            nodes = listOf(node("a"), node("b"), node("c"), node("d")),
            groups = listOf(group("g2", listOf("a", "b", "c", "d"))),
        )
        val strategies = mapOf(GroupStrategy.keyFor(cfg.id, "g2") to GroupStrategy(GroupStrategy.MODE_AUTO, toleranceMs = 80))
        val (probe, _, coord) = coordinatorHarness(cfg, strategies)
        probe.delayMs = 400L
        coord.start()
        coord.notifyStrategyChanged()
        advanceTimeBy(3_000); runCurrent()
        assertTrue("probes should run", probe.calls.isNotEmpty())
        assertEquals(2, probe.maxActive)
    }

    @Test
    fun cancellingSessionDuringProbePreventsStaleRuntimeSwitch() = runTest {
        val cfg = config(
            nodes = listOf(node("a"), node("b")),
            groups = listOf(group("g2", listOf("a", "b"))),
        )
        val strategies = mapOf(GroupStrategy.keyFor(cfg.id, "g2") to GroupStrategy(GroupStrategy.MODE_FALLBACK, listOf("a", "b")))
        val (probe, host, coord) = coordinatorHarness(cfg, strategies)
        probe.hangProbe = true
        coord.start()
        coord.notifyStrategyChanged()
        advanceTimeBy(500); runCurrent()
        assertEquals(2, probe.calls.size)

        // User disconnects (session gone) while probes are still hanging; onSessionCancelled cancels child job.
        host.session = null
        coord.onSessionCancelled()
        probe.hangProbe = false
        advanceTimeBy(10_000); runCurrent()
        assertTrue(host.applied.isEmpty())
        assertTrue(coord.uiStates.value.isEmpty())
    }

    @Test
    fun coordinatorFallbackFailoverAndAllDownStatePublished() = runTest {
        val cfg = config(
            nodes = listOf(node("a"), node("b")),
            groups = listOf(group("g2", listOf("a", "b"))),
        )
        val strategies = mapOf(GroupStrategy.keyFor(cfg.id, "g2") to GroupStrategy(GroupStrategy.MODE_FALLBACK, listOf("a", "b")))
        val (probe, host, coord) = coordinatorHarness(cfg, strategies)
        // a fails from round 1 onward (2 rounds -> down); b healthy.
        probe.script["a"] = ArrayDeque(listOf(null, null, null, null, null, null))
        coord.start()
        coord.notifyStrategyChanged()
        advanceTimeBy(2_000); runCurrent()
        // Round 1: a failed once -> not down yet, no switch.
        assertTrue(host.applied.isEmpty())

        advanceTimeBy(10_000); runCurrent()
        // Round 2: a failed again -> switch to b.
        assertEquals(listOf(Triple(1L, "g2", "b")), host.applied)
        assertEquals("b", coord.uiStates.value["g2"]?.targetNodeId)
        assertTrue(coord.uiStates.value["g2"]?.nodeDown?.get("a") == true)
    }

    @Test
    fun customFallbackProbesInjectedMembersAndSwitchesBackOnlyAfterRecovery() = runTest {
        val cfg = config(listOf(node("a")), emptyList(), "a")
        val backup = config(listOf(node("b")), emptyList(), "b", id = "p2")
        val def = CustomGroupDef("cg_fail", "故障转移", strategy = CustomGroupStrategy.FALLBACK)
        val resolved = CustomGroupResolver.resolve(cfg.id, cfg, listOf(def), mapOf(backup.id to backup))
        val remote = resolved.groups.single().members.single { it.sourceProfileId == backup.id }.outboundTag
        val (probe, host, coord) = coordinatorHarness(cfg, emptyMap())
        host.session = host.session!!.copy(customGroups = resolved)
        probe.script["a"] = ArrayDeque(listOf(null, null, 70, 75))
        coord.start()
        coord.notifySessionChanged()
        advanceTimeBy(1_000)
        assertEquals(listOf("a", remote), probe.calls)
        assertTrue(host.applied.isEmpty())
        advanceTimeBy(10_000)
        assertEquals(remote, host.kernelSelected[def.id])
        advanceTimeBy(11_000)
        assertEquals(remote, host.kernelSelected[def.id])
        advanceTimeBy(11_000)
        assertEquals(listOf(remote, "a"), host.applied.map { it.third })
        coord.stop()
    }

    @Test
    fun smartSelectionUsesLiveScoresRotatesCandidatesAndNeverTouchesManualGroup() = runTest {
        val cfg = config((1..15).map { node("n$it") }, emptyList(), "n1")
        val smart = CustomGroupDef("cg_smart", "智能", strategy = CustomGroupStrategy.SMART, probeServiceId = "github")
        val fixed = CustomGroupDef("cg_manual", "手动", strategy = CustomGroupStrategy.MANUAL)
        val resolved = CustomGroupResolver.resolve(cfg.id, cfg, listOf(smart, fixed), emptyMap())
        val host = FakeGroupHost(GroupSelectionCoordinator.GroupSession(1, cfg.id, ProxyMode.RULE, cfg,
            emptyList(), emptyMap(), resolved))
        val probe = FakeProbeClient()
        val coord = GroupSelectionCoordinator(backgroundScope, { emptyMap() }, probe, host,
            clock = { testScheduler.currentTime }, smartScore = { member, _, service ->
                if (service == "github" && member.sourceNodeId == "n15") 95.0 else 50.0
            })
        coord.start()
        coord.notifySessionChanged()
        repeat(4) { i ->
            if (i != 0) coord.triggerImmediateCheck()
            val before = probe.calls.size
            advanceTimeBy(2_000)
            assertTrue(probe.calls.size - before in 1..6)
        }
        assertEquals(15, probe.calls.distinct().size)
        assertEquals(listOf(Triple(1L, smart.id, "n15")), host.applied)
        coord.stop()
    }

    @Test
    fun smartDoesNotSwitchOnOneMissOrToAnUntestedCandidate() {
        val health = GroupHealthPolicy("cg_s", listOf("a", "b", "c"))
        val st = GroupStrategy(GroupStrategy.MODE_AUTO)
        val scores = mapOf("b" to 70.0, "c" to 95.0)
        health.recordRound(mapOf("a" to null, "b" to 42, "c" to 35))
        assertFalse(health.decide(st, "a", 0L, scores, setOf("a", "b")).changed)
        health.recordRound(mapOf("a" to null, "b" to 45))
        assertEquals("b", health.decide(st, "a", 1L, scores, setOf("a", "b")).targetNodeId)
    }

    // ---------------- CrossProfileSearch ----------------

    @Test
    fun crossProfileSearchKeepsSourceIdentityAndResolvesTargetGroup() {
        val nodesA = listOf(node("n1", "香港 01", "hk1.example"), node("shared", "同名节点", "a.example"), node("loose", "独立节点", "loose.example"))
        val nodesB = listOf(node("n2", "香港 02", "hk2.example"), node("shared", "同名节点", "b.example"))
        val cfgA = config(
            nodes = nodesA,
            groups = listOf(group("g_main", listOf("n1", "shared")), group("g_other", listOf("loose"))),
            id = "pA",
        )
        val cfgB = config(
            nodes = nodesB,
            groups = listOf(group("g_main", listOf("n2")), group("g_sec", listOf("shared"))),
            id = "pB",
        )
        val catalog = listOf(
            CrossProfileEntry("pA", "订阅甲", cfgA, isCurrent = true),
            CrossProfileEntry("pB", "订阅乙", cfgB, isCurrent = false),
        )

        // Scope limited to current profile: pB nodes excluded.
        val currentOnly = CrossProfileSearch.search(catalog, "香港", allProfiles = false, currentProfileId = "pA")
        assertEquals(listOf("n1"), currentOnly.map { it.node.id })

        // All profiles: same display name from two profiles stays distinguishable by profileId+nodeId or profileId+identity.
        val sameName = CrossProfileSearch.search(catalog, "同名节点", allProfiles = true, currentProfileId = "pA")
        assertEquals(2, sameName.size)
        assertTrue(sameName[0].isCurrentProfile)
        assertEquals("订阅甲", sameName[0].profileName)
        assertEquals("订阅乙", sameName[1].profileName)
        assertEquals("g_main", sameName[0].targetGroupId)
        assertEquals("g_sec", sameName[1].targetGroupId)
        assertTrue(sameName.map { it.identityKey }.distinct().size == 2)

        // Node not in default group maps to its own select group; node outside all select groups yields null target group.
        val loose = CrossProfileSearch.search(catalog, "独立节点", allProfiles = true, currentProfileId = "pA").single()
        assertEquals("g_other", loose.targetGroupId)

        // Search by profile name finds its nodes with profile labels intact.
        val byProfile = CrossProfileSearch.search(catalog, "订阅乙", allProfiles = true, currentProfileId = "pA")
        assertEquals(2, byProfile.size)
        assertTrue(byProfile.all { it.profileId == "pB" })

        // Profile deletion: removed profile simply disappears from results without affecting others.
        val afterDelete = CrossProfileSearch.search(listOf(catalog[0]), "同名节点", allProfiles = true, currentProfileId = "pA")
        assertEquals(1, afterDelete.size)
        assertEquals("pA", afterDelete.single().profileId)
    }

    @Test
    fun defaultProxyViewPrefersKernelSelectedOverSaved() {
        val cfg = config(
            nodes = listOf(node("n1", "节点甲"), node("n2", "节点乙")),
            groups = listOf(group("g_main", listOf("n1", "n2"))),
        )
        val kg = CoreGroup("g_main", GroupType.SELECT, true, "n2", false, emptyList())
        val v1 = DefaultProxyResolver.view(cfg, listOf(kg), mapOf("g_main" to "n1"))
        assertEquals("n2", v1.selectedId)
        assertEquals("节点乙", v1.label)

        // Without kernel groups, falls back to persisted selection.
        val v2 = DefaultProxyResolver.view(cfg, emptyList(), mapOf("g_main" to "n1"))
        assertEquals("n1", v2.selectedId)
        assertEquals("节点甲", v2.label)
    }

    @Test fun manualSelectionCancelsInFlightPrioritySwitch() = runTest {
        val cfg = config(listOf(node("a"), node("b")), listOf(group("g", listOf("a", "b"))))
        val strategies = mutableMapOf(GroupStrategy.keyFor(cfg.id, "g") to
            GroupStrategy(GroupStrategy.MODE_FALLBACK, listOf("b", "a")))
        val (probe, host, coord) = coordinatorHarness(cfg, strategies)
        coord.start()
        coord.notifyStrategyChanged()
        runCurrent()
        assertEquals(2, probe.active)
        strategies.clear()
        coord.notifyStrategyChanged()
        advanceTimeBy(2_000); runCurrent()
        assertTrue(host.applied.isEmpty())
        assertTrue(coord.uiStates.value.isEmpty())
    }

    @Test fun failedCandidateIsNotPromotedOnFirstProbeOrFromOldDelay() {
        val priority = GroupHealthPolicy("g", listOf("a", "b"))
        priority.recordRound(mapOf("a" to null, "b" to 110))
        assertFalse(priority.decide(GroupStrategy(GroupStrategy.MODE_FALLBACK), "b", 0).changed)
        val auto = GroupHealthPolicy("g", listOf("a", "b"))
        auto.recordRound(mapOf("a" to 10, "b" to 210))
        auto.recordRound(mapOf("a" to null, "b" to 210))
        assertFalse(auto.decide(GroupStrategy(GroupStrategy.MODE_AUTO), "b", 0).changed)
    }

    @Test fun overlappingGroupsShareOneProbePerNodePerRound() = runTest {
        val cfg = config(listOf(node("a"), node("b"), node("c")),
            listOf(group("g", listOf("a", "b")), group("h", listOf("b", "c"))))
        val (probe, _, coord) = coordinatorHarness(cfg, cfg.groups.associate {
            GroupStrategy.keyFor(cfg.id, it.id) to GroupStrategy(GroupStrategy.MODE_AUTO)
        })
        coord.start()
        coord.notifySessionChanged()
        advanceTimeBy(1_500); runCurrent()
        assertEquals(listOf("a", "b", "c"), probe.calls.sorted())
        assertEquals(setOf("g", "h"), coord.uiStates.value.keys)
    }

    @Test
    fun smartServiceExclusionAndPreferenceAlsoApplyToDetouredExits() = runTest {
        val cfg = config(listOf(node("a"), node("b"), node("relay")), emptyList(), "relay")
        val smart = CustomGroupDef("cg_exit", "Exit", strategy = CustomGroupStrategy.SMART,
            filter = CustomNodeFilter(excludeKeywords = listOf("relay")), probeServiceId = "github",
            smartPreference = SmartPreference.THROUGHPUT)
        val resolved = CustomGroupResolver.resolve(cfg.id, cfg, listOf(smart), emptyMap())
        val chain = ProxyChainDef("pc_ab", "AB", ChainHop(node = CustomNodeRef(cfg.id, "relay")),
            ChainHop(ChainHopKind.CUSTOM_GROUP, groupId = smart.id))
        val chains = ProxyChainResolver.resolve(cfg.id, cfg, listOf(chain), resolved, emptyMap())
        val host = FakeGroupHost(GroupSelectionCoordinator.GroupSession(1L, cfg.id, ProxyMode.RULE, cfg,
            emptyList(), emptyMap(), resolved, chains))
        val scores = mutableListOf<String>()
        val coord = GroupSelectionCoordinator(backgroundScope, { emptyMap() }, FakeProbeClient(), host,
            clock = { testScheduler.currentTime }, smartScoreWithPref = { member, _, service, pref ->
                scores += "${member.sourceNodeId}:$service:$pref"
                if (member.sourceNodeId == "a") null else 1.0
            })
        coord.start()
        coord.notifySessionChanged()
        advanceTimeBy(2000)
        coord.triggerImmediateCheck()
        advanceTimeBy(2000)
        assertEquals("b", host.kernelSelected[smart.id])
        assertEquals(chains.chains.single().exitNodes.last().outboundTag, host.kernelSelected[chain.id])
        assertEquals(4, scores.count { it == "b:github:throughput" })
        coord.stop()
    }
}
