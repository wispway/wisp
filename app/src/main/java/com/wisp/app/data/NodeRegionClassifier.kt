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

    fun classify(nodeName: String): String {
        val raw = nodeName.trim()
        if (raw.isEmpty()) return REGION_OTHER
        val lower = raw.lowercase()
        for (rule in rules) {
            for (tok in rule.tokens) {
                if (tok.length <= 3 && tok.all { it in 'a'..'z' }) {
                    // Word-boundary match for short ASCII region codes (HK, JP, SG, US, TW, KR, UK, DE)
                    val regex = Regex("(^|[^a-z])$tok([^a-z]|$)")
                    if (regex.containsMatchIn(lower)) return rule.label
                } else {
                    if (lower.contains(tok)) return rule.label
                }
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

    /** Filters by region/favorite/hideUnreachable and sorts (pinned first, optional latency ascending). */
    fun filterAndSort(
        nodes: List<Node>,
        filterKey: String,
        prefsById: Map<String, NodePref>,
        speedById: Map<String, SpeedState>,
        sortByLatency: Boolean,
        hideUnreachable: Boolean,
    ): List<Node> {
        val filtered = nodes.filter { node ->
            val pref = prefsById[node.id]
            val passFilter = when (filterKey) {
                FILTER_ALL -> true
                FILTER_FAV -> pref?.favorite == true
                else -> classify(node.name) == filterKey
            }
            if (!passFilter) return@filter false
            if (hideUnreachable) {
                val sp = speedById[node.id]
                if (sp is SpeedState.Failed) return@filter false
            }
            true
        }
        if (!sortByLatency) return filtered
        return filtered.sortedWith(
            compareByDescending<Node> { prefsById[it.id]?.pinned == true }
                .thenBy { node ->
                    when (speedById[node.id]) {
                        is SpeedState.Success -> 0
                        else -> 1
                    }
                }
                .thenBy { node ->
                    (speedById[node.id] as? SpeedState.Success)?.delayMs ?: Int.MAX_VALUE
                }
                .thenBy { it.name.lowercase() },
        )
    }
}
