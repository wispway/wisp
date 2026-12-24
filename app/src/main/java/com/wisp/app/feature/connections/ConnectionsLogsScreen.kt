package com.wisp.app.feature.connections

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Targets
import com.wisp.core.policy.TemporaryRules
import com.wisp.core.policy.parseIpAddress
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppSettings
import com.wisp.app.data.DefaultProxyResolver
import com.wisp.app.data.LogLine
import com.wisp.app.data.LogStore
import com.wisp.app.data.SpeedState
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.ConnectionUi
import com.wisp.app.service.RunState
import com.wisp.app.service.UpdateUi
import com.wisp.app.feature.proxy.PersonalRuleSheet
import com.wisp.app.feature.proxy.ruleDraftForDestination
import com.wisp.app.service.formatBytes
import com.wisp.app.ui.ActivityCard
import com.wisp.app.ui.Chevron
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.Pressable
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.WispAlert
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.ChoiceChip
import com.wisp.app.ui.WispType
import com.wisp.app.ui.formatDurationHms
import com.wisp.app.ui.formatTime
import com.wisp.app.ui.kernelTargetName
import com.wisp.app.ui.latencyFor
import com.wisp.app.ui.pressFeedback
import com.wisp.app.ui.shareTextFile
import com.wisp.app.ui.writeTextToUri
import com.wisp.core.model.WispConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Connections & logs page (PRD §3.3 A/B, docs/preview light3):
 * - one top segment switches 活动连接 / 日志
 * - activity card (same component as home, no strip) + list of active connections with actual route
 * - tapping a connection opens its detail sheet with a dangerous "关闭连接" action
 */
@Composable
fun ConnectionsLogsScreen(
    graph: AppGraph,
    state: RunState,
    sheets: SheetController,
) {
    var showLogs by rememberSaveable { mutableStateOf(false) }
    if (showLogs) {
        androidx.activity.compose.BackHandler(onBack = { showLogs = false })
        WispPage(
            title = "日志",
            actions = { com.wisp.app.ui.IconTool(WispIcons.Back, "返回连接", onClick = { showLogs = false }) },
        ) {
            LogsTab(graph)
        }
        return
    }
    val live = state.phase == ConnPhase.CONNECTED
    val anims = com.wisp.app.ui.LocalWispAnimationsEnabled.current
    WispPage(title = "连接") {
        androidx.compose.animation.AnimatedVisibility(
            visible = live,
            enter = if (anims) {
                androidx.compose.animation.expandVertically(
                    animationSpec = androidx.compose.animation.core.spring(stiffness = 360f, dampingRatio = 0.92f),
                    expandFrom = Alignment.Top,
                ) + androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(180))
            } else androidx.compose.animation.EnterTransition.None,
            exit = if (anims) {
                androidx.compose.animation.shrinkVertically(
                    animationSpec = androidx.compose.animation.core.spring(stiffness = 420f, dampingRatio = 0.95f),
                    shrinkTowards = Alignment.Top,
                ) + androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(150))
            } else androidx.compose.animation.ExitTransition.None,
        ) {
            Column(Modifier.fillMaxWidth()) {
                LiveTrafficCard(graph, state)
                Spacer(Modifier.height(14.dp))
            }
        }
        GroupTitle("流量统计", Modifier.padding(start = 0.dp, top = 0.dp))
        UsageTab(graph)
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(top = 8.dp)) {
            WispRow(title = "日志", onClick = { showLogs = true })
        }
        if (live) {
            ActiveConnectionsList(graph, state, sheets)
        }
    }
}

@Composable
private fun UsageTab(graph: AppGraph) {
    val c = LocalWispColors.current
    val raw by graph.usageStore.state.collectAsStateWithLifecycle()
    // Roll the visible buckets even if there are no new bytes at midnight.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L - System.currentTimeMillis() % 60_000L)
            now = System.currentTimeMillis()
        }
    }
    val data = remember(raw, now) { graph.usageStore.snapshot() }
    var confirmClear by remember { mutableStateOf(false) }
    val empty = data.isEmpty

    Panel(padding = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth()) {
        UsageRow("今日", data.day)
        RowDivider(Modifier.padding(horizontal = 20.dp))
        UsageRow("本周", data.week)
        RowDivider(Modifier.padding(horizontal = 20.dp))
        UsageRow("本月", data.month)
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowAction("清空统计", { confirmClear = true }, enabled = !empty)
        Spacer(Modifier.weight(1f))
        if (!empty) {
            Text(
                "本月合计 ${formatBytes(data.month.up + data.month.down)}",
                style = WispType.caption,
                color = c.mid,
            )
        }
    }
    if (confirmClear) {
        WispAlert(
            title = "清空流量统计",
            message = "将删除本机保存的今日、本周、本月汇总，无法恢复；当前连接继续从零累计。",
            confirmText = "清空",
            danger = true,
            onConfirm = {
                confirmClear = false
                graph.controller.clearUsage()
            },
            onDismiss = { confirmClear = false },
        )
    }
}

@Composable
private fun UsageRow(label: String, amount: com.wisp.app.data.UsageAmount) {
    val c = LocalWispColors.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = WispType.body, color = c.ink, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                "↑ ${formatBytes(amount.up)}",
                style = WispType.body.copy(fontFeatureSettings = "tnum"),
                color = if (amount.up > 0) c.warn else c.mid,
                maxLines = 1,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                "↓ ${formatBytes(amount.down)}",
                style = WispType.body.copy(fontFeatureSettings = "tnum"),
                color = if (amount.down > 0) c.ink else c.mid,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun LiveTrafficCard(graph: AppGraph, state: RunState) {
    val config by graph.repository.currentConfig.collectAsStateWithLifecycle()
    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val connectivity by graph.connectivityTester.ui.collectAsStateWithLifecycle()
    val traffic by graph.controller.traffic.collectAsStateWithLifecycle()
    val total by graph.connections.total.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.phase) {
        while (state.phase == ConnPhase.CONNECTED) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val cfg = config
    val nodeId: String? = remember(cfg, state.groups, settings.savedSelections) {
        cfg?.let { DefaultProxyResolver.view(it, state.groups, settings.savedSelections[it.id].orEmpty()).selectedNodeId }
    }
    val latencyNode = nodeId?.let { id -> cfg?.nodes?.firstOrNull { it.id == id } }
    val latencyProfileId = state.runningProfileId ?: cfg?.id
    ActivityCard(
        traffic = traffic,
        elapsedMs = state.startedAtMs?.let { (now - it).coerceAtLeast(0) } ?: 0L,
        connections = total,
        latency = latencyNode?.let { connectivity.stateFor(latencyProfileId ?: it.id, it) },
        showStrip = false,
        onOpenConnections = null,
        onTestLatency = nodeId?.let { id ->
            latencyProfileId?.let { pid -> { graph.connectivityTester.testNode(pid, id) } }
        },
    )
}

@Composable
private fun ActiveConnectionsList(graph: AppGraph, state: RunState, sheets: SheetController) {
    val c = LocalWispColors.current
    val config by graph.repository.currentConfig.collectAsStateWithLifecycle()
    val cfg = config
    val list by graph.connections.connections.collectAsStateWithLifecycle()
    val total by graph.connections.total.collectAsStateWithLifecycle()
    GroupTitle("活动连接" + if (list.isNotEmpty()) " · ${list.size}" else "", Modifier.padding(start = 0.dp, top = 16.dp))
    if (list.isEmpty()) {
        HintText("暂无活动连接")
        return
    }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val shown = remember(list, query, filter, config) {
        val q = query.trim()
        list.filter { conn ->
            (filter == 0 || outboundKind(conn) == filter) &&
                (q.isEmpty() || conn.destination.contains(q, ignoreCase = true) ||
                    conn.rule.contains(q, ignoreCase = true) ||
                    resolveOutboundName(config, conn).contains(q, ignoreCase = true))
        }
    }
    OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        placeholder = { Text("搜索目标、规则或节点", style = WispType.label, color = c.quiet) },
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
        listOf(0 to "全部", 1 to "代理", 2 to "直连", 3 to "拒绝").forEach { (value, label) ->
            ChoiceChip(text = label, selected = filter == value, onClick = { filter = value })
        }
    }
    GroupTitle(
        "活动连接 · ${shown.size}" + if (shown.size != list.size) " / ${list.size}" else "",
        Modifier.padding(start = 0.dp, top = 8.dp),
    )
    if (shown.isEmpty()) {
        HintText("没有匹配的活动连接")
        return
    }
    Panel(padding = PaddingValues(0.dp)) {
        if (total > list.size) {
            Text(
                "仅显示最近 ${list.size} 条，共 $total 条",
                style = WispType.caption,
                color = c.mid,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            )
            RowDivider(Modifier.padding(horizontal = 20.dp))
        }
        shown.forEachIndexed { i, conn ->
            if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
            val route = routeLine(cfg, conn)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 57.dp)
                    .pressFeedback(
                        role = Role.Button,
                        onClick = {
                            sheets.open(SheetSpec("flow-${conn.id}") { ctl -> FlowSheet(graph, cfg, conn, ctl) })
                        },
                    )
                    .padding(horizontal = 20.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        conn.destination,
                        style = WispType.bodyStrong.copy(fontWeight = FontWeight.Medium),
                        color = c.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(route, style = WispType.caption, color = c.mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(8.dp))
                Chevron()
            }
        }
    }
}

/** 1 = proxy, 2 = direct, 3 = reject. Taken from actual outbound tags, never the current selection. */
internal fun outboundKind(conn: ConnectionUi): Int {
    val tags = listOf(conn.outbound) + conn.chain
    return when {
        tags.any { it == "reject" || it == "REJECT" } -> 3
        tags.any { it == "direct" || it == "DIRECT" } -> 2
        else -> 1
    }
}

internal fun displayRule(rule: String): String {
    val r = rule.trim()
    val prefix = when {
        r.startsWith("package_name=") -> "应用 "
        r.startsWith("process_name=") -> "进程 "
        r.startsWith("ip_cidr=") -> "IP "
        r.startsWith("domain_suffix=") -> "域名后缀 "
        r.startsWith("domain_keyword=") -> "关键词 "
        r.startsWith("domain=") -> "域名 "
        else -> return r
    }
    return prefix + r.substringAfter('=')
}

internal fun routeLine(config: WispConfig?, conn: ConnectionUi): String {
    val target = resolveOutboundName(config, conn)
    val rule = conn.rule.takeUnless { it.isBlank() || it == "未知" } ?: return target
    val label = when {
        rule.equals("match", ignoreCase = true) -> "MATCH"
        else -> displayRule(rule)
    }
    return "$label → $target"
}

/** Use this connection's event, never the current selection: it may already have changed. */
internal fun resolveOutboundName(config: WispConfig?, conn: ConnectionUi): String {
    val tags = listOf(conn.outbound) + conn.chain
    if (config == null) return tags.firstOrNull { it.isNotBlank() } ?: "未知"
    for (tag in tags) {
        if (tag == "direct" || tag == "reject" || config.nodes.any { it.id == tag }) {
            return kernelTargetName(config, tag)
        }
    }
    return "未知"
}

@Composable
private fun FlowSheet(
    graph: AppGraph,
    config: WispConfig?,
    conn: ConnectionUi,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val list by graph.connections.connections.collectAsStateWithLifecycle()
    val current = list.firstOrNull { it.id == conn.id }
    if (current == null) {
        SheetHeader(title = "连接详情", subtitle = conn.destination, controller = controller)
        SheetHint("这条连接已结束或不在最近的活动列表中。")
        return
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val route = resolveOutboundName(config, current)
    val context = LocalContext.current
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val profileId = index.currentId ?: config?.id
    val draft = remember(current.destination) { ruleDraftForDestination(current.destination) }
    val rawDestHost = remember(current.destinationAddress) { TemporaryRules.extractHost(current.destinationAddress) }
    val isFakeDest = remember(rawDestHost) { rawDestHost != null && TemporaryRules.isFakeIpHost(rawDestHost) }
    SheetHeader(title = "连接详情", subtitle = current.destination, controller = controller)
    SheetPanel {
        SheetRow(title = "实际走向", value = route)
        RowDivider(Modifier.padding(horizontal = 20.dp))
        val networkLine = listOf(current.network, current.protocol)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
            .ifBlank { "未知" }
        SheetRow(title = "网络与协议", value = networkLine)
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(title = "命中规则", value = current.rule.takeIf { it.isNotBlank() && it != "未知" }?.let { displayRule(it) } ?: "未知（事件未上报）")
        if (current.chain.isNotEmpty()) {
            RowDivider(Modifier.padding(horizontal = 20.dp))
            SheetRow(title = "出站链", value = current.chain.joinToString(" → ") { tag ->
                config?.let { kernelTargetName(it, tag) } ?: tag
            })
        }
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(title = "上传 / 下载", value = "↑ ${formatBytes(current.upload)}  ↓ ${formatBytes(current.download)}")
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(title = "持续时间", value = formatDurationHms((now - current.createdAtMs).coerceAtLeast(0)))
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(title = "开始时间", value = formatTime(current.createdAtMs))
        RowDivider(Modifier.padding(horizontal = 20.dp))
        val pm = context.packageManager
        var appLabel by remember(current.packageNames) { mutableStateOf("未知") }
        LaunchedEffect(current.packageNames) {
            appLabel = if (current.packageNames.isEmpty()) "未知" else kotlinx.coroutines.withContext(Dispatchers.IO) {
                current.packageNames.joinToString("、") { pkg ->
                    runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
                }
            }
        }
        SheetRow(
            title = "来源应用",
            value = appLabel,
            subtitle = current.packageNames.joinToString("、").takeIf { it.isNotEmpty() },
        )
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(title = "源地址", value = current.source.ifBlank { "未知" })
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(
            title = "目标地址",
            value = current.destinationAddress.ifBlank { current.destination },
            subtitle = when {
                current.domain.isNotBlank() && isFakeDest -> "连接原始地址为 Fake-IP 映射，真实域名：${current.domain}"
                isFakeDest -> "Fake-IP 虚拟地址，非真实目标（不能据此创建规则）"
                else -> null
            },
        )
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(title = "连接 ID", value = current.id, titleColor = c.mid)
    }
    // Temporary exception section (PRD §3.6 C)
    run {
        val st by graph.controller.state.collectAsStateWithLifecycle()
        val runProfileId = st.runningProfileId ?: profileId
        val domainHost = current.domain.trim().takeIf { it.isNotEmpty() && parseIpAddress(it) == null && !TemporaryRules.isFakeIpHost(it) }
        val ipHost = rawDestHost?.takeIf { parseIpAddress(it) != null && !TemporaryRules.isFakeIpHost(it) }
        var hostKind by remember(current.id, domainHost, ipHost) { mutableStateOf(if (domainHost != null) 0 else 1) }
        val chosenHost = if (hostKind == 0 && domainHost != null) domainHost else (ipHost ?: domainHost)
        val chosenExact = chosenHost?.let { h ->
            if (parseIpAddress(h) != null) {
                val b = parseIpAddress(h)!!
                val ipStr = runCatching { java.net.InetAddress.getByAddress(b).hostAddress }.getOrNull()
                (if (b.size == 4) "$ipStr/32" else "$ipStr/128")
            } else h.lowercase().removeSuffix(".")
        }
        val isLiveRule = st.phase == ConnPhase.CONNECTED && (st.activeMode ?: st.mode) == ProxyMode.RULE
        GroupTitle("临时例外", Modifier.padding(start = 0.dp, top = 12.dp, bottom = 6.dp))
        if (domainHost != null && ipHost != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 4.dp)) {
                ChoiceChip(text = "精确域名", selected = hostKind == 0, onClick = { hostKind = 0 })
                ChoiceChip(text = "精确 IP", selected = hostKind == 1, onClick = { hostKind = 1 })
            }
        }
        if (isLiveRule && chosenHost != null) {
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                listOf(Targets.DIRECT to "临时直连", com.wisp.core.policy.PolicyTargets.PROXY to "临时代理", Targets.REJECT to "临时拒绝").forEach { (tgt, label) ->
                    RowAction(label, onClick = {
                        if (runProfileId != null) {
                            controller.replace(SheetSpec("temp-new-${current.id}-$tgt") { ctl ->
                                TemporaryExceptionSheet(
                                    graph = graph,
                                    profileId = runProfileId,
                                    config = config,
                                    hostValue = chosenHost,
                                    initialTarget = tgt,
                                    actualRouteLabel = route,
                                    controller = ctl,
                                )
                            })
                        }
                    })
                    Spacer(Modifier.width(16.dp))
                }
            }
            if (runProfileId != null && chosenExact != null) {
                TemporaryRuleListPanel(graph, runProfileId, config, onlyValue = chosenExact, showTitle = false)
            }
        } else {
            HintText(
                when {
                    !isLiveRule -> "请使用规则模式连接。"
                    else -> "无法确认真实目标。"
                }
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        var copied by remember { mutableStateOf(false) }
        LaunchedEffect(copied) {
            if (copied) {
                delay(1_500)
                copied = false
            }
        }
        RowAction(if (copied) "已复制" else "复制目标", {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val ok = runCatching {
                clipboard?.setPrimaryClip(ClipData.newPlainText("target", current.destination))
            }.isSuccess
            if (ok) copied = true
        })
        Spacer(Modifier.weight(1f))
        RowAction(
            "以此目标新建规则",
            {
                if (draft != null && profileId != null) {
                    controller.replace(SheetSpec("rule-from-conn-${current.id}") { ctl ->
                        PersonalRuleSheet(
                            graph = graph,
                            profileId = profileId,
                            config = config,
                            controller = ctl,
                            prefill = draft,
                            fromConnection = true,
                        )
                    })
                }
            },
            enabled = draft != null && profileId != null,
        )
    }
    Spacer(Modifier.height(6.dp))
    // A red-text action on a plain panel, matching the prototype's .primary.danger
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(c.panel)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = {
                    graph.controller.closeConnection(current.id)
                    controller.close()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text("关闭连接", style = WispType.bodyStrong.copy(fontWeight = FontWeight.SemiBold), color = c.red)
    }
}

@Composable
private fun HintText(text: String) {
    val c = LocalWispColors.current
    Text(
        text,
        style = WispType.label,
        color = c.mid,
        lineHeight = 24.sp,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
    )
}

@Composable
private fun LogsTab(graph: AppGraph) {
    val c = LocalWispColors.current
    val logs by graph.logStore.lines.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var levelFilter by remember { mutableStateOf<Int?>(LogStore.LEVEL_INFO) }
    var keyword by remember { mutableStateOf("") }
    var privacyAction by remember { mutableStateOf<String?>(null) }
    var pendingSaveText by remember { mutableStateOf<String?>(null) }
    var logError by remember { mutableStateOf<String?>(null) }

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val text = pendingSaveText
        pendingSaveText = null
        if (uri != null && text != null) {
            scope.launch {
                val ok = writeTextToUri(context, uri, text)
                if (!ok) logError = "写入日志文件失败"
            }
        }
    }

    val filtered = remember(logs, levelFilter, keyword) {
        val kw = keyword.trim()
        logs.filter { line ->
            (levelFilter == null || line.level <= levelFilter!!) &&
                (kw.isEmpty() || line.message.contains(kw, ignoreCase = true))
        }
    }
    // Newest first keeps the filters reachable while new entries arrive.
    logError?.let { msg ->
        com.wisp.app.ui.IssueRow(text = msg, actionLabel = "知道了", onAction = { logError = null })
    }
    OutlinedTextField(
        value = keyword,
        onValueChange = { keyword = it },
        placeholder = { Text("按关键词筛选日志", style = WispType.label, color = c.quiet) },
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
        val filters = listOf<Pair<String, Int?>>(
            "全部" to null,
            "info+" to LogStore.LEVEL_INFO,
            "warn+" to LogStore.LEVEL_WARN,
            "error" to LogStore.LEVEL_ERROR,
        )
        filters.forEach { (label, value) ->
            val on = levelFilter == value
            Pressable(
                onClick = { levelFilter = value },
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
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        com.wisp.app.ui.RowAction("清空", { graph.controller.clearLogs() }, enabled = logs.isNotEmpty())
        Spacer(Modifier.weight(1f))
        com.wisp.app.ui.RowAction("保存文本", { privacyAction = "save" }, enabled = filtered.isNotEmpty())
        Spacer(Modifier.width(16.dp))
        com.wisp.app.ui.RowAction("分享", { privacyAction = "share" }, enabled = filtered.isNotEmpty())
    }
    Text(
        "${filtered.size} 条 · 最新在前",
        style = WispType.caption,
        color = c.mid,
        lineHeight = 19.sp,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
    )
    Spacer(Modifier.height(8.dp))
    if (filtered.isEmpty()) {
        HintText(if (logs.isEmpty()) "暂无日志。" else "没有匹配筛选条件的日志。")
    } else {
        Panel(padding = PaddingValues(0.dp)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
                filtered.asReversed().forEachIndexed { i, line ->
                    if (i > 0) RowDivider(Modifier.padding(vertical = 6.dp))
                    LogRow(line)
                }
            }
        }
    }

    privacyAction?.let { action ->
        WispAlert(
            title = "隐私提示",
            message = "日志文本可能包含访问的域名与节点地址。分享或保存前请确认接收方可信，并避免公开传播。",
            confirmText = if (action == "save") "继续保存" else "继续分享",
            onConfirm = {
                val text = graph.logStore.exportText(levelFilter, keyword)
                privacyAction = null
                if (action == "save") {
                    pendingSaveText = text
                    runCatching { saveLauncher.launch("wisp-log.txt") }
                } else {
                    scope.launch {
                        if (!shareTextFile(context, graph.repository.exportsDir(), "wisp-log.txt", text, "text/plain")) {
                            logError = "无法打开系统分享"
                        }
                    }
                }
            },
            onDismiss = { privacyAction = null },
        )
    }
}

@Composable
private fun LogRow(line: LogLine) {
    val c = LocalWispColors.current
    val color = when {
        line.level <= LogStore.LEVEL_ERROR -> c.red
        line.level == LogStore.LEVEL_WARN -> c.warn
        else -> c.mid
    }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
            java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date(line.timestampMs)),
            style = WispType.mono.copy(fontSize = 12.sp),
            color = c.quiet,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            line.levelName.uppercase(java.util.Locale.US),
            style = WispType.mono.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold),
            color = color,
            modifier = Modifier.width(44.dp),
        )
        Text(
            line.message,
            style = WispType.mono.copy(fontSize = 12.sp),
            color = c.ink,
            modifier = Modifier.weight(1f),
        )
    }
}
