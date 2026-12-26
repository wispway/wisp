package com.wisp.app.data

import com.wisp.core.model.WispJson
import com.wisp.core.policy.NodePerformanceSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File

@Serializable
data class NodeTestState(
    /** Keyed by `"$profileId|$nodeId"`. */
    val snapshots: Map<String, NodePerformanceSnapshot> = emptyMap(),
)

/**
 * Local store for layered node test metrics (v1.10.0):
 * latency burst / jitter / loss, exit IP / ASN / ISP, IPv4/IPv6, UDP relay, download Mbps,
 * and service reachability. Feeds [com.wisp.core.policy.SmartNodeScorer] and custom groups.
 */
class NodeTestStore(
    filesDir: File,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val file = File(filesDir, "node_tests.json")
    private val mutex = Mutex()
    private val _state = MutableStateFlow(NodeTestState())
    val state: StateFlow<NodeTestState> = _state.asStateFlow()

    suspend fun initialize() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val loaded = runCatching {
                if (file.isFile) WispJson.json.decodeFromString(NodeTestState.serializer(), file.readText())
                else NodeTestState()
            }.getOrDefault(NodeTestState())
            val pruned = prune(loaded, clock())
            _state.value = pruned
            if (pruned != loaded) runCatching { persistLocked(pruned) }
        }
    }

    fun current(): NodeTestState = prune(_state.value, clock())

    fun snapshot(profileId: String, nodeId: String): NodePerformanceSnapshot? =
        _state.value.snapshots[keyFor(profileId, nodeId)]?.fresh(clock())

    fun allSnapshots(): Map<String, NodePerformanceSnapshot> = current().snapshots

    suspend fun mergeUpdate(
        profileId: String,
        nodeId: String,
        sampledServices: Set<String> = emptySet(),
        transform: (NodePerformanceSnapshot) -> NodePerformanceSnapshot,
    ) = withContext(Dispatchers.IO) {
        if (profileId.isBlank() || nodeId.isBlank()) return@withContext
        mutex.withLock {
            val key = keyFor(profileId, nodeId)
            val now = clock()
            val current = pruneMap(_state.value.snapshots, now)
            val existing = current[key] ?: NodePerformanceSnapshot(profileId, nodeId)
            val sample = transform(existing)
            val serviceTimes = sample.serviceResults.mapValues { (id, status) ->
                if (id in sampledServices || existing.serviceResults[id] != status) now
                else existing.serviceTestedAt[id] ?: existing.testedAtMs
            }
            val updated = sample.copy(
                profileId = profileId, nodeId = nodeId, testedAtMs = now, serviceTestedAt = serviceTimes,
                latencyAt = if (sample.avgLatencyMs != existing.avgLatencyMs || sample.lossPercent != existing.lossPercent) now else sample.latencyAt,
                downloadAt = if (sample.downloadMbps != existing.downloadMbps) now else sample.downloadAt,
                udpAt = if (sample.udpSupported != existing.udpSupported) now else sample.udpAt,
                exitAt = if (sample.exitIp != existing.exitIp) now else sample.exitAt,
                stackAt = if (sample.ipv4Supported != existing.ipv4Supported || sample.ipv6Supported != existing.ipv6Supported) now else sample.stackAt,
            )
            val next = NodeTestState(current + (key to updated))
            _state.value = next
            runCatching { persistLocked(next) }
        }
    }

    suspend fun migrateNodeIds(profileId: String, remap: Map<String, String>): Boolean = withContext(Dispatchers.IO) {
        if (remap.isEmpty()) return@withContext true
        mutex.withLock {
            var changed = false
            val nextMap = LinkedHashMap<String, NodePerformanceSnapshot>(_state.value.snapshots.size)
            for ((k, v) in _state.value.snapshots) {
                if (v.profileId == profileId && v.nodeId in remap) {
                    val newId = remap.getValue(v.nodeId)
                    nextMap[keyFor(profileId, newId)] = v.copy(nodeId = newId)
                    changed = true
                } else {
                    nextMap[k] = v
                }
            }
            if (!changed) return@withContext true
            val next = NodeTestState(nextMap)
            _state.value = next
            runCatching { persistLocked(next) }.isSuccess
        }
    }

    suspend fun clearProfile(profileId: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val filtered = _state.value.snapshots.filterValues { it.profileId != profileId }
            if (filtered.size == _state.value.snapshots.size) return@withLock
            val next = NodeTestState(filtered)
            _state.value = next
            runCatching { persistLocked(next) }
        }
    }

    private fun persistLocked(state: NodeTestState) {
        writeTextAtomic(file, WispJson.json.encodeToString(NodeTestState.serializer(), state))
    }

    companion object {
        const val RETENTION_MS = 7L * 24 * 60 * 60 * 1000L

        fun keyFor(profileId: String, nodeId: String): String = "$profileId|$nodeId"

        private fun prune(state: NodeTestState, nowMs: Long): NodeTestState =
            NodeTestState(pruneMap(state.snapshots, nowMs))

        private fun pruneMap(
            map: Map<String, NodePerformanceSnapshot>,
            nowMs: Long,
        ): Map<String, NodePerformanceSnapshot> {
            return buildMap { map.forEach { (key, value) -> value.fresh(nowMs)?.let { put(key, it) } } }
        }

        // Normalize legacy records before the next write can move their snapshot timestamp.
        private fun NodePerformanceSnapshot.fresh(now: Long): NodePerformanceSnapshot? {
            val cutoff = now - RETENTION_MS
            if (testedAtMs < cutoff) return null
            fun valid(sample: Long?) = (sample ?: testedAtMs) >= cutoff
            val latency = valid(latencyAt)
            val exit = valid(exitAt)
            val stack = valid(stackAt)
            val services = serviceResults.filterKeys { valid(serviceTestedAt[it]) }
            return copy(
                serviceResults = services, serviceTestedAt = services.mapValues { serviceTestedAt[it.key] ?: testedAtMs },
                latencyAt = latencyAt ?: testedAtMs, exitAt = exitAt ?: testedAtMs, stackAt = stackAt ?: testedAtMs,
                udpAt = udpAt ?: testedAtMs, downloadAt = downloadAt ?: testedAtMs,
                avgLatencyMs = avgLatencyMs.takeIf { latency }, minLatencyMs = minLatencyMs.takeIf { latency },
                maxLatencyMs = maxLatencyMs.takeIf { latency }, jitterMs = jitterMs.takeIf { latency },
                lossPercent = if (latency) lossPercent else 0,
                downloadMbps = downloadMbps.takeIf { valid(downloadAt) }, udpSupported = udpSupported.takeIf { valid(udpAt) },
                ipv4Supported = ipv4Supported.takeIf { stack }, ipv6Supported = ipv6Supported.takeIf { stack },
                exitIp = exitIp.takeIf { exit }, exitCountryCode = exitCountryCode.takeIf { exit },
                exitRegion = exitRegion.takeIf { exit }, exitIsp = exitIsp.takeIf { exit }, exitAsn = exitAsn.takeIf { exit },
            )
        }
    }
}
