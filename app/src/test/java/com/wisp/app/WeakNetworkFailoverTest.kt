package com.wisp.app

import com.wisp.app.corebridge.CoreGroup
import com.wisp.app.corebridge.CoreGroupItem
import com.wisp.app.data.AppSettings
import com.wisp.app.data.GroupStrategy
import com.wisp.app.data.GroupStrategyCodec
import com.wisp.app.data.ResolvedScenePlan
import com.wisp.app.service.health.NodeFailoverGuard
import com.wisp.app.service.network.NetworkEnvironment
import com.wisp.app.service.network.NetworkPolicyRules
import com.wisp.app.service.network.NetworkRecoveryCoordinator
import com.wisp.app.service.network.NetworkRecoveryCoordinator.ActiveRecoverySession
import com.wisp.app.service.network.NetworkSnapshot
import com.wisp.app.service.network.NetworkTransport
import com.wisp.app.service.network.RecoveryPhase
import com.wisp.app.service.network.SessionRouting
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.Reserved
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.Scheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WeakNetworkFailoverTest {
    private val route = SessionRouting(
        mapOf("leaf" to "a"), ResolvedScenePlan(null, null, Scheme.ORIGINAL, ProxyMode.RULE), null,
    )

    @Test fun manualSurvivesStorageAndOnlyInheritanceFollowsTheGlobalSwitch() {
        val key = GroupStrategy.keyFor("p", "leaf")
        val other = GroupStrategy.keyFor("other", "leaf")
        val fallback = GroupStrategy(GroupStrategy.MODE_FALLBACK, listOf("b", "a"))
        val manual = GroupStrategy.manual()
        val initial = mapOf(key to manual, other to fallback)
        val restored = GroupStrategyCodec.decode(GroupStrategyCodec.encode(initial))
        assertEquals(initial, restored)
        assertFalse(route.allowsAutoFailover("leaf", restored[key], true))
        assertFalse(route.allowsAutoFailover("leaf", fallback, true))
        assertFalse(route.allowsAutoFailover("leaf", GroupStrategy(GroupStrategy.MODE_AUTO), true))

        val inherit = GroupStrategy()
        assertFalse(inherit.isAutoManaged)
        assertTrue(GroupStrategy.labelShort(inherit.mode) != GroupStrategy.labelShort(manual.mode))
        val cleared = GroupStrategyCodec.decode(GroupStrategyCodec.encode(restored + (key to inherit)))
        assertEquals(mapOf(other to fallback), cleared)
        assertNull(GroupStrategyCodec.encode(mapOf(key to inherit)))
        assertTrue(route.allowsAutoFailover("leaf", cleared[key], true))
        assertTrue(route.allowsAutoFailover("leaf", inherit, true))
        assertFalse(route.allowsAutoFailover("leaf", cleared[key], false))
    }

    @Test fun sceneAndManualOverridesStayPinnedAndAReselectionInvalidatesAnOldProbe() {
        val scene = route.copy(plan = route.plan.copy(sceneId = "s", selectionPath = mapOf("leaf" to "a")))
        assertFalse(scene.allowsAutoFailover("leaf", null, true))
        val manual = scene.select("other", "b", manual = true)
        assertFalse(manual.allowsAutoFailover("other", null, true))
        assertFalse(route.withMode(ProxyMode.DIRECT).allowsAutoFailover("leaf", null, true))
        val reselected = route.select("leaf", "a", manual = true)
        assertEquals(route, reselected)
        assertNotSame(route.selectionToken, reselected.selectionToken)
    }

    private val config = WispConfig(
        id = "p", defaultProxy = "root", nodes = listOf(Node(id = "a"), Node(id = "b")),
        groups = listOf(
            Group("root", "Root", GroupType.SELECT, listOf("leaf", "a")),
            Group("leaf", "Leaf", GroupType.SELECT, listOf("a", Targets.DIRECT, Targets.REJECT, "b", "b")),
        ),
    )
    private val root = CoreGroup("root", "selector", true, "leaf", true, emptyList())
    private val leaf = CoreGroup("leaf", "selector", true, "a", true, emptyList())

    @Test fun requireLiveFailedSelectorAndConfirmationOnTheSamePath() = runTest {
        val guard = NodeFailoverGuard()
        fun candidate(groups: List<CoreGroup>, cfg: WispConfig = config) =
            guard.findCandidateGroup(cfg, groups, route.selections, "a")

        val groups = listOf(root, leaf)
        val expected = checkNotNull(candidate(groups))
        assertEquals(listOf("b"), expected.backupNodeIds)
        assertNull(candidate(emptyList())) // transient kernel reset, even when a saved pick exists
        assertNull(candidate(listOf(root, leaf.copy(selected = "b"))))
        assertNull(candidate(listOf(root, leaf.copy(selected = Reserved.DIRECT_OUTBOUND))))
        assertNull(candidate(listOf(root, leaf.copy(selectable = false))))
        assertNull(candidate(listOf(root, leaf.copy(items = listOf(CoreGroupItem("a", "ss", 0, 0))))))
        assertNull(guard.findCandidateGroup(config, groups, mapOf("leaf" to "b"), "a"))
        assertNull(candidate(groups, config.copy(nodes = listOf(Node(id = "a"), Node(id = Reserved.DIRECT_OUTBOUND)))))
        val noBackup = config.groups.last().copy(members = listOf("a", Targets.DIRECT, Targets.REJECT))
        assertNull(candidate(groups, config.copy(groups = listOf(config.groups.first(), noBackup))))

        val decision = checkNotNull(guard.evaluate(1L, expected, config, emptyMap()) { 20 })
        val confirmedLeaf = leaf.copy(selected = "b")
        // The leaf switched, but an ancestor now selects a different path to the same failed node.
        val changed = root.copy(selected = "a")
        assertNull(candidate(listOf(changed, leaf)))
        assertFalse(guard.confirmSwitch(1L, expected, decision, listOf(changed, confirmedLeaf)))
        assertFalse(guard.isInCooldown(1L))
        assertTrue(guard.confirmSwitch(1L, expected, decision, listOf(root, confirmedLeaf)))
    }

    @Test fun failedAndCancelledProbesNeverProduceASwitchOrSpendCooldown() = runTest {
        val guard = NodeFailoverGuard()
        val candidate = checkNotNull(guard.findCandidateGroup(config, listOf(root, leaf), route.selections, "a"))
        assertNull(guard.evaluate(1L, candidate, config, emptyMap()) { null })
        val pending = CompletableDeferred<Int>()
        val job = launch {
            guard.evaluate(1L, candidate, config, emptyMap()) {
                // Even a non-cooperative probe returning a latency after cancellation must be discarded.
                runCatching { pending.await() }.getOrDefault(10)
            }
            error("cancelled probe returned a decision")
        }
        runCurrent()
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
        assertFalse(guard.isInCooldown(1L))
        assertEquals("b", guard.evaluate(1L, candidate, config, emptyMap()) { 25 }?.targetNodeId)
    }

    private class Recovery(scope: TestScope, enabled: Boolean = true) : NetworkEnvironment, NetworkRecoveryCoordinator.Host {
        val wifi = NetworkSnapshot("wifi", NetworkTransport.WIFI, connected = true, validated = true)
        var network: NetworkSnapshot? = wifi
        private var callback: () -> Unit = {}
        override fun current() = network
        override fun hasFineLocationPermission() = false
        override fun registerCallback(onChange: () -> Unit): () -> Unit {
            callback = onChange
            return { callback = {} }
        }
        fun emit(next: NetworkSnapshot?) {
            network = next
            callback()
        }

        var live = ActiveRecoverySession(7L, "p", ProxyMode.RULE, Scheme.ORIGINAL, Scheme.ORIGINAL, "a")
        val probes = mutableListOf<String>()
        val ack = CompletableDeferred<Boolean>()
        var reloads = 0
        var hints = 0
        var checkNetwork: (() -> Boolean)? = null
        var finished = false
        override fun activeSession() = live
        override suspend fun probeProxy(nodeId: String, timeoutMs: Long): Boolean {
            probes += nodeId
            return nodeId == "b"
        }
        override fun onActiveNodeProbingFailed(epoch: Long, nodeId: String) { hints++ }
        override suspend fun tryAutoFailover(session: ActiveRecoverySession, networkCurrent: () -> Boolean): Boolean {
            checkNetwork = networkCurrent
            return try {
                if (!ack.await()) return false
                live = session.copy(activeNodeId = "b")
                true
            } finally {
                finished = true
            }
        }
        override suspend fun softReload(epoch: Long, targetScheme: String, reason: String): Boolean {
            reloads++
            return true
        }
        override fun recordEvent(message: String, isWarning: Boolean) = Unit
        val coordinator = NetworkRecoveryCoordinator(
            scope.backgroundScope, this, { AppSettings(autoFailover = enabled) }, this,
            clock = { scope.testScheduler.currentTime }, debounceMs = 10L,
        ).also {
            it.start()
            it.onSessionEpochStarted(live.epoch)
        }
    }

    @Test fun sameNetworkAfterBriefLossInvalidatesTheOriginalGenerationAndCancelsBackup() = runTest {
        val host = Recovery(this)
        advanceTimeBy(1_300); runCurrent()
        val valid = checkNotNull(host.checkNetwork)
        assertTrue(valid())
        host.network = host.wifi.copy(captivePortal = true) // ahead of the Android callback
        assertFalse(valid())
        host.emit(null)
        host.emit(host.wifi)
        runCurrent()
        assertFalse(valid())
        assertTrue(host.finished)
        assertEquals("a", host.live.activeNodeId)
        assertEquals(0, host.reloads)
    }

    @Test fun freshTrafficDuringBackupCancelsTheAttemptInsteadOfPublishingFailure() = runTest {
        val host = Recovery(this)
        advanceTimeBy(1_300); runCurrent()
        host.coordinator.onProxyTrafficConfirmed("a")
        runCurrent()
        assertTrue(host.finished)
        assertFalse(checkNotNull(host.checkNetwork).invoke())
        assertEquals(RecoveryPhase.IDLE, host.coordinator.state.value.phase)
        assertEquals(0, host.reloads)
    }

    @Test fun userPickDuringBackupCancelsTheOldAttemptAndVerifiesTheNewNode() = runTest {
        val host = Recovery(this)
        advanceTimeBy(1_300); runCurrent()
        val valid = checkNotNull(host.checkNetwork)
        host.live = host.live.copy(activeNodeId = "b", selectionToken = Any())
        host.coordinator.onGroupsChanged()
        advanceTimeBy(100); runCurrent()
        assertTrue(host.finished)
        assertFalse(valid())
        assertEquals(listOf("a", "a", "b"), host.probes)
        assertEquals(RecoveryPhase.IDLE, host.coordinator.state.value.phase)
        assertEquals(0, host.reloads)
    }

    @Test fun replacingTheProfileEvenAtTheSameEpochCancelsOldProbes() = runTest {
        val host = Recovery(this)
        advanceTimeBy(1_300); runCurrent()
        val valid = checkNotNull(host.checkNetwork)
        host.live = host.live.copy(profileId = "other")
        host.coordinator.onSessionEpochStarted(host.live.epoch)
        runCurrent()
        assertTrue(host.finished)
        assertFalse(valid())
        assertEquals(0, host.reloads)
    }

    @Test fun reselectingBetweenFailuresRequiresTwoFreshFailuresAndGlobalOffLeavesManagedHints() = runTest {
        val host = Recovery(this, enabled = false)
        advanceTimeBy(50); runCurrent()
        host.live = host.live.copy(selectionToken = Any())
        advanceTimeBy(NetworkPolicyRules.PASSIVE_RETRY_DELAY_MS); runCurrent()
        assertEquals(0, host.hints)
        advanceTimeBy(NetworkPolicyRules.PASSIVE_RETRY_DELAY_MS); runCurrent()
        assertEquals(1, host.hints)
        assertNull(host.checkNetwork)
        assertEquals(RecoveryPhase.UNCONFIRMED, host.coordinator.state.value.phase)
    }

    @Test fun repairWaitsForFailoverAndDoesNotReloadOverTheNewNode() = runTest {
        val host = Recovery(this)
        host.coordinator.recoverNow()
        advanceTimeBy(1_300); runCurrent()
        assertEquals(listOf("a", "a"), host.probes)
        assertEquals(0, host.reloads)
        host.ack.complete(true)
        advanceTimeBy(100); runCurrent()
        assertEquals(listOf("a", "a", "b"), host.probes)
        assertEquals(0, host.reloads)
        assertEquals(RecoveryPhase.IDLE, host.coordinator.state.value.phase)
    }
}
