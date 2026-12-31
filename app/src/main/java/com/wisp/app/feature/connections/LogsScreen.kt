package com.wisp.app.feature.connections

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.LogLine
import com.wisp.app.data.LogStore
import com.wisp.app.ui.ChoiceChip
import com.wisp.app.ui.GroupedCardRow
import com.wisp.app.ui.IssueRow
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.WispAlert
import com.wisp.app.ui.WispLazyPage
import com.wisp.app.ui.WispSearchField
import com.wisp.app.ui.WispType
import com.wisp.app.ui.formatTime
import com.wisp.app.ui.shareTextFile
import com.wisp.app.ui.writeTextToUri
import kotlinx.coroutines.launch

/** Virtualized logs page using [WispLazyPage] so up to 2,000 log lines scroll effortlessly. */
@Composable
internal fun LogsScreen(graph: AppGraph, onBack: () -> Unit) {
    WispLazyPage(
        title = "日志",
        onBack = onBack,
    ) {
        inlineLogsContent(graph = graph)
    }
}

@Composable
internal fun rememberLogsHostState(graph: AppGraph): LogsHostState {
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

    val filteredReversed = remember(logs, levelFilter, keyword) {
        val kw = keyword.trim()
        val lf = levelFilter
        logs.filter { line ->
            (lf == null || line.level <= lf) &&
                (kw.isEmpty() || line.message.contains(kw, ignoreCase = true))
        }.asReversed()
    }

    privacyAction?.let { action ->
        val s = com.wisp.app.ui.LocalAppStrings.current
        WispAlert(
            title = s.tr("隐私提示", "Privacy Notice"),
            message = s.tr("日志可能包含访问域名与节点地址，请仅分享给可信对象", "Logs may include visited domains and server hosts. Share only with trusted recipients."),
            confirmText = if (action == "save") s.tr("继续保存", "Save") else s.tr("继续分享", "Share"),
            onConfirm = {
                val text = graph.logStore.exportText(levelFilter, keyword)
                privacyAction = null
                if (action == "save") {
                    pendingSaveText = text
                    runCatching { saveLauncher.launch("wisp-log.txt") }
                } else {
                    scope.launch {
                        val ok = shareTextFile(context, graph.repository.exportsDir(), "wisp-log.txt", text, "text/plain")
                        if (!ok) logError = s.tr("分享日志失败", "Failed to share logs")
                    }
                }
            },
            onDismiss = { privacyAction = null },
        )
    }

    return LogsHostState(
        logsCount = logs.size,
        filteredReversed = filteredReversed,
        levelFilter = levelFilter,
        keyword = keyword,
        logError = logError,
        onLevelFilter = { levelFilter = it },
        onKeyword = { keyword = it },
        onClearError = { logError = null },
        onClearLogs = { graph.controller.clearLogs() },
        onRequestSave = { privacyAction = "save" },
        onRequestShare = { privacyAction = "share" },
    )
}

internal class LogsHostState(
    val logsCount: Int,
    val filteredReversed: List<LogLine>,
    val levelFilter: Int?,
    val keyword: String,
    val logError: String?,
    val onLevelFilter: (Int?) -> Unit,
    val onKeyword: (String) -> Unit,
    val onClearError: () -> Unit,
    val onClearLogs: () -> Unit,
    val onRequestSave: () -> Unit,
    val onRequestShare: () -> Unit,
)

internal fun androidx.compose.foundation.lazy.LazyListScope.inlineLogsItems(state: LogsHostState) {
    item(key = "log-controls") {
        val c = LocalWispColors.current
        val s = com.wisp.app.ui.LocalAppStrings.current
        Column(Modifier.fillMaxWidth()) {
            state.logError?.let { msg ->
                Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                    IssueRow(text = msg, actionLabel = s.tr("知道了", "Got it"), onAction = state.onClearError)
                }
            }
            WispSearchField(
                value = state.keyword,
                onValueChange = state.onKeyword,
                placeholder = s.tr("按关键词筛选日志", "Filter logs by keyword"),
                modifier = Modifier.padding(bottom = 8.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val filters = listOf<Pair<String, Int?>>(
                    s.tr("全部", "All") to null,
                    s.tr("常规", "Info") to LogStore.LEVEL_INFO,
                    s.tr("警告", "Warn") to LogStore.LEVEL_WARN,
                    s.tr("错误", "Error") to LogStore.LEVEL_ERROR,
                )
                filters.forEach { (label, value) ->
                    ChoiceChip(
                        text = label,
                        selected = state.levelFilter == value,
                        onClick = { state.onLevelFilter(value) },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RowAction("清空", state.onClearLogs, enabled = state.logsCount > 0)
                Spacer(Modifier.weight(1f))
                RowAction("保存文本", state.onRequestSave, enabled = state.filteredReversed.isNotEmpty())
                Spacer(Modifier.width(16.dp))
                RowAction("分享", state.onRequestShare, enabled = state.filteredReversed.isNotEmpty())
            }
            Text(
                "${state.filteredReversed.size} 条 · 最新在前",
                style = WispType.caption,
                color = c.mid,
                modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
            )
        }
    }

    if (state.filteredReversed.isEmpty()) {
        item(key = "log-empty") {
            HintText(if (state.logsCount == 0) "暂无日志" else "没有匹配的日志")
        }
    } else {
        val totalFiltered = state.filteredReversed.size
        itemsIndexed(
            state.filteredReversed,
            key = { idx, line -> "log-${line.id}-$idx" },
        ) { i, line ->
            GroupedCardRow(index = i, count = totalFiltered, dividerStart = 14.dp) {
                LogRow(line)
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.inlineLogsContent(graph: AppGraph) {
    item(key = "standalone-logs-redirect") {
        val c = LocalWispColors.current
        Text("请在活动页日志分段查看实时日志", style = WispType.label, color = c.mid)
    }
}

@Composable
private fun LogRow(line: LogLine) {
    val c = LocalWispColors.current
    val lvlColor = when (line.level) {
        LogStore.LEVEL_ERROR -> c.red
        LogStore.LEVEL_WARN -> c.warn
        else -> c.mid
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp)) {
        Text(
            "${formatTime(line.timestampMs)} · ${com.wisp.app.corebridge.logLevelName(line.level).uppercase()}",
            style = WispType.caption,
            color = lvlColor,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            line.message,
            style = WispType.mono,
            color = c.ink,
        )
    }
}
