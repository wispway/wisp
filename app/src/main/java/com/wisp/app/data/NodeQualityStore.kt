package com.wisp.app.data

import com.wisp.core.model.Node
import com.wisp.core.model.WispConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class QualitySample(
    val atMs: Long,
    val ok: Boolean,
    val latencyMs: Int? = null,
)

@Serializable
data class NodeQualityRecord(
    val samples: List<QualitySample> = emptyList(),
)

@Serializable
data class NodeQualityState(
    val profiles: Map<String, Map<String, NodeQualityRecord>> = emptyMap(),
)

enum class NodeStability { UNKNOWN, STABLE, FLAKY, POOR }

data class NodeQualitySummary(
    val sampleCount: Int,
    val successCount: Int,
    val successRate: Float,
    val medianLatencyMs: Int?,
    val recentConsecutiveFailures: Int,
    val lastUpdatedMs: Long?,
    val stability: NodeStability,
) {
    val warningLabel: String?
        get() = when (stability) {
            NodeStability.POOR -> "近期不可用"
            NodeStability.FLAKY -> "近期不稳定"
            else -> null
        }

    val isDegraded: Boolean
        get() = stability == NodeStability.FLAKY || stability == NodeStability.POOR
}

/**
 * Passive sliding-window node quality ledger (v1.5.0).
 *
 * Strictly zero background probing: only consumes observations already produced by
 * user-initiated connectivity tests, active session recovery checks, and site diagnostics.
 */
class NodeQualityStore(
    filesDir: File,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val file = File(filesDir, "node_quality.json")
    private val tmpFile = File(filesDir, "node_quality.json.tmp")
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val _state = MutableStateFlow(NodeQualityState())
    val state: StateFlow<NodeQualityState> = _state.asStateFlow()

    suspend fun initialize() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val loaded = runCatching {
                if (file.isFile) json.decodeFromString(NodeQualityState.serializer(), file.readText())
                else NodeQualityState()
            }.getOrDefault(NodeQualityState())
            val pruned = pruneState(loaded, clock())
            _state.value = pruned
            if (pruned != loaded) runCatching { persistLocked(pruned) }
        }
    }

    fun current(): NodeQualityState = _state.value

    fun summary(profileId: String, nodeId: String, nowMs: Long = clock()): NodeQualitySummary {
        val rec = _state.value.profiles[profileId]?.get(nodeId) ?: return EMPTY_SUMMARY
        return summarize(rec.samples, nowMs)
    }

    fun summariesFor(
        profileId: String, nowMs: Long = clock(), remappedNodeIds: Map<String, String> = emptyMap(),
    ): Map<String, NodeQualitySummary> {
        val records = _state.value.profiles[profileId]?.remapped(remappedNodeIds, nowMs) ?: return emptyMap()
        if (records.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, NodeQualitySummary>(records.size)
        for ((nodeId, rec) in records) {
            val s = summarize(rec.samples, nowMs)
            if (s.sampleCount > 0) out[nodeId] = s
        }
        return out
    }

    suspend fun record(
        profileId: String,
        nodeId: String,
        ok: Boolean,
        latencyMs: Int? = null,
        atMs: Long = clock(),
    ) = withContext(Dispatchers.IO) {
        if (profileId.isBlank() || nodeId.isBlank()) return@withContext
        mutex.withLock {
            val cur = _state.value
            val prof = cur.profiles[profileId].orEmpty()
            val prev = prof[nodeId]?.samples.orEmpty()
            val sample = QualitySample(
                atMs = atMs,
                ok = ok,
                latencyMs = if (ok) latencyMs?.coerceAtLeast(1) else null,
            )
            val kept = pruneSamples(prev + sample, atMs)
            val nextProf = prof + (nodeId to NodeQualityRecord(kept))
            val next = cur.copy(profiles = cur.profiles + (profileId to nextProf))
            _state.value = next
            runCatching { persistLocked(next) }
        }
    }

    // A single update can remove the selected node and rename its fallback candidates.
    private fun Map<String, NodeQualityRecord>.remapped(
        remap: Map<String, String>, now: Long,
    ): Map<String, NodeQualityRecord> {
        if (remap.keys.none { it in this }) return this
        val result = LinkedHashMap<String, NodeQualityRecord>(size)
        for ((id, rec) in this) {
            val targetId = remap[id] ?: id
            val existing = result[targetId]
            result[targetId] = if (existing == null) rec
            else NodeQualityRecord(pruneSamples((existing.samples + rec.samples).sortedBy { it.atMs }, now))
        }
        return result
    }

    suspend fun migrateNodeIds(profileId: String, remap: Map<String, String>): Boolean = withContext(Dispatchers.IO) {
        if (remap.isEmpty()) return@withContext true
        mutex.withLock {
            val cur = _state.value
            val prof = cur.profiles[profileId] ?: return@withContext true
            val nextProf = prof.remapped(remap, clock())
            if (nextProf === prof) return@withContext true
            val next = cur.copy(profiles = cur.profiles + (profileId to nextProf))
            _state.value = next
            runCatching { persistLocked(next) }.isSuccess
        }
    }

    suspend fun clearProfile(profileId: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            if (profileId !in cur.profiles) return@withLock
            val next = cur.copy(profiles = cur.profiles - profileId)
            _state.value = next
            runCatching { persistLocked(next) }
        }
    }

    /**
     * Picks the best surviving fallback member when [lostNode] disappears from a SELECT group:
     * 1. Prefer surviving concrete nodes in the same region as [lostNode] (when classified).
     * 2. Prefer healthier nodes (STABLE > UNKNOWN > FLAKY > POOR) and higher success rate.
     * 3. Tie-break by lower historical median latency, preserving original member order when equal.
     */
    fun pickBestFallback(
        profileId: String,
        lostNode: Node?,
        candidates: List<String>,
        config: WispConfig,
        nowMs: Long = clock(),
        remappedNodeIds: Map<String, String> = emptyMap(),
    ): String? {
        if (candidates.isEmpty()) return null
        val nodesById = config.nodes.associateBy { it.id }
        val nodeCandidates = candidates.mapNotNull { id -> nodesById[id] }
        if (nodeCandidates.isEmpty()) return candidates.firstOrNull()

        val lostRegion = lostNode?.name?.let(NodeRegionClassifier::classify)
            ?.takeIf { it != NodeRegionClassifier.REGION_OTHER }
        val summaries = summariesFor(profileId, nowMs, remappedNodeIds)
        val orderIndex = candidates.withIndex().associate { it.value to it.index }

        fun stabilityRank(s: NodeQualitySummary?): Int = when (s?.stability) {
            NodeStability.STABLE -> 0
            null, NodeStability.UNKNOWN -> 1
            NodeStability.FLAKY -> 2
            NodeStability.POOR -> 3
        }

        val ranked = nodeCandidates.sortedWith(
            compareBy<Node> { node ->
                // Healthy same-region nodes come first; never pick a POOR same-region node over a healthy other-region node.
                val s = summaries[node.id]
                val sameRegion = lostRegion != null && NodeRegionClassifier.classify(node.name) == lostRegion
                when {
                    sameRegion && s?.stability != NodeStability.POOR -> 0
                    s?.stability != NodeStability.POOR -> 1
                    sameRegion -> 2
                    else -> 3
                }
            }
                .thenBy { stabilityRank(summaries[it.id]) }
                .thenByDescending { summaries[it.id]?.successRate ?: 0.5f }
                .thenBy { summaries[it.id]?.medianLatencyMs ?: Int.MAX_VALUE }
                .thenBy { orderIndex[it.id] ?: Int.MAX_VALUE },
        )
        return ranked.firstOrNull()?.id ?: candidates.firstOrNull()
    }

    private fun persistLocked(state: NodeQualityState) {
        file.parentFile?.mkdirs()
        tmpFile.writeText(json.encodeToString(NodeQualityState.serializer(), state))
        if (!tmpFile.renameTo(file)) {
            file.writeText(tmpFile.readText())
            runCatching { tmpFile.delete() }
        }
    }

    companion object {
        const val MAX_SAMPLES = 20
        const val WINDOW_MS = 14L * 86_400_000L

        val EMPTY_SUMMARY = NodeQualitySummary(
            sampleCount = 0,
            successCount = 0,
            successRate = 0f,
            medianLatencyMs = null,
            recentConsecutiveFailures = 0,
            lastUpdatedMs = null,
            stability = NodeStability.UNKNOWN,
        )

        fun pruneSamples(samples: List<QualitySample>, nowMs: Long): List<QualitySample> {
            val cutoff = nowMs - WINDOW_MS
            val fresh = samples.filter { it.atMs >= cutoff }
            return if (fresh.size <= MAX_SAMPLES) fresh else fresh.takeLast(MAX_SAMPLES)
        }

        fun pruneState(state: NodeQualityState, nowMs: Long): NodeQualityState {
            val nextProfiles = LinkedHashMap<String, Map<String, NodeQualityRecord>>()
            for ((pid, nodes) in state.profiles) {
                val keptNodes = LinkedHashMap<String, NodeQualityRecord>()
                for ((nid, rec) in nodes) {
                    val kept = pruneSamples(rec.samples, nowMs)
                    if (kept.isNotEmpty()) keptNodes[nid] = NodeQualityRecord(kept)
                }
                if (keptNodes.isNotEmpty()) nextProfiles[pid] = keptNodes
            }
            return NodeQualityState(nextProfiles)
        }

        fun summarize(samples: List<QualitySample>, nowMs: Long): NodeQualitySummary {
            val valid = pruneSamples(samples, nowMs)
            if (valid.isEmpty()) return EMPTY_SUMMARY
            val total = valid.size
            val okSamples = valid.filter { it.ok }
            val successCount = okSamples.size
            val rate = successCount.toFloat() / total.toFloat()

            var consecutiveFail = 0
            for (i in valid.lastIndex downTo 0) {
                if (!valid[i].ok) consecutiveFail++ else break
            }

            val latencies = okSamples.mapNotNull { it.latencyMs?.takeIf { ms -> ms > 0 } }.sorted()
            val median = if (latencies.isEmpty()) null else {
                val mid = latencies.size / 2
                if (latencies.size % 2 == 1) latencies[mid]
                else (latencies[mid - 1] + latencies[mid]) / 2
            }

            val stability = when {
                consecutiveFail >= 3 || (total >= 3 && rate < 0.40f) -> NodeStability.POOR
                consecutiveFail == 2 || (total >= 3 && rate < 0.75f) -> NodeStability.FLAKY
                successCount > 0 -> NodeStability.STABLE
                else -> NodeStability.UNKNOWN
            }

            return NodeQualitySummary(
                sampleCount = total,
                successCount = successCount,
                successRate = rate,
                medianLatencyMs = median,
                recentConsecutiveFailures = consecutiveFail,
                lastUpdatedMs = valid.lastOrNull()?.atMs,
                stability = stability,
            )
        }
    }
}
