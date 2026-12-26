package com.wisp.app.service.selection

import com.wisp.app.data.GroupStrategy
import kotlin.math.roundToInt

/**
 * Pure state machine for multi-node group health and selection (CONTRACT §11 B).
 *
 * - One probe round per node uses multi-target probing (NodeProbe.testNode): a single site failing
 *   never kills a node. Two consecutive failed rounds mark a node Down; two consecutive successful
 *   rounds mark it healthy again.
 * - FALLBACK picks the first non-Down member in priority order, switching back only after a higher
 *   priority node has recovered (i.e. cleared its Down state with consecutive successes).
 * - AUTO picks the lowest EWMA-delay non-Down member, keeping the current selection unless a candidate
 *   beats it by more than [toleranceMs] and the minimum switch interval has elapsed.
 * - When ALL candidates are Down, the current selection is kept (never DIRECT, never null).
 */
class GroupHealthPolicy(
    val groupId: String,
    initialMembers: List<String>,
    private val failThreshold: Int = DOWN_FAIL_ROUNDS,
    private val okThreshold: Int = RECOVERY_OK_ROUNDS,
    private val minAutoSwitchIntervalMs: Long = DEFAULT_MIN_AUTO_SWITCH_MS,
) {
    data class NodeHealthSnapshot(
        val failStreak: Int = 0,
        val okStreak: Int = 0,
        val down: Boolean = false,
        val ewmaDelayMs: Int? = null,
        val lastDelayMs: Int? = null,
    )

    data class Decision(
        val targetNodeId: String?,
        val allDown: Boolean,
        val changed: Boolean,
    )

    private class MutableHealth {
        var failStreak: Int = 0
        var okStreak: Int = 0
        var down: Boolean = false
        var ewmaDelayMs: Double? = null
        var lastDelayMs: Int? = null
    }

    private val lock = Any()
    private val health = mutableMapOf<String, MutableHealth>()

    var memberNodeIds: List<String> = initialMembers.distinct()
        private set

    private var lastAutoSwitchAtMs: Long? = null

    init {
        for (id in this.memberNodeIds) health[id] = MutableHealth()
    }

    fun updateMembers(members: List<String>) = synchronized(lock) {
        val clean = members.distinct()
        if (clean != memberNodeIds) {
            val removed = memberNodeIds.toSet() - clean.toSet()
            removed.forEach { health.remove(it) }
            clean.forEach { if (it !in health) health[it] = MutableHealth() }
            memberNodeIds = clean
        }
    }

    /** [delays] maps probed member node ID -> successful latency in ms or null when the multi-target round failed. */
    fun recordRound(delays: Map<String, Int?>) = synchronized(lock) {
        for (id in memberNodeIds) {
            if (!delays.containsKey(id)) continue
            val h = health.getOrPut(id) { MutableHealth() }
            val d = delays[id]
            if (d != null && d > 0) {
                h.okStreak += 1
                h.failStreak = 0
                h.lastDelayMs = d
                val prev = h.ewmaDelayMs
                h.ewmaDelayMs = if (prev == null) d.toDouble() else prev * 0.5 + d * 0.5
                if (h.down && h.okStreak >= okThreshold) h.down = false
            } else {
                h.failStreak += 1
                h.okStreak = 0
                if (h.failStreak >= failThreshold) h.down = true
            }
        }
    }

    fun snapshotHealth(): Map<String, NodeHealthSnapshot> = synchronized(lock) {
        memberNodeIds.associateWith { id ->
            val h = health.getValue(id)
            NodeHealthSnapshot(h.failStreak, h.okStreak, h.down, h.ewmaDelayMs?.roundToInt(), h.lastDelayMs)
        }
    }

    fun decide(
        strategy: GroupStrategy,
        currentSelectedNodeId: String?,
        nowMs: Long,
        scores: Map<String, Double>? = null,
        tested: Set<String>? = null,
    ): Decision = synchronized(lock) {
        if (!strategy.isAutoManaged || memberNodeIds.isEmpty()) {
            return@synchronized Decision(currentSelectedNodeId, allDown = false, changed = false)
        }
        val current = currentSelectedNodeId?.takeIf { it in memberNodeIds }
        val ordered = when (strategy.mode) {
            GroupStrategy.MODE_FALLBACK -> GroupStrategy.sanitizedPriority(strategy.priorityIds, memberNodeIds)
            else -> memberNodeIds
        }
        val nonDown = ordered.filter { !(health[it]?.down ?: false) }
        if (nonDown.isEmpty()) {
            // All candidates down: keep whatever is currently selected, never switch to DIRECT.
            return@synchronized Decision(currentSelectedNodeId, allDown = true, changed = false)
        }

        // One missed round is not enough to evict the current node, but a new target
        // must have actually answered this round. An old EWMA is not proof of reachability.
        val eligible = nonDown.filter {
            it == current || ((tested == null || it in tested) && (health[it]?.okStreak ?: 0) > 0)
        }
        if (eligible.isEmpty()) return@synchronized Decision(currentSelectedNodeId, allDown = false, changed = false)
        if (strategy.mode == GroupStrategy.MODE_FALLBACK) {
            val target = eligible.first()
            return@synchronized Decision(target, allDown = false, changed = current != target)
        }

        if (scores != null) {
            val best = eligible.filter { it in scores }.maxByOrNull { scores.getValue(it) }
                ?: return@synchronized Decision(current, allDown = true, changed = false)
            val oldScore = scores[current]
            val replace = current !in eligible || (oldScore != null && scores.getValue(best) >= oldScore + 5.0 &&
                lastAutoSwitchAtMs?.let { nowMs - it >= minAutoSwitchIntervalMs } != false)
            if (replace && best != current) lastAutoSwitchAtMs = nowMs
            return@synchronized Decision(if (replace) best else current, false, replace && best != current)
        }

        // AUTO: lowest EWMA delay beyond tolerance, or immediately away from a Down current node.
        val tolerance = strategy.toleranceMs.coerceIn(0, 1_000).toDouble()
        val withDelay = eligible.filter { health[it]?.ewmaDelayMs != null }
        val best: String = if (withDelay.isNotEmpty()) {
            withDelay.minBy { health[it]?.ewmaDelayMs ?: Double.MAX_VALUE }
        } else eligible.first()

        val currentHealth = current?.let { health[it] }
        val curDelay = currentHealth?.ewmaDelayMs
        val target: String = when {
            current == null || currentHealth?.down == true -> best
            best == current -> current
            curDelay == null -> current // never switch away from a working current node on unknown comparison
            else -> {
                val bestDelay = health[best]?.ewmaDelayMs ?: Double.MAX_VALUE
                val improvesBeyondTolerance = bestDelay + tolerance < curDelay
                val lastSwitch = lastAutoSwitchAtMs
                val cooldownElapsed = lastSwitch == null || nowMs - lastSwitch >= minAutoSwitchIntervalMs
                if (improvesBeyondTolerance && cooldownElapsed) best else current
            }
        }
        val changed = target != current
        if (changed) lastAutoSwitchAtMs = nowMs
        Decision(target, allDown = false, changed = changed)
    }

    companion object {
        const val DOWN_FAIL_ROUNDS = 2
        const val RECOVERY_OK_ROUNDS = 2
        const val DEFAULT_MIN_AUTO_SWITCH_MS = 10_000L
    }
}
