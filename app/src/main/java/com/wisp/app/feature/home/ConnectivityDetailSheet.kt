package com.wisp.app.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.service.MemberPick
import com.wisp.app.data.AddressCheckState
import com.wisp.app.data.AppSettings
import com.wisp.app.data.NodePickResult
import com.wisp.app.data.NodePickRouteKind
import com.wisp.app.data.NodeQuickPick
import com.wisp.app.data.ProbeNodeFilter
import com.wisp.app.data.ProbeNodeKey
import com.wisp.app.data.ProbeOrderFreezer
import com.wisp.app.data.ProbeSortMode
import com.wisp.app.data.SpeedState
import com.wisp.app.data.nodeParamHash
import com.wisp.app.feature.proxy.CrossPickTarget
import com.wisp.app.feature.proxy.CrossProfilePickSheet
import com.wisp.app.feature.proxy.NodeDetailSheet
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.LatencySlot
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.ProbeSortFilterBar
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispRowMinHeight
import com.wisp.app.ui.WispType
import com.wisp.app.ui.connectivityRowDisplay
import com.wisp.app.ui.pressFeedback
import com.wisp.core.model.WispConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Grouped-by-source connectivity detail sheet (PRD §3.7 A, §3.8 A, CONTRACT §13.1).
 * - Tapping a node's name picks into the default SELECT group (one cross-source confirm when needed);
 *   tapping latency only re-tests that node, never selects or switches.
 * - Checkmark marks the manual default choice only. Non-default-group routes open group/detail.
 * - Lightweight in-source sort/filter menu; order and rows freeze while a test run is active.
 * - Subscription URL errors appear only when failed, never as routine "可达" rows.
 */
@Composable
fun ConnectivityDetailSheet(graph: AppGraph, controller: SheetController) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val ui by graph.connectivityTester.ui.collectAsStateWithLifecycle()
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val runState by graph.controller.state.collectAsStateWithLifecycle()
    val summary = ui.summary
    val display = connectivityRowDisplay(ui)
    val failed = summary.hasFailures || ui.addresses.values.any { it is AddressCheckState.Failed }
    val sources = ui.catalog.sources
    val totalNodes = sources.sumOf { it.entries.size }

    // Effective configs per source for direct-group routing and manual-default checkmarks.
    var configsById by remember { mutableStateOf<Map<String, WispConfig>>(emptyMap()) }
    LaunchedEffect(index.profiles.map { "${it.id}:${it.revision}" }, index.currentId) {
        configsById = withContext(Dispatchers.IO) {
            index.profiles.mapNotNull { s -> graph.repository.loadProfile(s.id)?.config?.let { s.id to it } }.toMap()
        }
    }

    var menuOpen by remember { mutableStateOf(false) }
    var sortMode by rememberSaveable { mutableIntStateOf(0) }
    var filterIndex by rememberSaveable { mutableIntStateOf(0) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var busyNode by remember { mutableStateOf<String?>(null) }
    val sort = if (sortMode == 1) ProbeSortMode.LATENCY else ProbeSortMode.SOURCE
    val filter = when (filterIndex) {
        1 -> ProbeNodeFilter.AVAILABLE
        2 -> ProbeNodeFilter.FAILED
        else -> ProbeNodeFilter.ALL
    }

    // Freeze on-screen rows once per run from the last idle order; never reshuffle on streaming results.
    val liveOrder = remember(sources, ui.results, sort, filter) {
        sources.associate { src ->
            src.profileId to NodeQuickPick.arrangeSourceEntries(
                src.entries, ui.results, sort, filter, frozenOrder = null,
            ).map { it.key }
        }
    }
    val orderFreezer = remember { ProbeOrderFreezer() }
    val frozenOrders = remember(ui.running, liveOrder, orderFreezer) {
        orderFreezer.orders(ui.running, liveOrder)
    }
    val arrangedBySource = remember(sources, ui.results, sort, filter, frozenOrders) {
        sources.associate { src ->
            src.profileId to NodeQuickPick.arrangeSourceEntries(src.entries, ui.results, sort, filter, frozenOrders[src.profileId])
        }
    }

    SheetHeader(title = "连通性测试", controller = controller)
    if (sources.isEmpty() && !ui.running && ui.probeError == null) {
        Text("暂无节点", style = WispType.label, color = c.mid, modifier = Modifier.padding(8.dp))
        return
    }

    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            actionError ?: ui.probeError ?: display.text ?: "${totalNodes} 个节点",
            style = WispType.label,
            color = if (actionError != null || ui.probeError != null) c.warn else c.mid,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 4.dp, end = 4.dp),
        )
        if (ui.running) {
            RowAction("取消", onClick = { graph.connectivityTester.cancel() })
        } else {
            if (failed) {
                IconTool(WispIcons.Refresh, "重试失败项", onClick = { graph.connectivityTester.retryFailed() }, tint = c.accent)
            }
            if (totalNodes > 1) {
                IconTool(
                    WispIcons.Filter, "排序与筛选",
                    onClick = { menuOpen = !menuOpen },
                    tint = if (menuOpen || sortMode != 0 || filterIndex != 0) c.accent else c.mid,
                )
            }
            IconTool(WispIcons.Gauge, "测试全部节点", onClick = { graph.connectivityTester.testAll() }, tint = c.accent)
        }
    }
    if (menuOpen && totalNodes > 1 && !ui.running) {
        ProbeSortFilterBar(sortMode, { sortMode = it }, filterIndex, { filterIndex = it })
    }

    // Only the results scroll. Cancelling a long run never requires scrolling back to the top.
    LazyColumn(Modifier.fillMaxWidth()) {
        sources.forEach { src ->
            val sourceKey = "${src.profileId.length}:${src.profileId}"
            val cfg = configsById[src.profileId]
            val arranged = arrangedBySource[src.profileId].orEmpty()
            val addr = ui.addresses[src.profileId]
            val showAddrError = src.isSubscription && addr is AddressCheckState.Failed
            val selectedNodeId = cfg?.takeIf { it.id == index.currentId }?.let {
                NodeQuickPick.manualSelectedNodeId(it, runState.groups, settings.savedSelections[src.profileId].orEmpty())
            }

            item(key = "source:$sourceKey", contentType = "source") {
                Row(
                    Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        src.profileName, style = WispType.groupLabel, color = c.mid,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    if (src.profileId == index.currentId) Text("当前", style = WispType.caption, color = c.accent)
                }
            }

            if (showAddrError) {
                item(key = "addr:$sourceKey", contentType = "address") {
                    Column(
                        Modifier
                            .padding(horizontal = 0.dp)
                            .fillMaxWidth()
                            .background(c.panel, groupShape(first = true, last = arranged.isEmpty())),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 18.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("订阅地址不可达", style = WispType.body, color = c.warn, modifier = Modifier.weight(1f))
                            Text(
                                (addr as AddressCheckState.Failed).reason, style = WispType.caption, color = c.mid,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            if (arranged.isEmpty()) {
                item(key = "empty:$sourceKey", contentType = "empty") {
                    Text(
                        "没有符合筛选的节点", style = WispType.label, color = c.mid,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(c.panel, groupShape(first = !showAddrError, last = true))
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                    )
                }
            }

            itemsIndexed(
                items = arranged,
                key = { _, entry -> "node:$sourceKey:${entry.key.nodeId}" },
                contentType = { _, _ -> "node" },
            ) { indexInList, entry ->
                val first = indexInList == 0 && !showAddrError
                val last = indexInList == arranged.lastIndex
                val route = cfg?.let { NodeQuickPick.routeFor(it, entry.node.id) }
                val kind = route?.kind ?: NodePickRouteKind.DETAIL_ONLY
                val checked = selectedNodeId == entry.node.id
                Column(Modifier.fillMaxWidth().background(c.panel, groupShape(first, last))) {
                    if (!first) RowDivider(Modifier.padding(horizontal = 18.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = WispRowMinHeight)
                                .pressFeedback(
                                    onClick = {
                                        actionError = null
                                        val gid = route?.groupId
                                        when {
                                            kind == NodePickRouteKind.DEFAULT_GROUP && gid != null && src.profileId == index.currentId -> {
                                                if (busyNode != null) return@pressFeedback
                                                scope.launch {
                                                    busyNode = entry.key.nodeId
                                                    val res = graph.controller.pickGroupMember(
                                                        MemberPick(src.profileId, gid, entry.node.id, entry.key.paramHash),
                                                    )
                                                    busyNode = null
                                                    if (res is NodePickResult.Failed) actionError = res.reason
                                                }
                                            }
                                            kind == NodePickRouteKind.DEFAULT_GROUP && gid != null -> {
                                                controller.open(SheetSpec("cross-pick-${src.profileId}-$gid-${entry.node.id}") { ctl ->
                                                    CrossProfilePickSheet(
                                                        graph = graph,
                                                        target = CrossPickTarget(
                                                            profileId = src.profileId,
                                                            profileName = src.profileName,
                                                            groupId = gid,
                                                            groupName = route.groupName ?: "默认代理",
                                                            nodeId = entry.node.id,
                                                            nodeName = entry.node.name,
                                                            paramHash = entry.key.paramHash,
                                                        ),
                                                        controller = ctl,
                                                    )
                                                })
                                            }
                                            else -> {
                                                controller.open(SheetSpec("node-${src.profileId}-${entry.node.id}") { ctl ->
                                                    NodeDetailSheet(graph, src.profileId, entry.node.id, ctl)
                                                })
                                            }
                                        }
                                    },
                                    role = if (kind == NodePickRouteKind.DEFAULT_GROUP) Role.RadioButton else Role.Button,
                                    checked = if (kind == NodePickRouteKind.DEFAULT_GROUP) checked else null,
                                )
                                .padding(start = 16.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.width(24.dp), contentAlignment = Alignment.CenterStart) {
                                if (checked) {
                                    Icon(
                                        WispIcons.Check, contentDescription = "当前默认选择",
                                        tint = c.accent, modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                            Text(
                                entry.node.name, style = WispType.body,
                                color = if (checked) c.accent else c.ink,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                            )
                            if (kind != NodePickRouteKind.DEFAULT_GROUP) {
                                Icon(
                                    WispIcons.Right, contentDescription = null,
                                    tint = c.quiet.copy(alpha = 0.75f), modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        LatencySlot(
                            state = ui.results[entry.key], enabled = !ui.running && busyNode == null,
                            onTest = { graph.connectivityTester.testNode(src.profileId, entry.node.id) },
                            modifier = Modifier.padding(end = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun groupShape(first: Boolean, last: Boolean): RoundedCornerShape {
    val top = if (first) 18.dp else 0.dp
    val bottom = if (last) 18.dp else 0.dp
    return RoundedCornerShape(top, top, bottom, bottom)
}
