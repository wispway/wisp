package com.wisp.app.feature.proxy

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppSettings
import com.wisp.app.data.GroupStrategy
import com.wisp.app.data.DefaultProxyResolver
import com.wisp.app.data.DefaultProxyView
import com.wisp.app.data.SpeedState
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.RunState
import com.wisp.app.ui.Chevron
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.LatencySlot
import com.wisp.app.ui.SchemeSheet
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.Pressable
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.WispType
import com.wisp.app.ui.delayForNode
import com.wisp.app.ui.kernelTargetName
import com.wisp.app.ui.latencyFor
import com.wisp.app.ui.nodeProtocolLabel
import com.wisp.app.ui.resolveFromGroup
import com.wisp.app.data.hostOfUrl
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Node
import com.wisp.core.model.GroupType
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.Scheme

/**
 * Proxy page (PRD §3.3 A/B, docs/preview light2):
 * - default proxy row mirrors the home row (same resolver, same latency source)
 * - node list with tap-to-select and per-node latency/test
 * - rules, groups and effective settings stay discoverable via segments
 */
@Composable
fun ProxyScreen(graph: AppGraph, config: WispConfig?, state: RunState, sheets: SheetController, initialSection: Int = 0) {
    val c = LocalWispColors.current
    if (config == null) {
        WispPage(title = "代理") {
            Panel {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
                    Text("还没有可用配置", style = WispType.bodyStrong, color = c.ink)
                    Spacer(Modifier.height(4.dp))
                    Text("请先在“配置”页导入订阅、分享链接或本地文件。", style = WispType.label, color = c.mid)
                }
            }
        }
        return
    }
    var segment by rememberSaveable(config.id) { mutableIntStateOf(initialSection) } // 0 节点, 1 策略组, 2 规则
    val connectivity by graph.connectivityTester.ui.collectAsStateWithLifecycle()
    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val profileId = index.currentId ?: config.id
    val summary = index.profiles.firstOrNull { it.id == config.id }
    val live = state.phase == ConnPhase.CONNECTED
    val view: DefaultProxyView = remember(config, state.groups, settings.savedSelections) {
        DefaultProxyResolver.view(config, state.groups, settings.savedSelections[config.id].orEmpty())
    }

    WispPage(title = "代理") {
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 16.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 57.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = {
                            when {
                                view.canQuickPick -> sheets.open(SheetSpec("proxy-pick-${view.groupId}") { ctl ->
                                    DefaultProxyPicker(graph, config, state, ctl, view)
                                })
                                view.singleNodeId != null -> sheets.open(SheetSpec("proxy-pick-${view.groupId}") { ctl ->
                                    DefaultProxyPicker(graph, config, state, ctl, view)
                                })
                                else -> segment = 1
                            }
                        },
                    )
                    .padding(horizontal = 20.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("默认代理", style = WispType.bodyStrong, color = c.ink)
                Spacer(Modifier.width(12.dp))
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    Text(view.label, style = WispType.value, color = c.mid, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false))
                    Spacer(Modifier.width(6.dp))
                    Chevron()
                }
            }
            val scheme = Scheme.normalize(state.appliedPolicy?.scheme ?: summary?.scheme)
            RowDivider(Modifier.padding(horizontal = 20.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 57.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = {
                            sheets.open(SheetSpec("proxy-scheme") { ctl ->
                                SchemeSheet(
                                    current = scheme,
                                    reload = live && state.activeMode == ProxyMode.RULE,
                                    onSelect = { chosen -> ctl.close(); graph.controller.setScheme(config.id, chosen) },
                                    controller = ctl,
                                )
                            })
                        },
                    )
                    .padding(horizontal = 20.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("分流", style = WispType.bodyStrong, color = c.ink, modifier = Modifier.weight(1f))
                Text(Scheme.label(scheme), style = WispType.value, color = c.mid)
                Spacer(Modifier.width(6.dp))
                Chevron()
            }
        }

        val showGroupsTab = remember(config.groups, config.nodes.size) { shouldShowGroupsTab(config) }
        val tabs = remember(showGroupsTab) {
            buildList {
                add(0 to "节点")
                if (showGroupsTab) add(1 to "策略组")
                add(2 to "规则")
            }
        }
        val selectedTabIdx = tabs.indexOfFirst { it.first == segment }.coerceAtLeast(0)
        WispSegment(
            options = tabs.map { it.second },
            selectedIndex = selectedTabIdx,
            onSelect = { segment = tabs[it].first },
            modifier = Modifier.padding(bottom = 10.dp),
        )

        when (segment) {
            1 -> if (showGroupsTab) GroupsSection(graph, config, state, sheets) else NodesSection(graph, config, state, view, sheets)
            2 -> RulesSection(
                graph = graph,
                config = config,
                profileId = profileId,
                state = state,
                settings = settings,
                sheets = sheets,
            )
            else -> NodesSection(graph, config, state, view, sheets)
        }
        Spacer(Modifier.height(12.dp))
    }
}

/** Single-node configs with one trivial default group hide the redundant group tab (PRD §3.7 B). */
internal fun shouldShowGroupsTab(config: WispConfig): Boolean =
    config.groups.size > 1 || config.groups.any { it.members.size > 1 }

/** Default proxy chooser shared by the home row and the proxy page (docs/preview sheets.js choose). */
@Composable
fun DefaultProxyPicker(
    graph: AppGraph,
    config: WispConfig,
    state: RunState,
    controller: SheetController,
    view: DefaultProxyView? = null,
) {
    val connectivity by graph.connectivityTester.ui.collectAsStateWithLifecycle()
    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = com.wisp.app.data.AppSettings())
    val resolved = view ?: remember(config, state.groups, settings.savedSelections) {
        DefaultProxyResolver.view(config, state.groups, settings.savedSelections[config.id].orEmpty())
    }
    val nodes = config.nodes.associateBy { it.id }
    SheetHeader(title = "默认代理", controller = controller)
    SheetPanel {
        resolved.choices.forEachIndexed { i, choice ->
            if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
            val checked = resolved.selectedId == choice.id
            val node = nodes[choice.id]
            SheetRow(
                title = choice.name,
                subtitle = node?.let { nodeProtocolLabel(it) },
                checked = checked,
                onClick = {
                    if (!checked) graph.controller.selectGroupMember(resolved.groupId, choice.id)
                    controller.close()
                },
                trailing = if (node != null) ({
                    LatencySlot(
                        state = connectivity.stateFor(config.id, node),
                        onTest = { graph.connectivityTester.testNode(config.id, node.id) },
                    )
                }) else null,
            )
        }
    }
}

@Composable
private fun NodesSection(
    graph: AppGraph,
    config: WispConfig,
    state: RunState,
    view: DefaultProxyView,
    sheets: SheetController,
) {
    val c = LocalWispColors.current
    val connectivity by graph.connectivityTester.ui.collectAsStateWithLifecycle()
    val speed = remember(connectivity, config.nodes) { connectivity.statesByNodeId(config.id, config.nodes) }
    val nodePrefs by graph.nodePrefs.state.collectAsStateWithLifecycle()
    val prefMap = nodePrefs.profiles[config.id].orEmpty()
    var query by rememberSaveable(config.id) { mutableStateOf("") }
    var searching by rememberSaveable(config.id) { mutableStateOf(false) }
    var sortMode by rememberSaveable(config.id) { mutableIntStateOf(0) } // 0 默认, 1 名称, 2 延迟
    var allProfiles by rememberSaveable(config.id) { mutableStateOf(false) }
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val crossSearch = searching && allProfiles && index.profiles.size > 1
    val shown = remember(config.nodes, query, sortMode, speed, prefMap) {
        val q = query.trim()
        val filtered = if (q.isEmpty()) config.nodes else config.nodes.filter {
            it.name.contains(q, ignoreCase = true) || it.server.contains(q, ignoreCase = true) ||
                it.type.contains(q, ignoreCase = true)
        }
        val ordered = when (sortMode) {
            1 -> filtered.sortedBy { it.name.lowercase() }
            2 -> filtered.sortedBy { (speed[it.id] as? SpeedState.Success)?.delayMs ?: Int.MAX_VALUE }
            else -> filtered
        }
        // Pinned nodes always stay on top; favorites float first within the default order.
        ordered.sortedWith(
            compareBy<Node> { if (prefMap[it.id]?.pinned == true) 0 else 1 }
                .thenBy { if (sortMode == 0 && prefMap[it.id]?.favorite == true) 0 else 1 },
        )
    }
    val openDetail: (Node) -> Unit = { node ->
        sheets.open(SheetSpec("node-${node.id}") { ctl ->
            NodeDetailSheet(graph, config.id, node.id, ctl)
        })
    }
    val choiceIds = remember(view.choices) { view.choices.map { it.id }.toSet() }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        GroupTitle(if (crossSearch) "全部配置" else "节点 · ${config.nodes.size}", Modifier.weight(1f))
        if (config.nodes.size > 1 || index.profiles.size > 1 || searching) {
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
        if (config.nodes.size > 1 && !crossSearch) {
            IconTool(
                WispIcons.Gauge,
                if (connectivity.running) "连通性测试进行中" else "测试当前配置的节点",
                onClick = { graph.connectivityTester.testProfile(config.id) },
                enabled = !connectivity.running,
                tint = if (connectivity.running) c.quiet else c.accent,
            )
        }
    }
    if (searching) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text(if (crossSearch) "搜索全部订阅的节点名称、协议或服务器" else "搜索名称、协议或服务器", style = WispType.label, color = c.quiet) },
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
        if (index.profiles.size > 1) {
            WispSegment(
                options = listOf("当前配置", "全部配置"),
                selectedIndex = if (allProfiles) 1 else 0,
                onSelect = { allProfiles = it == 1 },
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
        if (!crossSearch && config.nodes.size > 1) Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf("默认顺序", "按名称", "按延迟").forEachIndexed { i, label ->
                val on = sortMode == i
                Pressable(
                    onClick = { sortMode = i },
                    role = Role.Tab,
                    stateDescription = if (on) "已选中" else "未选中",
                    modifier = Modifier
                        .heightIn(min = 34.dp)
                        .clip(RoundedCornerShape(17.dp))
                        .background(if (on) c.focus else c.track)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text(
                        label,
                        style = WispType.caption,
                        color = if (on) c.accent else c.mid,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }

    if (crossSearch) {
        CrossProfileSearchContent(graph, config, query, sheets)
        return
    }

    Panel(padding = PaddingValues(0.dp)) {
        if (shown.isEmpty()) {
            Text("没有匹配的节点", style = WispType.label, color = c.mid, modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp))
        }
        shown.forEachIndexed { i, node ->
            if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
            val st = speed[node.id]
            val manualSelected = !view.isAuto && view.selectedId == node.id
            val selectable = node.id in choiceIds
            val np = prefMap[node.id]
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 57.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Tap the node name to select it; tapping the latency slot tests only.
                Pressable(
                    onClick = {
                        if (selectable && !manualSelected) graph.controller.selectGroupMember(view.groupId, node.id)
                        else openDetail(node)
                    },
                    modifier = Modifier.weight(1f),
                    stateDescription = if (manualSelected) "已选中" else "未选中",
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 57.dp).padding(start = 14.dp, end = 2.dp, top = 9.dp, bottom = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(25.dp), contentAlignment = Alignment.CenterStart) {
                            if (manualSelected) {
                                Icon(WispIcons.Check, contentDescription = "已选中", tint = c.accent, modifier = Modifier.size(20.dp))
                            }
                        }
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    node.name,
                                    style = WispType.bodyStrong.copy(fontWeight = if (manualSelected) FontWeight.SemiBold else FontWeight.Medium),
                                    color = c.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (np?.pinned == true) {
                                    Spacer(Modifier.width(5.dp))
                                    Icon(WispIcons.Pin, contentDescription = "已置顶", tint = c.accent, modifier = Modifier.size(15.dp))
                                }
                                if (np?.favorite == true) {
                                    Spacer(Modifier.width(5.dp))
                                    Icon(WispIcons.Star, contentDescription = "已收藏", tint = c.accent, modifier = Modifier.size(15.dp))
                                }
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(nodeProtocolLabel(node), style = WispType.caption, color = c.mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                LatencySlot(
                    state = st,
                    onTest = { graph.connectivityTester.testNode(config.id, node.id) },
                    modifier = Modifier.padding(end = 0.dp),
                )
                IconTool(
                    WispIcons.More,
                    "节点操作",
                    onClick = { openDetail(node) },
                    tint = c.mid,
                )
            }
        }
    }
}

@Composable
private fun GroupsSection(graph: AppGraph, config: WispConfig, state: RunState, sheets: SheetController) {
    val c = LocalWispColors.current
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
    val groups = config.groups
    if (groups.isEmpty()) {
        HintText("当前配置没有策略组。")
        return
    }
    groups.forEach { group ->
        val kernelGroup = state.groups.firstOrNull { it.tag == group.id }
        val actual = if (connected) resolveFromGroup(config, state.groups, group.id) else null
        val savedMember = saved[group.id]
        val kernelSelected = kernelGroup?.selected
        val effectiveSelected = kernelSelected?.takeIf { it.isNotBlank() } ?: savedMember ?: group.members.firstOrNull()
        val isAuto = group.type == GroupType.URL_TEST
        val isDefault = group.id == config.defaultProxy
        val nodeMembers = group.members.filter { m -> config.nodes.any { it.id == m } }
        val gStrategy = strategies[GroupStrategy.keyFor(config.id, group.id)] ?: GroupStrategy()
        val showStrategyControls = !isAuto && group.type == GroupType.SELECT && nodeMembers.size >= 2
        GroupTitle(
            group.name + (if (isAuto) " · 自动优选" else "") + if (isDefault) " · 默认代理" else "",
            Modifier.padding(start = 0.dp, top = 16.dp),
        )
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 12.dp)) {
            if (showStrategyControls) {
                SheetRowInline(
                    title = "分组策略",
                    value = GroupStrategy.label(gStrategy.mode),
                    onClick = {
                        sheets.open(SheetSpec("group-strategy-${group.id}") { ctl ->
                            GroupStrategySheet(graph, config, group, ctl)
                        })
                    },
                )
                RowDivider(Modifier.padding(horizontal = 20.dp))
                val gUi = groupSelectionUi[group.id]
                if (gUi?.allDown == true) {
                    Text(
                        "所有成员暂时均不可达，保持当前选择并稍后重试（不会切到直连）",
                        style = WispType.caption,
                        color = c.warn,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                    RowDivider(Modifier.padding(horizontal = 20.dp))
                }
            }
            if (actual != null) {
                InfoLine("实际走向", kernelTargetName(config, actual))
                RowDivider(Modifier.padding(horizontal = 20.dp))
            }
            // url-test target/interval are built into compilation, not shown as parameter rows (PRD §3.7 B).
            if (group.members.isEmpty()) {
                Text("没有可用成员", style = WispType.label, color = c.warn, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
            }
            group.members.forEachIndexed { mi, memberId ->
                if (mi > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
                val isSelected = if (connected) kernelSelected == kernelTagOf(memberId) else effectiveSelected == memberId
                val healthUi = if (gStrategy.isAutoManaged) groupSelectionUi[group.id] else null
                val memberDown = healthUi?.nodeDown[memberId] == true
                val memberDelay = healthUi?.nodeDelays?.get(memberId) ?: (speed[memberId] as? SpeedState.Success)?.delayMs
                val priorityRank = if (gStrategy.mode == GroupStrategy.MODE_FALLBACK) {
                    GroupStrategy.sanitizedPriority(gStrategy.priorityIds, nodeMembers).indexOf(memberId).let { if (it >= 0) it + 1 else null }
                } else null
                val memberName = kernelTargetName(config, memberId)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 54.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            enabled = !isAuto && group.type == GroupType.SELECT,
                            role = Role.RadioButton,
                            onClick = { graph.controller.selectGroupMember(group.id, memberId) },
                        )
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(27.dp), contentAlignment = Alignment.CenterStart) {
                        if (isSelected) {
                            Icon(WispIcons.Check, contentDescription = "已选中", tint = c.accent, modifier = Modifier.size(21.dp))
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            memberName,
                            style = WispType.bodyStrong.copy(fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium),
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val sub = buildString {
                            if (memberDown) append("暂不可达")
                            if (priorityRank != null && priorityRank > 0) {
                                if (isNotEmpty()) append(" · ")
                                append("优先级 $priorityRank")
                            }
                            if (config.groups.any { it.id == memberId }) {
                                if (isNotEmpty()) append(" · ")
                                append("子策略组")
                            } else if (memberId != memberName && !memberDown && priorityRank == null) append(memberId)
                        }
                        if (sub.isNotEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            Text(sub, style = WispType.caption, color = if (memberDown) c.warn else c.mid, maxLines = 1)
                        }
                    }
                    if (memberDelay != null && !memberDown) {
                        Text("$memberDelay ms", style = WispType.value, color = c.accent)
                    }
                    if (memberId == savedMember && !gStrategy.isAutoManaged) {
                        Spacer(Modifier.width(8.dp))
                        Text("已手选", style = WispType.caption, color = c.mid)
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

@Composable
private fun InfoLine(label: String, value: String) {
    val c = LocalWispColors.current
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = WispType.label, color = c.mid, modifier = Modifier.weight(1f))
        Text(
            value,
            style = WispType.value,
            color = c.ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 220.dp),
        )
    }
}

private fun kernelTagOf(memberId: String): String =
    if (memberId == com.wisp.core.model.Targets.DIRECT) "direct" else memberId

@Composable
private fun SheetRowInline(title: String, value: String, onClick: () -> Unit) {
    val c = LocalWispColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = WispType.bodyStrong, color = c.ink, modifier = Modifier.weight(1f))
        Text(value, style = WispType.value, color = c.accent)
        Spacer(Modifier.width(4.dp))
        Chevron()
    }
}
