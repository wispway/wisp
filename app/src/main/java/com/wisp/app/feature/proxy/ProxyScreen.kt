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
import com.wisp.app.data.DefaultProxyResolver
import com.wisp.app.data.DefaultProxyView
import com.wisp.app.data.SpeedState
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.RunState
import com.wisp.app.ui.Chevron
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
import com.wisp.core.model.Node
import com.wisp.core.model.GroupType
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.WispConfig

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
    val speed by graph.speedTester.results.collectAsStateWithLifecycle()
    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val live = state.phase == ConnPhase.CONNECTED
    val multi = config.nodes.size > 1
    val view: DefaultProxyView = remember(config, state.groups, settings.savedSelections) {
        DefaultProxyResolver.view(config, state.groups, settings.savedSelections[config.id].orEmpty())
    }
    val selectedNodeId = view.selectedNodeId
    val singleTestable = view.singleNodeId != null

    WispPage(
        title = "代理",
        actions = {
            if (multi) {
                RowAction(
                    text = "全部测速",
                    onClick = { graph.controller.testNodes() },
                    enabled = live,
                )
            }
        },
    ) {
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
                                singleTestable -> config.nodes.firstOrNull { it.id == view.singleNodeId }?.let {
                                    if (!live) sheets.showNode(it)
                                    else if (speed[it.id] !is SpeedState.Testing) graph.controller.testNodes(listOf(it.id))
                                }
                                view.canQuickPick -> sheets.open(SheetSpec("proxy-pick-${view.groupId}") { ctl ->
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
                    val delay = latencyFor(state, speed, selectedNodeId)
                    val testing = selectedNodeId != null && speed[selectedNodeId] is SpeedState.Testing
                    if (singleTestable && live) {
                        when {
                            testing -> Text("测速中", style = WispType.value, color = c.mid)
                            delay != null && delay > 0 ->
                                Text("$delay ms", style = WispType.value, color = c.accent, fontWeight = FontWeight.Medium)
                            speed[selectedNodeId] is SpeedState.Failed -> Text("失败", style = WispType.value, color = c.warn)
                            else -> Text("测速", style = WispType.value, color = c.accent, fontWeight = FontWeight.Medium)
                        }
                    } else {
                        Text(view.label, style = WispType.value, color = c.mid, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false))
                        Spacer(Modifier.width(6.dp))
                        Chevron()
                    }
                }
            }
            RowDivider(Modifier.padding(horizontal = 20.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 57.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = { segment = 2 },
                    )
                    .padding(horizontal = 20.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("分流规则", style = WispType.bodyStrong, color = c.ink, modifier = Modifier.weight(1f))
                Text("${config.rules.size} 条", style = WispType.value, color = c.mid)
                Spacer(Modifier.width(6.dp))
                Chevron()
            }
        }

        WispSegment(
            options = listOf("节点", "策略组", "规则"),
            selectedIndex = segment,
            onSelect = { segment = it },
            modifier = Modifier.padding(bottom = 10.dp),
        )

        when (segment) {
            0 -> NodesSection(graph, config, state, view, live, sheets)
            1 -> GroupsSection(graph, config, state)
            else -> RulesSection(config, state)
        }
        Spacer(Modifier.height(12.dp))
    }
}

/** Default proxy chooser shared by the home row and the proxy page (docs/preview sheets.js choose). */
@Composable
fun DefaultProxyPicker(
    graph: AppGraph,
    config: WispConfig,
    state: RunState,
    controller: SheetController,
    view: DefaultProxyView? = null,
) {
    val c = LocalWispColors.current
    val speed by graph.speedTester.results.collectAsStateWithLifecycle()
    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = com.wisp.app.data.AppSettings())
    val live = state.phase == ConnPhase.CONNECTED
    val resolved = view ?: remember(config, state.groups, settings.savedSelections) {
        DefaultProxyResolver.view(config, state.groups, settings.savedSelections[config.id].orEmpty())
    }
    val nodes = config.nodes.associateBy { it.id }
    SheetHeader(title = "默认代理", controller = controller)
    SheetPanel {
        resolved.choices.forEachIndexed { i, choice ->
            if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
            val checked = resolved.selectedId == choice.id
            SheetRow(
                title = choice.name,
                subtitle = nodes[choice.id]?.let { nodeProtocolLabel(it) },
                checked = checked,
                onClick = {
                    if (!checked) graph.controller.selectGroupMember(resolved.groupId, choice.id)
                    controller.close()
                },
                trailing = {
                    if (live && !choice.isAuto) {
                        val d = latencyFor(state, speed, choice.id)
                        val s = speed[choice.id]
                        val text = when {
                            s is SpeedState.Testing -> "测速中"
                            d != null && d > 0 -> "$d ms"
                            s is SpeedState.Failed -> "失败"
                            else -> "—"
                        }
                        Text(text, style = WispType.value, color = if (d != null && d > 0) c.accent else c.mid, maxLines = 1)
                    }
                },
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
    live: Boolean,
    sheets: SheetController,
) {
    val c = LocalWispColors.current
    val speed by graph.speedTester.results.collectAsStateWithLifecycle()
    var query by rememberSaveable(config.id) { mutableStateOf("") }
    var sortMode by rememberSaveable(config.id) { mutableIntStateOf(0) } // 0 默认, 1 名称, 2 延迟
    val shown = remember(config.nodes, query, sortMode, speed, state.outbounds, state.groups) {
        val q = query.trim()
        val filtered = if (q.isEmpty()) config.nodes else config.nodes.filter {
            it.name.contains(q, ignoreCase = true) || it.server.contains(q, ignoreCase = true) ||
                it.type.contains(q, ignoreCase = true)
        }
        when (sortMode) {
            1 -> filtered.sortedBy { it.name.lowercase() }
            2 -> filtered.sortedBy { delayForNode(it.id, state.outbounds, state.groups, speed[it.id]) ?: Int.MAX_VALUE }
            else -> filtered
        }
    }
    val choiceIds = remember(view.choices) { view.choices.map { it.id }.toSet() }

    var filtering by rememberSaveable(config.id) { mutableStateOf(config.nodes.size > 6) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        GroupTitle("节点 · ${config.nodes.size}", Modifier.weight(1f))
        RowAction(if (filtering) "收起" else "筛选", onClick = {
            filtering = !filtering
            if (!filtering) {
                query = ""
                sortMode = 0
            }
        })
    }
    if (filtering) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("搜索名称、协议或服务器", style = WispType.label, color = c.quiet) },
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
        Row(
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

    Panel(padding = PaddingValues(0.dp)) {
        if (shown.isEmpty()) {
            Text("没有匹配的节点", style = WispType.label, color = c.mid, modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp))
        }
        shown.forEachIndexed { i, node ->
            if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
            val st = speed[node.id]
            val externalDelay = delayForNode(node.id, state.outbounds, state.groups)
            val manualSelected = !view.isAuto && view.selectedId == node.id
            val selectable = node.id in choiceIds
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 57.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // left: check (only when a manual member is effective) + name/protocol; tapping selects the node
                Pressable(
                    onClick = {
                        if (selectable && !manualSelected) graph.controller.selectGroupMember(view.groupId, node.id)
                        else sheets.showNode(node)
                    },
                    modifier = Modifier.weight(1f),
                    stateDescription = if (manualSelected) "已选中" else "未选中",
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 57.dp).padding(start = 14.dp, end = 4.dp, top = 9.dp, bottom = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(27.dp), contentAlignment = Alignment.CenterStart) {
                            if (manualSelected) {
                                Icon(WispIcons.Check, contentDescription = null, tint = c.accent, modifier = Modifier.size(21.dp))
                            }
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                node.name,
                                style = WispType.bodyStrong.copy(fontWeight = if (manualSelected) FontWeight.SemiBold else FontWeight.Medium),
                                color = c.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(nodeProtocolLabel(node), style = WispType.caption, color = c.mid, maxLines = 1)
                        }
                    }
                }
                // right: latency + test action
                val testing = st is SpeedState.Testing
                val delayText = when {
                    testing -> "测速中"
                    st is SpeedState.Success -> "${st.delayMs} ms"
                    st is SpeedState.Failed -> "失败"
                    externalDelay != null -> "$externalDelay ms"
                    else -> "测速"
                }
                val delayColor = when {
                    testing -> c.mid
                    st is SpeedState.Failed -> c.warn
                    else -> c.accent
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (live) {
                        RowAction(
                            text = delayText,
                            onClick = { graph.controller.testNodes(listOf(node.id)) },
                            enabled = !testing,
                            color = delayColor,
                        )
                    }
                    Pressable(onClick = { sheets.showNode(node) }, modifier = Modifier.size(48.dp)) {
                        Icon(WispIcons.Right, contentDescription = "节点详情", tint = c.quiet,
                            modifier = Modifier.size(20.dp).align(Alignment.Center))
                    }
                }
            }
        }
    }
}

private fun SheetController.showNode(node: Node) {
    open(SheetSpec("node-${node.id}") { ctl ->
        SheetHeader(title = "节点详情", controller = ctl)
        SheetPanel {
            InfoLine("名称", node.name)
            InfoLine("协议", nodeProtocolLabel(node))
            InfoLine("服务器", node.server)
            InfoLine("端口", node.port.toString())
        }
    })
}

@Composable
private fun GroupsSection(graph: AppGraph, config: WispConfig, state: RunState) {
    val c = LocalWispColors.current
    val speed by graph.speedTester.results.collectAsStateWithLifecycle()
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
        GroupTitle(
            "${group.name} · ${if (isAuto) "自动优选" else "手动选择"}" + if (isDefault) " · 默认代理" else "",
            Modifier.padding(start = 0.dp, top = 16.dp),
        )
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 12.dp)) {
            if (actual != null) {
                InfoLine("实际走向", kernelTargetName(config, actual))
                RowDivider(Modifier.padding(horizontal = 20.dp))
            }
            if (isAuto) {
                InfoLine("测速地址", hostOfUrl(group.url) ?: "使用全局测速地址")
                RowDivider(Modifier.padding(horizontal = 20.dp))
                InfoLine("间隔与容差", "${group.intervalSec}s · ${group.toleranceMs}ms")
                RowDivider(Modifier.padding(horizontal = 20.dp))
            }
            if (group.members.isEmpty()) {
                Text("没有可用成员", style = WispType.label, color = c.warn, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
            }
            group.members.forEachIndexed { mi, memberId ->
                if (mi > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
                val isSelected = if (connected) kernelSelected == kernelTagOf(memberId) else effectiveSelected == memberId
                val memberDelay = delayForNode(kernelTagOf(memberId), state.outbounds, state.groups, speed[memberId])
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
                            if (config.groups.any { it.id == memberId }) append("子策略组")
                            else if (memberId != memberName) append(memberId)
                        }
                        if (sub.isNotEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            Text(sub, style = WispType.caption, color = c.mid, maxLines = 1)
                        }
                    }
                    if (memberDelay != null) {
                        Text("$memberDelay ms", style = WispType.value, color = c.accent)
                    }
                    if (memberId == savedMember) {
                        Spacer(Modifier.width(8.dp))
                        Text("已手选", style = WispType.caption, color = c.mid)
                    }
                }
            }
        }
    }
}

@Composable
private fun RulesSection(config: WispConfig, state: RunState) {
    val c = LocalWispColors.current
    val match = config.rules.firstOrNull { it.type == RuleTypes.MATCH }
    GroupTitle("兜底与默认代理", Modifier.padding(start = 0.dp, top = 8.dp))
    Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 12.dp)) {
        InfoLine("默认代理", kernelTargetName(config, config.defaultProxy))
        RowDivider(Modifier.padding(horizontal = 20.dp))
        InfoLine("兜底 MATCH", match?.let { kernelTargetName(config, it.target) } ?: "未单独设置")
        RowDivider(Modifier.padding(horizontal = 20.dp))
        InfoLine("配置 DNS", "Fake-IP=${if (config.dns.fakeIp) "开" else "关"} · 直连 ${config.dns.directDns}")
        RowDivider(Modifier.padding(horizontal = 20.dp))
        InfoLine("规则总数", "${config.rules.size} 条 · 规则集 ${config.ruleSets.size} 个")
    }
    val dns = state.appliedEffective ?: state.desiredEffective
    if (dns != null) {
        GroupTitle(if (state.appliedEffective == null) "下次连接设置" else "当前生效设置", Modifier.padding(start = 0.dp, top = 12.dp))
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 12.dp)) {
            InfoLine("Fake-IP", if (dns.fakeIp) "开启" else "关闭")
            RowDivider(Modifier.padding(horizontal = 20.dp))
            InfoLine("直连 DNS", dns.directDns)
            RowDivider(Modifier.padding(horizontal = 20.dp))
            InfoLine("远程 DoH", hostOfUrl(dns.remoteDoh) ?: "未设置")
            RowDivider(Modifier.padding(horizontal = 20.dp))
            InfoLine(
                "分应用",
                when (dns.perAppMode) {
                    com.wisp.core.compile.PerAppMode.ALL -> "全部应用"
                    com.wisp.core.compile.PerAppMode.ALLOW -> "仅代理所选（${dns.allowPackages.size}）"
                    com.wisp.core.compile.PerAppMode.DISALLOW -> "排除所选（${dns.disallowPackages.size}）"
                },
            )
            RowDivider(Modifier.padding(horizontal = 20.dp))
            InfoLine("日志级别", dns.logLevel)
        }
    }
    if (config.ruleSets.isNotEmpty()) {
        GroupTitle("规则集", Modifier.padding(start = 0.dp, top = 12.dp))
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 12.dp)) {
            config.ruleSets.forEachIndexed { i, rs ->
                if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                    Text(rs.name.ifBlank { rs.id }, style = WispType.bodyStrong, color = c.ink)
                    Spacer(Modifier.height(4.dp))
                    Text("${rs.behavior} · ${rs.format} · ${hostOfUrl(rs.url) ?: "未知来源"}", style = WispType.caption, color = c.mid)
                }
            }
        }
    }
    GroupTitle("规则 · ${config.rules.size}", Modifier.padding(start = 0.dp, top = 12.dp))
    Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 12.dp)) {
        if (config.rules.isEmpty()) {
            Text("未设置规则", style = WispType.label, color = c.mid, modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp))
        }
        config.rules.forEachIndexed { idx, rule ->
            if (idx > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("${idx + 1}", style = WispType.caption, color = c.quiet, modifier = Modifier.width(28.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when (rule.type) {
                            RuleTypes.MATCH -> RuleTypes.MATCH
                            RuleTypes.RULE_SET -> "规则集 ${config.ruleSets.firstOrNull { it.id == rule.value }?.name ?: "未知"}"
                            else -> "${rule.type} ${rule.value ?: ""}"
                        },
                        style = WispType.label,
                        color = c.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (rule.noResolve == true) {
                        Spacer(Modifier.height(2.dp))
                        Text("no-resolve", style = WispType.caption, color = c.mid)
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    "→ ${kernelTargetName(config, rule.target)}",
                    style = WispType.caption,
                    color = c.accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 140.dp),
                )
            }
        }
    }
    if (state.runtimeWarnings.isNotEmpty()) {
        GroupTitle("运行期编译提示", Modifier.padding(start = 0.dp, top = 12.dp))
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 12.dp)) {
            state.runtimeWarnings.forEachIndexed { i, w ->
                if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
                Text(
                    "${w.code} ${w.message}",
                    style = WispType.caption,
                    color = c.warn,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                )
            }
        }
    }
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
