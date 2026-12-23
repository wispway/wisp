package com.wisp.app.feature.connections

import com.wisp.app.ui.*

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.LogLine
import com.wisp.app.data.LogStore
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.RunState
import com.wisp.app.service.formatBytes
import com.wisp.app.service.formatDuration
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun ConnectionsLogsScreen(graph: AppGraph, state: RunState) {
    var subTab by rememberSaveable { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = subTab) {
            Tab(selected = subTab == 0, onClick = { subTab = 0 }, text = { Text("活动连接") })
            Tab(selected = subTab == 1, onClick = { subTab = 1 }, text = { Text("日志") })
        }
        when (subTab) {
            0 -> ConnectionsTab(graph, state)
            else -> LogsTab(graph)
        }
    }
}

@Composable
private fun ConnectionsTab(graph: AppGraph, state: RunState) {
    val config by graph.repository.currentConfig.collectAsStateWithLifecycle()
    fun display(tag: String) = config?.let { kernelTargetName(it, tag) } ?: tag.ifBlank { "未知" }
    val list by graph.connections.connections.collectAsStateWithLifecycle()
    val total by graph.connections.total.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.phase) {
        while (state.phase == ConnPhase.CONNECTED) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("活动连接 $total 条", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                if (state.phase == ConnPhase.CONNECTED) "仅展示最近 200 条" else "未连接",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            "展示内容来自内核事件；不关闭超出 200 条展示上限的连接，总数取内核统计。无证据的字段显示“未知”。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
        )
        if (list.isEmpty()) {
            Text(
                if (state.phase == ConnPhase.CONNECTED) "当前没有活动连接。发起新的网络请求后会出现在这里。" else "连接后显示活动连接。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(14.dp),
            )
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(list, key = { it.id }) { c ->
                SectionCard(title = c.destination) {
                    InfoRow("网络", "${c.network} · ${c.protocol}")
                    InfoRow("命中规则", c.rule)
                    InfoRow("出站节点", display(c.outbound))
                    if (c.chain.isNotEmpty()) InfoRow("出站链", c.chain.joinToString(" → ", transform = ::display))
                    InfoRow("流量", "↑ ${formatBytes(c.upload)}  ↓ ${formatBytes(c.download)}")
                    InfoRow("持续时间", formatDuration((now - c.createdAtMs).coerceAtLeast(0)))
                    InfoRow("开始时间", formatTime(c.createdAtMs))
                    InfoRow("连接 ID", c.id, mono = true)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        OutlinedButton(onClick = { graph.controller.closeConnection(c.id) }) { Text("关闭此连接") }
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun LogsTab(graph: AppGraph) {
    val logs by graph.logStore.lines.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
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
    LaunchedEffect(filtered.size) {
        if (filtered.isNotEmpty()) runCatching { listState.animateScrollToItem(filtered.size - 1) }
    }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            OutlinedTextField(
                value = keyword,
                onValueChange = { keyword = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("按关键词筛选日志") },
                singleLine = true,
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = levelFilter == null, onClick = { levelFilter = null }, label = { Text("全部") })
                FilterChip(selected = levelFilter == LogStore.LEVEL_INFO, onClick = { levelFilter = LogStore.LEVEL_INFO }, label = { Text("info+") })
                FilterChip(selected = levelFilter == LogStore.LEVEL_WARN, onClick = { levelFilter = LogStore.LEVEL_WARN }, label = { Text("warn+") })
                FilterChip(selected = levelFilter == LogStore.LEVEL_ERROR, onClick = { levelFilter = LogStore.LEVEL_ERROR }, label = { Text("error") })
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(onClick = { graph.controller.clearLogs() }) { Text("清空") }
                OutlinedButton(onClick = {
                    privacyAction = "save"
                }, enabled = filtered.isNotEmpty()) { Text("保存为文本") }
                OutlinedButton(onClick = {
                    privacyAction = "share"
                }, enabled = filtered.isNotEmpty()) { Text("分享") }
            }
            Text(
                "内存保留最近 ${LogStore.MAX_LINES} 行（当前 ${logs.size} 行）。保存/分享内容为筛选后的纯文本。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            items(filtered, key = { it.id }) { line ->
                LogRow(line)
            }
        }
    }

    privacyAction?.let { action ->
        AlertDialog(
            onDismissRequest = { privacyAction = null },
            title = { Text("隐私提示") },
            text = { Text("日志文本可能包含访问的域名与节点地址。分享或保存前请确认接收方可信，并避免公开传播。") },
            confirmButton = {
                TextButton(onClick = {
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
                }) { Text(if (action == "save") "继续保存" else "继续分享") }
            },
            dismissButton = { TextButton(onClick = { privacyAction = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun LogRow(line: LogLine) {
    val color = when {
        line.level <= LogStore.LEVEL_ERROR -> MaterialTheme.colorScheme.error
        line.level == LogStore.LEVEL_WARN -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date(line.timestampMs)),
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            " ${line.levelName.uppercase()} ",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            color = color,
        )
        Text(
            line.message,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.weight(1f),
        )
    }
}
