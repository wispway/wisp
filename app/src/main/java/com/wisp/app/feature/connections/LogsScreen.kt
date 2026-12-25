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

    val filteredReversed = remember(logs, levelFilter, keyword) {
        val kw = keyword.trim()
        logs.filter { line ->
            (levelFilter == null || line.level <= levelFilter!!) &&
                (kw.isEmpty() || line.message.contains(kw, ignoreCase = true))
        }.asReversed()
    }

    WispLazyPage(
        title = "日志",
        onBack = onBack,
    ) {
        item(key = "log-controls") {
            logError?.let { msg ->
                Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                    IssueRow(text = msg, actionLabel = "知道了", onAction = { logError = null })
                }
            }
            WispSearchField(
                value = keyword,
                onValueChange = { keyword = it },
                placeholder = "按关键词筛选日志",
                modifier = Modifier.padding(bottom = 8.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val filters = listOf<Pair<String, Int?>>(
                    "全部" to null,
                    "常规" to LogStore.LEVEL_INFO,
                    "警告" to LogStore.LEVEL_WARN,
                    "错误" to LogStore.LEVEL_ERROR,
                )
                filters.forEach { (label, value) ->
                    ChoiceChip(
                        text = label,
                        selected = levelFilter == value,
                        onClick = { levelFilter = value },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RowAction("清空", { graph.controller.clearLogs() }, enabled = logs.isNotEmpty())
                Spacer(Modifier.weight(1f))
                RowAction("保存文本", { privacyAction = "save" }, enabled = filteredReversed.isNotEmpty())
                Spacer(Modifier.width(16.dp))
                RowAction("分享", { privacyAction = "share" }, enabled = filteredReversed.isNotEmpty())
            }
            Text(
                "${filteredReversed.size} 条 · 最新在前",
                style = WispType.caption,
                color = c.mid,
                modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
            )
        }

        if (filteredReversed.isEmpty()) {
            item(key = "log-empty") {
                HintText(if (logs.isEmpty()) "暂无日志" else "没有匹配的日志")
            }
        } else {
            val totalFiltered = filteredReversed.size
            itemsIndexed(
                filteredReversed,
                key = { idx, line -> "${line.timestampMs}-${totalFiltered - idx}-${line.message.hashCode()}" },
            ) { i, line ->
                GroupedCardRow(index = i, count = totalFiltered, dividerStart = 14.dp) {
                    LogRow(line)
                }
            }
        }
    }

    privacyAction?.let { action ->
        WispAlert(
            title = "隐私提示",
            message = "日志可能包含访问域名与节点地址，请仅分享给可信对象",
            confirmText = if (action == "save") "继续保存" else "继续分享",
            onConfirm = {
                val text = graph.logStore.exportText(levelFilter, keyword)
                privacyAction = null
                if (action == "save") {
                    pendingSaveText = text
                    runCatching { saveLauncher.launch("wisp-log.txt") }
                } else {
                    scope.launch {
                        val ok = shareTextFile(context, graph.repository.exportsDir(), "wisp-log.txt", text, "text/plain")
                        if (!ok) logError = "分享日志失败"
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
