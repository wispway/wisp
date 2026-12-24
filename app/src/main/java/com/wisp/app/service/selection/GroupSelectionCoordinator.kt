package com.wisp.app.service.selection

import com.wisp.app.corebridge.CoreGroup
import com.wisp.app.data.GroupStrategy
import com.wisp.app.data.NodeProbe
import com.wisp.app.data.NodeProbeClient
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.GroupType
import com.wisp.core.model.WispConfig
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

data class GroupSelectionUi(
    val groupId: String,
    val mode: String,
    val targetNodeId: String? = null,
    val allDown: Boolean = false,
    val nodeDelays: Map<String, Int?> = emptyMap(),
    val nodeDown: Map<String, Boolean> = emptyMap(),
)

/**
 * Runs background multi-target health rounds for active profile groups whose strategy is
 * fallback or auto. Concurrency is capped (default 2) so it never occupies all 4 kernel probe slots.
 * Runtime switches go through Host.applyRuntimeSelection (in-memory selections only; never persisted).
 */
class GroupSelectionCoordinator(
    private val scope: CoroutineScope,
    private val strategyProvider: suspend () -> Map<String, GroupStrategy>,
    private val probe: NodeProbeClient,
    private val host: Host,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val roundIntervalMs: Long = DEFAULT_ROUND_INTERVAL_MS,
    private val allDownBackoffMs: Long = DEFAULT_ALL_DOWN_INTERVAL_MS,
    private val probeTimeoutMs: Long = DEFAULT_PROBE_TIMEOUT_MS,
    private val probeConcurrency: Int = MAX_PROBE_CONCURRENCY,
) {
    data class GroupSession(
        val epoch: Long,
        val profileId: String,
        val mode: ProxyMode,
        val config: WispConfig,
        val kernelGroups: List<CoreGroup>,
        val selections: Map<String, String>,
    )

    interface Host {
        fun activeSession(): GroupSession?
        suspend fun applyRuntimeSelection(epoch: Long, groupId: String, nodeId: String): Boolean
        fun recordEvent(message: String, isWarning: Boolean = false)
    }

    private val _uiStates = MutableStateFlow<Map<String, GroupSelectionUi>>(emptyMap())
    val uiStates: StateFlow<Map<String, GroupSelectionUi>> = _uiStates.asStateFlow()

    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    private val generation = AtomicLong(0L)
    @Volatile private var roundJob: Job? = null
    @Volatile private var started = false

    private val policies = mutableMapOf<String, GroupHealthPolicy>()
    private val nextRoundAt = mutableMapOf<String, Long>()

    fun start() {
        if (started) return
        started = true
        scope.launch {
            while (isActive) {
                val waitMs = computeWaitMs()
                // Wait on timer or an explicit wakeup, whichever comes first.
                val woken = withTimeoutOrNull(waitMs) { wakeups.receive(); true } ?: false
                if (!woken) {
                    // Drain any queued burst so we never spin.
                    while (wakeups.tryReceive().isSuccess) Unit
                }
                val gen = generation.get()
                val child = launch { runPassSafely(gen) }
                roundJob = child
                try {
                    child.join()
                } catch (_: CancellationException) {
                    if (!isActive) throw CancellationException()
                } finally {
                    if (roundJob === child) roundJob = null
                }
            }
        }
    }

    private fun computeWaitMs(): Long {
        if (nextRoundAt.isEmpty()) return 1_000L
        val now = clock()
        val minAt = nextRoundAt.values.minOrNull() ?: return roundIntervalMs
        return (minAt - now).coerceIn(100L, 5_000L)
    }

    fun stop() {
        onSessionCancelled()
        started = false
    }

    fun onSessionCancelled() {
        generation.incrementAndGet()
        roundJob?.cancel()
        roundJob = null
        policies.clear()
        nextRoundAt.clear()
        _uiStates.value = emptyMap()
    }

    fun notifySessionChanged() {
        policies.clear()
        nextRoundAt.clear()
        wakeups.trySend(Unit)
    }

    fun notifyStrategyChanged() {
        // Immediate re-check on strategy edits so choosing fallback/auto starts probing promptly.
        nextRoundAt.clear()
        wakeups.trySend(Unit)
    }

    private fun isSessionCurrent(gen: Long, epoch: Long, profileId: String): Boolean {
        if (generation.get() != gen || !scope.isActive) return false
        val s = host.activeSession() ?: return false
        return s.epoch == epoch && s.profileId == profileId && s.mode != ProxyMode.DIRECT
    }

    private suspend fun runPassSafely(gen: Long) {
        try {
            runPass(gen)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            host.recordEvent("分组健康检查异常：${t.message ?: t.javaClass.simpleName}", isWarning = true)
        }
    }

    private suspend fun runPass(gen: Long) {
        val session = host.activeSession()
        if (session == null || session.mode == ProxyMode.DIRECT) {
            if (policies.isNotEmpty() || _uiStates.value.isNotEmpty()) {
                policies.clear()
                nextRoundAt.clear()
                _uiStates.value = emptyMap()
            }
            return
        }
        val allStrategies = runCatching { strategyProvider() }.getOrDefault(emptyMap())
        val nodeIds = session.config.nodes.map { it.id }.toSet()
        val managed = session.config.groups.filter { g ->
            if (g.type != GroupType.SELECT) return@filter false
            val members = g.members.filter { it in nodeIds }
            val st = allStrategies[GroupStrategy.keyFor(session.profileId, g.id)]
            members.size >= 2 && st?.isAutoManaged == true
        }
        if (managed.isEmpty()) {
            if (policies.isNotEmpty() || _uiStates.value.isNotEmpty()) {
                policies.clear()
                nextRoundAt.clear()
                _uiStates.value = emptyMap()
            }
            return
        }

        val managedIds = managed.map { it.id }.toSet()
        policies.keys.retainAll { it in managedIds }
        nextRoundAt.keys.retainAll { it in managedIds }

        val now = clock()
        val due = managed.filter { (nextRoundAt[it.id] ?: 0L) <= now }
        if (due.isEmpty()) return

        for (group in due) {
            if (!isSessionCurrent(gen, session.epoch, session.profileId)) return
            val st = allStrategies[GroupStrategy.keyFor(session.profileId, group.id)] ?: GroupStrategy.manual()
            val members = group.members.filter { it in nodeIds }
            val policy = policies[group.id]?.takeIf { it.memberNodeIds == members }
                ?: GroupHealthPolicy(group.id, members).also { policies[group.id] = it }

            // Probe each candidate member through the multi-target probe (absorbs single-site failure),
            // with bounded concurrency so manual tests and network recovery keep probe slots.
            val semaphore = Semaphore(probeConcurrency.coerceIn(1, 2))
            val results: Map<String, Int?> = coroutineScope {
                members.map { nodeId ->
                    async {
                        semaphore.withPermit {
                            val v = runCatching { probe.testNode(nodeId, NodeProbe.SPEED_TARGETS, probeTimeoutMs) }
                                .getOrElse { e ->
                                    if (e is CancellationException) throw e
                                    null
                                }
                            nodeId to v
                        }
                    }
                }.associate { it.await() }
            }

            // Discard stale probe results if session changed while probing.
            if (!isSessionCurrent(gen, session.epoch, session.profileId)) return

            policy.recordRound(results)
            val currentSelectedId = session.kernelGroups.firstOrNull { it.tag == group.id }?.selected?.takeIf { it.isNotBlank() }
                ?: session.selections[group.id]?.takeIf { it in group.members }
                ?: group.members.firstOrNull()
            val currentNodeId = resolveNode(session.config, currentSelectedId, members)
            val decision = policy.decide(st, currentNodeId, clock())

            var appliedTarget = decision.targetNodeId
            if (decision.changed && decision.targetNodeId != null) {
                val ok = try {
                    host.applyRuntimeSelection(session.epoch, group.id, decision.targetNodeId)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    false
                }
                if (!ok) {
                    appliedTarget = currentNodeId
                    host.recordEvent("${group.name}：自动切换未获内核确认，保持当前节点", isWarning = true)
                }
            }

            val healthSnap = policy.snapshotHealth()
            val nextUi = _uiStates.value.toMutableMap()
            nextUi[group.id] = GroupSelectionUi(
                groupId = group.id,
                mode = st.mode,
                targetNodeId = appliedTarget,
                allDown = decision.allDown,
                nodeDelays = healthSnap.mapValues { it.value.ewmaDelayMs },
                nodeDown = healthSnap.mapValues { it.value.down },
            )
            _uiStates.value = nextUi
            val interval = if (decision.allDown) allDownBackoffMs else roundIntervalMs
            nextRoundAt[group.id] = clock() + interval
        }
    }

    private fun resolveNode(config: WispConfig, selectedId: String?, nodeMembers: List<String>): String? {
        if (selectedId == null) return nodeMembers.firstOrNull()
        if (selectedId in nodeMembers) return selectedId
        // Selected member is a subgroup: resolve down through kernel selections.
        var cur: String? = selectedId
        val seen = mutableSetOf<String>()
        var depth = 0
        while (cur != null && depth < 12 && cur !in seen) {
            seen.add(cur)
            if (cur in nodeMembers) return cur
            val g = config.groups.firstOrNull { it.id == cur } ?: return null
            cur = host.activeSession()?.kernelGroups?.firstOrNull { it.tag == g.id }?.selected?.takeIf { it.isNotBlank() }
                ?: g.members.firstOrNull()
            depth++
        }
        return null
    }

    companion object {
        const val DEFAULT_ROUND_INTERVAL_MS = 12_000L
        const val DEFAULT_ALL_DOWN_INTERVAL_MS = 30_000L
        const val DEFAULT_PROBE_TIMEOUT_MS = 3_000L
        const val MAX_PROBE_CONCURRENCY = 2
    }
}
