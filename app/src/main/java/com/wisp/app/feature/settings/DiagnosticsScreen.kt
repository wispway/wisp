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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.CheckStatus
import com.wisp.app.data.DiagnosisContext
import com.wisp.app.data.DiagnosisReport
import com.wisp.app.data.DiagnosticCheck
import com.wisp.app.data.DiagnosticsProxy
import com.wisp.app.data.DiagnosticsRunner
import com.wisp.app.service.ConnPhase
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispType
import com.wisp.core.compile.ProxyMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal suspend fun AppGraph.diagnoseCurrent(onProgress: (String) -> Unit): DiagnosisReport {
    val st = controller.state.value
    val active = controller.activeProxyForDiagnostics()
    val proxy = when {
        (st.activeMode ?: st.mode) == ProxyMode.DIRECT -> DiagnosticsProxy.Direct
        st.phase != ConnPhase.CONNECTED -> DiagnosticsProxy.Disconnected
        active == null -> DiagnosticsProxy.Unknown
        else -> DiagnosticsProxy.Node(active.nodeId, active.name)
    }
    val index = repository.index.value
    val id = st.runningProfileId ?: index.currentId
    val summary = index.profiles.firstOrNull { it.id == id }
    val info = summary?.userinfo
    val ctx = DiagnosisContext(
        isSubscription = !summary?.sourceUrl.isNullOrBlank(),
        subscriptionExpired = info?.hasExpire == true && (info.expireEpochSec ?: Long.MAX_VALUE) <= System.currentTimeMillis() / 1000L,
        subscriptionExhausted = info?.exhausted == true,
        canSwitchNode = (repository.currentConfig.value?.takeIf { it.id == id }?.nodes?.size ?: 0) > 1,
    )
    val confirm = (proxy as? DiagnosticsProxy.Node)?.let { controller.recoveryCoordinator?.pendingDiagnosisConfirmation(it.nodeId) }
    val result = diagnosticsRunner.run(proxy, ctx, onProgress)
    currentCoroutineContext().ensureActive()
    if (result.proxyReachable) confirm?.invoke()
    return result
}

/**
 * 设置 → 网络诊断 (PRD §3.5 D): runs only on user action, can be cancelled,
 * shows the conclusion and actionable failures first and the details below.
 */
@Composable
fun DiagnosticsScreen(
    graph: AppGraph,
    sheets: com.wisp.app.ui.SheetController? = null,
    onBack: () -> Unit,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val state by graph.controller.state.collectAsStateWithLifecycle()
    val nodeId = graph.controller.activeProxyForDiagnostics()?.nodeId
    var changed by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    var report by remember { mutableStateOf<DiagnosisReport?>(null) }
    var cancelled by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }

    fun start() {
        job?.cancel()
        changed = false
        cancelled = false
        failed = false
        report = null
        running = true
        progress = "准备中"
        job = scope.launch {
            try {
                report = graph.diagnoseCurrent { progress = it }
            } catch (ce: CancellationException) {
                cancelled = true
            } catch (_: Exception) {
                failed = true
            } finally {
                running = false
            }
        }
    }

    val window by graph.connections.window.collectAsStateWithLifecycle()
    LaunchedEffect(state.phase, state.runningProfileId, window, nodeId, state.mode, state.recovery.networkLabel) {
        if (job == null) start() else {
            job?.cancel()
            report = null
            changed = true
            cancelled = true
        }
    }
    DisposableEffect(Unit) {
        onDispose { job?.cancel() }
    }
    BackHandler(onBack = onBack)

    WispPage(
        title = "网络诊断",
        onBack = onBack,
    ) {
        SiteDiagnosisSection(
            graph = graph,
            sheets = sheets,
            modifier = Modifier.padding(bottom = 14.dp),
        )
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
            cancelled || failed -> {
                Panel(padding = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
                        Text(when { changed -> "连接已变化"; failed -> "检查未完成"; else -> "已取消诊断" }, style = WispType.bodyStrong, color = c.ink)
                        Spacer(Modifier.height(8.dp))
                        RowAction("重新诊断", { start() }, enabled = true)
                    }
                }
            }
            report != null -> ReportContent(report!!, onRetry = { start() })
        }
    }
}

@Composable
private fun ReportContent(report: DiagnosisReport, onRetry: () -> Unit) {
    val c = LocalWispColors.current
    val statusTone = when (report.kind) {
        com.wisp.app.data.DiagnosisKind.HEALTHY -> com.wisp.app.ui.StatusTone.SUCCESS
        com.wisp.app.data.DiagnosisKind.DISCONNECTED,
        com.wisp.app.data.DiagnosisKind.SITE_RESTRICTED -> com.wisp.app.ui.StatusTone.WARN
        else -> com.wisp.app.ui.StatusTone.DANGER
    }
    Panel(padding = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                com.wisp.app.ui.StatusDot(tone = statusTone, size = 8.dp)
                Spacer(Modifier.width(9.dp))
                Text(
                    report.headline,
                    style = WispType.bodyStrong.copy(fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
                    color = c.ink,
                    lineHeight = 24.sp,
                )
            }
            if (!report.detailLine.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(report.detailLine, style = WispType.label, color = c.mid, lineHeight = 20.sp)
            }
            if (report.actions.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                for (a in report.actions) {
                    Text(a, style = WispType.caption, color = c.warn, lineHeight = 20.sp)
                }
            }
            Spacer(Modifier.height(8.dp))
            RowAction("重新诊断", onRetry, enabled = true)
        }
    }
    val groups = listOf(
        DiagnosticsRunner.GROUP_LOCAL,
        DiagnosticsRunner.GROUP_PROXY,
        DiagnosticsRunner.GROUP_SITES,
    )
    for (group in groups) {
        val items = report.checks.filter { it.group == group && it.status != CheckStatus.SKIPPED }
        if (items.isEmpty()) continue
        Text(
            group,
            style = WispType.groupLabel,
            color = c.mid,
            modifier = Modifier.padding(start = 4.dp, top = 18.dp, bottom = 8.dp),
        )
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth()) {
            items.forEachIndexed { i, item ->
                if (i > 0) InsetDivider(16.dp)
                CheckRow(item)
            }
        }
    }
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
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp)) {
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
