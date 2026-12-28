package com.wisp.app.feature.proxy

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppSettings
import com.wisp.app.data.DefaultProxyResolver
import com.wisp.app.data.DefaultProxyView
import com.wisp.app.data.GroupStrategy
import com.wisp.app.data.NodePref
import com.wisp.app.data.SpeedState
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.RunState
import com.wisp.app.ui.ChoiceChip
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.GroupedCardRow
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.LocalWispAnimationsEnabled
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.Pressable
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.StatusPill
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispEmptyRow
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispLatencyBadge
import com.wisp.app.ui.WispLazyPage
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispSearchField
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.WispTopIconButton
import com.wisp.app.ui.WispType
import com.wisp.app.ui.kernelTargetName
import com.wisp.app.ui.nodeProtocolLabel
import com.wisp.app.ui.resolveFromGroup
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.WispConfig
import kotlinx.coroutines.launch

/**
 * Wisp 2.0 Proxies Workspace (`代理` — dedicated purely to Outbounds):
 * - Clean 2-segment structure: `策略组` | `全部节点` (Services & Rules moved to first-class `分流` tab).
 * - FlClash-inspired in-page Delay Ping button + Card Density toggle (2-col spatial grid / compact list).
 * - Surge 6-inspired Group Category Switcher (`全部 / 自建组 / 链式代理 / 订阅组`) + In-Place Expanding Groups
 *   with inline per-group delay ping.
 */
@Composable
fun ProxyScreen(
    graph: AppGraph,
    config: WispConfig?,
    state: RunState,
    sheets: SheetController,
    section: Int, // 0 = 策略组, 1 = 全部节点
    onSectionChange: (Int) -> Unit,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    if (config == null) {
        WispPage(title = "代理") {
            Panel(padding = PaddingValues(0.dp)) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp)) {
                    Text("还没有可用配置", style = WispType.bodyStrong, color = c.ink)
                    Spacer(Modifier.height(4.dp))
                    Text("请在概览页导入订阅、节点链接或配置文件", style = WispType.label, color = c.mid)
                }
            }
        }
        return
    }

    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val orch by graph.orchestration.state.collectAsStateWithLifecycle()
    val policyUiState by graph.policyStore.state.collectAsStateWithLifecycle()
    val connectivity by graph.connectivityTester.ui.collectAsStateWithLifecycle()
    val nodePrefs by graph.nodePrefs.state.collectAsStateWithLifecycle()
    val qualityState by graph.nodeQualityStore.state.collectAsStateWithLifecycle()

    val showGroupsTab = remember(
        config.groups, config.nodes.size, index.profiles.size,
        policyUiState.customGroups.size, policyUiState.proxyChains.size,
    ) {
        shouldShowGroupsTab(config) ||
            index.profiles.size > 1 ||
            config.nodes.size > 1 ||
            policyUiState.customGroups.isNotEmpty() ||
            policyUiState.proxyChains.isNotEmpty()
    }

    val activeSection = if (showGroupsTab) section.coerceIn(0, 1) else 1

    val view: DefaultProxyView = remember(config, state.groups, settings.savedSelections) {
        DefaultProxyResolver.view(config, state.groups, settings.savedSelections[config.id].orEmpty())
    }
    val speed = remember(connectivity, config.id, config.nodes) { connectivity.statesByNodeId(config.id, config.nodes) }
    val ranking = remember(config.id) { com.wisp.app.data.ProbeRanking() }.results(connectivity)
    val prefMap = nodePrefs.profiles[config.id].orEmpty()
    val qualityById = remember(qualityState, config.id) { graph.nodeQualityStore.summariesFor(config.id) }

    var query by rememberSaveable(config.id) { mutableStateOf("") }
    var searching by rememberSaveable(config.id) { mutableStateOf(false) }
    var sortMode by rememberSaveable(config.id) { mutableIntStateOf(0) } // 0 默认, 1 名称, 2 延迟
    var sortMenu by rememberSaveable(config.id) { mutableStateOf(false) }
    var hideUnreachable by rememberSaveable(config.id) { mutableStateOf(false) }
    var regionFilter by rememberSaveable(config.id) { mutableStateOf(com.wisp.app.data.NodeRegionClassifier.FILTER_ALL) }
    var allProfiles by rememberSaveable(config.id) { mutableStateOf(false) }
    val crossSearch = activeSection == 1 && searching && allProfiles && index.profiles.size > 1
    val compactList = settings.compactNodeList

    val availableRegions = remember(config.nodes) {
        if (config.nodes.size >= 4) com.wisp.app.data.NodeRegionClassifier.availableRegions(config.nodes) else emptyList()
    }
    val hasFavorites = remember(prefMap, config.nodes) {
        config.nodes.any { prefMap[it.id]?.favorite == true }
    }
    val effectiveRegionFilter = remember(regionFilter, availableRegions, hasFavorites) {
        when {
            regionFilter == com.wisp.app.data.NodeRegionClassifier.FILTER_ALL -> regionFilter
            regionFilter == com.wisp.app.data.NodeRegionClassifier.FILTER_FAV && hasFavorites -> regionFilter
            regionFilter in availableRegions -> regionFilter
            else -> com.wisp.app.data.NodeRegionClassifier.FILTER_ALL
        }
    }
    val hideUnmeasured = hideUnreachable && config.nodes.size > 1
    val shownNodes = remember(config, query, sortMode, hideUnmeasured, effectiveRegionFilter, ranking, connectivity.catalog, prefMap, qualityById) {
        val q = query.trim()
        val textFiltered = if (q.isEmpty()) config.nodes else config.nodes.filter {
            it.name.contains(q, ignoreCase = true) || it.server.contains(q, ignoreCase = true) ||
                it.type.contains(q, ignoreCase = true)
        }
        val regionFiltered = com.wisp.app.data.NodeRegionClassifier.filterAndSort(
            nodes = textFiltered,
            filterKey = effectiveRegionFilter,
            prefsById = prefMap,
            speedById = if (!hideUnmeasured) emptyMap() else textFiltered.associate { node ->
                node.id to (ranking[connectivity.catalog.keyFor(config.id, node)] ?: SpeedState.Untested)
            },
            sortByLatency = false,
            hideUnreachable = hideUnmeasured,
        )
        val ordered = when (sortMode) {
            1 -> regionFiltered.sortedBy { it.name.lowercase() }
            2 -> regionFiltered.sortedWith(
                compareBy<Node> { node ->
                    val key = connectivity.catalog.keyFor(config.id, node)
                    val live = ranking[key]
                    val qm = qualityById[node.id]
                    when {
                        live is SpeedState.Success && qm?.stability != com.wisp.app.data.NodeStability.POOR -> 0
                        live is SpeedState.Success -> 1
                        qm?.stability == com.wisp.app.data.NodeStability.STABLE && qm.medianLatencyMs != null -> 2
                        qm == null || qm.stability == com.wisp.app.data.NodeStability.UNKNOWN -> 3
                        qm.stability == com.wisp.app.data.NodeStability.FLAKY -> 4
                        else -> 5
                    }
                }
                    .thenBy { node ->
                        val key = connectivity.catalog.keyFor(config.id, node)
                        (ranking[key] as? SpeedState.Success)?.delayMs
                            ?: qualityById[node.id]?.medianLatencyMs
                            ?: Int.MAX_VALUE
                    }
                    .thenByDescending { node -> qualityById[node.id]?.successRate ?: 0.5f },
            )
            else -> regionFiltered
        }
        ordered.sortedWith(
            compareBy<Node> { if (prefMap[it.id]?.pinned == true) 0 else 1 }
                .thenBy { if (sortMode == 0 && prefMap[it.id]?.favorite == true) 0 else 1 },
        )
    }
    val choiceIds = remember(view.choices) { view.choices.map { it.id }.toSet() }
    val openDetail: (Node) -> Unit = { node ->
        sheets.open(SheetSpec("node-${node.id}") { ctl ->
            NodeDetailSheet(graph, config.id, node.id, ctl)
        })
    }

    val measuredCount = remember(connectivity) { connectivity.measuredInRun }
    val totalCount = connectivity.runKeys.size

    WispLazyPage(
        title = "代理",
        actions = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Animated delay-ping button: smooth rotating Cobalt arc + center stop square while running
                ProxySpeedtestTopButton(
                    running = connectivity.running,
                    onClick = {
                        if (connectivity.running) {
                            graph.connectivityTester.cancel()
                        } else {
                            val liveGroups = if (state.phase == ConnPhase.CONNECTED && state.runningProfileId == config.id) {
                                state.activeCustomGroups
                            } else {
                                orch.takeIf { it.profileId == config.id }?.customGroups
                            }
                            val crossTargets = liveGroups?.groups
                                ?.asSequence()
                                ?.flatMap { it.members.asSequence() }
                                ?.map { it.sourceProfileId to it.sourceNodeId }
                                ?.toMutableSet()
                                ?: LinkedHashSet()
                            if (crossTargets.isEmpty()) {
                                graph.connectivityTester.testProfile(config.id)
                            } else {
                                config.nodes.forEach { n -> crossTargets.add(config.id to n.id) }
                                graph.connectivityTester.testTargets(crossTargets)
                            }
                        }
                    },
                )
                // Layout switcher: toggles 2-column cards <-> compact single-column list in BOTH Policy Groups & All Nodes
                WispTopIconButton(
                    icon = if (compactList) WispIcons.GridView else WispIcons.ListView,
                    contentDescription = if (compactList) "切换为双列卡片" else "切换为紧凑列表",
                    active = compactList,
                    tint = c.mid,
                    onClick = { graph.scope.launch { graph.settingsStore.toggleCompactNodeList() } },
                )
            }
        },
    ) {
        if (showGroupsTab) {
            item(key = "proxy-tabs") {
                WispSegment(
                    options = listOf("策略组", "全部节点"),
                    selectedIndex = activeSection,
                    onSelect = onSectionChange,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
            }
        }

        if (connectivity.running) {
            item(key = "proxy-speedtest-progress") {
                val frac = (measuredCount.toFloat() / totalCount.coerceAtLeast(1)).coerceIn(0.06f, 1f)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (connectivity.preparing || totalCount == 0) "准备测速中…" else "正在测速  $measuredCount / $totalCount",
                            style = WispType.caption.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                            color = c.accent,
                        )
                        RowAction("取消", onClick = { graph.connectivityTester.cancel() })
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(c.focus),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(frac)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .background(c.accent.copy(alpha = 0.72f)),
                        )
                    }
                }
            }
        }

        if (activeSection == 0) {
            item(key = "groups-section") {
                GroupsSection(graph, config, state, sheets, compactList = compactList)
            }
        } else {
            item(key = "nodes-header") {
                Column(Modifier.fillMaxWidth()) {
                if (view.singleNodeId == null) {
                    Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                        WispRow(title = "默认代理", value = view.label, onClick = {
                            if (view.canQuickPick || com.wisp.app.data.NodeQuickPick.defaultSelectGroup(config) != null) {
                                sheets.open(SheetSpec("default-proxy") { ctl ->
                                    DefaultProxyPicker(graph, config.id, ctl)
                                })
                            } else if (showGroupsTab) {
                                onSectionChange(0)
                            }
                        })
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    GroupTitle(
                        nodeSortSummary(config.nodes.size, sortMode, crossSearch),
                        Modifier.weight(1f), top = 4.dp, bottom = 6.dp,
                    )
                    if (config.nodes.size > 1 && !crossSearch) {
                        IconTool(
                            WispIcons.Sort,
                            "节点排序",
                            onClick = { sortMenu = !sortMenu },
                            tint = if (sortMenu || sortMode != 0 || hideUnmeasured) c.accent else c.mid,
                        )
                    }
                    if (config.nodes.size > 1 || index.profiles.size > 1 || searching) {
                        IconTool(
                            WispIcons.Search,
                            if (searching) "收起搜索" else "搜索节点",
                            onClick = {
                                searching = !searching
                                if (!searching) query = ""
                            },
                            tint = if (searching || query.isNotBlank()) c.accent else c.mid,
                        )
                    }
                }
                val anims = LocalWispAnimationsEnabled.current
                AnimatedVisibility(
                    visible = sortMenu && !crossSearch && config.nodes.size > 1,
                    enter = if (anims) expandVertically() + fadeIn() else EnterTransition.None,
                    exit = if (anims) shrinkVertically() + fadeOut() else ExitTransition.None,
                ) {
                    Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 10.dp)) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
                            WispSegment(
                                options = listOf("默认顺序", "按名称", "按延迟"),
                                selectedIndex = sortMode,
                                onSelect = { sortMode = it },
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ChoiceChip(
                                    text = "隐藏未测得 / 超时",
                                    selected = hideUnreachable,
                                    onClick = { hideUnreachable = !hideUnreachable },
                                )
                                Spacer(Modifier.weight(1f))
                                RowAction("完成", onClick = { sortMenu = false })
                            }
                        }
                    }
                }
                if (!crossSearch && (availableRegions.isNotEmpty() || hasFavorites)) {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item("all") {
                            ChoiceChip(
                                text = "全部",
                                selected = effectiveRegionFilter == com.wisp.app.data.NodeRegionClassifier.FILTER_ALL,
                                onClick = { regionFilter = com.wisp.app.data.NodeRegionClassifier.FILTER_ALL },
                            )
                        }
                        if (hasFavorites) {
                            item("fav") {
                                ChoiceChip(
                                    text = "收藏",
                                    selected = effectiveRegionFilter == com.wisp.app.data.NodeRegionClassifier.FILTER_FAV,
                                    onClick = { regionFilter = com.wisp.app.data.NodeRegionClassifier.FILTER_FAV },
                                )
                            }
                        }
                        items(availableRegions.size, key = { availableRegions[it] }) { idx ->
                            val reg = availableRegions[idx]
                            ChoiceChip(
                                text = reg,
                                selected = effectiveRegionFilter == reg,
                                onClick = { regionFilter = reg },
                            )
                        }
                    }
                }
                if (searching) {
                    WispSearchField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = "名称、协议或服务器",
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    if (index.profiles.size > 1) {
                        WispSegment(
                            options = listOf("当前配置", "全部配置"),
                            selectedIndex = if (allProfiles) 1 else 0,
                            onSelect = { allProfiles = it == 1 },
                            modifier = Modifier.padding(bottom = 10.dp),
                        )
                    }
                }
                }
            }
            if (crossSearch) {
                item(key = "cross-search") {
                    CrossProfileSearchContent(graph, config, query, sheets)
                }
            } else if (shownNodes.isEmpty()) {
                item(key = "nodes-empty") {
                    Panel(padding = PaddingValues(0.dp)) {
                        if (hideUnmeasured) {
                            WispRow(
                                title = "没有符合条件的节点",
                                value = "显示未测得节点",
                                onClick = { hideUnreachable = false },
                            )
                        } else WispEmptyRow("没有匹配的节点")
                    }
                }
            } else if (shownNodes.size == 1 && config.nodes.size == 1) {
                item(key = "single-node-minimal") {
                    val node = shownNodes.single()
                    val st = speed[node.id]
                    val qHint = qualityById[node.id]?.warningLabel
                    Panel(padding = PaddingValues(0.dp)) {
                        WispRow(
                            title = node.name,
                            subtitle = nodeProtocolLabel(node).uppercase(),
                            value = (st as? SpeedState.Success)?.delayMs?.let { "$it ms" }
                                ?: if (st is SpeedState.Failed) "不可达" else qHint,
                            valueColor = if (st is SpeedState.Success) c.accent else c.warn,
                            onClick = { openDetail(node) },
                        )
                    }
                }
            } else if (compactList) {
                compactNodeList(
                    shown = shownNodes,
                    config = config,
                    view = view,
                    choiceIds = choiceIds,
                    prefMap = prefMap,
                    speed = speed,
                    qualityById = qualityById,
                    onSelectNode = { node ->
                        graph.controller.selectGroupMember(config.id, view.groupId, node.id, node, requireDefault = true)
                    },
                    onOpenDetail = openDetail,
                )
            } else {
                surgeNodeTileGrid(
                    shown = shownNodes,
                    config = config,
                    view = view,
                    choiceIds = choiceIds,
                    prefMap = prefMap,
                    speed = speed,
                    qualityById = qualityById,
                    onSelectNode = { node ->
                        graph.controller.selectGroupMember(config.id, view.groupId, node.id, node, requireDefault = true)
                    },
                    onOpenDetail = openDetail,
                )
            }
        }
        item(key = "proxy-bottom-spacer") { Spacer(Modifier.height(14.dp)) }
    }
}

internal fun nodeSortSummary(count: Int, sortMode: Int, crossSearch: Boolean): String {
    if (crossSearch) return "全部配置"
    val suffix = when (sortMode) {
        1 -> "  名称"
        2 -> "  延迟"
        else -> ""
    }
    return "节点 $count$suffix"
}

internal fun shouldShowGroupsTab(config: WispConfig): Boolean =
    config.groups.size > 1 || config.groups.any { it.members.size > 1 }

/** FlClash-inspired high-density single-column node list for large subscriptions. */
private fun LazyListScope.compactNodeList(
    shown: List<Node>,
    config: WispConfig,
    view: DefaultProxyView,
    choiceIds: Set<String>,
    prefMap: Map<String, NodePref>,
    speed: Map<String, SpeedState>,
    qualityById: Map<String, com.wisp.app.data.NodeQualitySummary>,
    onSelectNode: (Node) -> Unit,
    onOpenDetail: (Node) -> Unit,
) {
    itemsIndexed(shown, key = { _, n -> "ncompact-${config.id}-${n.id}" }) { idx, node ->
        val c = LocalWispColors.current
        val haptic = LocalHapticFeedback.current
        val st = speed[node.id]
        val selected = !view.isAuto && view.selectedId == node.id
        val selectable = node.id in choiceIds
        val np = prefMap[node.id]
        GroupedCardRow(index = idx, count = shown.size, dividerStart = 16.dp) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (selected) c.tileSelected else androidx.compose.ui.graphics.Color.Transparent)
                    .rowPressFeedback(
                        onClick = {
                            if (selectable && !selected) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelectNode(node)
                            } else onOpenDetail(node)
                        },
                        role = Role.RadioButton,
                        stateDescription = if (selected) "已选中" else "未选中",
                    )
                    .padding(start = 15.dp, end = 6.dp, top = 11.dp, bottom = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            node.name,
                            style = WispType.bodyStrong.copy(
                                fontSize = 14.5.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = if (selected) c.accent else c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (np?.pinned == true) {
                            Spacer(Modifier.width(5.dp))
                            Icon(WispIcons.Pin, contentDescription = null, tint = c.accent, modifier = Modifier.size(12.dp))
                        }
                        if (np?.favorite == true) {
                            Spacer(Modifier.width(5.dp))
                            Icon(WispIcons.Star, contentDescription = null, tint = c.accent, modifier = Modifier.size(12.dp))
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        nodeProtocolLabel(node).uppercase(),
                        style = WispType.badge.copy(fontSize = 10.sp),
                        color = if (selected) c.accent.copy(alpha = 0.8f) else c.quiet,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.width(8.dp))
                when (st) {
                    is SpeedState.Success -> WispLatencyBadge(delayMs = st.delayMs)
                    is SpeedState.Failed -> WispLatencyBadge(delayMs = null, down = true)
                    is SpeedState.Testing -> WispLatencyBadge(delayMs = null, testing = true)
                    else -> qualityById[node.id]?.warningLabel?.let {
                        Text(it, style = WispType.badge.copy(fontSize = 10.sp), color = c.warn)
                    }
                }
                IconTool(WispIcons.More, "节点详情", onClick = { onOpenDetail(node) }, tint = c.quiet)
            }
        }
    }
}

private fun LazyListScope.surgeNodeTileGrid(
    shown: List<Node>,
    config: WispConfig,
    view: DefaultProxyView,
    choiceIds: Set<String>,
    prefMap: Map<String, NodePref>,
    speed: Map<String, SpeedState>,
    qualityById: Map<String, com.wisp.app.data.NodeQualitySummary> = emptyMap(),
    onSelectNode: (Node) -> Unit,
    onOpenDetail: (Node) -> Unit,
) {
    val rows = shown.chunked(2)
    items(rows, key = { pair -> "nrow-${config.id}-${pair.first().id}" }) { pair ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            pair.forEach { node ->
                val st = speed[node.id]
                val selected = !view.isAuto && view.selectedId == node.id
                val selectable = node.id in choiceIds
                val np = prefMap[node.id]
                SurgeNodeTile(
                    name = node.name,
                    tag = nodeProtocolLabel(node).uppercase(),
                    selected = selected,
                    pinned = np?.pinned == true,
                    favorite = np?.favorite == true,
                    delayMs = (st as? SpeedState.Success)?.delayMs,
                    down = st is SpeedState.Failed,
                    testing = st is SpeedState.Testing,
                    qualityHint = if (st is SpeedState.Success || st is SpeedState.Failed) null else qualityById[node.id]?.warningLabel,
                    nested = false,
                    onClick = {
                        if (selectable && !selected) onSelectNode(node)
                        else onOpenDetail(node)
                    },
                    onMore = { onOpenDetail(node) },
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
            if (pair.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
internal fun SurgeNodeTile(
    name: String,
    tag: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    pinned: Boolean = false,
    favorite: Boolean = false,
    delayMs: Int? = null,
    down: Boolean = false,
    testing: Boolean = false,
    qualityHint: String? = null,
    nested: Boolean = true,
    onClick: () -> Unit,
    onMore: (() -> Unit)? = null,
) {
    val c = LocalWispColors.current
    val haptic = LocalHapticFeedback.current
    val shape = RoundedCornerShape(if (nested) 14.dp else 18.dp)
    val bg by animateColorAsState(
        targetValue = when {
            selected -> c.tileSelected
            nested -> c.tile
            else -> c.panel
        },
        animationSpec = tween(180),
        label = "tileBg",
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            selected -> c.accent.copy(alpha = if (c.dark) 0.58f else 0.38f)
            else -> c.cardBorder
        },
        animationSpec = tween(180),
        label = "tileBorder",
    )
    val titleColor by animateColorAsState(
        targetValue = if (selected) c.accent else c.ink,
        animationSpec = tween(180),
        label = "tileTitle",
    )
    val borderWidth = if (selected) 1.dp else 0.5.dp

    Box(
        modifier = modifier
            .clip(shape)
            .background(bg)
            .border(borderWidth, borderColor, shape)
            .rowPressFeedback(
                onClick = {
                    if (!selected) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
                role = Role.RadioButton,
                stateDescription = if (selected) "已选中" else "未选中",
            )
            .padding(start = 13.dp, end = if (onMore != null) 6.dp else 13.dp, top = 12.dp, bottom = 12.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    name,
                    style = WispType.label.copy(
                        fontSize = 14.5.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (pinned) {
                    Spacer(Modifier.width(4.dp))
                    Icon(WispIcons.Pin, contentDescription = null, tint = c.accent, modifier = Modifier.size(12.dp))
                }
                if (favorite) {
                    Spacer(Modifier.width(4.dp))
                    Icon(WispIcons.Star, contentDescription = null, tint = c.accent, modifier = Modifier.size(12.dp))
                }
                if (onMore != null) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Button,
                                onClick = onMore,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(WispIcons.More, contentDescription = "节点操作", tint = c.quiet, modifier = Modifier.size(14.dp))
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth().padding(end = if (onMore != null) 6.dp else 0.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    tag,
                    style = WispType.badge.copy(fontSize = 10.sp, letterSpacing = 0.4.sp),
                    color = if (selected) c.accent.copy(alpha = 0.85f) else c.quiet,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                when {
                    testing -> SmallSpinner(size = 11.dp, color = c.accent)
                    down -> Text("不可达", style = WispType.badge.copy(fontSize = 10.5.sp), color = c.warn)
                    delayMs != null -> WispLatencyBadge(delayMs = delayMs)
                    !qualityHint.isNullOrBlank() -> {
                        Text(qualityHint, style = WispType.badge.copy(fontSize = 10.sp), color = c.warn.copy(alpha = 0.85f))
                    }
                }
            }
        }
    }
}

/**
 * Surge 6-inspired Category Switcher + In-Place Expanding Policy Groups with FlClash inline group ping.
 */
@Composable
private fun GroupsSection(
    graph: AppGraph,
    config: WispConfig,
    state: RunState,
    sheets: SheetController,
    compactList: Boolean,
) {
    val c = LocalWispColors.current
    val anims = LocalWispAnimationsEnabled.current
    val connectivity by graph.connectivityTester.ui.collectAsStateWithLifecycle()
    val speed = remember(connectivity, config.id, config.nodes) { connectivity.statesByNodeId(config.id, config.nodes) }
    val strategies by graph.groupStrategyStore.flow.collectAsStateWithLifecycle(initialValue = emptyMap())
    val groupSelectionUi by remember {
        graph.controller.groupSelectionCoordinator?.uiStates ?: kotlinx.coroutines.flow.flowOf(emptyMap())
    }.collectAsStateWithLifecycle(initialValue = emptyMap())
    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val saved = settings.savedSelections[config.id].orEmpty()
    val connected = state.phase == ConnPhase.CONNECTED && state.runningProfileId == config.id
    val groups = remember(config.groups, config.defaultProxy) { displayGroups(config) }
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()

    // Surge 6-inspired category filter when multiple orchestration categories exist
    var category by rememberSaveable(config.id) { mutableIntStateOf(0) } // 0 全部, 1 自建组, 2 链式代理, 3 订阅组
    val hasCustom = policyState.customGroups.isNotEmpty()
    val hasChains = policyState.proxyChains.isNotEmpty()
    val hasNative = groups.isNotEmpty()
    val showCategoryStrip = listOf(hasCustom, hasChains, hasNative).count { it } >= 2
    val effectiveCat = groupCategory(category, hasCustom, hasChains, hasNative)

    if (showCategoryStrip) {
        LazyRow(
            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item("cat-all") { ChoiceChip("全部", effectiveCat == 0, onClick = { category = 0 }) }
            if (hasCustom) item("cat-custom") { ChoiceChip("自建组 ${policyState.customGroups.size}", effectiveCat == 1, onClick = { category = 1 }) }
            if (hasChains) item("cat-chains") { ChoiceChip("链式代理 ${policyState.proxyChains.size}", effectiveCat == 2, onClick = { category = 2 }) }
            if (hasNative) item("cat-native") { ChoiceChip("订阅组 ${groups.size}", effectiveCat == 3, onClick = { category = 3 }) }
        }
    }

    if (effectiveCat == 0 || effectiveCat == 1) {
        CustomGroupsSection(graph = graph, config = config, state = state, sheets = sheets)
    }
    if (effectiveCat == 0 || effectiveCat == 2) {
        ProxyChainsSection(graph = graph, config = config, state = state, sheets = sheets)
    }

    if (effectiveCat != 0 && effectiveCat != 3) return

    if (groups.isEmpty()) {
        if (policyState.customGroups.isEmpty() && policyState.proxyChains.isEmpty()) {
            HintText("当前配置没有自带策略组，可在上方新建自定义策略组")
        }
        return
    }

    GroupTitle("配置策略组", top = 2.dp, bottom = 6.dp)

    var expandedGroupId by rememberSaveable(config.id, groups.map { it.id }) {
        mutableStateOf(if (groups.size == 1) groups.first().id else null)
    }

    val blocks = remember(groups, expandedGroupId, compactList) {
        if (compactList) {
            groups.map { listOf(it) }
        } else {
            val out = mutableListOf<List<Group>>()
            var pending: Group? = null
            for (g in groups) {
                if (g.id == expandedGroupId) {
                    if (pending != null) {
                        out += listOf(pending)
                        pending = null
                    }
                    out += listOf(g)
                } else {
                    if (pending == null) pending = g
                    else {
                        out += listOf(pending, g)
                        pending = null
                    }
                }
            }
            if (pending != null) out += listOf(pending)
            out
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (anims) Modifier.animateContentSize(spring(stiffness = 420f, dampingRatio = 0.88f)) else Modifier),
        verticalArrangement = Arrangement.spacedBy(if (compactList) 8.dp else 10.dp),
    ) {
        blocks.forEach { rowGroups ->
            if (rowGroups.size == 1 && rowGroups.first().id == expandedGroupId) {
                val group = rowGroups.first()
                ExpandedPolicyGroupCard(
                    graph = graph,
                    config = config,
                    group = group,
                    state = state,
                    saved = saved,
                    speed = speed,
                    strategies = strategies,
                    groupSelectionUi = groupSelectionUi,
                    connected = connected,
                    testingActive = connectivity.running,
                    compactList = compactList,
                    sheets = sheets,
                    canCollapse = groups.size > 1,
                    onCollapse = { expandedGroupId = null },
                )
            } else if (compactList) {
                val group = rowGroups.first()
                val kernelGroup = state.groups.firstOrNull { connected && it.tag == group.id }
                val actual = if (connected) resolveFromGroup(config, state.groups, group.id) else null
                val effectiveSelected = kernelGroup?.selected?.takeIf { it.isNotBlank() }
                    ?: saved[group.id]
                    ?: group.members.firstOrNull()
                val selectedLabel = actual?.let { kernelTargetName(config, it) }
                    ?: effectiveSelected?.let { kernelTargetName(config, it) }
                    ?: "未选择"
                val gStrategy = strategies[GroupStrategy.keyFor(config.id, group.id)] ?: GroupStrategy()
                CompactCollapsedPolicyGroupRow(
                    group = group,
                    selectedLabel = selectedLabel,
                    isDefault = group.id == config.defaultProxy,
                    isAuto = group.type == GroupType.URL_TEST,
                    strategy = gStrategy,
                    allDown = groupSelectionUi[group.id]?.allDown == true,
                    onClick = { expandedGroupId = group.id },
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    rowGroups.forEach { group ->
                        val kernelGroup = state.groups.firstOrNull { connected && it.tag == group.id }
                        val actual = if (connected) resolveFromGroup(config, state.groups, group.id) else null
                        val effectiveSelected = kernelGroup?.selected?.takeIf { it.isNotBlank() }
                            ?: saved[group.id]
                            ?: group.members.firstOrNull()
                        val selectedLabel = actual?.let { kernelTargetName(config, it) }
                            ?: effectiveSelected?.let { kernelTargetName(config, it) }
                            ?: "未选择"
                        val gStrategy = strategies[GroupStrategy.keyFor(config.id, group.id)] ?: GroupStrategy()
                        val isAuto = group.type == GroupType.URL_TEST
                        val isDefault = group.id == config.defaultProxy
                        CollapsedPolicyGroupCard(
                            group = group,
                            selectedLabel = selectedLabel,
                            isDefault = isDefault,
                            isAuto = isAuto,
                            strategy = gStrategy,
                            allDown = groupSelectionUi[group.id]?.allDown == true,
                            onClick = { expandedGroupId = group.id },
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                    if (rowGroups.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

internal fun groupCategory(selected: Int, custom: Boolean, chains: Boolean, native: Boolean): Int {
    val available = listOf(custom, chains, native)
    return if (available.count { it } >= 2 && available.getOrNull(selected - 1) == true) selected else 0
}

internal fun displayGroups(config: WispConfig): List<Group> {
    val groups = config.groups
    val default = groups.firstOrNull { it.id == config.defaultProxy } ?: return groups
    val others = groups.filterNot { it.id == default.id }.mapTo(HashSet()) { it.name }
    if (default.name !in others) return groups
    val label = if ("默认代理" !in others) "默认代理" else "${default.name} · 默认"
    return groups.map { if (it.id == default.id) it.copy(name = label) else it }
}

@Composable
private fun ProxySpeedtestTopButton(
    running: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalWispColors.current
    val anims = LocalWispAnimationsEnabled.current
    val shape = CircleShape
    val bg by animateColorAsState(if (running) c.focus else c.panel, tween(180), label = "speedBtnBg")
    val border by animateColorAsState(if (running) c.accent.copy(alpha = 0.34f) else c.cardBorder, tween(180), label = "speedBtnBorder")
    val desc = if (running) "取消测速" else "测速全部节点"

    Pressable(
        onClick = onClick,
        role = Role.Button,
        stateDescription = desc,
        modifier = Modifier
            .size(40.dp)
            .clip(shape)
            .background(bg)
            .border(0.5.dp, border, shape)
            .semantics { this.contentDescription = desc },
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (running) {
                if (anims) {
                    val inf = rememberInfiniteTransition(label = "proxySpeedRing")
                    val angle by inf.animateFloat(
                        initialValue = 0f,
                        targetValue = 360f,
                        animationSpec = infiniteRepeatable(tween(920, easing = LinearEasing), RepeatMode.Restart),
                        label = "ringAngle",
                    )
                    val trackColor = c.accent.copy(alpha = 0.16f)
                    val sweepColor = c.accent
                    Canvas(Modifier.size(26.dp)) {
                        val stroke = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round)
                        drawCircle(color = trackColor, style = stroke)
                        drawArc(
                            color = sweepColor,
                            startAngle = angle - 90f,
                            sweepAngle = 108f,
                            useCenter = false,
                            style = stroke,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(8.5.dp)
                        .clip(RoundedCornerShape(2.5.dp))
                        .background(c.accent),
                )
            } else {
                Icon(
                    WispIcons.Gauge,
                    contentDescription = null,
                    tint = c.accent,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}

@Composable
private fun CompactCollapsedPolicyGroupRow(
    group: Group,
    selectedLabel: String,
    isDefault: Boolean,
    isAuto: Boolean,
    strategy: GroupStrategy,
    allDown: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalWispColors.current
    val icon = when {
        isAuto || strategy.mode == GroupStrategy.MODE_AUTO -> WispIcons.Bolt
        strategy.mode == GroupStrategy.MODE_FALLBACK -> WispIcons.Layers
        isDefault -> WispIcons.Globe
        else -> WispIcons.NodesOutline
    }
    val iconBg = when {
        allDown -> c.warnBg
        isAuto || strategy.isAutoManaged || isDefault -> c.focus
        else -> c.neutralBg
    }
    val iconTint = when {
        allDown -> c.warn
        isAuto || strategy.isAutoManaged || isDefault -> c.accent
        else -> c.mid
    }
    Panel(padding = PaddingValues(0.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .rowPressFeedback(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(iconBg),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(16.dp))
            }
            Spacer(Modifier.width(11.dp))
            Text(
                text = group.name,
                style = WispType.bodyStrong,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = if (allDown) "不可用" else selectedLabel,
                style = WispType.caption,
                color = if (allDown) c.warn else c.mid,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(0.9f, fill = false),
            )
            Spacer(Modifier.width(4.dp))
            com.wisp.app.ui.Chevron()
        }
    }
}

@Composable
private fun CollapsedPolicyGroupCard(
    group: Group,
    selectedLabel: String,
    isDefault: Boolean,
    isAuto: Boolean,
    strategy: GroupStrategy,
    allDown: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    val icon = when {
        isAuto || strategy.mode == GroupStrategy.MODE_AUTO -> WispIcons.Bolt
        strategy.mode == GroupStrategy.MODE_FALLBACK -> WispIcons.Layers
        isDefault -> WispIcons.Globe
        else -> WispIcons.NodesOutline
    }
    val iconBg = when {
        allDown -> c.warnBg
        isAuto || strategy.isAutoManaged || isDefault -> c.focus
        else -> c.neutralBg
    }
    val iconTint = when {
        allDown -> c.warn
        isAuto || strategy.isAutoManaged || isDefault -> c.accent
        else -> c.mid
    }
    Panel(modifier = modifier, padding = PaddingValues(0.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .rowPressFeedback(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(iconBg),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(17.dp))
                }
                Spacer(Modifier.weight(1f))
                if (allDown) {
                    StatusPill(text = "异常", tone = StatusTone.WARN)
                } else {
                    Text(
                        text = "${group.members.size}",
                        style = WispType.caption.copy(fontWeight = FontWeight.Medium),
                        color = c.quiet,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Column {
                Text(
                    group.name,
                    style = WispType.bodyStrong.copy(fontWeight = FontWeight.SemiBold),
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    selectedLabel,
                    style = WispType.caption,
                    color = if (allDown) c.warn else c.accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ExpandedPolicyGroupCard(
    graph: AppGraph,
    config: WispConfig,
    group: Group,
    state: RunState,
    saved: Map<String, String>,
    speed: Map<String, SpeedState>,
    strategies: Map<String, GroupStrategy>,
    groupSelectionUi: Map<String, com.wisp.app.service.selection.GroupSelectionUi>,
    connected: Boolean,
    testingActive: Boolean,
    compactList: Boolean,
    sheets: SheetController,
    canCollapse: Boolean,
    onCollapse: () -> Unit,
) {
    val c = LocalWispColors.current
    val kernelGroup = state.groups.firstOrNull { connected && it.tag == group.id }
    val actual = if (connected) resolveFromGroup(config, state.groups, group.id) else null
    val savedMember = saved[group.id]
    val kernelSelected = kernelGroup?.selected
    val effectiveSelected = kernelSelected?.takeIf { it.isNotBlank() } ?: savedMember ?: group.members.firstOrNull()
    val isAuto = group.type == GroupType.URL_TEST
    val isDefault = group.id == config.defaultProxy
    val nodesById = remember(config.nodes) { config.nodes.associateBy { it.id } }
    val groupsById = remember(config.groups) { config.groups.associateBy { it.id } }
    val concreteMemberNodeIds = remember(group.members, nodesById) {
        group.members.filter { it in nodesById }
    }
    val multipleNodes = concreteMemberNodeIds.size >= 2
    val gStrategy = strategies[GroupStrategy.keyFor(config.id, group.id)] ?: GroupStrategy()
    val showStrategyControls = !isAuto && group.type == GroupType.SELECT && multipleNodes
    val gUi = groupSelectionUi[group.id]
    var sortByDelay by rememberSaveable(config.id, group.id) { mutableStateOf(false) }

    val orderedMembers = remember(group.members, sortByDelay, speed, gUi) {
        if (!sortByDelay) group.members
        else group.members.sortedBy { memberId ->
            val d = gUi?.nodeDelays?.get(memberId) ?: (speed[memberId] as? SpeedState.Success)?.delayMs
            d ?: Int.MAX_VALUE
        }
    }

    Panel(padding = PaddingValues(0.dp)) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        group.name,
                        style = WispType.bodyStrong.copy(fontSize = 16.5.sp, fontWeight = FontWeight.SemiBold),
                        color = c.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    val targetName = actual?.let { kernelTargetName(config, it) }
                        ?: effectiveSelected?.let { kernelTargetName(config, it) }
                        ?: "未选择"
                    val modeTag = if (showStrategyControls && gStrategy.mode != GroupStrategy.MODE_INHERIT) {
                        " · ${GroupStrategy.labelShort(gStrategy.mode)}"
                    } else ""
                    Text(
                        "$targetName$modeTag",
                        style = WispType.caption,
                        color = c.mid,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (concreteMemberNodeIds.size >= 3) {
                    IconTool(
                        icon = WispIcons.Sort,
                        label = if (sortByDelay) "恢复原序" else "按延迟排序",
                        tint = if (sortByDelay) c.accent else c.mid,
                        onClick = { sortByDelay = !sortByDelay },
                    )
                }
                if (showStrategyControls) {
                    IconTool(
                        icon = WispIcons.More,
                        label = "分组策略",
                        tint = if (gStrategy.mode != GroupStrategy.MODE_INHERIT) c.accent else c.mid,
                        onClick = {
                            sheets.open(SheetSpec("group-strategy-${group.id}") { ctl ->
                                GroupStrategySheet(graph, config, groupsById.getValue(group.id), ctl)
                            })
                        },
                    )
                }
                if (canCollapse) {
                    IconTool(WispIcons.ChevronUp, "收起策略组", onClick = onCollapse, tint = c.mid)
                }
            }

            if (gUi?.allDown == true) {
                Spacer(Modifier.height(8.dp))
                Text("全部候选暂不可达，已保持当前节点", style = WispType.caption, color = c.warn)
            }

            Spacer(Modifier.height(12.dp))
            if (orderedMembers.isEmpty()) {
                Text("没有可用成员", style = WispType.label, color = c.warn)
            } else {
                var limit by remember(group.id, orderedMembers) { mutableIntStateOf(40) }
                val visibleMembers = remember(orderedMembers, limit) { orderedMembers.take(limit) }
                if (compactList) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        visibleMembers.forEach { memberId ->
                            val isSelected = if (connected) kernelSelected == kernelTagOf(memberId) else effectiveSelected == memberId
                            val healthUi = if (gStrategy.isAutoManaged) gUi else null
                            val memberDown = healthUi?.nodeDown[memberId] == true || speed[memberId] is SpeedState.Failed
                            val memberTesting = speed[memberId] is SpeedState.Testing
                            val memberDelay = healthUi?.nodeDelays?.get(memberId) ?: (speed[memberId] as? SpeedState.Success)?.delayMs
                            val node = nodesById[memberId]
                            val subGroup = groupsById[memberId]
                            val memberName = node?.name ?: subGroup?.name ?: kernelTargetName(config, memberId)
                            val tag = memberProtocolTag(node, subGroup, memberId)
                            CompactGroupMemberRow(
                                name = memberName,
                                tag = tag,
                                selected = isSelected,
                                delayMs = memberDelay,
                                down = memberDown,
                                testing = memberTesting,
                                onClick = {
                                    if (!isAuto && group.type == GroupType.SELECT) {
                                        graph.controller.selectGroupMember(config.id, group.id, memberId, node, isDefault)
                                    }
                                },
                            )
                        }
                        if (limit < orderedMembers.size) {
                            RowAction("显示更多 · 余 ${orderedMembers.size - limit}", onClick = { limit += 40 })
                        }
                    }
                } else {
                    val memberRows = remember(visibleMembers) { visibleMembers.chunked(2) }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        memberRows.forEach { pair ->
                            Row(
                                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                pair.forEach { memberId ->
                                    val isSelected = if (connected) kernelSelected == kernelTagOf(memberId) else effectiveSelected == memberId
                                    val healthUi = if (gStrategy.isAutoManaged) gUi else null
                                    val memberDown = healthUi?.nodeDown[memberId] == true || speed[memberId] is SpeedState.Failed
                                    val memberTesting = speed[memberId] is SpeedState.Testing
                                    val memberDelay = healthUi?.nodeDelays?.get(memberId) ?: (speed[memberId] as? SpeedState.Success)?.delayMs
                                    val node = nodesById[memberId]
                                    val subGroup = groupsById[memberId]
                                    val memberName = node?.name ?: subGroup?.name ?: kernelTargetName(config, memberId)
                                    val tag = memberProtocolTag(node, subGroup, memberId)
                                    SurgeNodeTile(
                                        name = memberName,
                                        tag = tag,
                                        selected = isSelected,
                                        delayMs = memberDelay,
                                        down = memberDown,
                                        testing = memberTesting,
                                        nested = true,
                                        onClick = {
                                            if (!isAuto && group.type == GroupType.SELECT) {
                                                graph.controller.selectGroupMember(
                                                    config.id, group.id, memberId, node, isDefault,
                                                )
                                            }
                                        },
                                        modifier = Modifier.weight(1f).fillMaxHeight(),
                                    )
                                }
                                if (pair.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                        if (limit < orderedMembers.size) {
                            RowAction("显示更多 · 余 ${orderedMembers.size - limit}", onClick = { limit += 40 })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactGroupMemberRow(
    name: String,
    tag: String,
    selected: Boolean,
    delayMs: Int?,
    down: Boolean,
    testing: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalWispColors.current
    val haptic = LocalHapticFeedback.current
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) c.tileSelected else c.tile)
            .border(if (selected) 1.dp else 0.5.dp, if (selected) c.accent.copy(alpha = 0.45f) else c.cardBorder, shape)
            .rowPressFeedback(
                onClick = {
                    if (!selected) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
                role = Role.RadioButton,
                stateDescription = if (selected) "已选中" else "未选中",
            )
            .padding(horizontal = 13.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            name,
            style = WispType.label.copy(
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (selected) c.accent else c.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            tag,
            style = WispType.badge.copy(fontSize = 10.sp),
            color = c.quiet,
            maxLines = 1,
        )
        Spacer(Modifier.width(10.dp))
        WispLatencyBadge(delayMs = delayMs, down = down, testing = testing)
    }
}

private fun memberProtocolTag(node: Node?, subGroup: Group?, memberId: String): String = when {
    node != null -> nodeProtocolLabel(node).uppercase()
    subGroup?.type == GroupType.URL_TEST -> "AUTO"
    subGroup != null -> "GROUP"
    memberId == com.wisp.core.model.Targets.DIRECT -> "DIRECT"
    memberId == com.wisp.core.model.Targets.REJECT -> "REJECT"
    else -> "OUTBOUND"
}

@Composable
private fun HintText(text: String) {
    val c = LocalWispColors.current
    Text(
        text,
        style = WispType.label,
        color = c.mid,
        lineHeight = 22.sp,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
    )
}

private fun kernelTagOf(memberId: String): String =
    if (memberId == com.wisp.core.model.Targets.DIRECT) "direct" else memberId
