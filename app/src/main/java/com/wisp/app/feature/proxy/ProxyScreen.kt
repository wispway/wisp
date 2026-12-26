package com.wisp.app.feature.proxy

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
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
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.LocalWispAnimationsEnabled
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.Pressable
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.StatusPill
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispEmptyRow
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispLazyPage
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispSearchField
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.WispType
import com.wisp.app.ui.kernelTargetName
import com.wisp.app.ui.nodeProtocolLabel
import com.wisp.app.ui.resolveFromGroup
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.WispConfig

/**
 * Surge 6-inspired Proxy & Policy Group page (v1.2.0):
 * - Nodes render as a crisp 2-column spatial tile grid with uppercase protocol badges & translucent
 *   brand-blue selection fills (single-node configs stay calm & minimal).
 * - Policy Groups render as a 2-column card grid that expands IN PLACE into a nested 2-column
 *   member tile grid without losing spatial context.
 */
@Composable
fun ProxyScreen(graph: AppGraph, config: WispConfig?, state: RunState, sheets: SheetController, initialSection: Int = 0) {
    val c = LocalWispColors.current
    if (config == null) {
        WispPage(title = "代理") {
            Panel(padding = PaddingValues(0.dp)) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp)) {
                    Text("还没有可用配置", style = WispType.bodyStrong, color = c.ink)
                    Spacer(Modifier.height(4.dp))
                    Text("请在配置页导入订阅、节点链接或文件", style = WispType.label, color = c.mid)
                }
            }
        }
        return
    }
    var segment by rememberSaveable(config.id) { mutableIntStateOf(initialSection) } // 0 节点, 1 策略组, 2 规则
    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val profileId = index.currentId ?: config.id
    val view: DefaultProxyView = remember(config, state.groups, settings.savedSelections) {
        DefaultProxyResolver.view(config, state.groups, settings.savedSelections[config.id].orEmpty())
    }
    val connectivity by graph.connectivityTester.ui.collectAsStateWithLifecycle()
    val speed = remember(connectivity, config.nodes) { connectivity.statesByNodeId(config.id, config.nodes) }
    val ranking = remember(config.id) { com.wisp.app.data.ProbeRanking() }.results(connectivity)
    val nodePrefs by graph.nodePrefs.state.collectAsStateWithLifecycle()
    val prefMap = nodePrefs.profiles[config.id].orEmpty()
    var query by rememberSaveable(config.id) { mutableStateOf("") }
    var searching by rememberSaveable(config.id) { mutableStateOf(false) }
    var sortMode by rememberSaveable(config.id) { mutableIntStateOf(0) } // 0 默认, 1 名称, 2 延迟
    var sortMenu by rememberSaveable(config.id) { mutableStateOf(false) }
    var hideUnreachable by rememberSaveable(config.id) { mutableStateOf(false) }
    var regionFilter by rememberSaveable(config.id) { mutableStateOf(com.wisp.app.data.NodeRegionClassifier.FILTER_ALL) }
    var allProfiles by rememberSaveable(config.id) { mutableStateOf(false) }
    val crossSearch = searching && allProfiles && index.profiles.size > 1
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
    val qualityState by graph.nodeQualityStore.state.collectAsStateWithLifecycle()
    val qualityById = remember(qualityState, config.id) {
        graph.nodeQualityStore.summariesFor(config.id)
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
                    val q = qualityById[node.id]
                    when {
                        live is SpeedState.Success && q?.stability != com.wisp.app.data.NodeStability.POOR -> 0
                        live is SpeedState.Success -> 1
                        q?.stability == com.wisp.app.data.NodeStability.STABLE && q.medianLatencyMs != null -> 2
                        q == null || q.stability == com.wisp.app.data.NodeStability.UNKNOWN -> 3
                        q.stability == com.wisp.app.data.NodeStability.FLAKY -> 4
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

    val policyUiState by graph.policyStore.state.collectAsStateWithLifecycle()
    val showGroupsTab = remember(config.groups, config.nodes.size, index.profiles.size, policyUiState.customGroups.size, policyUiState.proxyChains.size) {
        shouldShowGroupsTab(config) ||
            index.profiles.size > 1 ||
            config.nodes.size > 1 ||
            policyUiState.customGroups.isNotEmpty() ||
            policyUiState.proxyChains.isNotEmpty()
    }
    val tabs = remember(showGroupsTab) {
        buildList {
            add(0 to "节点")
            if (showGroupsTab) add(1 to "策略组")
            add(3 to "服务")
            add(2 to "规则")
        }
    }
    val selectedTabIdx = tabs.indexOfFirst { it.first == segment }.coerceAtLeast(0)
    val activeSection = tabs[selectedTabIdx].first

    WispLazyPage(title = "代理") {
        item(key = "proxy-tabs") {
            WispSegment(
                options = tabs.map { it.second },
                selectedIndex = selectedTabIdx,
                onSelect = { segment = tabs[it].first },
                modifier = Modifier.padding(bottom = 12.dp),
            )
            if (activeSection == 0 && view.singleNodeId == null) {
                Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                    WispRow(title = "默认代理", value = view.label, onClick = {
                        if (view.canQuickPick || com.wisp.app.data.NodeQuickPick.defaultSelectGroup(config) != null) {
                            sheets.open(SheetSpec("default-proxy") { ctl ->
                                DefaultProxyPicker(graph, config.id, ctl)
                            })
                        } else segment = 1
                    })
                }
            }
        }
        when (activeSection) {
            1 -> item(key = "groups-section") {
                GroupsSection(graph, config, state, sheets)
            }
            3 -> item(key = "services-section") {
                ServicesSection(graph, config, profileId, sheets)
            }
            2 -> item(key = "rules-section") {
                RulesSection(
                    graph = graph,
                    config = config,
                    profileId = profileId,
                    state = state,
                    settings = settings,
                    sheets = sheets,
                )
            }
            else -> {
                item(key = "nodes-header") {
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
                    androidx.compose.animation.AnimatedVisibility(
                        visible = sortMenu && !crossSearch && config.nodes.size > 1,
                        enter = if (anims) androidx.compose.animation.expandVertically() + androidx.compose.animation.fadeIn() else androidx.compose.animation.EnterTransition.None,
                        exit = if (anims) androidx.compose.animation.shrinkVertically() + androidx.compose.animation.fadeOut() else androidx.compose.animation.ExitTransition.None,
                    ) {
                        Panel(padding = PaddingValues(horizontal = 12.dp, vertical = 10.dp), modifier = Modifier.padding(bottom = 10.dp)) {
                            Column(Modifier.fillMaxWidth()) {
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
                                    com.wisp.app.ui.ChoiceChip(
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
                        androidx.compose.foundation.lazy.LazyRow(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            item("all") {
                                com.wisp.app.ui.ChoiceChip(
                                    text = "全部",
                                    selected = effectiveRegionFilter == com.wisp.app.data.NodeRegionClassifier.FILTER_ALL,
                                    onClick = { regionFilter = com.wisp.app.data.NodeRegionClassifier.FILTER_ALL },
                                )
                            }
                            if (hasFavorites) {
                                item("fav") {
                                    com.wisp.app.ui.ChoiceChip(
                                        text = "收藏",
                                        selected = effectiveRegionFilter == com.wisp.app.data.NodeRegionClassifier.FILTER_FAV,
                                        onClick = { regionFilter = com.wisp.app.data.NodeRegionClassifier.FILTER_FAV },
                                    )
                                }
                            }
                            items(availableRegions.size, key = { availableRegions[it] }) { idx ->
                                val reg = availableRegions[idx]
                                com.wisp.app.ui.ChoiceChip(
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
                if (crossSearch) {
                    item(key = "cross-search") {
                        CrossProfileSearchContent(graph, config, query, sheets)
                    }
                } else if (shownNodes.isEmpty()) {
                    item(key = "nodes-empty") {
                        Panel(padding = PaddingValues(0.dp)) {
                            if (hideUnmeasured) {
                                WispRow(title = "没有符合条件的节点", value = "显示未测得节点",
                                    onClick = { hideUnreachable = false })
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
        }
        item(key = "proxy-bottom-spacer") { Spacer(Modifier.height(14.dp)) }
    }
}

/** Node section header always reflects the active sort outside the search field (PRD §3.8 A). */
internal fun nodeSortSummary(count: Int, sortMode: Int, crossSearch: Boolean): String {
    if (crossSearch) return "全部配置"
    val suffix = when (sortMode) {
        1 -> "  名称"
        2 -> "  延迟"
        else -> ""
    }
    return "节点 $count$suffix"
}

/** Single-node configs with one trivial default group hide the redundant group tab (PRD §3.7 B). */
internal fun shouldShowGroupsTab(config: WispConfig): Boolean =
    config.groups.size > 1 || config.groups.any { it.members.size > 1 }

/** Surge 6-inspired 2-column spatial node tile grid with uppercase protocol tags & tinted selection fill. */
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
            nested -> c.cardBorder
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
                    down -> Text("不可达", style = WispType.badge.copy(fontSize = 10.5.sp), color = c.warn)
                    delayMs != null -> {
                        val msColor = when {
                            delayMs < 180 -> c.success
                            delayMs < 450 -> c.accent
                            else -> c.warn
                        }
                        Text("$delayMs ms", style = WispType.badge.copy(fontSize = 10.5.sp), color = msColor)
                    }
                    !qualityHint.isNullOrBlank() -> {
                        Text(qualityHint, style = WispType.badge.copy(fontSize = 10.sp), color = c.warn.copy(alpha = 0.85f))
                    }
                }
            }
        }
    }
}

/**
 * Surge 6-inspired 2-column Policy Group Grid with smooth In-Place Expansion:
 * tapping any group card expands it right in place into a full-width card containing a 2-column
 * nested member tile grid, keeping surrounding context intact.
 */
@Composable
private fun GroupsSection(graph: AppGraph, config: WispConfig, state: RunState, sheets: SheetController) {
    val c = LocalWispColors.current
    val anims = LocalWispAnimationsEnabled.current
    val connectivity by graph.connectivityTester.ui.collectAsStateWithLifecycle()
    val speed = remember(connectivity, config.nodes) { connectivity.statesByNodeId(config.id, config.nodes) }
    val strategies by graph.groupStrategyStore.flow.collectAsStateWithLifecycle(initialValue = emptyMap())
    val groupSelectionUi by remember {
        graph.controller.groupSelectionCoordinator?.uiStates ?: kotlinx.coroutines.flow.flowOf(emptyMap())
    }.collectAsStateWithLifecycle(initialValue = emptyMap())
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val currentId = index.currentId
    val saved = currentId?.let { settings.savedSelections[it] }.orEmpty()
    val connected = state.phase == ConnPhase.CONNECTED
    val groups = remember(config.groups, config.defaultProxy) { displayGroups(config) }
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()

    CustomGroupsSection(graph = graph, config = config, state = state, sheets = sheets)
    ProxyChainsSection(graph = graph, config = config, state = state, sheets = sheets)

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

    // Build visual blocks: expanded group gets a full-width row; collapsed neighbors pair 2-across.
    val blocks = remember(groups, expandedGroupId) {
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

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (anims) Modifier.animateContentSize(spring(stiffness = 420f, dampingRatio = 0.88f)) else Modifier),
        verticalArrangement = Arrangement.spacedBy(10.dp),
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
                    sheets = sheets,
                    canCollapse = groups.size > 1,
                    onCollapse = { expandedGroupId = null },
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    rowGroups.forEach { group ->
                        val kernelGroup = state.groups.firstOrNull { it.tag == group.id }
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

// Imported subscriptions may already have a group named like the synthetic default selector.
internal fun displayGroups(config: WispConfig): List<Group> {
    val groups = config.groups
    val default = groups.firstOrNull { it.id == config.defaultProxy } ?: return groups
    val others = groups.filterNot { it.id == default.id }.mapTo(HashSet()) { it.name }
    if (default.name !in others) return groups
    val label = if ("默认代理" !in others) "默认代理" else "${default.name} · 默认"
    return groups.map { if (it.id == default.id) it.copy(name = label) else it }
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
                val badgeText = when {
                    allDown -> "异常"
                    isAuto -> "自动"
                    strategy.mode != GroupStrategy.MODE_INHERIT -> GroupStrategy.labelShort(strategy.mode)
                    isDefault -> "默认"
                    else -> "${group.members.size}"
                }
                StatusPill(
                    text = badgeText,
                    tone = when {
                        allDown -> StatusTone.WARN
                        isDefault || isAuto || strategy.isAutoManaged -> StatusTone.ACCENT
                        else -> StatusTone.NEUTRAL
                    },
                )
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
    sheets: SheetController,
    canCollapse: Boolean,
    onCollapse: () -> Unit,
) {
    val c = LocalWispColors.current
    val kernelGroup = state.groups.firstOrNull { it.tag == group.id }
    val actual = if (connected) resolveFromGroup(config, state.groups, group.id) else null
    val savedMember = saved[group.id]
    val kernelSelected = kernelGroup?.selected
    val effectiveSelected = kernelSelected?.takeIf { it.isNotBlank() } ?: savedMember ?: group.members.firstOrNull()
    val isAuto = group.type == GroupType.URL_TEST
    val isDefault = group.id == config.defaultProxy
    val nodesById = remember(config.nodes) { config.nodes.associateBy { it.id } }
    val groupsById = remember(config.groups) { config.groups.associateBy { it.id } }
    val multipleNodes = remember(group.members, nodesById) { group.members.asSequence().filter { it in nodesById }.take(2).count() == 2 }
    val gStrategy = strategies[GroupStrategy.keyFor(config.id, group.id)] ?: GroupStrategy()
    val showStrategyControls = !isAuto && group.type == GroupType.SELECT && multipleNodes
    val gUi = groupSelectionUi[group.id]

    Panel(padding = PaddingValues(0.dp)) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            group.name,
                            style = WispType.bodyStrong.copy(fontSize = 16.5.sp, fontWeight = FontWeight.SemiBold),
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (isDefault) {
                            Spacer(Modifier.width(6.dp))
                            StatusPill("默认", StatusTone.ACCENT)
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    val activeText = actual?.let { "实际走向 · ${kernelTargetName(config, it)}" }
                        ?: effectiveSelected?.let { kernelTargetName(config, it) }
                        ?: "未选择"
                    Text(activeText, style = WispType.caption, color = c.mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (showStrategyControls) {
                    Pressable(
                        onClick = {
                            sheets.open(SheetSpec("group-strategy-${group.id}") { ctl ->
                                GroupStrategySheet(graph, config, groupsById.getValue(group.id), ctl)
                            })
                        },
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(c.focus)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text(
                            GroupStrategy.labelShort(gStrategy.mode),
                            style = WispType.badge,
                            color = c.accent,
                        )
                    }
                }
                if (canCollapse) {
                    Spacer(Modifier.width(4.dp))
                    IconTool(WispIcons.ChevronUp, "收起策略组", onClick = onCollapse, tint = c.mid)
                }
            }

            if (gUi?.allDown == true) {
                Spacer(Modifier.height(8.dp))
                Text("全部候选暂不可达，已保持当前节点", style = WispType.caption, color = c.warn)
            }

            Spacer(Modifier.height(12.dp))
            if (group.members.isEmpty()) {
                Text("没有可用成员", style = WispType.label, color = c.warn)
            } else {
                var limit by remember(group.id, group.members) { mutableIntStateOf(40) }
                val memberRows = remember(group.members, limit) { group.members.take(limit).chunked(2) }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    memberRows.forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            pair.forEach { memberId ->
                                val isSelected = if (connected) kernelSelected == kernelTagOf(memberId) else effectiveSelected == memberId
                                val healthUi = if (gStrategy.isAutoManaged) gUi else null
                                val memberDown = healthUi?.nodeDown[memberId] == true
                                val memberDelay = healthUi?.nodeDelays?.get(memberId) ?: (speed[memberId] as? SpeedState.Success)?.delayMs
                                val node = nodesById[memberId]
                                val subGroup = groupsById[memberId]
                                val memberName = node?.name ?: subGroup?.name ?: kernelTargetName(config, memberId)
                                val tag = when {
                                    node != null -> nodeProtocolLabel(node).uppercase()
                                    subGroup?.type == GroupType.URL_TEST -> "AUTO"
                                    subGroup != null -> "GROUP"
                                    memberId == com.wisp.core.model.Targets.DIRECT -> "DIRECT"
                                    memberId == com.wisp.core.model.Targets.REJECT -> "REJECT"
                                    else -> "OUTBOUND"
                                }
                                SurgeNodeTile(
                                    name = memberName,
                                    tag = tag,
                                    selected = isSelected,
                                    delayMs = memberDelay,
                                    down = memberDown,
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
                    if (limit < group.members.size) {
                        RowAction("显示更多 · 余 ${group.members.size - limit}", onClick = { limit += 40 })
                    }
                }
            }
        }
    }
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
