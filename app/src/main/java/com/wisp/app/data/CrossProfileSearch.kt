package com.wisp.app.data

import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.WispConfig

data class CrossProfileEntry(
    val profileId: String,
    val profileName: String,
    val config: WispConfig,
    val isCurrent: Boolean = false,
)

data class CrossNodeHit(
    val profileId: String,
    val profileName: String,
    val node: Node,
    /** Select group to pick this node into, or null if the node is not a direct member of any select group. */
    val targetGroupId: String?,
    val targetGroupName: String?,
    val isCurrentProfile: Boolean,
    val targetsDefault: Boolean,
) {
    val identityKey: String get() = "$profileId|${node.id}"
}

/**
 * Cross-subscription lookup (PRD §3.6 B). Results keep their source profile identity; nothing merges
 * subscriptions into one runtime config. Switching is delegated to the normal profile switch transaction.
 */
object CrossProfileSearch {
    fun search(
        catalog: List<CrossProfileEntry>,
        query: String,
        allProfiles: Boolean,
        currentProfileId: String?,
        maxResults: Int = 200,
    ): List<CrossNodeHit> {
        val q = query.trim().lowercase()
        val entries = if (allProfiles) catalog else catalog.filter { it.profileId == currentProfileId }
        val ordered = entries.sortedWith(compareByDescending<CrossProfileEntry> { it.isCurrent }.thenBy { it.profileName })
        val out = ArrayList<CrossNodeHit>()
        for (entry in ordered) {
            val targetGroups = buildMap<String, Pair<String, String>> {
                val defaultGroup = entry.config.groups.firstOrNull { it.id == entry.config.defaultProxy && it.type == GroupType.SELECT }
                // Populate in group order so default group wins when a node belongs to several groups.
                for (g in entry.config.groups) {
                    if (g.type == GroupType.SELECT) {
                        for (m in g.members) if (!containsKey(m)) put(m, g.id to g.name)
                    }
                }
                if (defaultGroup != null) {
                    for (m in defaultGroup.members) put(m, defaultGroup.id to defaultGroup.name)
                }
            }
            val matches = entry.config.nodes.filter { node ->
                if (q.isEmpty()) true
                else node.name.lowercase().contains(q) || node.server.lowercase().contains(q) ||
                    node.type.lowercase().contains(q) || entry.profileName.lowercase().contains(q)
            }
            for (node in matches) {
                val tg = targetGroups[node.id]
                out += CrossNodeHit(
                    profileId = entry.profileId,
                    profileName = entry.profileName,
                    node = node,
                    targetGroupId = tg?.first,
                    targetsDefault = tg?.first == entry.config.defaultProxy,
                    targetGroupName = tg?.second,
                    isCurrentProfile = entry.profileId == currentProfileId,
                )
                if (out.size >= maxResults) return out
            }
        }
        return out
    }
}
