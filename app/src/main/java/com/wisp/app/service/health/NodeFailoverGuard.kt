package com.wisp.app.service.health

import com.wisp.app.corebridge.CoreGroup
import com.wisp.app.data.NodeQualitySummary
import com.wisp.app.data.NodeRegionClassifier
import com.wisp.app.data.NodeStability
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.Reserved
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class FailoverCandidateGroup(
    val group: Group,
    val failedNodeId: String,
    val backupNodeIds: List<String>,
    val selectionPath: Map<String, String>,
)

data class FailoverDecision(
    val groupId: String,
    val groupName: String,
    val failedNodeId: String,
    val targetNodeId: String,
    val targetNodeName: String,
    val latencyMs: Int,
)

/**
 * Weak-network auto-failover guard for SELECT groups inheriting the global setting:
 * - Fires only after the active node fails probing on a verified healthy physical link.
 * - Never switches to DIRECT/REJECT, never switches on single-node profiles, never switches to
 *   an unresponsive backup, and enforces a 90s cooldown to prevent oscillation.
 */
class NodeFailoverGuard(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val maxProbeCandidates: Int = MAX_PROBE_CANDIDATES,
) {
    private val mutex = Mutex()
    private data class Switch(val epoch: Long, val atMs: Long)
    @Volatile private var lastSwitch: Switch? = null

    fun isInCooldown(epoch: Long, nowMs: Long = clock()): Boolean {
        val last = lastSwitch ?: return false
        return last.epoch == epoch && nowMs - last.atMs < cooldownMs
    }

    /** Called under the controller gate. A command returning normally is not a kernel acknowledgement. */
    fun confirmSwitch(
        epoch: Long,
        candidate: FailoverCandidateGroup,
        decision: FailoverDecision,
        kernelGroups: List<CoreGroup>,
    ): Boolean {
        if (decision.groupId != candidate.group.id || decision.failedNodeId != candidate.failedNodeId ||
            candidate.selectionPath[decision.groupId] != decision.failedNodeId || decision.targetNodeId !in candidate.backupNodeIds
        ) return false
        for ((id, previous) in candidate.selectionPath) {
            val expected = if (id == decision.groupId) decision.targetNodeId else previous
            val live = kernelGroups.singleOrNull { it.tag == id } ?: return false
            if (live.selected != expected || (id == decision.groupId && !live.selectable)) return false
        }
        lastSwitch = Switch(epoch, clock())
        return true
    }

    /**
     * Walks from [WispConfig.defaultProxy] along active selections to find the concrete SELECT
     * group currently selecting [failedNodeId], returning concrete backup node IDs.
     */
    fun findCandidateGroup(
        config: WispConfig,
        kernelGroups: List<CoreGroup>,
        selections: Map<String, String>,
        failedNodeId: String,
    ): FailoverCandidateGroup? {
        if (config.nodes.size < 2) return null
        val nodeIds = config.nodes.mapTo(HashSet()) { it.id }
        nodeIds.removeAll(setOf(Targets.DIRECT, Reserved.DIRECT_OUTBOUND, Targets.REJECT))
        if (nodeIds.size < 2 || failedNodeId !in nodeIds) return null

        val groupsById = config.groups.associateBy { it.id }
        val path = linkedMapOf<String, String>()
        var cur = config.defaultProxy
        while (path.size < 12 && cur !in path) {
            val g = groupsById[cur] ?: return null
            // A reload can temporarily clear groups. Never mistake a saved/default pick for live proof.
            val live = kernelGroups.singleOrNull { it.tag == g.id } ?: return null
            val selected = live.selected
            if (selected !in g.members) return null
            if (g.type == GroupType.SELECT && (!live.selectable || (selections[g.id] ?: selected) != selected)) return null
            path[g.id] = selected
            if (g.type == GroupType.SELECT && selected == failedNodeId) {
                val available = live.items.mapTo(HashSet()) { it.tag }
                val backups = g.members.filter { m ->
                    m != failedNodeId && m in nodeIds && (available.isEmpty() || m in available)
                }.distinct()
                return if (backups.isEmpty()) null else FailoverCandidateGroup(g, failedNodeId, backups, path)
            }
            cur = selected
        }
        return null
    }

    /**
     * Orders backup node candidates preferring healthy/stable nodes, same region when healthy,
     * higher success rate, and lower historical median latency.
     */
    fun rankBackups(
        failedNode: Node?,
        backupIds: List<String>,
        config: WispConfig,
        qualitySummaries: Map<String, NodeQualitySummary>,
    ): List<Node> {
        val nodesById = config.nodes.associateBy { it.id }
        val candidates = backupIds.mapNotNull { nodesById[it] }
        if (candidates.size <= 1) return candidates
        val failedRegion = failedNode?.name?.let(NodeRegionClassifier::classify)
            ?.takeIf { it != NodeRegionClassifier.REGION_OTHER }
        val orderIdx = backupIds.withIndex().associate { it.value to it.index }

        fun stabilityRank(s: NodeQualitySummary?): Int = when (s?.stability) {
            NodeStability.STABLE -> 0
            null, NodeStability.UNKNOWN -> 1
            NodeStability.FLAKY -> 2
            NodeStability.POOR -> 3
        }

        return candidates.sortedWith(
            compareBy<Node> { node ->
                val s = qualitySummaries[node.id]
                val sameRegion = failedRegion != null && NodeRegionClassifier.classify(node.name) == failedRegion
                when {
                    sameRegion && s?.stability != NodeStability.POOR -> 0
                    s?.stability != NodeStability.POOR -> 1
                    sameRegion -> 2
                    else -> 3
                }
            }
                .thenBy { stabilityRank(qualitySummaries[it.id]) }
                .thenByDescending { qualitySummaries[it.id]?.successRate ?: 0.5f }
                .thenBy { qualitySummaries[it.id]?.medianLatencyMs ?: Int.MAX_VALUE }
                .thenBy { orderIdx[it.id] ?: Int.MAX_VALUE },
        )
    }

    /**
     * Evaluates up to [maxProbeCandidates] ranked backup nodes via [probeCandidate].
     * Returns a proposal only. A rejected, stale or cancelled switch must not spend the cooldown.
     */
    suspend fun evaluate(
        epoch: Long,
        candidateGroup: FailoverCandidateGroup,
        config: WispConfig,
        qualitySummaries: Map<String, NodeQualitySummary>,
        probeCandidate: suspend (nodeId: String) -> Int?,
    ): FailoverDecision? = mutex.withLock {
        currentCoroutineContext().ensureActive()
        if (isInCooldown(epoch)) return@withLock null
        val failedNode = config.nodes.firstOrNull { it.id == candidateGroup.failedNodeId }
        val ranked = rankBackups(failedNode, candidateGroup.backupNodeIds, config, qualitySummaries)
            .take(maxProbeCandidates)
        for (candidate in ranked) {
            val latency = probeCandidate(candidate.id)
            currentCoroutineContext().ensureActive()
            if (latency != null && latency > 0) {
                return@withLock FailoverDecision(
                    groupId = candidateGroup.group.id,
                    groupName = candidateGroup.group.name,
                    failedNodeId = candidateGroup.failedNodeId,
                    targetNodeId = candidate.id,
                    targetNodeName = candidate.name,
                    latencyMs = latency,
                )
            }
        }
        null
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 90_000L
        const val MAX_PROBE_CANDIDATES = 3
    }
}

/** Pure weekly Wi-Fi-only check gate for built-in policy data hot-updates (v1.9.0). */
object PolicyDataAutoCheckPolicy {
    const val INTERVAL_MS = 7L * 24 * 60 * 60 * 1000L

    fun shouldCheck(nowMs: Long, lastCheckedAtMs: Long, onWifi: Boolean): Boolean {
        if (!onWifi) return false
        return delayUntilNextCheck(nowMs, lastCheckedAtMs) == 0L
    }

    fun delayUntilNextCheck(nowMs: Long, lastCheckedAtMs: Long): Long {
        if (lastCheckedAtMs <= 0L || lastCheckedAtMs > nowMs) return 0L
        return (INTERVAL_MS - (nowMs - lastCheckedAtMs)).coerceAtLeast(0L)
    }
}
