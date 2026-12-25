package com.wisp.app.data

import com.wisp.app.corebridge.CoreGroup
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig

/** Where tapping a node's name in test results / quick picker leads (CONTRACT §13.2). */
enum class NodePickRouteKind { DEFAULT_GROUP, OTHER_GROUP, DETAIL_ONLY }

data class NodePickRoute(
    val kind: NodePickRouteKind,
    val groupId: String? = null,
    val groupName: String? = null,
)

/** One quick-pick candidate keeping its source profile identity (never merged by display name). */
data class QuickPickItem(
    val profileId: String,
    val profileName: String,
    val nodeId: String,
    val nodeName: String,
    val paramHash: String,
    val route: NodePickRoute,
    val isCurrentProfile: Boolean,
    val isFavorite: Boolean = false,
    val isPinned: Boolean = false,
) {
    val identityKey: String get() = "$profileId|$nodeId"
}

enum class ProbeNodeFilter { ALL, AVAILABLE, FAILED }
enum class ProbeSortMode { SOURCE, LATENCY }

/** Outcome of an awaited selection request; UI updates checkmarks only on [Success]. */
sealed interface NodePickResult {
    data object Success : NodePickResult
    data class Failed(val reason: String) : NodePickResult
}

/** Pure selection & result-listing rules for PRD §3.8 A / CONTRACT §13.1–13.2. */
object NodeQuickPick {
    fun defaultSelectGroup(config: WispConfig): Group? =
        config.groups.firstOrNull { it.id == config.defaultProxy && it.type == GroupType.SELECT }

    fun directSelectGroups(config: WispConfig, nodeId: String): List<Group> =
        config.groups.filter { it.type == GroupType.SELECT && nodeId in it.members }

    /**
     * Quick-pick only targets a direct member of the default SELECT group.
     * Nodes in other SELECT groups route to that group explicitly; nested/auto-only nodes go to detail.
     */
    fun routeFor(config: WispConfig, nodeId: String): NodePickRoute {
        val defaultGroup = defaultSelectGroup(config)
        if (defaultGroup != null && nodeId in defaultGroup.members) {
            return NodePickRoute(NodePickRouteKind.DEFAULT_GROUP, defaultGroup.id, defaultGroup.name)
        }
        val other = directSelectGroups(config, nodeId).firstOrNull()
        if (other != null) return NodePickRoute(NodePickRouteKind.OTHER_GROUP, other.id, other.name)
        return NodePickRoute(NodePickRouteKind.DETAIL_ONLY)
    }

    /**
     * Re-validates at confirm/execute time against freshly loaded effective config.
     * Returns null when valid, otherwise a short user-facing reason. Never switches profile on error.
     */
    fun validateTarget(
        config: WispConfig,
        groupId: String?,
        nodeId: String?,
        expectedParamHash: String? = null,
        requireDefault: Boolean = false,
    ): String? {
        if (requireDefault && config.defaultProxy != groupId) return "默认代理组已变更，请重选"
        if (groupId.isNullOrBlank() || nodeId.isNullOrBlank()) return "该节点需查看详情后选择"
        val group = config.groups.firstOrNull { it.id == groupId } ?: return "策略组已变更，请重选"
        if (group.type != GroupType.SELECT || nodeId !in group.members) return "该节点不在可手选组内，请重选"
        val node = config.nodes.firstOrNull { it.id == nodeId }
        val isBuiltin = nodeId == Targets.DIRECT || nodeId == Targets.REJECT
        val isSubGroup = config.groups.any { it.id == nodeId }
        if (node == null && !isBuiltin && !isSubGroup) return "节点已被移除，请重选"
        if (expectedParamHash != null && (node == null || nodeParamHash(node) != expectedParamHash)) {
            return "节点参数已变更，请重选"
        }
        return null
    }

    /**
     * Checkmark for the default proxy row: only a manual node selection in the default SELECT group.
     * Automatic group selections (and group members that are groups, not nodes) never mark one node.
     */
    fun manualSelectedNodeId(
        config: WispConfig,
        kernelGroups: List<CoreGroup> = emptyList(),
        saved: Map<String, String> = emptyMap(),
    ): String? {
        val selected = selectedDefaultMember(config, kernelGroups, saved) ?: return null
        return selected.takeIf { id -> config.nodes.any { it.id == id } }
    }

    fun selectedDefaultMember(config: WispConfig, kernelGroups: List<CoreGroup>, saved: Map<String, String>): String? {
        val group = defaultSelectGroup(config) ?: return null
        val kernel = kernelGroups.firstOrNull { it.tag == group.id }?.selected
        return kernel?.takeIf { it in group.members }
            ?: saved[group.id]?.takeIf { it in group.members }
            ?: group.members.firstOrNull()
    }

    fun buildItem(
        entryProfileId: String,
        profileName: String,
        nodeId: String,
        config: WispConfig,
        prefs: Map<String, NodePref>,
        currentProfileId: String?,
    ): QuickPickItem? {
        val node = config.nodes.firstOrNull { it.id == nodeId } ?: return null
        val pref = prefs[nodeId] ?: NodePref()
        return QuickPickItem(
            profileId = entryProfileId,
            profileName = profileName,
            nodeId = node.id,
            nodeName = node.name,
            paramHash = nodeParamHash(node),
            route = routeFor(config, node.id),
            isCurrentProfile = entryProfileId == currentProfileId,
            isFavorite = pref.favorite,
            isPinned = pref.pinned,
        )
    }

    /** Cross-source favorites for the single home default-proxy picker (pinned first, source order kept). */
    fun crossFavorites(
        catalog: List<CrossProfileEntry>,
        prefs: NodePrefsState,
        currentProfileId: String?,
        maxResults: Int = 100,
    ): List<QuickPickItem> {
        if (maxResults <= 0) return emptyList()
        val out = ArrayList<QuickPickItem>()
        // Apply the cap after priority, before hashing nodes: late pinned favorites must not disappear.
        for (pinned in listOf(true, false)) {
            for (entry in catalog) {
                if (entry.profileId == currentProfileId) continue
                val p = prefs.profiles[entry.profileId] ?: continue
                for (node in entry.config.nodes) {
                    val pref = p[node.id] ?: continue
                    if (!pref.favorite || pref.pinned != pinned) continue
                    buildItem(entry.profileId, entry.profileName, node.id, entry.config, p, currentProfileId)?.let(out::add)
                    if (out.size >= maxResults) return out
                }
            }
        }
        return out
    }

    /** Cross-subscription search for quick pick; keeps source labels and never merges same names/ids. */
    fun search(
        catalog: List<CrossProfileEntry>,
        prefs: NodePrefsState,
        query: String,
        currentProfileId: String?,
        maxResults: Int = 120,
    ): List<QuickPickItem> {
        val q = query.trim().lowercase()
        val ordered = catalog.sortedWith(compareByDescending<CrossProfileEntry> { it.isCurrent }.thenBy { it.profileName })
        val out = ArrayList<QuickPickItem>()
        for (entry in ordered) {
            val p = prefs.profiles[entry.profileId].orEmpty()
            for (node in entry.config.nodes) {
                val match = q.isEmpty() ||
                    node.name.lowercase().contains(q) ||
                    node.server.lowercase().contains(q) ||
                    node.type.lowercase().contains(q) ||
                    entry.profileName.lowercase().contains(q)
                if (!match) continue
                val item = buildItem(entry.profileId, entry.profileName, node.id, entry.config, p, currentProfileId)
                if (item != null) out += item
                if (out.size >= maxResults) return out
            }
        }
        return out
    }

    /** Applies the same filter/sort rules to cross-source quick-pick items (favorites / search). */
    fun arrangeQuickItems(
        items: List<QuickPickItem>,
        results: Map<ProbeNodeKey, SpeedState>,
        sort: ProbeSortMode,
        filter: ProbeNodeFilter,
    ): List<QuickPickItem> {
        val filtered = items.filter { item ->
            val st = results[ProbeNodeKey(item.profileId, item.nodeId, item.paramHash)]
            when (filter) {
                ProbeNodeFilter.ALL -> true
                ProbeNodeFilter.AVAILABLE -> st is SpeedState.Success
                ProbeNodeFilter.FAILED -> st is SpeedState.Failed
            }
        }
        return if (sort == ProbeSortMode.SOURCE) filtered
        else filtered.sortedBy {
            (results[ProbeNodeKey(it.profileId, it.nodeId, it.paramHash)] as? SpeedState.Success)?.delayMs?.toLong() ?: Long.MAX_VALUE
        }
    }

    /** Filters node entries inside one source without reordering. */
    fun filterEntries(
        entries: List<ProbeCatalogEntry>,
        results: Map<ProbeNodeKey, SpeedState>,
        filter: ProbeNodeFilter,
    ): List<ProbeCatalogEntry> = when (filter) {
        ProbeNodeFilter.ALL -> entries
        ProbeNodeFilter.AVAILABLE -> entries.filter { results[it.key] is SpeedState.Success }
        ProbeNodeFilter.FAILED -> entries.filter { results[it.key] is SpeedState.Failed }
    }

    /**
     * Sorts by latency within one source: only current SpeedState.Success values order by delay;
     * failed / cancelled / untested entries always come after successes, in stable original order.
     */
    fun sortByLatency(
        entries: List<ProbeCatalogEntry>,
        results: Map<ProbeNodeKey, SpeedState>,
    ): List<ProbeCatalogEntry> = entries.sortedBy { e ->
        (results[e.key] as? SpeedState.Success)?.delayMs?.toLong() ?: Long.MAX_VALUE
    }

    /** Applies filter + sort inside one source, honouring a frozen key order while a run is active. */
    fun arrangeSourceEntries(
        entries: List<ProbeCatalogEntry>,
        results: Map<ProbeNodeKey, SpeedState>,
        sort: ProbeSortMode,
        filter: ProbeNodeFilter,
        frozenOrder: List<ProbeNodeKey>? = null,
    ): List<ProbeCatalogEntry> {
        if (frozenOrder != null) {
            // While a run is active, keep the exact rows and order captured at snapshot time so arriving
            // results or filter thresholds never move a row out from under the user's finger.
            val rank = HashMap<ProbeNodeKey, Int>(frozenOrder.size)
            for (i in frozenOrder.indices) rank.putIfAbsent(frozenOrder[i], i)
            return entries
                .mapIndexedNotNull { idx, e -> rank[e.key]?.let { Triple(e, it, idx) } }
                .sortedWith(compareBy<Triple<ProbeCatalogEntry, Int, Int>> { it.second }.thenBy { it.third })
                .map { it.first }
        }
        val filtered = filterEntries(entries, results, filter)
        if (sort == ProbeSortMode.SOURCE) return filtered
        return sortByLatency(filtered, results)
    }
}

/**
 * Holds the on-screen row order captured before a probe run starts until that run finishes.
 * Uses the last idle order (not the first running frame's order) because ConnectivityTester marks
 * results as testing at run start, which would otherwise collapse latency sort to source order immediately.
 */
internal class ProbeOrderFreezer {
    private var lastIdle: Map<String, List<ProbeNodeKey>>? = null
    private var active: Map<String, List<ProbeNodeKey>>? = null

    fun orders(running: Boolean, liveOrder: Map<String, List<ProbeNodeKey>>): Map<String, List<ProbeNodeKey>> {
        if (!running) {
            lastIdle = liveOrder
            active = null
            return emptyMap()
        }
        val snap = active ?: (lastIdle ?: liveOrder)
        active = snap
        return snap
    }
}

/** Keep live measurement labels independent from the results used for ranking and filtering. */
internal class ProbeRanking {
    private var lastIdle: Map<ProbeNodeKey, SpeedState>? = null

    fun results(ui: ConnectivityUiState): Map<ProbeNodeKey, SpeedState> {
        if (!ui.running || lastIdle == null) lastIdle = ui.results
        return lastIdle ?: emptyMap()
    }
}
