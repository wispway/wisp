package com.wisp.app.service.selection

import com.wisp.app.corebridge.CoreGroup
import com.wisp.app.data.GroupStrategy
import com.wisp.app.data.NodeProbe
import com.wisp.app.data.NodeProbeClient
import com.wisp.app.data.SiteDiagnostics
import com.wisp.core.compile.ProxyMode
import com.wisp.core.policy.CustomGroupResolution
import com.wisp.core.policy.CustomGroupResolver
import com.wisp.core.policy.CustomGroupStrategy
import com.wisp.core.policy.NodePerformanceSnapshot
import com.wisp.core.policy.PolicyTarget
import com.wisp.core.policy.ProxyChainResolution
import com.wisp.core.policy.ProxyChainResolver
import com.wisp.core.policy.ResolvedCustomMember
import com.wisp.core.policy.SmartNodeScorer
import com.wisp.core.policy.SmartPreference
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
import kotlinx.coroutines.delay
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
    private val backgroundRoundIntervalMs: Long = DEFAULT_BACKGROUND_ROUND_INTERVAL_MS,
    private val allDownBackoffMs: Long = DEFAULT_ALL_DOWN_INTERVAL_MS,
    private val probeTimeoutMs: Long = DEFAULT_PROBE_TIMEOUT_MS,
    private val probeConcurrency: Int = MAX_PROBE_CONCURRENCY,
    private val smartScore: (ResolvedCustomMember, Int, String?) -> Double? = { member, _, _ -> member.score },
    private val smartScoreWithPref: ((ResolvedCustomMember, Int, String?, String) -> Double?)? = null,
) {
    data class GroupSession(
        val epoch: Long,
        val profileId: String,
        val mode: ProxyMode,
        val config: WispConfig,
        val kernelGroups: List<CoreGroup>,
        val selections: Map<String, String>,
        val customGroups: CustomGroupResolution = CustomGroupResolution(),
        val proxyChains: ProxyChainResolution = ProxyChainResolution(),
    ) {
        fun leaf(member: String): String? {
            val chain = proxyChains.byId(member)
            if (chain != null) {
                if (!chain.available) return null
                return if (!chain.exitIsGroup) chain.outboundTag
                else SiteDiagnostics.resolveTargetChain(
                    ProxyChainResolver.injectOutbounds(
                        CustomGroupResolver.injectOutbounds(config, customGroups), proxyChains,
                    ),
                    PolicyTarget.chain(member), kernelGroups, selections, requireLive = true,
                ).leafNodeId
            }
            if (customGroups.byId(member) == null) return member
            return SiteDiagnostics.resolveTargetChain(
                ProxyChainResolver.injectOutbounds(
                    CustomGroupResolver.injectOutbounds(config, customGroups), proxyChains,
                ),
                PolicyTarget.group(member), kernelGroups, selections, requireLive = true,
            ).leafNodeId
        }
    }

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
    private var worker: Job? = null

    private val policies = mutableMapOf<String, GroupHealthPolicy>()
    private val nextRoundAt = mutableMapOf<String, Long>()
    private val cursors = mutableMapOf<String, Int>()
    @Volatile private var networkAvailable: Boolean = true
    @Volatile private var screenInteractive: Boolean = true
    @Volatile private var deviceIdle: Boolean = false

    private val isPausedForEnvironment: Boolean
        get() = !networkAvailable || deviceIdle

    private fun effectiveRoundIntervalMs(): Long =
        if (screenInteractive) roundIntervalMs else maxOf(roundIntervalMs, backgroundRoundIntervalMs)

    fun setNetworkAvailable(available: Boolean) {
        if (networkAvailable == available) return
        networkAvailable = available
        if (!available) {
            // Freeze in-flight probes immediately so an offline tunnel/elevator never marks nodes Down.
            generation.incrementAndGet()
            roundJob?.cancel()
            roundJob = null
        } else {
            // Link returned: drop stale all-down backoff so recovery is immediate.
            nextRoundAt.clear()
            wakeups.trySend(Unit)
        }
    }

    fun setPowerState(interactive: Boolean, idle: Boolean) {
        val wasPaused = isPausedForEnvironment
        val screenChanged = screenInteractive != interactive
        screenInteractive = interactive
        deviceIdle = idle
        if (idle) {
            generation.incrementAndGet()
            roundJob?.cancel()
            roundJob = null
        } else if (!isPausedForEnvironment && (wasPaused || screenChanged)) {
            if (wasPaused) {
                nextRoundAt.clear()
            } else {
                // The timer was scheduled under the previous screen state.
                val deadline = clock() + effectiveRoundIntervalMs()
                nextRoundAt.replaceAll { _, old -> if (interactive) minOf(old, deadline) else maxOf(old, deadline) }
            }
            wakeups.trySend(Unit)
        }
    }

    /** Called by network recovery when the active outbound stops responding on a healthy link. */
    fun triggerImmediateCheck() {
        if (isPausedForEnvironment) return
        nextRoundAt.clear()
        wakeups.trySend(Unit)
    }

    fun start() {
        if (worker?.isActive == true) return
        worker = scope.launch {
            while (isActive) {
                val waitMs = computeWaitMs()
                // Wait on timer or an explicit wakeup, whichever comes first.
                val woken = if (waitMs == null) {
                    wakeups.receive()
                    true
                } else withTimeoutOrNull(waitMs) { wakeups.receive(); true } ?: false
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

    private fun computeWaitMs(): Long? {
        if (isPausedForEnvironment) return null
        val minAt = nextRoundAt.values.minOrNull() ?: return null
        val maxWait = maxOf(allDownBackoffMs, effectiveRoundIntervalMs())
        return (minAt - clock()).coerceIn(100L, maxWait)
    }

    fun stop() {
        onSessionCancelled()
        worker?.cancel()
        worker = null
    }

    fun onSessionCancelled() {
        generation.incrementAndGet()
        roundJob?.cancel()
        roundJob = null
        policies.clear()
        cursors.clear()
        nextRoundAt.clear()
        _uiStates.value = emptyMap()
    }

    fun notifySessionChanged() {
        onSessionCancelled()
        wakeups.trySend(Unit)
    }

    fun notifyStrategyChanged() {
        // An earlier result must not switch a group after the user has chosen Manual.
        generation.incrementAndGet()
        roundJob?.cancel()
        nextRoundAt.clear()
        _uiStates.value = emptyMap()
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
            if (gen != generation.get()) return
            host.recordEvent("分组健康检查异常：${t.message ?: t.javaClass.simpleName}", isWarning = true)
            // A failed first pass has no scheduled groups yet. Retry unless superseded.
            delay(5_000L)
            if (gen == generation.get()) wakeups.trySend(Unit)
        }
    }

    private suspend fun runPass(gen: Long) {
        if (isPausedForEnvironment) return
        val session = host.activeSession()
        if (session == null || session.mode == ProxyMode.DIRECT) {
            if (policies.isNotEmpty() || _uiStates.value.isNotEmpty()) {
                policies.clear()
                nextRoundAt.clear()
                _uiStates.value = emptyMap()
            }
            return
        }
        val allStrategies = strategyProvider()
        if (!isSessionCurrent(gen, session.epoch, session.profileId)) return
        val nodeIds = session.config.nodes.map { it.id }.toSet()
        val custom = session.customGroups.groups.filter {
            it.compiledGroup.type == GroupType.SELECT && it.compiledGroup.members.size >= 2 &&
                it.def.strategy in setOf(CustomGroupStrategy.SMART, CustomGroupStrategy.FALLBACK)
        }.associateBy { it.def.id }
        val chainExitGroups = session.proxyChains.chains.filter { ch ->
            ch.available && ch.exitIsGroup && ch.exitGroup != null &&
                ch.exitGroup!!.type == GroupType.SELECT && ch.exitGroup!!.members.size >= 2 &&
                ch.def.exit.groupId?.let { session.customGroups.byId(it)?.def?.strategy } in
                    setOf(CustomGroupStrategy.SMART, CustomGroupStrategy.FALLBACK)
        }.associateBy { it.def.id }
        val managed = custom.values.map { it.compiledGroup } +
            chainExitGroups.values.mapNotNull { it.exitGroup } +
            session.config.groups.filter { g ->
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
        if (_uiStates.value.keys.any { it !in managedIds }) {
            _uiStates.value = _uiStates.value.filterKeys { it in managedIds }
        }
        cursors.keys.retainAll { it in managedIds }
        policies.keys.retainAll { it in managedIds }
        nextRoundAt.keys.retainAll { it in managedIds }

        val now = clock()
        val due = managed.filter { (nextRoundAt[it.id] ?: 0L) <= now }
        if (due.isEmpty()) return

        val membersByTag = session.customGroups.groups.flatMap { it.members }.associateByTo(mutableMapOf()) { it.outboundTag }
        // Detoured clones have their own probe tags but share the source node's service and throughput data.
        for (chain in chainExitGroups.values) {
            val source = session.customGroups.byId(chain.def.exit.groupId.orEmpty()) ?: continue
            for (exit in chain.exitNodes) {
                val member = source.members.firstOrNull {
                    it.sourceProfileId == exit.sourceProfileId && it.sourceNodeId == exit.sourceNodeId
                } ?: continue
                membersByTag[exit.outboundTag] = member
            }
        }
        val roundResults = mutableMapOf<String, Int?>()
        for (group in due) {
            if (!isSessionCurrent(gen, session.epoch, session.profileId)) return
            val cg = custom[group.id]
            val chainExit = chainExitGroups[group.id]
            // Anti-cascade guard: never probe or mark down a chain's exit group while its front relay group is down.
            if (chainExit != null) {
                val fgId = chainExit.frontGroupId
                if (fgId != null && _uiStates.value[fgId]?.allDown == true) {
                    nextRoundAt[group.id] = clock() + effectiveRoundIntervalMs()
                    continue
                }
            }
            val exitDef = chainExit?.def?.exit?.groupId?.let { session.customGroups.byId(it)?.def }
            val st = when (cg?.def?.strategy ?: exitDef?.strategy) {
                CustomGroupStrategy.FALLBACK -> GroupStrategy(GroupStrategy.MODE_FALLBACK)
                CustomGroupStrategy.SMART -> GroupStrategy(GroupStrategy.MODE_AUTO)
                else -> allStrategies[GroupStrategy.keyFor(session.profileId, group.id)] ?: GroupStrategy()
            }
            val managedCustom = cg != null || chainExit != null
            val members = if (managedCustom) group.members else group.members.filter { it in nodeIds }
            val selected = session.kernelGroups.firstOrNull { it.tag == group.id }?.selected?.takeIf { it.isNotBlank() }
                ?: session.selections[group.id]?.takeIf { it in group.members } ?: cg?.recommendedTag ?: group.members.firstOrNull()
            // Always check the active and highest-priority members; rotate the rest on large subscriptions.
            val sample = if (!managedCustom || members.size <= 6) members else {
                val offset = cursors[group.id] ?: 0
                cursors[group.id] = (offset + 4) % members.size
                (listOfNotNull(selected, members.first()) + List(4) { members[(offset + it) % members.size] }).distinct()
            }
            val leaves = sample.associateWith { if (cg == null) it else session.leaf(it) }
            val policy = policies[group.id]?.takeIf { it.memberNodeIds == members }
                ?: GroupHealthPolicy(group.id, members).also { policies[group.id] = it }

            // Probe each candidate member through the multi-target probe (absorbs single-site failure),
            // with bounded concurrency so manual tests and network recovery keep probe slots.
            val semaphore = Semaphore(probeConcurrency.coerceIn(1, 2))
            val results: Map<String, Int?> = coroutineScope {
                leaves.values.filterNotNull().distinct().filterNot { it in roundResults }.map { nodeId ->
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

            roundResults.putAll(results)
            val latest = host.activeSession() ?: return
            if (managedCustom && (latest.customGroups != session.customGroups || latest.proxyChains != session.proxyChains ||
                    latest.kernelGroups.firstOrNull { it.tag == group.id }?.selected !=
                        session.kernelGroups.firstOrNull { it.tag == group.id }?.selected ||
                    leaves.any { (tag, leaf) -> latest.leaf(tag) != leaf })) {
                triggerImmediateCheck()
                return
            }
            val delays = leaves.mapValues { (_, leaf) -> roundResults[leaf] }
            val pref = cg?.def?.smartPreference ?: exitDef?.smartPreference ?: SmartPreference.BALANCED
            val isSmartManaged = (cg?.def?.strategy == CustomGroupStrategy.SMART) ||
                (exitDef?.strategy == CustomGroupStrategy.SMART)
            val scores = if (isSmartManaged) {
                val service = cg?.def?.probeServiceId ?: cg?.def?.filter?.requireServiceId
                    ?: exitDef?.probeServiceId ?: exitDef?.filter?.requireServiceId
                buildMap<String, Double> {
                    for ((tag, leaf) in leaves) {
                        val latency = delays[tag] ?: continue
                        val member = membersByTag[leaf]
                        val sc = if (member != null) {
                            // A null score means the service is unavailable, not that the scorer is missing.
                            if (smartScoreWithPref != null) smartScoreWithPref.invoke(member, latency, service, pref)
                            else smartScore(member, latency, service)
                        } else {
                            SmartNodeScorer.score(
                                NodePerformanceSnapshot(session.profileId, tag, avgLatencyMs = latency),
                                null, null, service, pref,
                            )
                        }
                        sc?.let { put(tag, it) }
                    }
                }
            } else null
            policy.recordRound(if (scores == null) delays else delays.mapValues { (tag, ms) -> ms.takeIf { tag in scores } })
            val currentNodeId = if (managedCustom) selected else resolveNode(session.config, selected, members)
            val decision = policy.decide(st, currentNodeId, clock(), scores, leaves.keys)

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

            if (!isSessionCurrent(gen, session.epoch, session.profileId)) return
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
            val interval = if (decision.allDown) maxOf(allDownBackoffMs, effectiveRoundIntervalMs()) else effectiveRoundIntervalMs()
            nextRoundAt[group.id] = clock() + if (cg != null && st.mode == GroupStrategy.MODE_AUTO) {
                maxOf(interval, backgroundRoundIntervalMs)
            } else interval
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
        const val DEFAULT_BACKGROUND_ROUND_INTERVAL_MS = 60_000L
        const val DEFAULT_ALL_DOWN_INTERVAL_MS = 30_000L
        const val DEFAULT_PROBE_TIMEOUT_MS = 3_000L
        const val MAX_PROBE_CONCURRENCY = 2
    }
}
