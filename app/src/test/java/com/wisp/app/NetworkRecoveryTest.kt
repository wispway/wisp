package com.wisp.app

import com.wisp.app.corebridge.CoreConnection
import com.wisp.app.data.AppSettings
import com.wisp.app.service.network.NetworkEnvironment
import com.wisp.app.service.network.NetworkPolicyRules
import com.wisp.app.service.network.NetworkRecoveryCoordinator
import com.wisp.app.service.network.NetworkSnapshot
import com.wisp.app.service.network.NetworkTransport
import com.wisp.app.service.network.RecoveryPhase
import com.wisp.core.compile.ProxyMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
class NetworkRecoveryTest {
    private class FakeEnv(var snap: NetworkSnapshot?) : NetworkEnvironment {
        private val listeners = mutableListOf<() -> Unit>()
        override fun current(): NetworkSnapshot? = snap
        override fun registerCallback(onChange: () -> Unit): () -> Unit {
            listeners.add(onChange)
            return { listeners.remove(onChange) }
        }

        override fun hasFineLocationPermission(): Boolean = snap?.ssid != null

        fun emit(next: NetworkSnapshot?) {
            snap = next
            listeners.toList().forEach { it() }
        }

        fun emitDuplicate() {
            listeners.toList().forEach { it() }
        }
    }

    private class FakeHost(
        var session: NetworkRecoveryCoordinator.ActiveRecoverySession?,
    ) : NetworkRecoveryCoordinator.Host {
        val probes = mutableListOf<Long>()
        val reloads = mutableListOf<Pair<Long, String>>()
        val probeScript = ArrayDeque<Boolean>()
        val reloadScript = ArrayDeque<Boolean>()
        val events = mutableListOf<String>()
        var probeHook: (suspend () -> Boolean)? = null
        var reloadCountWhileDisconnected = 0

        override fun activeSession(): NetworkRecoveryCoordinator.ActiveRecoverySession? = session

        override suspend fun probeProxy(nodeId: String, timeoutMs: Long): Boolean {
            probes += timeoutMs
            probeHook?.let { return it() }
            return if (probeScript.isEmpty()) true else probeScript.removeFirst()
        }

        override suspend fun softReload(epoch: Long, targetScheme: String, reason: String): Boolean {
            if (session == null) {
                reloadCountWhileDisconnected++
                return false
            }
            reloads += (epoch to targetScheme)
            val ok = if (reloadScript.isEmpty()) true else reloadScript.removeFirst()
            if (ok) session = session?.copy(appliedScheme = targetScheme)
            return ok
        }

        override fun recordEvent(message: String, isWarning: Boolean) {
            events += message
        }
    }

    private val wifiOffice = NetworkSnapshot("100@wlan0", NetworkTransport.WIFI, connected = true, validated = true, ssid = "Office")
    private val wifiGuest = NetworkSnapshot("101@wlan0", NetworkTransport.WIFI, connected = true, validated = true, ssid = "Guest")
    private val cellular = NetworkSnapshot("200@rmnet0", NetworkTransport.CELLULAR, connected = true, validated = true, ssid = null)

    private fun session(
        epoch: Long = 7L,
        persisted: String = "original",
        applied: String = persisted,
        mode: ProxyMode = ProxyMode.RULE,
    ) = NetworkRecoveryCoordinator.ActiveRecoverySession(
        epoch = epoch, profileId = "p1", mode = mode, persistedScheme = persisted,
        appliedScheme = applied, activeNodeId = "n_a",
    )

    private fun TestScope.harness(
        initialNet: NetworkSnapshot? = wifiOffice,
        initialSession: NetworkRecoveryCoordinator.ActiveRecoverySession? = session(),
        settings: AppSettings = AppSettings(),
        debounce: Long = 300L,
    ): Triple<FakeEnv, FakeHost, NetworkRecoveryCoordinator> {
        val env = FakeEnv(initialNet)
        val host = FakeHost(initialSession)
        var currentSettings = settings
        val coord = NetworkRecoveryCoordinator(
            scope = backgroundScope,
            env = env,
            settingsProvider = { currentSettings },
            host = host,
            clock = { testScheduler.currentTime },
            debounceMs = debounce,
            probeTimeoutMs = 1_000L,
        )
        coord.start()
        return Triple(env, host, coord)
    }

    private fun advance(ms: Long) {
        // no-op marker; tests use testScheduler directly
    }

    @Test
    fun policyRulesCoverWifiCellularUnknownAndDefaults() {
        val base = AppSettings(
            networkAutoScheme = true,
            wifiSchemeMap = mapOf("Office" to "smart"),
            cellularScheme = "proxy_only",
        )
        assertEquals("smart", NetworkPolicyRules.resolveTargetScheme(wifiOffice, base, "original"))
        assertEquals("original", NetworkPolicyRules.resolveTargetScheme(wifiGuest, base, "original"))
        // Unreadable SSID on Wi-Fi must NOT fall into cellular scheme.
        val unknownSsidWifi = wifiOffice.copy(ssid = null)
        assertEquals("original", NetworkPolicyRules.resolveTargetScheme(unknownSsidWifi, base, "original"))
        assertEquals("proxy_only", NetworkPolicyRules.resolveTargetScheme(cellular, base, "original"))
        assertEquals("original", NetworkPolicyRules.resolveTargetScheme(null, base, "original"))
        assertEquals("original", NetworkPolicyRules.resolveTargetScheme(wifiOffice.copy(connected = false), base, "original"))
        assertEquals("original", NetworkPolicyRules.resolveTargetScheme(wifiOffice, base, "original", manualSchemeHold = true))
        assertEquals("original", NetworkPolicyRules.resolveTargetScheme(wifiOffice, base.copy(networkAutoScheme = false), "original"))

        assertEquals("Home", NetworkPolicyRules.cleanSsid("\"Home\""))
        assertNull(NetworkPolicyRules.cleanSsid("<unknown ssid>"))
        assertNull(NetworkPolicyRules.cleanSsid("\"\""))
        // Hex SSID for UTF-8 "小": E5B08F
        assertEquals("小", NetworkPolicyRules.cleanSsid("0xE5B08F"))
        assertTrue(NetworkPolicyRules.backoffMs(0) < NetworkPolicyRules.backoffMs(1))
        assertEquals(NetworkPolicyRules.backoffMs(3), NetworkPolicyRules.backoffMs(20))
    }

    @Test
    fun successfulProbeCannotConfirmAnotherRouteBeforeCallbacksArrive() = runTest {
        val (env, host, coord) = harness()
        host.probeHook = {
            if (host.probes.size == 1) host.session = session().copy(activeNodeId = "n_b")
            if (host.probes.size == 2) env.snap = null
            true
        }
        coord.onSessionEpochStarted(7L)
        advanceTimeBy(1_000); runCurrent()
        assertEquals(2, host.probes.size)
        assertEquals(RecoveryPhase.WAITING_NETWORK, coord.state.value.phase)
        assertTrue(host.reloads.isEmpty())
    }

    @Test
    fun duplicateCallbacksMergeAndDoNotReload() = runTest {
        val (env, host, coord) = harness()
        coord.onSessionEpochStarted(7L)
        advanceTimeBy(500); runCurrent()
        val initialProbes = host.probes.size
        assertEquals(1, initialProbes)
        assertTrue(host.reloads.isEmpty())

        repeat(6) {
            env.emitDuplicate()
            advanceTimeBy(50)
        }
        runCurrent()
        assertEquals(initialProbes, host.probes.size)
        assertTrue(host.reloads.isEmpty())
    }

    @Test
    fun linkLossWaitsForLinkThenRecoversWithRetriesAndElapsed() = runTest {
        val (env, host, coord) = harness()
        coord.onSessionEpochStarted(7L)
        advanceTimeBy(500); runCurrent()
        assertTrue(host.reloads.isEmpty())

        // Link lost (Wi-Fi disconnect with no fallback internet network)
        env.emit(null)
        advanceTimeBy(2_000); runCurrent()
        assertEquals(RecoveryPhase.WAITING_NETWORK, coord.state.value.phase)
        val probesWhileDown = host.probes.size
        assertTrue(host.reloads.isEmpty())

        // Link back on cellular; proxy needs soft reload (two failed probes then success)
        host.probeScript.addAll(listOf(false, false, true))
        env.emit(cellular)
        advanceTimeBy(10_000); runCurrent()

        assertEquals(1, host.reloads.size)
        assertTrue(probesWhileDown < host.probes.size)
        assertEquals(2, coord.state.value.lastRetries)
        assertNotNull(coord.state.value.lastRecoveryMs)
        assertTrue(coord.state.value.lastRecoveryMs!! > 0L)
        assertEquals(RecoveryPhase.RECOVERED, coord.state.value.phase)
        assertEquals("original", host.session?.persistedScheme)
    }

    @Test
    fun staleProbeFromOldNetworkCannotOverrideNewCycle() = runTest {
        val oldGate = CompletableDeferred<Boolean>()
        val (env, host, coord) = harness()
        var firstCall = true
        host.probeHook = {
            if (firstCall) {
                firstCall = false
                oldGate.await()
            } else true
        }
        coord.onSessionEpochStarted(7L)
        advanceTimeBy(400); runCurrent()
        // Old probe is now suspended inside host.probeProxy on wifiOffice.
        assertEquals(1, host.probes.size)

        // Switch to cellular while old probe is still in flight; new network callback bumps generation & cancels old.
        env.emit(cellular)
        advanceTimeBy(400); runCurrent()
        // New cycle completes (probeHook second call returns true).
        assertEquals(RecoveryPhase.RECOVERED, coord.state.value.phase)
        val lastMsAfterNew = coord.state.value.lastRecoveryMs
        val eventCount = host.events.size

        // Late result from old network arrives even though generation cancelled it.
        oldGate.complete(false)
        advanceTimeBy(2_000); runCurrent()
        assertEquals(lastMsAfterNew, coord.state.value.lastRecoveryMs)
        assertEquals(eventCount, host.events.size)
        assertTrue(coord.state.value.networkLabel!!.startsWith("蜂窝网络"))
    }

    @Test
    fun manualDisconnectDuringRecoveryStopsEverythingAndNeverRestarts() = runTest {
        val (env, host, coord) = harness()
        host.probeScript.addAll(listOf(false, false, false, false, false))
        coord.onSessionEpochStarted(7L)
        coord.recoverNow()
        advanceTimeBy(1_200); runCurrent()
        assertTrue(coord.state.value.phase != RecoveryPhase.IDLE)

        // Manual disconnect (same hook RunController.disconnect() calls).
        host.session = null
        coord.onSessionCancelled()
        val probesAtStop = host.probes.size
        val reloadsAtStop = host.reloads.size
        advanceTimeBy(60_000); runCurrent()

        assertEquals(probesAtStop, host.probes.size)
        assertEquals(reloadsAtStop, host.reloads.size)
        assertEquals(0, host.reloadCountWhileDisconnected)
        assertEquals(RecoveryPhase.IDLE, coord.state.value.phase)
        assertNull(coord.state.value.appliedOverrideScheme)

        // Even later network switches must NOT reconnect or reload from DISCONNECTED.
        env.emit(cellular)
        advanceTimeBy(10_000); runCurrent()
        assertEquals(probesAtStop, host.probes.size)
        assertNull(host.session)
    }

    @Test
    fun revokeServiceLostAndDirectAllCancelRecovery() = runTest {
        // Revoke / service lost
        for (mode in listOf(ProxyMode.RULE, ProxyMode.DIRECT)) {
            val (env, host, coord) = harness(
                initialSession = session(mode = mode),
            )
            host.probeScript.addAll(listOf(false, false, false, false))
            coord.onSessionEpochStarted(7L)
            advanceTimeBy(600); runCurrent()
            host.session = null
            coord.onSessionCancelled()
            val probes = host.probes.size
            advanceTimeBy(30_000); runCurrent()
            assertEquals(probes, host.probes.size)
            assertTrue(host.reloads.isEmpty())
        }
        // Switching mode to DIRECT while active also disconnects session in RunController (host returns null).
        val (env, host, coord) = harness()
        host.probeScript.addAll(listOf(false, false, false))
        coord.onSessionEpochStarted(7L)
        advanceTimeBy(400); runCurrent()
        host.session = host.session?.copy(mode = ProxyMode.DIRECT)
        env.emit(cellular)
        advanceTimeBy(10_000); runCurrent()
        // DIRECT session in host: activeSession is still non-null in this fake unless null — RunController returns null for DIRECT.
        assertTrue(host.reloads.isEmpty())
    }

    @Test
    fun autoSchemeOverridesAtRuntimeAndRestoresOnLeavingNetwork() = runTest {
        val settings = AppSettings(
            networkAutoScheme = true,
            wifiSchemeMap = mapOf("Office" to "smart"),
            cellularScheme = "proxy_only",
        )
        val (env, host, coord) = harness(settings = settings)
        coord.onSessionEpochStarted(7L)
        advanceTimeBy(3_000); runCurrent()

        // On Office Wi-Fi: runtime override applied, persisted untouched.
        assertEquals("smart", host.session?.appliedScheme)
        assertEquals("original", host.session?.persistedScheme)
        assertEquals("smart", coord.state.value.appliedOverrideScheme)

        // Move to unmatched Wi-Fi: restore persisted user scheme.
        env.emit(wifiGuest)
        advanceTimeBy(3_000); runCurrent()
        assertEquals("original", host.session?.appliedScheme)
        assertNull(coord.state.value.appliedOverrideScheme)
        assertEquals("original", host.session?.persistedScheme)

        // Move to cellular: cellular scheme applies at runtime.
        env.emit(cellular)
        advanceTimeBy(3_000); runCurrent()
        assertEquals("proxy_only", host.session?.appliedScheme)
        assertEquals("original", host.session?.persistedScheme)

        // Back to Wi-Fi with unreadable SSID (permission denied simulation): falls back to persisted, NOT cellular.
        env.emit(cellular.copy(transport = NetworkTransport.WIFI, ssid = null, networkId = "300@wlan0"))
        advanceTimeBy(3_000); runCurrent()
        assertEquals("original", host.session?.appliedScheme)
        assertEquals("proxy_only", settings.cellularScheme)
    }

    @Test
    fun manualSchemeChoiceYieldsUntilNetworkChanges() = runTest {
        val settings = AppSettings(networkAutoScheme = true, wifiSchemeMap = mapOf("Office" to "smart"))
        val (env, host, coord) = harness(settings = settings)
        coord.onSessionEpochStarted(7L)
        advanceTimeBy(3_000); runCurrent()
        assertEquals("smart", host.session?.appliedScheme)

        // User explicitly selects proxy_only on home (persisted + applied updated by setScheme).
        host.session = host.session?.copy(persistedScheme = "proxy_only", appliedScheme = "proxy_only")
        coord.onManualSchemeSelected()
        advanceTimeBy(2_000); runCurrent()
        assertEquals("proxy_only", host.session?.appliedScheme)

        // Duplicate callback must not snap back to smart.
        env.emitDuplicate()
        advanceTimeBy(2_000); runCurrent()
        assertEquals("proxy_only", host.session?.appliedScheme)

        // Network changes to Guest Wi-Fi (no specific rule) -> hold cleared, follows persisted user choice.
        env.emit(wifiGuest)
        advanceTimeBy(3_000); runCurrent()
        assertEquals("proxy_only", host.session?.appliedScheme)
    }

    @Test
    fun modeSwitchDivergenceReappliesOverrideAndClearsStaleBadgeOutsideRule() = runTest {
        val settings = AppSettings(networkAutoScheme = true, wifiSchemeMap = mapOf("Office" to "smart"))
        val (_, host, coord) = harness(settings = settings)
        coord.onSessionEpochStarted(7L)
        advanceTimeBy(3_000); runCurrent()
        assertEquals("smart", host.session?.appliedScheme)
        assertEquals("smart", coord.state.value.appliedOverrideScheme)

        // Switching RULE -> GLOBAL reloads kernel and must clear the auto override badge.
        host.session = session(mode = ProxyMode.GLOBAL, applied = "smart")
        coord.notifySettingsChanged()
        advanceTimeBy(3_000); runCurrent()
        assertNull(coord.state.value.appliedOverrideScheme)

        // Switching GLOBAL -> RULE reloads persisted scheme ("original"); coordinator re-applies Wi-Fi override.
        host.session = session(mode = ProxyMode.RULE, applied = "original")
        coord.notifySettingsChanged()
        advanceTimeBy(3_000); runCurrent()
        assertEquals("smart", host.session?.appliedScheme)
        assertEquals("smart", coord.state.value.appliedOverrideScheme)
        assertEquals("original", host.session?.persistedScheme)
    }

    @Test fun retryDoesNotUndoUsersManualSchemeOnSameWifi() = runTest {
        val (_, host, coord) = harness(settings = AppSettings(networkAutoScheme = true, wifiSchemeMap = mapOf("Office" to "smart")))
        coord.onSessionEpochStarted(7)
        advanceTimeBy(1_000); runCurrent()
        host.session = session(persisted = "proxy_only")
        coord.onManualSchemeSelected()
        advanceTimeBy(1_000); runCurrent()
        coord.recoverNow()
        advanceTimeBy(1_000); runCurrent()
        assertEquals("proxy_only", host.session?.appliedScheme)
    }

    @Test fun sameEpochProfileSwitchDoesNotInheritAutoBadgeOrHealth() = runTest {
        val (_, host, coord) = harness()
        coord.onSessionEpochStarted(7)
        advanceTimeBy(1_000); runCurrent()
        host.session = session().copy(profileId = "other", activeNodeId = "node_b")
        coord.onSessionEpochStarted(7)
        advanceTimeBy(1_000); runCurrent()
        assertEquals(2, host.probes.size)
    }

    @Test fun passiveFailureDoesNotInterruptWorkingTrafficButExplicitRetryCanRepair() = runTest {
        val (env, host, coord) = harness()
        host.probeHook = { false }
        coord.onSessionEpochStarted(7L)
        advanceTimeBy(60_000); runCurrent()
        assertTrue(host.reloads.isEmpty())
        assertEquals(RecoveryPhase.UNCONFIRMED, coord.state.value.phase)
        assertFalse(coord.state.value.showInline)
        env.emitDuplicate()
        advanceTimeBy(1_000); runCurrent()
        assertEquals(2, host.probes.size)
        coord.recoverNow()
        advanceTimeBy(60_000); runCurrent()
        assertEquals(NetworkPolicyRules.MAX_ROUNDS + 2, host.probes.size)
        assertTrue(host.reloads.size in 1..NetworkPolicyRules.MAX_RELOADS_PER_CYCLE)
        assertEquals(RecoveryPhase.FAILED, coord.state.value.phase)
        assertTrue(coord.state.value.showInline)
        host.probeHook = { true }
        host.session = session().copy(activeNodeId = "n_b")
        coord.onGroupsChanged()
        assertFalse(coord.state.value.showInline)
        advanceTimeBy(1_000); runCurrent()
        assertEquals(RecoveryPhase.IDLE, coord.state.value.phase)
    }

    @Test fun nodeSwitchCancelsPreviousOutboundRecovery() = runTest {
        val (_, host, coord) = harness()
        coord.onSessionEpochStarted(7L)
        advanceTimeBy(500); runCurrent()
        host.probeHook = { false }
        coord.recoverNow()
        advanceTimeBy(400); runCurrent()
        assertEquals(RecoveryPhase.BACKOFF, coord.state.value.phase)
        host.session = session().copy(activeNodeId = "n_b")
        host.probeHook = { true }
        coord.onGroupsChanged()
        advanceTimeBy(30_000); runCurrent()
        assertTrue(host.reloads.isEmpty())
        assertEquals(3, host.probes.size)
        assertEquals(RecoveryPhase.IDLE, coord.state.value.phase)
    }

    private fun reply(at: Long) = CoreConnection(
        id = "c", inbound = "tun-in", inboundType = "tun", network = "tcp", protocol = "http",
        source = "", destination = "", domain = "", rule = "", outbound = "selector", outboundType = "selector",
        chain = listOf("selector", "n_a"), upload = 100, download = 1, createdAtMs = at,
    )

    @Test fun coldStartGetsOneSilentRetryWithoutRebuildingVpn() = runTest {
        val (_, host, coord) = harness()
        host.probeScript.addAll(listOf(false, true))
        coord.onSessionEpochStarted(7)
        advanceTimeBy(500); runCurrent()
        assertEquals(RecoveryPhase.CONFIRMING, coord.state.value.phase)
        advanceTimeBy(5_000); runCurrent()
        assertEquals(RecoveryPhase.IDLE, coord.state.value.phase)
        assertEquals(2, host.probes.size)
        assertTrue(host.reloads.isEmpty())
    }

    @Test fun firstReplyDuringDebounceStillCountsAfterProbeStarts() = runTest {
        val (_, host, coord) = harness()
        host.probeHook = { false }
        coord.onSessionEpochStarted(7)
        advanceTimeBy(500); runCurrent()
        coord.onConnections(listOf(reply(80).copy(closedAtMs = 110)))
        advanceTimeBy(4_000); runCurrent()
        assertEquals(RecoveryPhase.IDLE, coord.state.value.phase)
        assertEquals(1, host.probes.size)
    }

    @Test fun onlyFreshTunReplyThroughSelectedNodeCorrectsInconclusiveProbe() = runTest {
        val (env, host, coord) = harness()
        advanceTimeBy(1_000)
        host.probeHook = { false }
        coord.onSessionEpochStarted(7)
        advanceTimeBy(4_000); runCurrent()
        val fresh = reply(testScheduler.currentTime)
        coord.onConnections(listOf(reply(1), fresh.copy(download = 0), fresh.copy(inbound = "probe"),
            fresh.copy(chain = emptyList(), outbound = "direct"), fresh.copy(chain = listOf("n_b"))))
        runCurrent()
        assertEquals(RecoveryPhase.UNCONFIRMED, coord.state.value.phase)
        coord.onConnections(listOf(fresh.copy(closedAtMs = testScheduler.currentTime)))
        runCurrent()
        assertEquals(RecoveryPhase.IDLE, coord.state.value.phase)
        env.emitDuplicate()
        advanceTimeBy(1_000); runCurrent()
        assertEquals(2, host.probes.size)
        assertTrue(host.reloads.isEmpty())
    }

    @Test fun recentSnapshotCannotCarryProofAcrossNetworkChangeAndLiveTrafficStopsReloads() = runTest {
        val (env, host, coord) = harness()
        host.probeHook = { false }
        coord.onSessionEpochStarted(7)
        advanceTimeBy(4_000); runCurrent()
        coord.onConnections(listOf(reply(3_000)))
        env.emit(cellular)
        advanceTimeBy(400); runCurrent()
        coord.onConnections(listOf(reply(3_000)))
        runCurrent()
        assertEquals(RecoveryPhase.BACKOFF, coord.state.value.phase)
        coord.onConnections(listOf(reply(testScheduler.currentTime).copy(chain = emptyList(), outbound = "n_a")))
        advanceTimeBy(60_000); runCurrent()
        assertTrue(host.reloads.isEmpty())
        assertEquals(RecoveryPhase.IDLE, coord.state.value.phase)
    }
}
