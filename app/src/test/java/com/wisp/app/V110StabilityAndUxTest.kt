package com.wisp.app

import com.wisp.app.corebridge.CoreGroup
import com.wisp.app.corebridge.InterfaceReports
import com.wisp.app.data.AppSettings
import com.wisp.app.data.DiagnosisActionKind
import com.wisp.app.data.DiagnosisContext
import com.wisp.app.data.DiagnosisKind
import com.wisp.app.data.DiagnosticsIo
import com.wisp.app.data.DiagnosticsProxy
import com.wisp.app.data.DiagnosticsRunner
import com.wisp.app.data.DnsResult
import com.wisp.app.data.GroupStrategy
import com.wisp.app.data.LocalNetworkState
import com.wisp.app.data.NodeProbeClient
import com.wisp.app.data.ProbeHttpResponse
import com.wisp.app.data.ProbeOutcome
import com.wisp.app.data.TestTarget
import com.wisp.app.feature.connections.translateRuleReason
import com.wisp.app.service.ConnectionUi
import com.wisp.app.service.network.NetworkEnvironment
import com.wisp.app.service.network.NetworkPolicyRules
import com.wisp.app.service.network.NetworkRecoveryCoordinator
import com.wisp.app.service.network.NetworkSnapshot
import com.wisp.app.service.network.NetworkTransport
import com.wisp.app.service.network.RecoveryPhase
import com.wisp.app.service.selection.GroupSelectionCoordinator
import com.wisp.core.compile.Compiler
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.WispConfig
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.1.0 adversarial fault-injection & UX regression suite:
 * exercises background traffic proof, captive portals, reload cooldowns, Doze/screen-off throttling,
 * recovery <-> failover coordination, layered root-cause diagnosis, and humanized rule translation.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class V110StabilityAndUxTest {

    // ------------------------------------------------------------------ Helpers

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
    }

    private class InstrumentedRecoveryHost(
        var session: NetworkRecoveryCoordinator.ActiveRecoverySession?,
    ) : NetworkRecoveryCoordinator.Host {
        val probeCalls = mutableListOf<String>()
        val reloadTimes = mutableListOf<Long>()
        val trafficWatchHistory = mutableListOf<Pair<String?, Long>>()
        val linkAvailabilityHistory = mutableListOf<Boolean>()
        val failoverHints = mutableListOf<Pair<Long, String>>()
        var probeResult: suspend (String) -> Boolean = { true }
        var clock: () -> Long = { 0L }

        override fun activeSession(): NetworkRecoveryCoordinator.ActiveRecoverySession? = session
        override suspend fun probeProxy(nodeId: String, timeoutMs: Long): Boolean {
            probeCalls += nodeId
            return probeResult(nodeId)
        }
        override suspend fun softReload(epoch: Long, targetScheme: String, reason: String): Boolean {
            reloadTimes += clock()
            session = session?.copy(appliedScheme = targetScheme)
            return true
        }
        override fun recordEvent(message: String, isWarning: Boolean) = Unit
        override fun setTrafficProofWatch(nodeId: String?, sinceMs: Long) {
            trafficWatchHistory += (nodeId to sinceMs)
        }
        override fun onNetworkAvailabilityChanged(available: Boolean) {
            linkAvailabilityHistory += available
        }
        override fun onActiveNodeProbingFailed(epoch: Long, nodeId: String) {
            failoverHints += (epoch to nodeId)
        }
    }

    private val wifi = NetworkSnapshot("1@wlan0", NetworkTransport.WIFI, connected = true, validated = true, ssid = "Home")
    private val wifiPortal = NetworkSnapshot("2@wlan0", NetworkTransport.WIFI, connected = true, validated = false, ssid = "Hotel", captivePortal = true)
    private val cellular = NetworkSnapshot("3@rmnet0", NetworkTransport.CELLULAR, connected = true, validated = true)

    private fun recoverySession(nodeId: String = "n_a") =
        NetworkRecoveryCoordinator.ActiveRecoverySession(
            epoch = 10L,
            profileId = "p1",
            mode = ProxyMode.RULE,
            persistedScheme = "smart",
            appliedScheme = "smart",
            activeNodeId = nodeId,
        )

    private fun TestScope.recoveryHarness(
        initial: NetworkSnapshot? = wifi,
        nodeId: String = "n_a",
    ): Triple<FakeEnv, InstrumentedRecoveryHost, NetworkRecoveryCoordinator> {
        val env = FakeEnv(initial)
        val host = InstrumentedRecoveryHost(recoverySession(nodeId)).apply {
            clock = { testScheduler.currentTime }
        }
        val coord = NetworkRecoveryCoordinator(
            scope = backgroundScope,
            env = env,
            settingsProvider = { AppSettings() },
            host = host,
            clock = { testScheduler.currentTime },
            debounceMs = 650L,
            probeTimeoutMs = 1_000L,
        )
        coord.start()
        return Triple(env, host, coord)
    }

    // ------------------------------------------------------------------ 1. Background Traffic Proof

    @Test fun sameInterfaceIsReportedAfterLossAndAfterNetworkReplacement() {
        val indexes = mutableListOf<Int>()
        val reports = InterfaceReports { _, index, _, _ -> indexes += index }
        fun wifi(handle: Long) = reports.update(handle, "wlan0", 7, false, false)
        wifi(1); wifi(1)
        reports.lost(); reports.lost()
        wifi(1); wifi(2)
        assertEquals(listOf(7, -1, 7, 7), indexes)
    }

    @Test fun briefDisconnectBackToSameLinkInvalidatesOldConfirmation() = runTest {
        val (env, host, coord) = recoveryHarness()
        coord.onSessionEpochStarted(10L)
        advanceTimeBy(1_000); runCurrent()
        assertEquals(1, host.probeCalls.size)
        env.emit(null)
        assertEquals(false, host.linkAvailabilityHistory.last())
        env.emit(wifi)
        advanceTimeBy(1_000); runCurrent()
        assertEquals(2, host.probeCalls.size)
        assertEquals(true, host.linkAvailabilityHistory.last())
        assertTrue(host.reloadTimes.isEmpty())
    }

    @Test fun delayedPlatformSnapshotStillAllowsNewTrafficToConfirm() = runTest {
        val (env, host, coord) = recoveryHarness()
        coord.onSessionEpochStarted(10L)
        advanceTimeBy(1_000); runCurrent()
        env.emit(wifi)
        env.snap = null // Android's onLost arrived before the link disappeared from allNetworks.
        advanceTimeBy(1_000); runCurrent()
        assertEquals(RecoveryPhase.WAITING_NETWORK, coord.state.value.phase)
        host.probeResult = { false }
        env.emit(null)
        env.snap = cellular
        advanceTimeBy(900); runCurrent()
        coord.onProxyTrafficConfirmed("n_a")
        runCurrent()
        assertEquals(RecoveryPhase.IDLE, coord.state.value.phase)
        assertTrue(host.reloadTimes.isEmpty())
    }

    @Test fun briefDisconnectRearmsBackgroundWatchWhenNodeWasUnconfirmed() = runTest {
        val (env, host, coord) = recoveryHarness()
        host.probeResult = { false }
        coord.onSessionEpochStarted(10L)
        advanceTimeBy(4_000); runCurrent()
        val firstWatch = host.trafficWatchHistory.last()
        val staleResult = checkNotNull(coord.pendingDiagnosisConfirmation("n_a"))
        env.emit(null)
        env.emit(wifi)
        advanceTimeBy(4_000); runCurrent()
        assertTrue(host.trafficWatchHistory.last().second > firstWatch.second)
        staleResult()
        runCurrent()
        assertEquals(RecoveryPhase.UNCONFIRMED, coord.state.value.phase)
        assertNull(coord.pendingDiagnosisConfirmation("n_other"))
        checkNotNull(coord.pendingDiagnosisConfirmation("n_a"))()
        runCurrent()
        assertEquals(RecoveryPhase.IDLE, coord.state.value.phase)
        assertTrue(host.reloadTimes.isEmpty())
    }

    @Test
    fun backgroundTrafficProofResolvesUnconfirmedWithoutForegroundUi() = runTest {
        val (_, host, coord) = recoveryHarness()
        host.probeResult = { false }
        coord.onSessionEpochStarted(10L)
        advanceTimeBy(5_000); runCurrent()
        assertEquals(RecoveryPhase.UNCONFIRMED, coord.state.value.phase)
        // Background traffic watcher was armed for the active node.
        assertEquals("n_a", host.trafficWatchHistory.last().first)

        // Confirmation for an unrelated node must be ignored.
        coord.onProxyTrafficConfirmed("n_other")
        runCurrent()
        assertEquals(RecoveryPhase.UNCONFIRMED, coord.state.value.phase)

        // Real proxy downlink byte confirmed in background resolves state cleanly and disarms watch.
        coord.onProxyTrafficConfirmed("n_a")
        runCurrent()
        assertEquals(RecoveryPhase.IDLE, coord.state.value.phase)
        assertNull(host.trafficWatchHistory.last().first)
    }

    // ------------------------------------------------------------------ 2. Captive Portal

    @Test
    fun captivePortalWifiWaitsWithoutProbingOrReloadThrashing() = runTest {
        val (env, host, coord) = recoveryHarness(initial = wifiPortal)
        coord.onSessionEpochStarted(10L)
        advanceTimeBy(5_000); runCurrent()

        assertEquals(RecoveryPhase.WAITING_NETWORK, coord.state.value.phase)
        assertTrue(coord.state.value.statusText?.contains("认证") == true)
        assertTrue(host.probeCalls.isEmpty())
        assertTrue(host.reloadTimes.isEmpty())
        assertEquals(listOf(false), host.linkAvailabilityHistory)

        // Once user completes captive-portal sign-in (captivePortal flips false), recovery proceeds cleanly.
        env.emit(wifiPortal.copy(captivePortal = false, validated = true))
        advanceTimeBy(3_000); runCurrent()
        assertEquals(RecoveryPhase.RECOVERED, coord.state.value.phase)
        assertEquals(listOf(false, true), host.linkAvailabilityHistory)
    }

    // ------------------------------------------------------------------ 3. Reload Cooldown & Cap

    @Test
    fun flakyLinkRespectsReloadCooldownAndMaxReloadCap() = runTest {
        val (env, host, coord) = recoveryHarness(initial = wifi)
        coord.onSessionEpochStarted(10L)
        advanceTimeBy(2_000); runCurrent()
        assertEquals(RecoveryPhase.IDLE, coord.state.value.phase)

        // Switch to cellular where proxy fails repeatedly.
        host.probeResult = { false }
        env.emit(cellular)
        advanceTimeBy(90_000); runCurrent()

        assertEquals(RecoveryPhase.FAILED, coord.state.value.phase)
        assertTrue("reloads must be capped", host.reloadTimes.size in 1..NetworkPolicyRules.MAX_RELOADS_PER_CYCLE)
        if (host.reloadTimes.size >= 2) {
            val gap = host.reloadTimes[1] - host.reloadTimes[0]
            assertTrue("reloads must respect cooldown (gap=$gap)", gap >= NetworkPolicyRules.MIN_RELOAD_INTERVAL_MS)
        }
        // Failover hint was emitted once active node failed on a healthy physical link.
        assertTrue(host.failoverHints.contains(10L to "n_a"))
    }

    // ------------------------------------------------------------------ 4. Doze / Screen-Wake Recheck

    @Test
    fun longSleepWakeTriggersGentleNonReloadingRecheckWhileShortBlinkDoesNothing() = runTest {
        val (_, host, coord) = recoveryHarness(initial = wifi)
        coord.onSessionEpochStarted(10L)
        advanceTimeBy(2_000); runCurrent()
        assertEquals(1, host.probeCalls.size)

        // Short screen-off blink (< 45s): no probe.
        coord.onDeviceWake(idleDurationMs = 10_000L)
        advanceTimeBy(3_000); runCurrent()
        assertEquals(1, host.probeCalls.size)

        // Long Doze / sleep wake (>= 45s) where test targets don't answer: passive check only, zero VPN reload!
        host.probeResult = { false }
        coord.onDeviceWake(idleDurationMs = 120_000L)
        advanceTimeBy(10_000); runCurrent()
        assertTrue(host.probeCalls.size >= 2)
        assertTrue(host.reloadTimes.isEmpty())
        assertEquals(RecoveryPhase.UNCONFIRMED, coord.state.value.phase)
        assertTrue(host.failoverHints.contains(10L to "n_a"))
    }

    // ------------------------------------------------------------------ 5. Group Failover Power & Offline Coordination

    private class ScriptedProbe : NodeProbeClient {
        val calls = mutableListOf<String>()
        var failAll = false
        override suspend fun testNode(nodeId: String, targets: List<TestTarget>, timeoutMs: Long): Int? {
            calls += nodeId
            delay(50)
            return if (failAll) null else 80
        }
    }

    private class SimpleGroupHost(val cfg: WispConfig) : GroupSelectionCoordinator.Host {
        var selected = cfg.groups.first().members.first()
        val switches = mutableListOf<String>()
        override fun activeSession() = GroupSelectionCoordinator.GroupSession(
            epoch = 1L,
            profileId = cfg.id,
            mode = ProxyMode.RULE,
            config = cfg,
            kernelGroups = listOf(CoreGroup(cfg.groups.first().id, GroupType.SELECT, true, selected, false, emptyList())),
            selections = mapOf(cfg.groups.first().id to selected),
        )
        override suspend fun applyRuntimeSelection(epoch: Long, groupId: String, nodeId: String): Boolean {
            selected = nodeId
            switches += nodeId
            return true
        }
        override fun recordEvent(message: String, isWarning: Boolean) = Unit
    }

    @Test
    fun groupFailoverFreezesDuringOfflineAndDozeAndThrottlesScreenOff() = runTest {
        val cfg = WispConfig(
            id = "p1",
            name = "Test",
            nodes = listOf(
                Node(id = "a", name = "A", type = "shadowsocks", server = "1.1.1.1", port = 443),
                Node(id = "b", name = "B", type = "shadowsocks", server = "2.2.2.2", port = 443),
            ),
            groups = listOf(Group(id = "g1", name = "G", type = GroupType.SELECT, members = listOf("a", "b"))),
            defaultProxy = "g1",
        )
        val strategies = mapOf(GroupStrategy.keyFor("p1", "g1") to GroupStrategy(GroupStrategy.MODE_FALLBACK, listOf("a", "b")))
        val probe = ScriptedProbe()
        val host = SimpleGroupHost(cfg)
        val coord = GroupSelectionCoordinator(
            scope = backgroundScope,
            strategyProvider = { strategies },
            probe = probe,
            host = host,
            clock = { testScheduler.currentTime },
            roundIntervalMs = 12_000L,
            backgroundRoundIntervalMs = 60_000L,
        )
        coord.start()
        coord.notifySessionChanged()
        advanceTimeBy(1_000); runCurrent()
        assertEquals(2, probe.calls.size)

        // Subway / elevator offline: zero probes and healthy nodes NEVER marked down!
        probe.failAll = true
        coord.setNetworkAvailable(false)
        advanceTimeBy(120_000); runCurrent()
        assertEquals(2, probe.calls.size)
        assertFalse(coord.uiStates.value["g1"]?.nodeDown?.get("a") == true)

        // Network returns: resumes immediately without stale backoff!
        probe.failAll = false
        coord.setNetworkAvailable(true)
        advanceTimeBy(500); runCurrent()
        assertEquals(4, probe.calls.size)

        // Enter Android Doze: zero probes for 10 full minutes!
        coord.setPowerState(interactive = false, idle = true)
        advanceTimeBy(600_000); runCurrent()
        assertEquals(4, probe.calls.size)

        // Screen off (non-Doze): throttles to 60s background interval (not 12s).
        coord.setPowerState(interactive = false, idle = false)
        advanceTimeBy(500); runCurrent()
        val afterResume = probe.calls.size
        advanceTimeBy(30_000); runCurrent()
        assertEquals("must not re-probe at 12s while screen off", afterResume, probe.calls.size)
        advanceTimeBy(35_000); runCurrent()
        assertTrue("should probe after 60s background interval", probe.calls.size > afterResume)

        // Immediate failover hint from recovery triggers check right away!
        val beforeHint = probe.calls.size
        coord.triggerImmediateCheck()
        advanceTimeBy(500); runCurrent()
        assertTrue(probe.calls.size > beforeHint)

        // Ordinary screen changes must also adjust an already scheduled round.
        coord.setPowerState(interactive = true, idle = false)
        advanceTimeBy(13_000); runCurrent()
        assertTrue(probe.calls.size > beforeHint + 2)
        val atLock = probe.calls.size
        coord.setPowerState(interactive = false, idle = false)
        advanceTimeBy(30_000); runCurrent()
        assertEquals(atLock, probe.calls.size)
    }

    // ------------------------------------------------------------------ 6. Layered Root-Cause Diagnosis

    private class FakeDiagIo(
        var net: LocalNetworkState = LocalNetworkState(true, "Wi-Fi"),
        var dns: DnsResult = DnsResult(true, "1.1.1.1", 10),
        var directFn: (String) -> ProbeOutcome = {
            ProbeOutcome.Ok(ProbeHttpResponse(204, emptyMap(), "", 25))
        },
        var proxyFn: (String) -> ProbeOutcome = {
            ProbeOutcome.Ok(ProbeHttpResponse(204, emptyMap(), "", 45))
        },
    ) : DiagnosticsIo {
        override suspend fun localNetwork() = net
        override suspend fun resolve(host: String, timeoutMs: Long) = dns
        override suspend fun direct(url: String, timeoutMs: Long, maxBodyBytes: Int) = directFn(url)
        override suspend fun viaProxy(nodeId: String, url: String, timeoutMs: Long, maxBodyBytes: Int) = proxyFn(url)
    }

    @Test
    fun layeredDiagnosticsDistinguishesAllFiveRootCausesWithActionableNextSteps() = runBlocking {
        // 1) No link
        val rNoNet = DiagnosticsRunner(FakeDiagIo(net = LocalNetworkState(false, "无网络"))).run(
            DiagnosticsProxy.Node("n1", "日本 01"),
        )
        assertEquals(DiagnosisKind.NO_NETWORK, rNoNet.kind)
        assertEquals(DiagnosisActionKind.OPEN_NETWORK_SETTINGS, rNoNet.actionKind)

        // 2) Captive portal Wi-Fi
        val rPortal = DiagnosticsRunner(
            FakeDiagIo(
                net = LocalNetworkState(true, "Wi-Fi", captivePortal = true, validated = false),
                directFn = { ProbeOutcome.Ok(ProbeHttpResponse(302, emptyMap(), "<html>login</html>", 15)) },
                proxyFn = { ProbeOutcome.Failed("timeout") },
            ),
        ).run(DiagnosticsProxy.Node("n1", "日本 01"))
        assertEquals(DiagnosisKind.CAPTIVE_PORTAL, rPortal.kind)
        assertTrue(rPortal.headline.contains("认证"))

        // 3) Subscription expired + proxy unreachable
        val rSub = DiagnosticsRunner(
            FakeDiagIo(proxyFn = { ProbeOutcome.Failed("eof") }),
        ).run(
            DiagnosticsProxy.Node("n1", "日本 01"),
            DiagnosisContext(isSubscription = true, subscriptionExpired = true, canSwitchNode = true),
        )
        assertEquals(DiagnosisKind.SUBSCRIPTION_ISSUE, rSub.kind)
        assertEquals(DiagnosisActionKind.REFRESH_SUBSCRIPTION, rSub.actionKind)

        // 4) DNS error + proxy unreachable
        val rDns = DiagnosticsRunner(
            FakeDiagIo(
                dns = DnsResult(false, error = "超时"),
                proxyFn = { ProbeOutcome.Failed("dns") },
            ),
        ).run(DiagnosticsProxy.Node("n1", "日本 01"))
        assertEquals(DiagnosisKind.DNS_ERROR, rDns.kind)
        assertEquals(DiagnosisActionKind.OPEN_NETWORK_SETTINGS, rDns.actionKind)

        // 5) Node unreachable with multi-node switch option
        val rNode = DiagnosticsRunner(
            FakeDiagIo(proxyFn = { ProbeOutcome.Failed("timeout") }),
        ).run(
            DiagnosticsProxy.Node("n1", "日本 01"),
            DiagnosisContext(canSwitchNode = true),
        )
        assertEquals(DiagnosisKind.NODE_UNREACHABLE, rNode.kind)
        assertEquals(DiagnosisActionKind.SWITCH_NODE, rNode.actionKind)

        // 6) Proxy reachable but 2+ sites failing
        val rSite = DiagnosticsRunner(
            FakeDiagIo(proxyFn = { url ->
                when {
                    url.contains("cp.cloudflare.com") -> ProbeOutcome.Ok(ProbeHttpResponse(204, emptyMap(), "", 40))
                    url.contains("trace") -> ProbeOutcome.Ok(ProbeHttpResponse(200, emptyMap(), "ip=203.0.113.5\nloc=SG\n", 50))
                    else -> ProbeOutcome.Failed("blocked")
                }
            }),
        ).run(
            DiagnosticsProxy.Node("n1", "新加坡 01"),
            DiagnosisContext(canSwitchNode = true),
        )
        assertEquals(DiagnosisKind.SITE_RESTRICTED, rSite.kind)
        assertEquals(DiagnosisActionKind.SWITCH_NODE, rSite.actionKind)
    }

    // ------------------------------------------------------------------ 7. Humanized Rule Translation

    @Test
    fun ruleReasonTranslatesCustomRuleSetsAndBuiltinSetsIntoPlainChinese() {
        fun conn(rule: String) = ConnectionUi(
            id = "1", network = "tcp", protocol = "tls",
            source = "172.19.0.1:1234", destination = "example.com:443", domain = "example.com",
            destinationAddress = "1.2.3.4:443", rule = rule, outbound = "n1",
            chain = listOf("n1"), upload = 0, download = 0, createdAtMs = 1L,
        )

        val customNames = mapOf("media" to "流媒体分流")
        assertEquals(
            "规则集 · 流媒体分流",
            translateRuleReason(conn("rule_set=[${Compiler.CUSTOM_RULESET_TAG_PREFIX}media]"), null, null, ProxyMode.RULE, customRuleSetNames = customNames).summary,
        )
        assertEquals(
            "内置规则 · 国内域名",
            translateRuleReason(conn("rule_set=[geosite-cn]"), null, null, ProxyMode.RULE).summary,
        )
        assertEquals(
            "内置规则 · 国内 IP",
            translateRuleReason(conn("rule_set=[geoip-cn]"), null, null, ProxyMode.RULE).summary,
        )
        assertEquals(
            "内置规则 · 海外域名",
            translateRuleReason(conn("rule_set=[geosite-geolocation-!cn]"), null, null, ProxyMode.RULE).summary,
        )
        assertEquals(
            "本地局域网",
            translateRuleReason(conn("ip_is_private=true"), null, null, ProxyMode.RULE).summary,
        )
        assertEquals(
            "域名解析",
            translateRuleReason(conn("protocol=dns"), null, null, ProxyMode.RULE).summary,
        )
    }
}
