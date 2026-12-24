package com.wisp.app.feature.connections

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
import com.wisp.app.service.formatBytes
import com.wisp.app.ui.ActivityCard
import com.wisp.app.ui.Chevron
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.Pressable
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.WispAlert
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.WispType
import com.wisp.app.ui.formatDurationHms
import com.wisp.app.ui.formatTime
import com.wisp.app.ui.kernelTargetName
import com.wisp.app.ui.latencyFor
import com.wisp.app.ui.resolveFromGroup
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
    var subTab by rememberSaveable { mutableIntStateOf(0) }
    val pageScroll = rememberScrollState()
    WispPage(title = "连接", scrollState = pageScroll) {
        WispSegment(
            options = listOf("活动连接", "日志"),
            selectedIndex = subTab,
            onSelect = { subTab = it },
            modifier = Modifier.padding(bottom = 16.dp),
        )
        if (subTab == 0) ConnectionsTab(graph, state, sheets) else LogsTab(graph, pageScroll)
    }
}

@Composable
private fun ConnectionsTab(graph: AppGraph, state: RunState, sheets: SheetController) {
    val c = LocalWispColors.current
    val config by graph.repository.currentConfig.collectAsStateWithLifecycle()
    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val speed by graph.speedTester.results.collectAsStateWithLifecycle()
    val traffic by graph.controller.traffic.collectAsStateWithLifecycle()
    val list by graph.connections.connections.collectAsStateWithLifecycle()
    val total by graph.connections.total.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.phase) {
        while (state.phase == ConnPhase.CONNECTED) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val live = state.phase == ConnPhase.CONNECTED
    if (!live) {
        HintText("连接后显示活动连接与实时流量。")
        return
    }
    val cfg = config
    val nodeId: String? = remember(cfg, state.groups, settings.savedSelections) {
        cfg?.let { DefaultProxyResolver.view(it, state.groups, settings.savedSelections[it.id].orEmpty()).selectedNodeId }
    }
    val delayMs = latencyFor(state, speed, nodeId)
    val testing = nodeId != null && speed[nodeId] is SpeedState.Testing
    ActivityCard(
        traffic = traffic,
        elapsedMs = state.startedAtMs?.let { (now - it).coerceAtLeast(0) } ?: 0L,
        connections = total,
        delayMs = delayMs,
        testing = testing,
        showStrip = false,
        onOpenConnections = null,
        onTestLatency = { nodeId?.let { graph.controller.testNodes(listOf(it)) } },
    )
    if (list.isEmpty()) {
        HintText("暂无活动连接。发起新的网络请求后会出现在这里。")
        return
    }
    GroupTitle("活动连接 · $total", Modifier.padding(start = 0.dp, top = 16.dp))
    Panel(padding = PaddingValues(0.dp)) {
        if (total > list.size) {
            Text(
                "仅展示最近 ${list.size} 条（共 $total 条）；关闭超出展示上限的连接不会影响它们。",
                style = WispType.caption,
                color = c.mid,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            )
            RowDivider(Modifier.padding(horizontal = 20.dp))
        }
        list.forEachIndexed { i, conn ->
            if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
            val route = routeLine(cfg, state, conn)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 57.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = {
                            sheets.open(SheetSpec("flow-${conn.id}") { ctl -> FlowSheet(graph, cfg, state, conn, ctl) })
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
    HintText("展示内容来自内核事件；无证据的字段显示“未知”。")
}

private fun routeLine(config: WispConfig?, state: RunState, conn: ConnectionUi): String {
    val outboundName = resolveOutboundName(config, state, conn)
    val ruleLabel = when {
        conn.rule == "MATCH" || conn.rule.startsWith("match", ignoreCase = true) -> "MATCH"
        conn.rule.isBlank() || conn.rule == "未知" -> "规则"
        else -> conn.rule
    }
    return "$ruleLabel → $outboundName"
}

/** Actual exit node for a connection: follow the outbound chain when available, else the outbound tag. */
private fun resolveOutboundName(config: WispConfig?, state: RunState, conn: ConnectionUi): String {
    val tag = conn.outbound.ifBlank { state.activeMode?.let { it.name } ?: "" }
    if (config == null) return tag.ifBlank { "未知" }
    val fromChain = conn.chain.firstOrNull { it.isNotBlank() }
    val candidate = tag.ifBlank { fromChain.orEmpty() }
    if (candidate.isBlank()) return "未知"
    val group = config.groups.firstOrNull { it.id == candidate }
    if (group != null) {
        val resolved = resolveFromGroup(config, state.groups, group.id)
        if (resolved != null) return kernelTargetName(config, resolved)
    }
    return kernelTargetName(config, candidate)
}

@Composable
private fun FlowSheet(
    graph: AppGraph,
    config: WispConfig?,
    state: RunState,
    conn: ConnectionUi,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val list by graph.connections.connections.collectAsStateWithLifecycle()
    val current = list.firstOrNull { it.id == conn.id } ?: conn
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val route = resolveOutboundName(config, state, current)
    SheetHeader(title = "连接详情", subtitle = current.destination, controller = controller)
    SheetPanel {
        SheetRow(title = "实际走向", value = route)
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(title = "网络与协议", value = "${current.network} · ${current.protocol}")
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(title = "命中规则", value = current.rule)
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(title = "出站节点", value = current.outbound.ifBlank { "未知" })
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
        SheetRow(title = "连接 ID", value = current.id, titleColor = c.mid)
    }
    Spacer(Modifier.height(16.dp))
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
    SheetHint("关闭只影响这一条连接；同一应用的后续请求仍会按规则建立新连接。")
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
private fun LogsTab(graph: AppGraph, pageScroll: androidx.compose.foundation.ScrollState) {
    val c = LocalWispColors.current
    val logs by graph.logStore.lines.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var levelFilter by remember { mutableStateOf<Int?>(null) }
    var keyword by remember { mutableStateOf("") }
    var privacyAction by remember { mutableStateOf<String?>(null) }
    var pendingSaveText by remember { mutableStateOf<String?>(null) }

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val text = pendingSaveText
        pendingSaveText = null
        if (uri != null && text != null) {
            scope.launch {
                val ok = writeTextToUri(context, uri, text)
                Toast.makeText(context, if (ok) "已保存日志" else "写入日志失败", Toast.LENGTH_SHORT).show()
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
    // Newest entries are appended at the end of the log list; keep the page scrolled to them.
    LaunchedEffect(filtered.size, filtered.lastOrNull()?.id) {
        if (filtered.isNotEmpty()) runCatching { pageScroll.animateScrollTo(pageScroll.maxValue) }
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
        com.wisp.app.ui.RowAction("分享", { privacyAction = "share" }, enabled = filtered.isNotEmpty())
    }
    Text(
        "内存保留最近 ${LogStore.MAX_LINES} 行（当前 ${logs.size} 行，筛选后 ${filtered.size} 行）。保存/分享内容为筛选后的纯文本，且已脱敏。",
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
                filtered.forEachIndexed { i, line ->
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
                            Toast.makeText(context, "无法分享日志", Toast.LENGTH_SHORT).show()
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
            modifier = Modifier.width(38.dp),
        )
        Text(
            line.message,
            style = WispType.mono.copy(fontSize = 12.sp),
            color = c.ink,
            modifier = Modifier.weight(1f),
        )
    }
}
