package com.wisp.core.policy

/** Existing matches anchor new exceptions, so an imported narrow rule stays ahead of its fallback. */
internal fun restoreRules(
    scope: PolicyScope,
    local: List<PersonalRule>,
    incoming: List<PlannedRuleItem>,
    duplicates: List<PlannedRuleItem>,
    replace: Boolean,
    idFactory: () -> String,
): List<PersonalRule> {
    val changes = incoming.filter { it.scope == scope }.sortedBy { it.originalIndex }
    fun materialize(item: PlannedRuleItem) = PersonalRule(
        id = item.localId ?: idFactory(),
        type = item.type,
        value = item.value,
        target = item.target,
        enabled = item.enabled,
        name = item.name,
        composite = item.composite,
    )
    if (replace) return changes.map(::materialize)
    if (changes.isEmpty()) return local

    val anchors = duplicates.filter { it.scope == scope }
    val positions = local.mapIndexed { i, rule -> rule.id to i }.toMap()
    val changedIds = changes.mapNotNullTo(HashSet()) { it.localId }
    val insertions = mutableMapOf<Int, MutableList<PersonalRule>>()
    var before = local.size
    // Walk backwards: an existing match limits where the preceding item may be inserted.
    // Unchanged local rules (including duplicates) always keep their relative order.
    for (item in (changes + anchors).sortedByDescending { it.originalIndex }) {
        val index = item.localId?.let { positions[it] }
        if (index != null) before = minOf(before, index)
        if (item.localId == null || item.localId in changedIds) {
            insertions.getOrPut(before) { mutableListOf() }.add(materialize(item))
        }
    }
    return buildList {
        for ((i, rule) in local.withIndex()) {
            insertions[i]?.let { addAll(it.asReversed()) }
            if (rule.id !in changedIds) add(rule)
        }
        insertions[local.size]?.let { addAll(it.asReversed()) }
    }
}
