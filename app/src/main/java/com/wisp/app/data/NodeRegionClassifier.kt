package com.wisp.app.data

import com.wisp.core.model.Node
import com.wisp.core.policy.NodeRegion

/**
 * Region classification and latency sorting helper for node lists (delegates to pure-JVM [NodeRegion]).
 */
object NodeRegionClassifier {
    const val FILTER_ALL = "__all__"
    const val FILTER_FAV = "__fav__"
    const val REGION_OTHER = NodeRegion.REGION_OTHER

    fun classify(nodeName: String): String = NodeRegion.classify(nodeName)

    /** Returns non-empty region pills ordered by frequency (excluding OTHER unless mixed). */
    fun availableRegions(nodes: List<Node>): List<String> {
        val counts = LinkedHashMap<String, Int>()
        for (n in nodes) {
            val r = classify(n.name)
            counts[r] = (counts[r] ?: 0) + 1
        }
        val named = counts.entries
            .filter { it.key != REGION_OTHER }
            .sortedByDescending { it.value }
            .map { it.key }
        if (named.isEmpty()) return emptyList()
        return if (REGION_OTHER in counts) named + REGION_OTHER else named
    }

    /** Filters by region/favorite/hideUnreachable and sorts (pinned first, optional latency + reliability ascending). */
    fun filterAndSort(
        nodes: List<Node>,
        filterKey: String,
        prefsById: Map<String, NodePref>,
        speedById: Map<String, SpeedState>,
        sortByLatency: Boolean,
        hideUnreachable: Boolean,
        qualityById: Map<String, NodeQualitySummary> = emptyMap(),
    ): List<Node> {
        val filtered = nodes.filter { node ->
            val pref = prefsById[node.id]
            val passFilter = when (filterKey) {
                FILTER_ALL -> true
                FILTER_FAV -> pref?.favorite == true
                else -> classify(node.name) == filterKey
            }
            if (!passFilter) return@filter false
            !hideUnreachable || speedById[node.id] is SpeedState.Success
        }
        if (!sortByLatency) return filtered
        return filtered.sortedWith(
            compareByDescending<Node> { prefsById[it.id]?.pinned == true }
                .thenBy { node ->
                    val live = speedById[node.id]
                    val quality = qualityById[node.id]
                    when {
                        live is SpeedState.Success && quality?.stability != NodeStability.POOR -> 0
                        live is SpeedState.Success -> 1
                        quality?.stability == NodeStability.STABLE && quality.medianLatencyMs != null -> 2
                        quality == null || quality.stability == NodeStability.UNKNOWN -> 3
                        quality.stability == NodeStability.FLAKY -> 4
                        else -> 5
                    }
                }
                .thenBy { node ->
                    (speedById[node.id] as? SpeedState.Success)?.delayMs
                        ?: qualityById[node.id]?.medianLatencyMs
                        ?: Int.MAX_VALUE
                }
                .thenByDescending { node -> qualityById[node.id]?.successRate ?: 0.5f }
                .thenBy { it.name.lowercase() },
        )
    }
}
