package com.wisp.app.service.network

import com.wisp.app.corebridge.CoreConnection
import com.wisp.app.data.AppSettings
import com.wisp.core.compile.Compiler
import com.wisp.core.compile.ProxyMode
import com.wisp.core.policy.Scheme
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Confirms underlying link first, then active proxy reachability, and only then performs a soft reload.
 * Scheme overrides are runtime-only and never written to persisted profile scheme (CONTRACT §11 A).
 */
class NetworkRecoveryCoordinator(
    private val scope: CoroutineScope,
    private val env: NetworkEnvironment,
    private val settingsProvider: suspend () -> AppSettings,
    private val host: Host,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val debounceMs: Long = NetworkPolicyRules.DEBOUNCE_MS,
    private val probeTimeoutMs: Long = NetworkPolicyRules.PROBE_TIMEOUT_MS,
) {
    data class ActiveRecoverySession(
        val epoch: Long,
        val profileId: String,
        val mode: ProxyMode,
        val persistedScheme: String,
        val appliedScheme: String,
        val activeNodeId: String?,
        val scenesManaged: Boolean = false,
        val selectionToken: Any? = null,
    ) {
        // Once migrated, only scene evaluation may change the scheme. Recovery repairs
        // the running policy rather than restoring the old Wi-Fi map or saved default.
        fun targetScheme(net: NetworkSnapshot?, settings: AppSettings, hold: Boolean): String =
            if (scenesManaged) appliedScheme else NetworkPolicyRules.resolveTargetScheme(net, settings, persistedScheme, hold)
    }

    interface Host {
        /** Non-null only while logically connected in a proxy-carrying mode (not user-stopped or DIRECT). */
        fun activeSession(): ActiveRecoverySession?
        fun onNetworkIdentityChanged() = Unit
        /** Tests active outbound through multi-target NodeProbe; single-site failure is absorbed inside. */
        suspend fun probeProxy(nodeId: String, timeoutMs: Long): Boolean
        /** Internal reload through RunController's applyReload transaction; must NOT persist scheme. */
        suspend fun softReload(epoch: Long, targetScheme: String, reason: String): Boolean
        fun recordEvent(message: String, isWarning: Boolean = false)
        /** Keeps background zero-alloc traffic proof in sync when UI is hidden. */
        fun setTrafficProofWatch(nodeId: String?, sinceMs: Long) = Unit
        /** Coordinates with group failover so offline rides never mark healthy nodes down. */
        fun onNetworkAvailabilityChanged(available: Boolean) = Unit
        /** Hints multi-node failover to evaluate backups immediately when the active node stops answering. */
        fun onActiveNodeProbingFailed(epoch: Long, nodeId: String) = Unit
        /** Inline with this cycle so a link change, traffic proof or disconnect cancels backup probes. */
        suspend fun tryAutoFailover(session: ActiveRecoverySession, networkCurrent: () -> Boolean): Boolean = false
    }

    private val _state = MutableStateFlow(RecoveryUiState())
    val state: StateFlow<RecoveryUiState> = _state.asStateFlow()

    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    private val generation = AtomicLong(0L)
    @Volatile private var cycleJob: Job? = null
    @Volatile private var manualSchemeHold: Boolean = false
    @Volatile private var forceCheck: Boolean = false
    @Volatile private var wakeCheckRequested: Boolean = false
    private var retryRequested = false
    private var observedNode: String? = null
    private var outboundChangedAt: Long? = null
    private var lastNetworkKey: String? = null
    @Volatile private var observedNetworkKey: String? = null
    private var observedValidated = false
    private var lastHealthyKey: String? = null
    private var lastReloadAtMs: Long? = null
    private var lastAnnouncedSession: Pair<Long, String>? = null
    private var lastReportedLinkAvailable: Boolean? = null
    private data class TrafficCheck(val generation: Long, val epoch: Long, val node: String, val sinceMs: Long)
    @Volatile private var trafficCheck: TrafficCheck? = null
    private var worker: Job? = null
    private var unregisterEnv: (() -> Unit)? = null
    @Volatile private var started = false

    private fun setTrafficCheck(next: TrafficCheck?) {
        trafficCheck = next
        host.setTrafficProofWatch(next?.node, next?.sinceMs ?: 0L)
    }

    private fun reportLinkAvailable(available: Boolean) {
        if (lastReportedLinkAvailable != available) {
            lastReportedLinkAvailable = available
            host.onNetworkAvailabilityChanged(available)
        }
    }

    fun start() {
        if (started) return
        started = true
        val initial = runCatching { env.current() }.getOrNull()
        observedNetworkKey = initial?.changeKey
        observedValidated = initial?.validated == true
        unregisterEnv = env.registerCallback {
            val snapshot = runCatching { env.current() }.getOrNull()
            val key = snapshot?.changeKey
            val wasValidated = observedValidated
            observedValidated = snapshot?.validated == true
            if (key != observedNetworkKey) {
                observedNetworkKey = key
                host.onNetworkIdentityChanged()
                // Network identity changed: invalidate & stop old cycle so stale probes cannot win.
                generation.incrementAndGet()
                cycleJob?.cancel()
                setTrafficCheck(null)
                // A -> offline -> A can collapse into one debounce interval. The old
                // proof is no longer valid even when the final interface is identical.
                outboundChangedAt = clock()
                forceCheck = true
                if (host.activeSession() != null) reportLinkAvailable(false)
                manualSchemeHold = false
            } else if (!wasValidated && observedValidated &&
                (state.value.phase == RecoveryPhase.UNCONFIRMED || state.value.phase == RecoveryPhase.FAILED)
            ) {
                forceCheck = true
            }
            trigger()
        }
        worker = scope.launch {
            for (ignored in wakeups) {
                delay(debounceMs)
                while (wakeups.tryReceive().isSuccess) { /* merge burst */ }
                val child = launch { runCycleSafely() }
                cycleJob = child
                try {
                    child.join()
                } finally {
                    if (cycleJob === child) cycleJob = null
                }
            }
        }
    }

    fun stop() {
        onSessionCancelled()
        worker?.cancel()
        worker = null
        unregisterEnv?.invoke()
        unregisterEnv = null
        started = false
    }

    /** Explicit cancellation hook for manual disconnect, revoke, DIRECT switch and unrecoverable stop. */
    fun onSessionCancelled() {
        setTrafficCheck(null)
        generation.incrementAndGet()
        cycleJob?.cancel()
        cycleJob = null
        manualSchemeHold = false
        forceCheck = false
        wakeCheckRequested = false
        lastHealthyKey = null
        lastReloadAtMs = null
        lastAnnouncedSession = null
        lastReportedLinkAvailable = null
        retryRequested = false
        observedNode = null
        outboundChangedAt = null
        _state.update {
            it.copy(
                phase = RecoveryPhase.IDLE,
                statusText = null,
                attempt = 0,
                overrideScheme = null,
                appliedOverrideScheme = null,
            )
        }
    }

    fun onSessionEpochStarted(epoch: Long) {
        val session = host.activeSession() ?: return
        if (session.epoch != epoch) return
        val identity = epoch to session.profileId
        if (lastAnnouncedSession == identity) return
        lastAnnouncedSession = identity
        observedNode = session.activeNodeId
        outboundChangedAt = clock()
        // The default interface may already have changed while the VPN was being established.
        val snapshot = runCatching { env.current() }.getOrNull()
        observedNetworkKey = snapshot?.changeKey
        observedValidated = snapshot?.validated == true
        lastNetworkKey = observedNetworkKey
        lastReloadAtMs = null
        lastReportedLinkAvailable = null
        if (snapshot?.connected != true || snapshot.captivePortal) reportLinkAvailable(false)
        retryRequested = false
        wakeCheckRequested = false
        setTrafficCheck(null)
        _state.value = RecoveryUiState(phase = RecoveryPhase.CONFIRMING)
        generation.incrementAndGet()
        cycleJob?.cancel()
        lastHealthyKey = null
        manualSchemeHold = false
        trigger()
    }

    fun onGroupsChanged() {
        val session = host.activeSession() ?: return
        if (lastAnnouncedSession != (session.epoch to session.profileId) || observedNode == session.activeNodeId) return
        observedNode = session.activeNodeId
        outboundChangedAt = clock()
        lastHealthyKey = null
        retryRequested = false
        _state.update { it.copy(phase = RecoveryPhase.CONFIRMING, statusText = null, attempt = 0) }
        notifySettingsChanged()
    }

    fun onManualSchemeSelected() {
        generation.incrementAndGet()
        cycleJob?.cancel()
        manualSchemeHold = true
        lastNetworkKey = observedNetworkKey
        _state.update { it.copy(phase = RecoveryPhase.IDLE, statusText = null, overrideScheme = null, appliedOverrideScheme = null) }
        trigger()
    }

    // Only a fresh reply on the selected node counts. Aggregate counters include DIRECT and
    // resolver traffic; old connection snapshots can survive a network or outbound change.
    fun onConnections(rows: List<CoreConnection>) {
        val check = trafficCheck ?: return
        val confirmed = rows.any { row ->
            row.inbound == Compiler.TUN_TAG && row.createdAtMs >= check.sinceMs && row.download > 0 &&
                (row.outbound == check.node || check.node in row.chain)
        }
        if (!confirmed) return
        confirmTrafficProof(check)
    }

    /** Fast-path confirmation from CoreBridge's zero-alloc background watcher while UI is hidden. */
    fun onProxyTrafficConfirmed(nodeId: String) {
        val check = trafficCheck ?: return
        if (check.node != nodeId) return
        confirmTrafficProof(check)
    }

    /** A successful explicit proxy check may only settle the exact watch that started it. */
    fun pendingDiagnosisConfirmation(nodeId: String): (() -> Unit)? {
        val check = trafficCheck?.takeIf { it.node == nodeId } ?: return null
        return { confirmTrafficProof(check) }
    }

    private fun confirmTrafficProof(check: TrafficCheck) {
        scope.launch {
            if (trafficCheck !== check || !isCurrent(check.generation, check.epoch)) return@launch
            if (host.activeSession()?.activeNodeId != check.node || lastNetworkKey != observedNetworkKey) return@launch
            setTrafficCheck(null)
            lastHealthyKey = lastNetworkKey
            generation.incrementAndGet()
            cycleJob?.cancel()
            _state.update { it.copy(phase = RecoveryPhase.IDLE, statusText = null, attempt = 0) }
        }
    }

    /**
     * Triggered after exiting Doze or waking from a long screen-off period.
     * Runs a gentle non-reloading verification so stale sockets are spotted without disturbing live sessions.
     */
    fun onDeviceWake(idleDurationMs: Long) {
        if (idleDurationMs < NetworkPolicyRules.WAKE_RECHECK_IDLE_MS) return
        if (host.activeSession() == null) return
        val phase = _state.value.phase
        if (phase != RecoveryPhase.IDLE && phase != RecoveryPhase.RECOVERED && phase != RecoveryPhase.UNCONFIRMED) return
        wakeCheckRequested = true
        forceCheck = true
        trigger()
    }

    fun notifyNetworkOrPermissionChanged() {
        host.onNetworkIdentityChanged()
        trigger()
    }

    fun notifySettingsChanged() {
        generation.incrementAndGet()
        cycleJob?.cancel()
        forceCheck = true
        trigger()
    }

    fun recoverNow() {
        if (host.activeSession() == null) return
        retryRequested = true
        forceCheck = true
        trigger()
    }

    private fun trigger() {
        wakeups.trySend(Unit)
    }

    private fun isCurrent(gen: Long, epoch: Long): Boolean {
        if (generation.get() != gen || !scope.isActive) return false
        val s = host.activeSession() ?: return false
        return s.epoch == epoch && lastAnnouncedSession == (epoch to s.profileId)
    }

    private suspend fun runCycleSafely() {
        val gen = generation.get()
        try {
            runCycle(gen)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (isCurrent(gen, host.activeSession()?.epoch ?: -1L)) {
                _state.update { it.copy(phase = RecoveryPhase.FAILED, statusText = "恢复检查异常，点这里重试") }
                host.recordEvent("网络恢复检查异常：${t.message ?: t.javaClass.simpleName}", isWarning = true)
            }
        }
    }

    private suspend fun runCycle(gen: Long) {
        val initialSession = host.activeSession()
        if (initialSession == null || initialSession.mode == ProxyMode.DIRECT) {
            _state.update { it.copy(phase = RecoveryPhase.IDLE, statusText = null, overrideScheme = null, appliedOverrideScheme = null) }
            return
        }
        if (!isCurrent(gen, initialSession.epoch)) return
        val cycleStart = clock()
        var net = env.current()
        val netKey = net?.changeKey
        // The debounced read may be newer than the state available inside the Android callback.
        if (netKey != observedNetworkKey) {
            observedNetworkKey = netKey
            host.onNetworkIdentityChanged()
            observedValidated = net?.validated == true
            outboundChangedAt = cycleStart
            forceCheck = true
        }
        val previousKey = lastNetworkKey
        lastNetworkKey = netKey
        val networkChanged = previousKey != netKey
        // A short request can already be finished by the time the debounce expires.
        var proofStart = outboundChangedAt ?: cycleStart
        outboundChangedAt = null
        val repair = networkChanged || retryRequested || state.value.phase == RecoveryPhase.WAITING_NETWORK
        retryRequested = false
        val force = forceCheck
        forceCheck = false
        val isWakeCheck = wakeCheckRequested && !repair
        wakeCheckRequested = false
        if (networkChanged) manualSchemeHold = false

        var retries = 0
        var backoffIndex = 0
        var reloads = 0
        var didReload = false
        var lastFailure: ActiveRecoverySession? = null
        var failoverHinted = false
        val wasHealthyBefore = lastHealthyKey == netKey && !repair && !force
        val settingsAtStart = settingsProvider()
        if (!isCurrent(gen, initialSession.epoch)) return
        val initialTarget = initialSession.targetScheme(net, settingsAtStart, manualSchemeHold)

        // Repeated OS callbacks must not restart a failed or inconclusive check on the same link.
        if (!repair && !force && net?.connected == true && !net.captivePortal &&
            (state.value.phase == RecoveryPhase.UNCONFIRMED || state.value.phase == RecoveryPhase.FAILED) &&
            (initialSession.mode != ProxyMode.RULE || initialSession.appliedScheme == initialTarget)
        ) return
        // Duplicate callbacks on an already-confirmed network with the right scheme: no probe, no reload.
        if (wasHealthyBefore && net?.connected == true && !net.captivePortal &&
            (initialSession.mode != ProxyMode.RULE || initialSession.appliedScheme == initialTarget)
        ) {
            reportLinkAvailable(true)
            _state.update {
                it.copy(
                    phase = RecoveryPhase.IDLE,
                    networkLabel = net?.label,
                    statusText = null,
                    overrideScheme = if (initialSession.mode == ProxyMode.RULE) initialTarget.takeIf { s -> s != initialSession.persistedScheme } else null,
                    appliedOverrideScheme = if (initialSession.mode == ProxyMode.RULE) initialTarget.takeIf { s -> s != initialSession.persistedScheme } else null,
                )
            }
            return
        }

        setTrafficCheck(null)
        lastHealthyKey = null
        while (true) {
            if (!isCurrent(gen, initialSession.epoch)) return
            val session = host.activeSession()?.takeIf { it.mode != ProxyMode.DIRECT } ?: run {
                setTrafficCheck(null)
                _state.update { it.copy(phase = RecoveryPhase.IDLE, statusText = null, appliedOverrideScheme = null) }
                return
            }
            val settings = settingsProvider()
            if (!isCurrent(gen, session.epoch)) return
            net = env.current()
            val label = net?.label ?: "无可用网络"
            val targetScheme = session.targetScheme(net, settings, manualSchemeHold)
            val overrideTarget = if (session.mode == ProxyMode.RULE) targetScheme.takeIf { it != session.persistedScheme } else null

            // 1. Underlying link check first: never reload or probe when link is down or behind captive portal.
            if (net == null || !net.connected || net.captivePortal) {
                setTrafficCheck(null)
                reportLinkAvailable(false)
                val waitText = if (net?.captivePortal == true) "当前 Wi-Fi 需要登录认证" else "等待可用网络…"
                _state.update {
                    it.copy(
                        phase = RecoveryPhase.WAITING_NETWORK,
                        networkLabel = label,
                        statusText = waitText,
                        overrideScheme = overrideTarget,
                        appliedOverrideScheme = null,
                    )
                }
                return
            }
            reportLinkAvailable(true)

            // 2. Apply runtime network scheme override (or restore user's scheme when leaving network) first.
            if (session.mode == ProxyMode.RULE && targetScheme != session.appliedScheme) {
                setTrafficCheck(null)
                _state.update {
                    it.copy(
                        phase = RecoveryPhase.RECOVERING,
                        networkLabel = label,
                        statusText = "正在按当前网络调整分流…",
                        overrideScheme = overrideTarget,
                    )
                }
                if (reloads >= NetworkPolicyRules.MAX_RELOADS_PER_CYCLE) break
                reloads++
                val ok = host.softReload(session.epoch, targetScheme, "按网络调整分流")
                if (!isCurrent(gen, session.epoch)) return
                if (!ok) {
                    retries++
                    if (retries >= NetworkPolicyRules.MAX_ROUNDS) break
                    if (!backoffOrInterrupt(NetworkPolicyRules.backoffMs(backoffIndex++))) return
                    continue
                }
                didReload = true
                lastReloadAtMs = clock()
                proofStart = clock()
                _state.update { it.copy(appliedOverrideScheme = overrideTarget) }
                host.recordEvent("按当前网络调整分流：${Scheme.label(targetScheme)}（仅本次运行生效）")
                continue
            }

            // 3. Confirm active proxy reachability through multi-target probe.
            val nodeId = session.activeNodeId
            if (nodeId == null) {
                setTrafficCheck(null)
                _state.update { it.copy(phase = RecoveryPhase.UNCONFIRMED, statusText = null, networkLabel = label,
                    overrideScheme = overrideTarget, appliedOverrideScheme = overrideTarget) }
                return
            }
            if (trafficCheck?.node != nodeId) setTrafficCheck(TrafficCheck(gen, session.epoch, nodeId, proofStart))
            if (!isWakeCheck) {
                _state.update {
                    it.copy(
                        phase = if (repair) RecoveryPhase.RECOVERING else RecoveryPhase.CONFIRMING,
                        networkLabel = label,
                        statusText = if (retries == 0) "正在确认代理连接…" else "正在重试代理确认（第 $retries 次）…",
                        overrideScheme = overrideTarget,
                    )
                }
            }
            val reachable = host.probeProxy(nodeId, probeTimeoutMs)
            if (!isCurrent(gen, session.epoch)) return
            fun networkCurrent(): Boolean {
                if (!isCurrent(gen, session.epoch) || observedNetworkKey != netKey) return false
                val link = env.current() ?: return false
                return link.connected && !link.captivePortal && link.changeKey == netKey
            }

            fun stillCurrentRoute(): Boolean {
                if (networkCurrent() && host.activeSession() == session) return true
                // A new pick or a changed OS snapshot can precede the corresponding callback.
                if (isCurrent(gen, session.epoch)) notifySettingsChanged()
                return false
            }
            if (!stillCurrentRoute()) return
            if (reachable) {
                setTrafficCheck(null)
                lastHealthyKey = net?.changeKey
                val countsAsRecovery = networkChanged || retries > 0 || didReload
                val elapsed = (clock() - cycleStart).coerceAtLeast(0L)
                _state.update {
                    it.copy(
                        phase = if (countsAsRecovery) RecoveryPhase.RECOVERED else RecoveryPhase.IDLE,
                        networkLabel = label,
                        statusText = null,
                        attempt = retries,
                        lastRecoveryMs = if (countsAsRecovery) elapsed else it.lastRecoveryMs,
                        lastRetries = if (countsAsRecovery) retries else it.lastRetries,
                        lastRecoveryAtMs = if (countsAsRecovery) clock() else it.lastRecoveryAtMs,
                        overrideScheme = overrideTarget,
                        appliedOverrideScheme = overrideTarget,
                    )
                }
                if (countsAsRecovery) {
                    host.recordEvent("切网恢复完成：耗时 ${elapsed} ms，重试 $retries 次" + if (reloads > 0) "，软重载 $reloads 次" else "")
                }
                return
            }

            // Count failures of the same route, not scheme reload errors or a previous user pick.
            // The key alone cannot distinguish A -> offline -> A; retain the original generation too.
            if (!failoverHinted && lastFailure == session) {
                failoverHinted = true
                host.onActiveNodeProbingFailed(session.epoch, nodeId)
                if (settings.autoFailover && host.tryAutoFailover(session, ::networkCurrent)) {
                    // Never soft-reload the failed route over an acknowledged switch.
                    onGroupsChanged()
                    return
                }
                if (!stillCurrentRoute()) return
            }
            lastFailure = session

            // Test sites can be unavailable even while the user's connections work. A passive
            // check (including first connect, wake check or new outbound) must not restart the service.
            if (!repair) {
                // Give a cold kernel / TLS handshake one more chance without reloading the VPN.
                if (!failoverHinted) {
                    if (!backoffOrInterrupt(NetworkPolicyRules.PASSIVE_RETRY_DELAY_MS)) return
                    continue
                }
                _state.update { it.copy(
                    phase = RecoveryPhase.UNCONFIRMED,
                    statusText = "测试目标未响应",
                    appliedOverrideScheme = overrideTarget,
                ) }
                return
            }
            lastHealthyKey = null
            // Probe failed: retry with backoff and guarded soft reloads; never fall back silently to DIRECT.
            retries++
            if (retries >= NetworkPolicyRules.MAX_ROUNDS) break
            val reloadCooldownOk = lastReloadAtMs == null || (clock() - lastReloadAtMs!!) >= NetworkPolicyRules.MIN_RELOAD_INTERVAL_MS
            if (retries >= 2 && reloads < NetworkPolicyRules.MAX_RELOADS_PER_CYCLE && (retries - 2) % 3 == 0 && reloadCooldownOk) {
                if (!isCurrent(gen, session.epoch)) return
                _state.update {
                    it.copy(
                        phase = RecoveryPhase.RECOVERING,
                        networkLabel = label,
                        statusText = "代理未响应，正在恢复内部连接…",
                        attempt = retries,
                    )
                }
                reloads++
                setTrafficCheck(null)
                val ok = host.softReload(session.epoch, targetScheme, "切网恢复")
                lastReloadAtMs = clock()
                proofStart = clock()
                if (!isCurrent(gen, session.epoch)) return
                if (ok) {
                    didReload = true
                    _state.update { it.copy(appliedOverrideScheme = overrideTarget) }
                } else {
                    host.recordEvent("切网恢复重载未成功，保留原连接重试", isWarning = true)
                }
                continue
            }
            val waitMs = NetworkPolicyRules.backoffMs(backoffIndex++)
            _state.update {
                it.copy(
                    phase = RecoveryPhase.BACKOFF,
                    networkLabel = label,
                    statusText = "代理暂未响应，稍后自动重试（第 $retries 次）",
                    attempt = retries,
                )
            }
            if (!backoffOrInterrupt(waitMs)) return
        }

        if (!isCurrent(gen, initialSession.epoch)) return
        _state.update {
            it.copy(
                phase = RecoveryPhase.FAILED,
                statusText = "代理恢复未完成，点击重试",
                attempt = retries,
                lastRetries = retries,
            )
        }
        host.recordEvent("网络恢复多次重试后仍未确认代理可达，点击状态可重试", isWarning = true)
    }

    /** Returns true to continue retry loop, false if session cancelled while backing off. */
    private suspend fun backoffOrInterrupt(waitMs: Long): Boolean {
        val interrupted = withTimeoutOrNull(waitMs.coerceAtLeast(1L)) {
            do { wakeups.receive() } while (!forceCheck)
            true
        }
        if (interrupted == true) {
            trigger()
            return false
        }
        return host.activeSession() != null
    }
}
