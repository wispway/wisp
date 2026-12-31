package com.wisp.app.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.widget.Toast
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppSettings
import com.wisp.app.data.CheckStatus
import com.wisp.app.data.DiagnosisContext
import com.wisp.app.data.DiagnosisReport
import com.wisp.app.data.DiagnosticCheck
import com.wisp.app.data.DiagnosticsProxy
import com.wisp.app.data.DiagnosticsRunner
import com.wisp.app.service.ConnPhase
import com.wisp.app.ui.AppLang
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalAppStrings
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispSearchField
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.WispType
import com.wisp.core.compile.ProxyMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    val s = LocalAppStrings.current
    val scope = rememberCoroutineScope()
    val state by graph.controller.state.collectAsStateWithLifecycle()
    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val nodeId = graph.controller.activeProxyForDiagnostics()?.nodeId
    var tab by remember { mutableIntStateOf(0) } // 0 = 诊断, 1 = 编译配置 (Expert Mode)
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
        progress = s.tr("准备中", "Preparing")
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
    LaunchedEffect(settings.expertMode) {
        if (!settings.expertMode && tab == 1) tab = 0
    }
    DisposableEffect(Unit) {
        onDispose { job?.cancel() }
    }
    BackHandler(onBack = onBack)

    WispPage(
        title = s.tr("网络诊断", "Diagnostics"),
        onBack = onBack,
    ) {
        if (settings.expertMode) {
            WispSegment(
                options = listOf(s.tr("链路诊断", "Diagnostics"), s.tr("编译配置", "Compiled Config")),
                selectedIndex = tab,
                onSelect = { tab = it },
                modifier = Modifier.padding(bottom = 14.dp),
            )
        }
        if (tab == 1 && settings.expertMode) {
            val index by graph.repository.index.collectAsStateWithLifecycle()
            val id = state.runningProfileId ?: index.currentId
            val revision = index.profiles.firstOrNull { it.id == id }?.revision
            key(id, revision, state.runningProfileId, state.activeMode ?: state.mode, state.activeSceneName, s.isEnglish) {
                CompiledConfigInspectorSection(graph = graph)
            }
            return@WispPage
        }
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
                        Text(s.tr("正在检查", "Checking"), style = WispType.bodyStrong, color = c.ink)
                        if (progress.isNotBlank()) {
                            Spacer(Modifier.height(3.dp))
                            Text(progress, style = WispType.caption, color = c.mid)
                        }
                    }
                    RowAction(s.tr("取消", "Cancel"), { job?.cancel() }, enabled = true)
                }
            }
            cancelled || failed -> {
                Panel(padding = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
                        Text(
                            when {
                                changed -> s.tr("连接已变化", "Connection changed")
                                failed -> s.tr("检查未完成", "Check incomplete")
                                else -> s.tr("已取消诊断", "Diagnostics cancelled")
                            },
                            style = WispType.bodyStrong,
                            color = c.ink,
                        )
                        Spacer(Modifier.height(8.dp))
                        RowAction(s.tr("重新诊断", "Run Again"), { start() }, enabled = true)
                    }
                }
            }
            report != null -> ReportContent(report!!, onRetry = { start() })
        }
    }
}

// Clipboard parcels contain UTF-16 text and share the Binder transaction buffer.
internal const val MAX_CLIPBOARD_CHARS = 400_000
internal data class ConfigPreview(val text: String, val truncated: Boolean, val totalLines: Int = 0)

internal suspend fun configPreview(raw: String, filter: String): ConfigPreview {
    val query = filter.trim()
    val out = StringBuilder()
    var matches = 0
    var totalLines = 0
    var truncated = false
    for (line in raw.lineSequence()) {
        currentCoroutineContext().ensureActive()
        totalLines++
        if (matches >= 400 || out.length >= 12_000) {
            if (query.isEmpty() || line.indexOf(query, ignoreCase = true) >= 0) {
                truncated = true
            }
            continue
        }
        val match = if (query.isEmpty()) 0 else line.indexOf(query, ignoreCase = true)
        if (match < 0) continue
        if (matches++ > 0) out.append('\n')
        val start = (match - 80).coerceAtLeast(0)
        val end = minOf(line.length, start + 512)
        if (start > 0) out.append('…')
        out.append(line, start, end)
        if (end < line.length) out.append('…')
        if (start > 0 || end < line.length) truncated = true
        if (out.length > 12_000) {
            out.setLength(12_000)
            truncated = true
        }
    }
    return ConfigPreview(out.toString(), truncated, totalLines)
}

@Composable
private fun CompiledConfigInspectorSection(graph: AppGraph) {
    val c = LocalWispColors.current
    val s = LocalAppStrings.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var refresh by remember { mutableIntStateOf(0) }
    var filter by remember { mutableStateOf("") }
    var loading by remember(refresh) { mutableStateOf(true) }
    var jsonText by remember(refresh) { mutableStateOf<String?>(null) }
    var warnings by remember(refresh) { mutableStateOf<List<String>>(emptyList()) }
    var errorMsg by remember(refresh) { mutableStateOf<String?>(null) }

    LaunchedEffect(graph, refresh) {
        val result = graph.previewCompiledConfig()
        currentCoroutineContext().ensureActive()
        result.onSuccess { (raw, warns) ->
            jsonText = raw
            warnings = warns
        }.onFailure { err ->
            errorMsg = err.message ?: s.tr("无法编译当前配置", "Failed to compile config")
        }
        loading = false
    }

    if (loading) {
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SmallSpinner()
                Spacer(Modifier.width(10.dp))
                Text(s.tr("正在编译 sing-box.json…", "Compiling sing-box.json…"), style = WispType.label, color = c.mid)
            }
        }
        return
    }

    if (errorMsg != null) {
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp)) {
                Text(errorMsg!!, style = WispType.bodyStrong, color = c.warn)
                Spacer(Modifier.height(8.dp))
                RowAction(s.tr("重试", "Retry"), onClick = { refresh++ })
            }
        }
        return
    }

    val raw = jsonText.orEmpty()
    val preview by produceState<ConfigPreview?>(null, raw, filter) {
        value = null
        value = withContext(Dispatchers.Default) { configPreview(raw, filter) }
    }

    if (warnings.isNotEmpty()) {
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(s.tr("编译告警 (${warnings.size})", "Compile Warnings (${warnings.size})"), style = WispType.bodyStrong, color = c.warn)
                warnings.take(8).forEach { w ->
                    Text(w, style = WispType.caption, color = c.mid, lineHeight = 18.sp)
                }
            }
        }
    }

    WispSearchField(
        value = filter,
        onValueChange = { filter = it },
        placeholder = s.tr("筛选字段或关键字（如 outbounds / dns）", "Filter lines (e.g. outbounds, dns)"),
        modifier = Modifier.padding(bottom = 10.dp),
    )

    Panel(padding = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val lineMeta = preview?.let { s.tr("sing-box.json  (${it.totalLines} 行)", "sing-box.json  (${it.totalLines} lines)") } ?: "sing-box.json"
                Text(
                    lineMeta,
                    style = WispType.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = c.mid,
                    modifier = Modifier.weight(1f),
                )
                RowAction(s.tr("刷新", "Refresh"), onClick = { refresh++ })
                Spacer(Modifier.width(12.dp))
                RowAction(s.tr("复制全文", "Copy JSON"), onClick = {
                    val message = when {
                        raw.length > MAX_CLIPBOARD_CHARS -> s.tr("配置过大，无法复制全文", "Config is too large for the clipboard")
                        runCatching { clipboard.setText(AnnotatedString(raw)) }.isSuccess ->
                            s.tr("已复制编译配置", "Compiled JSON copied")
                        else -> s.tr("复制失败", "Could not copy JSON")
                    }
                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                })
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = preview?.text?.ifEmpty { s.tr("没有匹配的配置行", "No matching lines") } ?: "…",
                style = WispType.mono.copy(fontSize = 11.sp, lineHeight = 16.sp),
                color = c.ink,
            )
            if (preview?.truncated == true) {
                Spacer(Modifier.height(8.dp))
                Text(
                    s.tr("预览已截断，请缩小筛选范围", "Preview truncated. Refine the filter to see more."),
                    style = WispType.caption,
                    color = c.quiet,
                )
            }
        }
    }
}

@Composable
private fun ReportContent(report: DiagnosisReport, onRetry: () -> Unit) {
    val c = LocalWispColors.current
    val s = LocalAppStrings.current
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
            RowAction(s.tr("重新诊断", "Run Again"), onRetry, enabled = true)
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
        val groupLabel = when (group) {
            DiagnosticsRunner.GROUP_LOCAL -> s.tr("本地与网络", "Local Network")
            DiagnosticsRunner.GROUP_PROXY -> s.tr("代理链路", "Proxy Path")
            DiagnosticsRunner.GROUP_SITES -> s.tr("目标网站", "Target Sites")
            else -> group
        }
        Text(
            groupLabel,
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
    val s = LocalAppStrings.current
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
                statusLabel(item.status, s.isEnglish),
                style = WispType.caption,
                color = statusColor,
                fontWeight = if (item.status == CheckStatus.OK) FontWeight.Medium else FontWeight.Normal,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(item.detail, style = WispType.caption, color = c.mid, lineHeight = 19.sp)
    }
}

private fun statusLabel(status: CheckStatus, en: Boolean = AppLang.isEnglish): String = when (status) {
    CheckStatus.OK -> if (en) "OK" else "正常"
    CheckStatus.WARN -> if (en) "Uncertain" else "未确定"
    CheckStatus.FAIL -> if (en) "Failed" else "未通过"
    CheckStatus.SKIPPED -> if (en) "Skipped" else "未测试"
}
