package com.wisp.app.data

import com.wisp.core.model.Node

/**
 * Pure JVM region classification and latency sorting helper for large node lists (v1.4.0).
 * Keeps single-node configs untouched; unlocks instant region filtering and latency sort for multi-node configs.
 */
object NodeRegionClassifier {
    const val FILTER_ALL = "__all__"
    const val FILTER_FAV = "__fav__"
    const val REGION_OTHER = "其他"

    private data class RegionRule(val label: String, val tokens: List<String>)

    private val rules = listOf(
        RegionRule("香港", listOf("香港", "🇭🇰", "hong kong", "hongkong", "hk", "hkg")),
        RegionRule("日本", listOf("日本", "🇯🇵", "东京", "大阪", "japan", "tokyo", "osaka", "jp", "jpn")),
        RegionRule("新加坡", listOf("新加坡", "狮城", "🇸🇬", "singapore", "sg", "sgp")),
        RegionRule("台湾", listOf("台湾", "台北", "🇹🇼", "taiwan", "taipei", "tw")),
        RegionRule("美国", listOf("美国", "洛杉矶", "硅谷", "圣何塞", "纽约", "西雅图", "🇺🇸", "united states", "america", "usa", "us", "lax", "sjc")),
        RegionRule("韩国", listOf("韩国", "首尔", "🇰🇷", "korea", "seoul", "kr")),
        RegionRule("英国", listOf("英国", "伦敦", "🇬🇧", "united kingdom", "london", "uk", "gb")),
        RegionRule("德国", listOf("德国", "法兰克福", "🇩🇪", "germany", "frankfurt", "de")),
    )

    private val shortCodes = rules.flatMap { it.tokens }
        .filter { token -> token.length <= 3 && token.all { it in 'a'..'z' } }
        .associateWith { Regex("(^|[^a-z])$it([^a-z]|$)") }

    fun classify(nodeName: String): String {
        val raw = nodeName.trim()
        if (raw.isEmpty()) return REGION_OTHER
        val lower = raw.lowercase()
        for (rule in rules) {
            for (tok in rule.tokens) {
                if (shortCodes[tok]?.containsMatchIn(lower) ?: lower.contains(tok)) return rule.label
            }
        }
        return REGION_OTHER
    }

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
