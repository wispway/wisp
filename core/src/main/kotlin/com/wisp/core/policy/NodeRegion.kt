package com.wisp.core.policy

/**
 * Pure-JVM canonical region classifier shared by `:core` custom strategy groups and `:app` node filters.
 */
object NodeRegion {
    const val REGION_HK = "香港"
    const val REGION_JP = "日本"
    const val REGION_SG = "新加坡"
    const val REGION_TW = "台湾"
    const val REGION_US = "美国"
    const val REGION_KR = "韩国"
    const val REGION_UK = "英国"
    const val REGION_DE = "德国"
    const val REGION_OTHER = "其他"

    val NAMED_REGIONS: List<String> = listOf(
        REGION_HK, REGION_JP, REGION_SG, REGION_TW, REGION_US, REGION_KR, REGION_UK, REGION_DE,
    )

    private data class RegionRule(val label: String, val tokens: List<String>)

    private val rules = listOf(
        RegionRule(REGION_HK, listOf("香港", "🇭🇰", "hong kong", "hongkong", "hk", "hkg")),
        RegionRule(REGION_JP, listOf("日本", "🇯🇵", "东京", "大阪", "japan", "tokyo", "osaka", "jp", "jpn")),
        RegionRule(REGION_SG, listOf("新加坡", "狮城", "🇸🇬", "singapore", "sg", "sgp")),
        RegionRule(REGION_TW, listOf("台湾", "台北", "🇹🇼", "taiwan", "taipei", "tw")),
        RegionRule(REGION_US, listOf("美国", "洛杉矶", "硅谷", "圣何塞", "纽约", "西雅图", "🇺🇸", "united states", "america", "los angeles", "san jose", "silicon valley", "new york", "seattle", "dallas", "usa", "us", "lax", "sjc")),
        RegionRule(REGION_KR, listOf("韩国", "首尔", "🇰🇷", "korea", "seoul", "kr")),
        RegionRule(REGION_UK, listOf("英国", "伦敦", "🇬🇧", "united kingdom", "london", "uk", "gb")),
        RegionRule(REGION_DE, listOf("德国", "法兰克福", "🇩🇪", "germany", "frankfurt", "de")),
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
}
