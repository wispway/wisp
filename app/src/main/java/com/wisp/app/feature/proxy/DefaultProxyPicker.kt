package com.wisp.app.feature.proxy

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.service.MemberPick
import com.wisp.app.data.CrossProfileEntry
import com.wisp.app.data.DefaultProxyResolver
import com.wisp.app.data.NodePickResult
import com.wisp.app.data.NodePickRouteKind
import com.wisp.app.data.NodeQuickPick
import com.wisp.app.data.ProbeNodeFilter
import com.wisp.app.data.ProbeNodeKey
import com.wisp.app.data.ProbeSortMode
import com.wisp.app.data.QuickPickItem
import com.wisp.app.data.SpeedState
import com.wisp.app.data.nodeParamHash
import com.wisp.app.data.withNodePrefs
import com.wisp.app.data.ProbeRanking
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.LatencySlot
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.ProbeSortFilterBar
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispType
import com.wisp.app.ui.nodeProtocolLabel
import com.wisp.core.model.GroupType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shared default proxy chooser for home and proxy page (PRD §3.8 A).
 * - Current source's default SELECT group choices plus cross-source favorites with source labels.
 * - Cross-subscription search and lightweight sort/filter reuse NodeQuickPick (no second node library).
 * - Single candidate with no cross-source favorites goes straight to NodeDetailSheet, with no empty
 *   group headers, search or sort/filter controls.
 */
@Composable
fun DefaultProxyPicker(
    graph: AppGraph,
    profileId: String,
    controller: SheetController,
) {
    val current by graph.repository.currentConfig.collectAsStateWithLifecycle()
    val config = current?.takeIf { it.id == profileId }
    if (config == null) {
        // A switch may finish after Back has already popped the confirmation sheet.
        LaunchedEffect(profileId) { controller.closeIfTop("default-proxy") }
        return
    }
    val state by graph.controller.state.collectAsStateWithLifecycle()
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val connectivity by graph.connectivityTester.ui.collectAsStateWithLifecycle()
    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = com.wisp.app.data.AppSettings())
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val nodePrefsState by graph.nodePrefs.state.collectAsStateWithLifecycle()
    val ranking = remember(config.id) { ProbeRanking() }.results(connectivity)
    val resolved = remember(config, state.groups, settings.savedSelections) {
        DefaultProxyResolver.view(config, state.groups, settings.savedSelections[config.id].orEmpty())
    }
    val singleCandidateId = resolved.singleNodeId
        ?: resolved.choices.singleOrNull()?.takeIf { !it.isAuto }?.id

    var catalogLoaded by remember { mutableStateOf(index.profiles.size <= 1) }
    var rawCatalog by remember { mutableStateOf<List<CrossProfileEntry>>(emptyList()) }
    LaunchedEffect(index.profiles, config) {
        rawCatalog = withContext(Dispatchers.IO) {
            index.profiles.mapNotNull { summary ->
                val cfg = if (summary.id == config.id) config else graph.repository.loadProfile(summary.id)?.config
                cfg?.let { CrossProfileEntry(summary.id, summary.name, it, isCurrent = summary.id == index.currentId) }
            }
        }
        catalogLoaded = true
    }
    val effectiveCatalog = remember(rawCatalog, nodePrefsState, index) {
        rawCatalog.map { e ->
            e.copy(
                config = e.config.withNodePrefs(nodePrefsState.profiles[e.profileId].orEmpty()),
                profileName = index.profiles.firstOrNull { it.id == e.profileId }?.name ?: e.profileName,
                isCurrent = e.profileId == index.currentId,
            )
        }
    }
    val crossFavs = remember(effectiveCatalog, nodePrefsState, index.currentId) {
        NodeQuickPick.crossFavorites(effectiveCatalog, nodePrefsState, index.currentId)
    }

    // Single candidate and no cross-source favorites: straight to detail (PRD §3.8 A).
    if (singleCandidateId != null && crossFavs.isEmpty()) {
        if (!catalogLoaded && index.profiles.size > 1) {
            SheetHeader(title = "默认代理", controller = controller)
            SheetPanel { SheetRow(title = "正在读取收藏…") }
        } else {
            NodeDetailSheet(graph, config.id, singleCandidateId, controller)
        }
        return
    }

    var searching by rememberSaveable(config.id) { mutableStateOf(false) }
    var query by rememberSaveable(config.id) { mutableStateOf("") }
    var menuOpen by remember { mutableStateOf(false) }
    var sortMode by rememberSaveable(config.id) { mutableIntStateOf(0) } // 0 来源顺序, 1 按延迟
    var filterIndex by rememberSaveable(config.id) { mutableIntStateOf(0) } // 0 全部, 1 可用, 2 失败
    var busyKey by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    val sort = if (sortMode == 1) ProbeSortMode.LATENCY else ProbeSortMode.SOURCE
    val filter = when (filterIndex) {
        1 -> ProbeNodeFilter.AVAILABLE
        2 -> ProbeNodeFilter.FAILED
        else -> ProbeNodeFilter.ALL
    }
    val defaultGroup = NodeQuickPick.defaultSelectGroup(config)
    val groupMembers = defaultGroup?.members.orEmpty()
    val nodesById = config.nodes.associateBy { it.id }
    val groupsById = config.groups.associateBy { it.id }
    val selected = NodeQuickPick.selectedDefaultMember(config, state.groups, settings.savedSelections[config.id].orEmpty())
    val hits = remember(effectiveCatalog, nodePrefsState, query, index.currentId) {
        if (query.isBlank()) emptyList() else NodeQuickPick.search(effectiveCatalog, nodePrefsState, query, index.currentId)
    }
    val searchHits = remember(hits, ranking, sort, filter) {
        NodeQuickPick.arrangeQuickItems(hits, ranking, sort, filter)
    }

    fun runPick(key: String, profileId: String, groupId: String, nodeId: String, paramHash: String?) {
        if (busyKey != null) return
        scope.launch {
            busyKey = key
            error = null
            val res = graph.controller.pickGroupMember(MemberPick(profileId, groupId, nodeId, paramHash))
            busyKey = null
            when (res) {
                is NodePickResult.Success -> controller.closeIfTop("default-proxy")
                is NodePickResult.Failed -> error = res.reason
            }
        }
    }

    fun openItem(item: QuickPickItem) {
        when {
            item.isCurrentProfile && item.route.kind == NodePickRouteKind.DEFAULT_GROUP ->
                runPick(item.identityKey, item.profileId, item.route.groupId!!, item.nodeId, item.paramHash)
            item.isCurrentProfile -> controller.open(SheetSpec("node-${item.identityKey}") { ctl ->
                NodeDetailSheet(graph, item.profileId, item.nodeId, ctl)
            })
            item.route.kind == NodePickRouteKind.DEFAULT_GROUP -> controller.open(SheetSpec("cross-pick-${item.identityKey}") { ctl ->
                CrossProfilePickSheet(
                    graph = graph,
                    target = CrossPickTarget(
                        profileId = item.profileId,
                        profileName = item.profileName,
                        groupId = item.route.groupId!!,
                        groupName = item.route.groupName ?: "默认代理",
                        nodeId = item.nodeId,
                        nodeName = item.nodeName,
                        paramHash = item.paramHash,
                    ),
                    controller = ctl,
                )
            })
            else -> controller.open(SheetSpec("node-${item.identityKey}") { ctl ->
                NodeDetailSheet(graph, item.profileId, item.nodeId, ctl)
            })
        }
    }

    SheetHeader(title = "默认代理", controller = controller)

    val canSearch = config.nodes.size > 1 || index.profiles.size > 1
    val canMenu = groupMembers.size > 1 || crossFavs.isNotEmpty() || query.isNotBlank()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            error ?: when {
                query.isNotBlank() -> "${searchHits.size} 个匹配节点"
                defaultGroup != null -> defaultGroup.name
                else -> "选择节点"
            },
            style = WispType.label,
            color = if (error != null) c.warn else c.mid,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        if (canSearch) {
            IconTool(
                WispIcons.Search,
                if (searching) "收起搜索" else "搜索节点",
                onClick = {
                    searching = !searching
                    if (!searching) query = ""
                },
                tint = if (searching) c.accent else c.mid,
            )
        }
        if (canMenu) {
            IconTool(
                WispIcons.Filter,
                "排序与筛选",
                onClick = { menuOpen = !menuOpen },
                tint = if (menuOpen || sortMode != 0 || filterIndex != 0) c.accent else c.mid,
            )
        }
    }
    if (searching) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("名称、来源、协议或服务器", style = WispType.label, color = c.quiet) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = c.ink,
                unfocusedTextColor = c.ink,
                focusedContainerColor = c.panel,
                unfocusedContainerColor = c.panel,
                focusedBorderColor = c.accent,
                unfocusedBorderColor = Color.Transparent,
                cursorColor = c.accent,
            ),
            textStyle = WispType.label,
        )
    }
    if (menuOpen && canMenu) {
        ProbeSortFilterBar(sortMode, { sortMode = it }, filterIndex, { filterIndex = it })
    }

    if (query.isNotBlank()) {
        SheetPanel {
            if (searchHits.isEmpty()) SheetRow(title = "没有匹配节点")
            searchHits.forEachIndexed { i, item ->
                if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
                val node = effectiveCatalog.firstOrNull { it.profileId == item.profileId }
                    ?.config?.nodes?.firstOrNull { it.id == item.nodeId }
                val checked = item.isCurrentProfile && selected == item.nodeId
                val rowBusy = busyKey != null
                SheetRow(
                    title = item.nodeName,
                    subtitle = (if (item.isCurrentProfile) "本配置" else item.profileName) +
                        (node?.let { " · ${nodeProtocolLabel(it)}" } ?: ""),
                    checked = checked,
                    onClick = if (rowBusy) null else ({ openItem(item) }),
                    trailing = {
                        LatencySlot(
                            state = connectivity.results[ProbeNodeKey(item.profileId, item.nodeId, item.paramHash)],
                            enabled = !connectivity.running && !rowBusy,
                            onTest = { graph.connectivityTester.testNode(item.profileId, item.nodeId) },
                        )
                    },
                )
            }
        }
        return
    }

    // Cross-source favorites first when present, with source labels to tell same-name nodes apart.
    if (crossFavs.isNotEmpty()) {
        val shownFavs = NodeQuickPick.arrangeQuickItems(crossFavs, ranking, sort, filter)
        GroupTitle("其他来源收藏", top = 12.dp, bottom = 6.dp)
        SheetPanel {
            if (shownFavs.isEmpty()) SheetRow(title = "无匹配收藏")
            shownFavs.forEachIndexed { i, item ->
                if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
                val node = effectiveCatalog.firstOrNull { it.profileId == item.profileId }
                    ?.config?.nodes?.firstOrNull { it.id == item.nodeId }
                val rowBusy = busyKey != null
                SheetRow(
                    title = item.nodeName,
                    subtitle = item.profileName + (node?.let { " · ${nodeProtocolLabel(it)}" } ?: ""),
                    onClick = if (rowBusy) null else ({ openItem(item) }),
                    trailing = {
                        LatencySlot(
                            state = connectivity.results[ProbeNodeKey(item.profileId, item.nodeId, item.paramHash)],
                            enabled = !connectivity.running && !rowBusy,
                            onTest = { graph.connectivityTester.testNode(item.profileId, item.nodeId) },
                        )
                    },
                )
            }
        }
    }

    if (crossFavs.isNotEmpty()) GroupTitle("本配置", top = 12.dp, bottom = 6.dp)
    SheetPanel {
        val memberLatency = { id: String ->
            nodesById[id]?.let { ranking[connectivity.catalog.keyFor(config.id, it)] }
        }
        val visibleMembers = groupMembers.filter { id ->
            when (filter) {
                ProbeNodeFilter.ALL -> true
                ProbeNodeFilter.AVAILABLE -> memberLatency(id) is SpeedState.Success
                ProbeNodeFilter.FAILED -> memberLatency(id) is SpeedState.Failed
            }
        }.let { list ->
            if (sort == ProbeSortMode.SOURCE) list
            else list.sortedBy { (memberLatency(it) as? SpeedState.Success)?.delayMs?.toLong() ?: Long.MAX_VALUE }
        }
        if (visibleMembers.isEmpty()) SheetRow(title = if (groupMembers.isEmpty()) "没有可选节点" else "无匹配节点")
        visibleMembers.forEachIndexed { i, id ->
            if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
            val node = nodesById[id]
            val subGroup = groupsById[id]
            val checked = selected == id
            val rowBusy = busyKey != null
            SheetRow(
                title = node?.name ?: subGroup?.name ?: id,
                subtitle = when {
                    node != null -> nodeProtocolLabel(node)
                    subGroup?.type == GroupType.URL_TEST -> "自动优选"
                    subGroup != null -> "策略组"
                    else -> null
                },
                checked = checked,
                value = if (busyKey == id) "…" else null,
                onClick = if (rowBusy || defaultGroup == null) null else ({
                    runPick(id, config.id, defaultGroup.id, id, node?.let { nodeParamHash(it) })
                }),
                trailing = if (node != null) ({
                    LatencySlot(
                        state = connectivity.stateFor(config.id, node),
                        enabled = !connectivity.running && !rowBusy,
                        onTest = { graph.connectivityTester.testNode(config.id, node.id) },
                    )
                }) else null,
            )
        }
    }
}
