package com.wisp.core

import com.wisp.core.model.ChangeSummary
import com.wisp.core.model.ConfigDiff
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.Rule
import com.wisp.core.model.RuleSet
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.WispConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigDiffTest {
    private fun node(id: String, name: String, server: String = "example.com") =
        Node(id = id, name = name, type = "vless", server = server, port = 443, params = NodeParams(uuid = "uuid-$id"))

    private fun config(
        nodes: List<Node> = listOf(node("n1", "香港 01"), node("n2", "日本 01")),
        groups: List<Group> = listOf(Group(id = "g_default", name = "节点选择", type = GroupType.SELECT, members = nodes.map { it.id })),
        rules: List<Rule> = listOf(Rule("r_001", RuleTypes.MATCH, null, "g_default")),
        ruleSets: List<RuleSet> = emptyList(),
    ) = WispConfig(id = "p1", name = "配置", nodes = nodes, groups = groups, rules = rules, defaultProxy = "g_default", ruleSets = ruleSets)

    @Test fun identicalConfigsHaveEmptySummary() {
        val a = config()
        val summary = ConfigDiff.between(a, a)
        assertTrue(summary.isEmpty)
        assertEquals(0, summary.total)
        assertTrue(summary.items.isEmpty())
    }

    @Test fun nodeReorderAndRenameKeepIdentity() {
        val old = config()
        val reordered = config(
            nodes = listOf(node("n2", "改名节点"), node("n1", "香港 01")),
            groups = old.groups.map { it.copy(members = listOf("n2", "n1")) },
        )
        val summary = ConfigDiff.between(old, reordered)
        assertEquals(0, summary.nodesAdded)
        assertEquals(0, summary.nodesRemoved)
        assertEquals(1, summary.nodesChanged)
        // Group members changed order/name membership, so the group itself is reported changed too.
        assertEquals(1, summary.groupsChanged)
        assertEquals(2, summary.total)
        assertTrue(summary.items.any { it.kind == "node" && it.action == "changed" && it.label.startsWith("改名节点") })
        assertTrue(summary.items.any { it.kind == "group" && it.action == "changed" && it.label == "节点选择" })
        assertEquals(2, summary.items.size)
        assertFalse(summary.items.any { it.action == "removed" || it.action == "added" })
    }

    @Test fun nodeAddedRemovedChangedCountsAndLabels() {
        val old = config()
        val new = config(
            nodes = listOf(
                node("n2", "日本 01", server = "new.example.com"),
                node("n3", "美国 01"),
            ),
            groups = emptyList(),
        )
        val summary = ConfigDiff.between(old, new)
        assertEquals(1, summary.nodesAdded)
        assertEquals(1, summary.nodesRemoved)
        assertEquals(1, summary.nodesChanged)
        // Group membership changed; old default group removed and no new group.
        assertEquals(0, summary.groupsAdded)
        assertEquals(1, summary.groupsRemoved)
        assertTrue(summary.items.any { it.kind == "node" && it.action == "added" && it.label == "美国 01（vless）" })
        assertTrue(summary.items.any { it.kind == "node" && it.action == "removed" && it.label == "香港 01（vless）" })
        assertTrue(summary.items.any { it.kind == "node" && it.action == "changed" && it.label == "日本 01（vless）" })
        assertEquals(1, summary.items.count { it.kind == "node" && it.action == "changed" })
        assertEquals(1, summary.items.count { it.kind == "node" && it.action == "removed" && it.label == "香港 01（vless）" })
        assertEquals(1, summary.items.count { it.kind == "node" && it.action == "added" && it.label == "美国 01（vless）" })
        assertFalse(summary.items.any { it.kind == "group" && it.action == "changed" })
    }

    @Test fun ruleChangesUseMultisetSoDuplicatesAreCountedOnce() {
        val base = listOf(
            Rule("r_001", RuleTypes.DOMAIN_SUFFIX, "example.com", "DIRECT"),
            Rule("r_002", RuleTypes.MATCH, null, "g_default"),
        )
        val old = config(rules = base)

        val withDuplicate = config(rules = listOf(base[0].copy(id = "r_001"), base[0].copy(id = "r_009"), base[1]))
        val added = ConfigDiff.between(old, withDuplicate)
        assertEquals(1, added.rulesAdded)
        assertEquals(0, added.rulesChanged)
        assertEquals(0, added.rulesRemoved)
        assertTrue(added.items.any { it.kind == "rule" && it.action == "added" && it.label == "DOMAIN_SUFFIX example.com" })

        val removed = ConfigDiff.between(withDuplicate, config(rules = listOf(base[0], base[1])))
        assertEquals(1, removed.rulesRemoved)
        assertEquals(0, removed.rulesAdded)
    }

    @Test fun changedPrecedenceCountsEvenWhenTheSetIsIdentical() {
        val exact = Rule("r1", RuleTypes.DOMAIN, "shop.demo.test", "g_default")
        val suffix = Rule("r2", RuleTypes.DOMAIN_SUFFIX, "demo.test", "DIRECT")
        val match = Rule("r3", RuleTypes.MATCH, null, "g_default")
        val before = config(rules = listOf(exact, suffix, match))
        val after = config(rules = listOf(suffix, exact, match))
        val delta = ConfigDiff.between(before, after)
        assertEquals(2, delta.rulesChanged)
        assertEquals(2, delta.total)
        assertTrue(delta.items.all { it.action == "changed" && it.label.contains("顺序调整") })
        val inserted = config(rules = listOf(exact.copy(value = "other.test"), exact, suffix, match))
        assertEquals(0, ConfigDiff.between(before, inserted).rulesChanged)
    }

    @Test fun ruleTargetOrNoResolveChangeCountsAsDifferentRule() {
        val old = config(rules = listOf(Rule("r_001", RuleTypes.IP_CIDR, "10.0.0.0/8", "DIRECT", noResolve = null)))
        val new = config(rules = listOf(Rule("r_001", RuleTypes.IP_CIDR, "10.0.0.0/8", "DIRECT", noResolve = true)))
        val s = ConfigDiff.between(old, new)
        assertEquals(1, s.rulesAdded)
        assertEquals(1, s.rulesRemoved)
    }

    @Test fun groupAndRuleSetChangesAreNamed() {
        val old = config(
            ruleSets = listOf(RuleSet(id = "rs_1", name = "广告", behavior = "domain")),
        )
        val new = config(
            groups = listOf(
                Group(id = "g_default", name = "节点选择", type = GroupType.SELECT, members = listOf("n1", "n2")),
                Group(id = "g_new", name = "备用", type = GroupType.URL_TEST, members = listOf("n1")),
            ),
            ruleSets = listOf(RuleSet(id = "rs_2", name = "国内", behavior = "classical")),
        )
        val s = ConfigDiff.between(old, new)
        assertEquals(1, s.groupsAdded)
        assertEquals(1, s.ruleSetsAdded)
        assertEquals(1, s.ruleSetsRemoved)
        assertTrue(s.items.any { it.kind == "group" && it.action == "added" && it.label == "备用" })
        assertTrue(s.items.any { it.kind == "rule_set" && it.action == "added" && it.label == "国内" })
        assertTrue(s.items.any { it.kind == "rule_set" && it.action == "removed" && it.label == "广告" })
    }

    @Test fun itemsAreCappedButCountsStayExact() {
        val additions = (1..80).map { node("n_new_$it", "新增节点 $it") }
        val old = config(nodes = emptyList(), groups = emptyList(), rules = emptyList())
        val new = config(nodes = additions, groups = emptyList(), rules = emptyList())
        val s = ConfigDiff.between(old, new)
        assertEquals(80, s.nodesAdded)
        assertEquals(ConfigDiff.MAX_ITEMS, s.items.size)
        assertTrue(s.total > s.items.size)
    }

    @Test fun labelsStripNewlinesLongNamesAndNeverIncludeCredentials() {
        val longName = "节点\n名称\t" + "x".repeat(200)
        val old = config(nodes = emptyList(), groups = emptyList(), rules = emptyList())
        val new = config(nodes = listOf(node("n_secret", longName, server = "secret.example")), groups = emptyList(), rules = emptyList())
        val items = ConfigDiff.between(old, new).items
        val label = items.single().label
        assertFalse(label.contains('\n'))
        assertFalse(label.contains('\t'))
        assertTrue(label.length <= 80)
        assertFalse(label.contains("uuid-n_secret"))
        assertFalse(label.contains("secret.example"))
    }

    @Test fun emptySummaryHelpers() {
        val empty = ChangeSummary()
        assertTrue(empty.isEmpty)
        assertEquals(0, empty.total)
        val one = ChangeSummary(nodesAdded = 1, rulesRemoved = 2, ruleSetsChanged = 1)
        assertFalse(one.isEmpty)
        assertEquals(4, one.total)
    }
}
