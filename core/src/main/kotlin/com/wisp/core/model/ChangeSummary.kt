package com.wisp.core.model

import kotlinx.serialization.Serializable

/** One visible change in an update summary; labels never include credentials or full URLs. */
@Serializable
data class ChangeItem(
    /** node / group / rule / rule_set */
    val kind: String,
    /** added / removed / changed */
    val action: String,
    val label: String,
)

/** Added / removed / changed counts for an update, with a bounded detail list (PRD §3.5 C). */
@Serializable
data class ChangeSummary(
    val nodesAdded: Int = 0,
    val nodesRemoved: Int = 0,
    val nodesChanged: Int = 0,
    val groupsAdded: Int = 0,
    val groupsRemoved: Int = 0,
    val groupsChanged: Int = 0,
    val rulesAdded: Int = 0,
    val rulesRemoved: Int = 0,
    val rulesChanged: Int = 0,
    val ruleSetsAdded: Int = 0,
    val ruleSetsRemoved: Int = 0,
    val ruleSetsChanged: Int = 0,
    val items: List<ChangeItem> = emptyList(),
) {
    val total: Int
        get() = nodesAdded + nodesRemoved + nodesChanged +
            groupsAdded + groupsRemoved + groupsChanged +
            rulesAdded + rulesRemoved + rulesChanged +
            ruleSetsAdded + ruleSetsRemoved + ruleSetsChanged
    val isEmpty: Boolean get() = total == 0
}

object ConfigDiff {
    const val MAX_ITEMS = 60
    private const val MAX_LABEL = 60

    fun between(old: WispConfig, new: WispConfig): ChangeSummary {
        val items = mutableListOf<ChangeItem>()
        fun add(kind: String, action: String, label: String) {
            if (items.size < MAX_ITEMS) items += ChangeItem(kind, action, safe(label))
        }
        var na = 0; var nr = 0; var nc = 0
        diffById(old.nodes, new.nodes, { it.id }, { nodeLabel(it) }) { a, r, c, o, n ->
            na = a; nr = r; nc = c
            when {
                o != null && n == null -> add("node", "removed", nodeLabel(o))
                o == null && n != null -> add("node", "added", nodeLabel(n))
                o != null && n != null -> add("node", "changed", nodeLabel(n))
            }
        }
        var ga = 0; var gr = 0; var gc = 0
        diffById(old.groups, new.groups, { it.id }, { it.name }) { a, r, c, o, n ->
            ga = a; gr = r; gc = c
            when {
                o != null && n == null -> add("group", "removed", o.name)
                o == null && n != null -> add("group", "added", n.name)
                o != null && n != null -> add("group", "changed", n.name)
            }
        }
        var ra = 0; var rr = 0; var rc = 0
        val oldRules = old.rules.map { ruleCanonical(it) }
        val newRules = new.rules.map { ruleCanonical(it) }
        // Compare the relative order of shared occurrences only: inserting a rule at the
        // top must not make every rule below it look modified. Duplicates retain FIFO order.
        val shared = ArrayList<String>(minOf(oldRules.size, newRules.size))
        val oldCounts = oldRules.groupingBy { it }.eachCount().toMutableMap()
        for (r in newRules) {
            val k = oldCounts[r] ?: 0
            if (k > 0) {
                oldCounts[r] = k - 1
                shared += r
            } else {
                ra++
                add("rule", "added", ruleLabel(r))
            }
        }
        val newCounts = newRules.groupingBy { it }.eachCount()
        val residualNew = newCounts.toMutableMap()
        var position = 0
        for (r in oldRules) {
            val k = residualNew[r] ?: 0
            if (k > 0) {
                residualNew[r] = k - 1
                if (r != shared[position++]) {
                    rc++
                    add("rule", "changed", "顺序调整  ${ruleLabel(r)}")
                }
            } else {
                rr++
                add("rule", "removed", ruleLabel(r))
            }
        }
        var sa = 0; var sr = 0; var sc = 0
        diffById(old.ruleSets, new.ruleSets, { it.id }, { it.name.ifBlank { it.id } }) { a, r, c, o, n ->
            sa = a; sr = r; sc = c
            when {
                o != null && n == null -> add("rule_set", "removed", o.name.ifBlank { o.id })
                o == null && n != null -> add("rule_set", "added", n.name.ifBlank { n.id })
                o != null && n != null -> add("rule_set", "changed", n.name.ifBlank { n.id })
            }
        }
        return ChangeSummary(
            nodesAdded = na, nodesRemoved = nr, nodesChanged = nc,
            groupsAdded = ga, groupsRemoved = gr, groupsChanged = gc,
            rulesAdded = ra, rulesRemoved = rr, rulesChanged = rc,
            ruleSetsAdded = sa, ruleSetsRemoved = sr, ruleSetsChanged = sc,
            items = items,
        )
    }

    private inline fun <T> diffById(
        old: List<T>,
        new: List<T>,
        id: (T) -> String,
        label: (T) -> String,
        sink: (added: Int, removed: Int, changed: Int, old: T?, new: T?) -> Unit,
    ) {
        val oldMap = old.associateBy(id)
        val newMap = new.associateBy(id)
        var added = 0; var removed = 0; var changed = 0
        for ((key, o) in oldMap) {
            val n = newMap[key]
            if (n == null) {
                removed++
                sink(added, removed, changed, o, null)
            } else if (n != o) {
                changed++
                sink(added, removed, changed, o, n)
            }
        }
        for ((key, n) in newMap) {
            if (key !in oldMap) {
                added++
                sink(added, removed, changed, null, n)
            }
        }
        // Ensure final counts reach the sink even when nothing changed for this category.
        sink(added, removed, changed, null, null)
    }

    private fun nodeLabel(n: Node): String = "${n.name.ifBlank { n.type }}（${n.type}）"

    private fun ruleCanonical(r: Rule): String = listOf(
        r.type, r.value.orEmpty(), r.target, r.noResolve?.toString().orEmpty(),
    ).joinToString("|")

    private fun ruleLabel(canonical: String): String {
        val type = canonical.substringBefore("|")
        val value = canonical.substringAfter("|").substringBefore("|")
        return if (value.isBlank()) type else "$type $value"
    }

    private fun safe(label: String): String = label.replace(Regex("[\\r\\n\\t]+"), " ").trim().take(MAX_LABEL)
}
