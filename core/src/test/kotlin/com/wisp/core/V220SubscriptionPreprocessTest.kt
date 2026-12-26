package com.wisp.core

import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.parse.NodeRenameRule
import com.wisp.core.parse.SubscriptionIntelligence
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class V220SubscriptionPreprocessTest {

    private fun sampleNode(id: String, name: String, server: String = "hk1.edge.example", port: Int = 443) = Node(
        id = id,
        name = name,
        type = NodeTypes.VLESS,
        server = server,
        port = port,
        params = NodeParams(uuid = "12345678-1234-4234-8234-123456789abc"),
    )

    @Test
    fun nodeRenameRule_parsesAndAppliesLiteralAndRegexRules() {
        val raw = """
            [VIP] => 
            re:\s*\|\s*倍率\d+x =>
            香港 => HK
        """.trimIndent()
        val rules = NodeRenameRule.parseLines(raw)
        assertEquals(3, rules.size)
        assertFalse(rules[0].isRegex)
        assertTrue(rules[1].isRegex)

        val renamed = SubscriptionIntelligence.applyRenameRules("[VIP] 香港 01 | 倍率2x", rules)
        assertEquals("HK 01", renamed)

        // Blank result falls back safely to original name
        val keepNonEmpty = SubscriptionIntelligence.applyRenameRules("[VIP]", rules)
        assertEquals("[VIP]", keepNonEmpty)
    }

    @Test
    fun extractPlaceholderNodesAndFilter_supportsStripInfoNodesExcludeRegexAndRename() {
        val nodes = listOf(
            sampleNode("n1", "剩余流量：286 GB"),
            sampleNode("n2", "套餐到期：2027-01-01"),
            sampleNode("n3", "[机场A] 东京 01 1x"),
            sampleNode("n4", "[机场A] 东京 实验 0.1x"),
            sampleNode("n5", "[机场A] 新加坡 02 1x"),
        )
        val groups = listOf(
            Group(id = "g1", name = "节点选择", type = GroupType.SELECT, members = nodes.map { it.id }),
        )

        val res = SubscriptionIntelligence.extractPlaceholderNodesAndFilter(
            nodes = nodes,
            groups = groups,
            sourceUrl = "https://sub.provider.example/feed",
            excludeKeywords = emptyList(),
            stripInfoNodes = true,
            excludeRegex = "实验|0\\.1x",
            renameRules = listOf(NodeRenameRule("[机场A]", "")),
        )

        assertEquals(2, res.placeholderNodesRemoved)
        assertEquals(1, res.keywordFilteredCount)
        assertEquals(listOf("东京 01 1x", "新加坡 02 1x"), res.nodes.map { it.name })
        // Node IDs remain stable even after renaming
        assertEquals(listOf("n3", "n5"), res.nodes.map { it.id })
        assertEquals(listOf("n3", "n5"), res.groups.first().members)
        // Stripped info pseudo-nodes are preserved verbatim in notices
        assertEquals(2, res.notices.size)
        assertTrue(res.notices.any { it.text.contains("剩余流量") })
    }
}
