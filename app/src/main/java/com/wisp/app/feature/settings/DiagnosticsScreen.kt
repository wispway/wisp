package com.wisp.app.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.app.AppGraph
import com.wisp.app.data.CheckStatus
import com.wisp.app.data.DiagnosisReport
import com.wisp.app.data.DiagnosticCheck
import com.wisp.app.data.DiagnosticsProxy
import com.wisp.app.data.DiagnosticsRunner
import com.wisp.app.service.ConnPhase
import com.wisp.app.ui.Hint
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 设置 → 网络诊断 (PRD §3.5 D): runs only on user action, can be cancelled,
 * shows the conclusion and actionable failures first and the details below.
 */
@Composable
fun DiagnosticsScreen(graph: AppGraph, onBack: () -> Unit) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    var report by remember { mutableStateOf<DiagnosisReport?>(null) }
    var cancelled by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }

    fun start() {
        job?.cancel()
        cancelled = false
        report = null
        running = true
        progress = "准备中"
        job = scope.launch {
            try {
                val st = graph.controller.state.value
                val active = graph.controller.activeProxyForDiagnostics()
                val proxy: DiagnosticsProxy = when {
                    st.phase != ConnPhase.CONNECTED -> DiagnosticsProxy.Disconnected
                    active == null -> DiagnosticsProxy.Direct
                    else -> DiagnosticsProxy.Node(active.nodeId, active.name)
                }
                report = graph.diagnosticsRunner.run(proxy) { progress = it }
            } catch (ce: CancellationException) {
                cancelled = true
            } finally {
                running = false
            }
        }
    }

    LaunchedEffect(Unit) { start() }
    DisposableEffect(Unit) {
        onDispose { job?.cancel() }
    }
    BackHandler(onBack = onBack)

    WispPage(
        title = "网络诊断",
        actions = { IconTool(WispIcons.Back, "返回设置", onBack) },
    ) {
        when {
            running -> Panel(padding = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SmallSpinner()
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("正在检查", style = WispType.bodyStrong, color = c.ink)
                        if (progress.isNotBlank()) {
                            Spacer(Modifier.height(3.dp))
                            Text(progress, style = WispType.caption, color = c.mid)
                        }
                    }
                    RowAction("取消", { job?.cancel() }, enabled = true)
                }
            }
            cancelled -> {
                Panel(padding = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
                        Text("已取消诊断", style = WispType.bodyStrong, color = c.ink)
                        Spacer(Modifier.height(4.dp))
                        Text("未完成的检查不会继续发起请求。", style = WispType.caption, color = c.mid, lineHeight = 19.sp)
                        Spacer(Modifier.height(8.dp))
                        RowAction("重新诊断", { start() }, enabled = true)
                    }
                }
            }
            report != null -> ReportContent(report!!, onRetry = { start() })
        }
        Hint(
            text = "诊断只在你主动运行时请求固定的公共测试目标，不上传配置、订阅或应用清单；出口 IP 只显示在本次结果中，不写入日志或通知。",
            modifier = Modifier.padding(top = 14.dp),
        )
    }
}

@Composable
private fun ReportContent(report: DiagnosisReport, onRetry: () -> Unit) {
    val c = LocalWispColors.current
    Panel(padding = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
            Text(report.conclusion, style = WispType.bodyStrong.copy(fontSize = 17.sp), color = c.ink, lineHeight = 24.sp)
            if (report.actions.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                for (a in report.actions) {
                    Text("· $a", style = WispType.caption, color = c.warn, lineHeight = 20.sp)
                }
            }
            Spacer(Modifier.height(10.dp))
            RowAction("重新诊断", onRetry, enabled = true)
        }
    }
    val groups = listOf(
        DiagnosticsRunner.GROUP_LOCAL,
        DiagnosticsRunner.GROUP_PROXY,
        DiagnosticsRunner.GROUP_SITES,
    )
    for (group in groups) {
        val items = report.checks.filter { it.group == group }
        if (items.isEmpty()) continue
        Text(
            group,
            style = WispType.groupLabel,
            color = c.mid,
            modifier = Modifier.padding(start = 4.dp, top = 18.dp, bottom = 8.dp),
        )
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth()) {
            items.forEachIndexed { i, item ->
                if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
                CheckRow(item)
            }
        }
    }
    Text(
        "本机检查经系统直连网络发出（Wisp 自身不进入 VPN）；代理检查经当前节点的独立测试通道，不改变你选择的节点。DNS 一栏为本机系统解析结果，代理连接中的实际解析由内核完成。",
        style = WispType.caption,
        color = c.mid,
        lineHeight = 19.sp,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 14.dp),
    )
}

@Composable
private fun CheckRow(item: DiagnosticCheck) {
    val c = LocalWispColors.current
    val statusColor = when (item.status) {
        CheckStatus.OK -> c.ink
        CheckStatus.WARN -> c.warn
        CheckStatus.FAIL -> c.red
        CheckStatus.SKIPPED -> c.mid
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 13.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                item.label,
                style = WispType.body,
                color = c.ink,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                statusLabel(item.status),
                style = WispType.caption,
                color = statusColor,
                fontWeight = if (item.status == CheckStatus.OK) FontWeight.Medium else FontWeight.Normal,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(item.detail, style = WispType.caption, color = c.mid, lineHeight = 19.sp)
    }
}

private fun statusLabel(status: CheckStatus): String = when (status) {
    CheckStatus.OK -> "正常"
    CheckStatus.WARN -> "未确定"
    CheckStatus.FAIL -> "未通过"
    CheckStatus.SKIPPED -> "未测试"
}
