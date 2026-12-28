package com.wisp.app.data

import com.wisp.core.compile.ProbeOutboundSpec
import com.wisp.core.compile.ProbeSource
import com.wisp.core.model.Node
import kotlinx.serialization.json.Json
import java.security.MessageDigest

/** Result key isolated by profile id, node id and effective connection-parameter hash (CONTRACT §12.2). */
data class ProbeNodeKey(val profileId: String, val nodeId: String, val paramHash: String)

/** One imported profile (source group) inside an immutable probe catalog snapshot. */
data class ProbeCatalogEntry(
    val key: ProbeNodeKey,
    /** Outbound tag inside the isolated probe config; identical for equivalent connections. */
    val outboundTag: String,
    val connectionHash: String,
    val node: Node,
    val source: ProbeSource? = null,
) {
    fun outboundSpec() = ProbeOutboundSpec(outboundTag, node, source)
}

data class ProbeSourceGroup(
    val profileId: String,
    val profileName: String,
    val isSubscription: Boolean,
    val urlHost: String?,
    /** Full URL kept only for the read-only address check; UI renders [urlHost] only. */
    val sourceUrl: String?,
    val revision: String,
    val entries: List<ProbeCatalogEntry>,
)

/** Immutable snapshot of all imported sources (subscriptions, manual imports and local files). */
data class ProbeCatalog(
    val sources: List<ProbeSourceGroup>,
    val capturedAtMs: Long,
) {
    val entries: List<ProbeCatalogEntry> by lazy { sources.flatMap { it.entries } }
    val entryKeys: Set<ProbeNodeKey> by lazy { entries.map { it.key }.toSet() }
    val relayConnections by lazy {
        entries.asSequence().filter { it.node.detour != null }.associate { it.key to it.connectionHash }
    }
    val subscriptions: List<ProbeSourceGroup> by lazy { sources.filter { it.isSubscription } }

    private val bySource by lazy { sources.associate { src -> src.profileId to src.entries.associateBy { it.key.nodeId } } }

    // Never serialize or hash every node on the UI thread for each arriving latency.
    fun keyFor(profileId: String, node: Node): ProbeNodeKey? {
        val entry = bySource[profileId]?.get(node.id) ?: return null
        return entry.key.takeIf { entry.node == node || entry.node.copy(name = node.name) == node }
    }

    fun outboundsFor(keys: Set<ProbeNodeKey>): List<ProbeOutboundSpec> = entries
        .filter { it.key in keys }
        .distinctBy { it.connectionHash }
        .map { it.outboundSpec() }

    companion object {
        val EMPTY = ProbeCatalog(emptyList(), 0L)
    }
}

sealed interface AddressCheckState {
    data object Untested : AddressCheckState
    data object Checking : AddressCheckState
    data object Reachable : AddressCheckState
    data class Failed(val reason: String) : AddressCheckState
    data object Cancelled : AddressCheckState
}

/** Home-row / detail summary derived from the same state map that node rows read. */
data class ConnectivitySummary(
    val total: Int,
    val completed: Int,
    val ok: Int,
    val running: Boolean,
    val testedAny: Boolean,
    val hasFailures: Boolean,
)

data class ConnectivityUiState(
    val catalog: ProbeCatalog = ProbeCatalog.EMPTY,
    val results: Map<ProbeNodeKey, SpeedState> = emptyMap(),
    /** Keyed by profileId; only subscription sources ever receive address entries. */
    val addresses: Map<String, AddressCheckState> = emptyMap(),
    val running: Boolean = false,
    val runId: Long = 0L,
    val preparing: Boolean = false,
    val testingOne: Boolean = false,
    val lastFinishedAtMs: Long? = null,
    val lastRunCancelled: Boolean = false,
    val probeError: String? = null,
    val runKeys: Set<ProbeNodeKey> = emptySet(),
) {
    val measuredInRun: Int get() = runKeys.count { key ->
        val outcome = results[key]
        outcome is SpeedState.Success || outcome is SpeedState.Failed
    }

    val summary: ConnectivitySummary
        get() {
            val keys = catalog.entryKeys
            var completed = 0
            var ok = 0
            var testedAny = false
            var failures = 0
            for ((key, state) in results) {
                if (key !in keys) continue
                when (state) {
                    is SpeedState.Success -> {
                        completed++; ok++; testedAny = true
                    }
                    is SpeedState.Failed -> {
                        completed++; failures++; testedAny = true
                    }
                    is SpeedState.Cancelled -> Unit
                    is SpeedState.Testing -> {
                        testedAny = true
                    }
                    is SpeedState.Untested -> Unit
                }
            }
            return ConnectivitySummary(
                total = keys.size,
                completed = completed,
                ok = ok,
                running = running,
                testedAny = testedAny,
                hasFailures = failures > 0,
            )
        }

    fun stateFor(profileId: String, node: Node): SpeedState =
        catalog.keyFor(profileId, node)?.let { results[it] } ?: SpeedState.Untested

    /** Convenience map for legacy row widgets keyed by node id within one profile. */
    fun statesByNodeId(profileId: String, nodes: List<Node>): Map<String, SpeedState> =
        buildMap(nodes.size) {
            for (node in nodes) put(node.id, stateFor(profileId, node))
        }
}

private val canonicalNodeJson = Json {
    encodeDefaults = true
    explicitNulls = false
}

/**
 * Canonical fingerprint of connection parameters only (excludes display name and node id).
 * Renaming a node does not invalidate latency; editing server/port/uuid/password/SNI/etc. does.
 */
fun nodeParamHash(node: Node): String =
    sha256Hex(canonicalNodeJson.encodeToString(Node.serializer(), node.copy(id = "", name = "")))

fun connectionOutboundTag(connectionHash: String): String = "x_" + connectionHash.take(28)

fun sha256Hex(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

/** Pure builder shared by AppGraph and JVM tests. `configs` must already carry effective node prefs. */
fun buildProbeCatalog(
    profiles: List<ProfileSummary>,
    configsById: Map<String, com.wisp.core.model.WispConfig>,
    capturedAtMs: Long,
    selections: Map<String, Map<String, String>> = emptyMap(),
): ProbeCatalog {
    val groups = profiles.mapNotNull { summary ->
        val config = configsById[summary.id] ?: return@mapNotNull null
        val source = if (config.nodes.any { it.detour != null }) {
            ProbeSource(config, selections[summary.id].orEmpty())
        } else null
        val scopeHash = source?.let { sha256Hex("${summary.id}|${summary.revision}|${it.selections.toSortedMap()}") }
        val entries = config.nodes.map { node ->
            val hash = nodeParamHash(node)
            // A group ID can name different relays in different profiles or revisions.
            val connection = if (node.detour == null) hash else sha256Hex("$scopeHash|$hash")
            ProbeCatalogEntry(
                key = ProbeNodeKey(summary.id, node.id, hash),
                outboundTag = connectionOutboundTag(connection),
                connectionHash = connection,
                source = if (node.detour != null) source else null,
                node = node,
            )
        }
        ProbeSourceGroup(
            profileId = summary.id,
            profileName = summary.name,
            isSubscription = !summary.sourceUrl.isNullOrBlank(),
            urlHost = summary.sourceHost ?: hostOfUrl(summary.sourceUrl),
            sourceUrl = summary.sourceUrl,
            revision = summary.revision,
            entries = entries,
        )
    }
    return ProbeCatalog(groups, capturedAtMs)
}
