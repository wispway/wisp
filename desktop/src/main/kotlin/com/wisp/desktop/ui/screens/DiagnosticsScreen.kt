package com.wisp.desktop.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.core.compile.LocalNetworkOptions
import com.wisp.core.model.WispConfig
import com.wisp.desktop.runtime.needsRoutingSources
import com.wisp.desktop.data.DesktopPolicyState
import com.wisp.desktop.data.DesktopProfileState
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.runtime.DesktopDiagnosticsExporter
import com.wisp.desktop.runtime.DesktopSelfCheck
import com.wisp.desktop.runtime.SelfCheckFixAction
import com.wisp.desktop.runtime.SelfCheckItem
import com.wisp.desktop.runtime.SelfCheckReport
import com.wisp.desktop.runtime.SelfCheckSeverity
import com.wisp.desktop.ui.components.DesktopButton
import com.wisp.desktop.ui.components.DesktopCometSpinner
import com.wisp.desktop.ui.components.DesktopQrCodePlate
import com.wisp.desktop.ui.components.DesktopTextField
import com.wisp.desktop.ui.components.LocalDesktopToast
import com.wisp.desktop.ui.components.SlidingSegmentedControl
import com.wisp.desktop.ui.components.SoftSurface
import com.wisp.desktop.ui.components.TextActionLink
import com.wisp.desktop.ui.components.WispDesktopSwitch
import com.wisp.desktop.ui.dialogs.backupDestination
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.WispDesktopType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import javax.swing.JFileChooser
import javax.swing.JOptionPane
import javax.swing.filechooser.FileNameExtensionFilter
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Proxy
import java.util.concurrent.TimeUnit

internal data class ChainDiagReport(
    val host: String,
    val ruleSummary: String,
    val ruleTarget: String,
    val dnsSummary: String,
    val dnsMs: Long,
    val httpSummary: String,
    val httpMs: Long,
    val httpOk: Boolean,
    val egressSummary: String,
)

private val DiagnosticsPrettyJson = kotlinx.serialization.json.Json { prettyPrint = true }

internal data class DesktopConfigPreview(val json: String, val warnings: List<com.wisp.core.model.Diagnostic>)

internal suspend fun buildConfigPreview(compile: suspend () -> com.wisp.core.compile.CompileResult): Result<DesktopConfigPreview> =
    try {
        val result = compile()
        val element = DiagnosticsPrettyJson.parseToJsonElement(result.configJson)
        val pretty = DiagnosticsPrettyJson.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), element)
        Result.success(DesktopConfigPreview(pretty, result.warnings))
    } catch (ex: CancellationException) {
        throw ex
    } catch (ex: Exception) {
        Result.failure(ex)
    }

internal fun enumerateLanIpv4Addresses(): List<String> = runCatching {
    NetworkInterface.getNetworkInterfaces()
        ?.toList()
        .orEmpty()
        .asSequence()
        .filter { runCatching { it.isUp && !it.isLoopback && !it.isVirtual }.getOrDefault(false) }
        .flatMap { it.inetAddresses.toList().asSequence() }
        .filterIsInstance<Inet4Address>()
        .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress && it.isSiteLocalAddress }
        .map { it.hostAddress }
        .distinct()
        .toList()
}.getOrDefault(emptyList())

internal fun buildLanProxyShareUri(ip: String, port: Int): String = "http://$ip:$port"

internal fun classifyLogLevel(line: String): String {
    val u = line.uppercase()
    return when {
        "ERROR" in u || "FATAL" in u || "PANIC" in u -> "ERROR"
        "WARN" in u -> "WARN"
        "DEBUG" in u || "TRACE" in u -> "DEBUG"
        else -> "INFO"
    }
}

@Composable
fun DiagnosticsScreen(
    graph: DesktopAppGraph,
    settings: DesktopSettings,
    policy: DesktopPolicyState,
    profileState: DesktopProfileState,
    runtime: DesktopRuntimeState,
) {
    val c = LocalDesktopColors.current
    val s = com.wisp.desktop.ui.theme.LocalDesktopStrings.current
    val toast = LocalDesktopToast.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var requestedTab by remember { mutableIntStateOf(0) } // 0=全链路诊断, 1=内核日志, 2=局域网共享, 3=编译配置(专家)
    val tab = if (settings.expertMode || requestedTab in 0..2) requestedTab else 0
    LaunchedEffect(tab, settings.expertMode) { requestedTab = tab }
    var compiledSearch by remember { mutableStateOf("") }
    // Replacing the state synchronously disables copying the previous profile while the new one compiles.
    val previewState = remember(tab, profileState, settings, policy, runtime.temporaryRules) {
        mutableStateOf<Result<DesktopConfigPreview>?>(null)
    }
    val compiledPreview = previewState.value?.getOrNull()
    val compiledPrettyJson = compiledPreview?.json.orEmpty()
    var selfCheckRunning by remember { mutableStateOf(false) }
    var selfCheckReport by remember { mutableStateOf<SelfCheckReport?>(null) }
    var logLevelFilter by remember { mutableStateOf("ALL") }
    var logSearch by remember { mutableStateOf("") }
    var logsPaused by remember { mutableStateOf(false) }
    var pausedSnapshot by remember { mutableStateOf<List<String>>(emptyList()) }

    var diagHost by remember { mutableStateOf("github.com") }
    var diagProcess by remember { mutableStateOf("") }
    var diagRunning by remember { mutableStateOf(false) }
    var diagReport by remember { mutableStateOf<ChainDiagReport?>(null) }

    var lanIps by remember { mutableStateOf<List<String>>(emptyList()) }
    var selectedLanIp by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(tab) {
        if (tab == 2) {
            val found = withContext(Dispatchers.IO) { enumerateLanIpv4Addresses() }
            lanIps = found
            if (selectedLanIp == null || selectedLanIp !in found) {
                selectedLanIp = found.firstOrNull()
            }
        }
    }
    LaunchedEffect(previewState) {
        if (tab != 3) return@LaunchedEffect
        val active = profileState.activeProfile ?: return@LaunchedEffect
        previewState.value = withContext(Dispatchers.Default) {
            buildConfigPreview {
                val sources = if (policy.needsRoutingSources) graph.profileStore.loadAllConfigs() else emptyMap()
                val resources = withContext(Dispatchers.IO) {
                    graph.ruleSetManager.buildResourceSnapshot("session", policy.customRuleSets)
                }
                com.wisp.desktop.runtime.compileDesktopPreview(
                    profileId = active.meta.id,
                    config = active.config,
                    settings = settings,
                    policyState = policy,
                    selections = active.meta.selections,
                    extraSourceConfigs = sources,
                    temporaryRules = runtime.temporaryRules,
                    resources = resources,
                )
            }
        }
    }

    fun triggerSelfCheck(fix: SelfCheckItem? = null) {
        if (selfCheckRunning) return
        selfCheckRunning = true
        scope.launch {
            try {
                if (fix != null) {
                    if (graph.controller.applySelfCheckFix(fix.fixAction)) toast.info("已处理：${fix.fixLabel}")
                    else toast.warning("未能自动处理，正在重新检查")
                }
                // The composition that received the click still has the pre-fix values.
                selfCheckReport = withContext(Dispatchers.IO) {
                    DesktopSelfCheck.run(
                        settings = graph.settingsStore.current(),
                        profiles = graph.profileStore.current(),
                        runtime = graph.controller.state.value,
                        runningMixedPort = graph.controller.runningMixedPort(),
                    )
                }
            } finally {
                selfCheckRunning = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 24.dp, end = 24.dp, top = 2.dp, bottom = 22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val diagTabs = buildList {
                add(0 to s.tr("全链路诊断", "Diagnostics"))
                add(1 to s.tr("内核日志", "Core Logs"))
                add(2 to s.tr("局域网共享", "LAN Share"))
                if (settings.expertMode) add(3 to s.tr("编译配置", "Config"))
            }
            Row(modifier = Modifier.animateContentSize(androidx.compose.animation.core.tween(220))) {
                SlidingSegmentedControl(
                    items = diagTabs,
                    selected = tab,
                    onSelect = { requestedTab = it },
                )
            }

            if (tab == 0) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TextActionLink(s.tr("复制诊断信息", "Copy Summary"), color = c.mid) {
                        val text = DesktopDiagnosticsExporter.buildShareableReport(
                            settings = graph.settingsStore.current(),
                            profiles = graph.profileStore.current(),
                            runtime = graph.controller.state.value,
                            selfCheck = selfCheckReport,
                            logs = graph.controller.state.value.logs,
                        )
                        runCatching { clipboard.setText(AnnotatedString(text)) }
                            .onSuccess { toast.success("已复制诊断信息") }
                            .onFailure { toast.warning("剪贴板暂不可用") }
                    }
                    TextActionLink(s.tr("导出日志包", "Export Bundle"), color = c.mid) {
                        scope.launch {
                            val chosen = withContext(Dispatchers.Main) {
                                val chooser = JFileChooser().apply {
                                    dialogTitle = "导出诊断日志包"
                                    selectedFile = File("wisp-diagnostics.zip")
                                    fileFilter = FileNameExtensionFilter("ZIP 诊断包 (*.zip)", "zip")
                                }
                                if (chooser.showSaveDialog(null) == JFileChooser.APPROVE_OPTION) {
                                    backupDestination(chooser.selectedFile, ".zip", exactPathConfirmed = false) { file ->
                                        JOptionPane.showConfirmDialog(
                                            null, "覆盖 ${file.name}？", chooser.dialogTitle, JOptionPane.YES_NO_OPTION,
                                        ) == JOptionPane.YES_OPTION
                                    }
                                } else null
                            } ?: return@launch
                            graph.exportSanitizedDiagnostics(chosen, selfCheckReport)
                                .onSuccess { toast.success("已导出 ${it.name}") }
                                .onFailure { toast.error(it.message ?: "导出失败") }
                        }
                    }
                }
            } else if (tab == 1) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SlidingSegmentedControl(
                        items = listOf("ALL" to "全部", "INFO" to "INFO", "WARN" to "WARN", "ERROR" to "ERROR"),
                        selected = logLevelFilter,
                        onSelect = { logLevelFilter = it },
                    )
                    DesktopTextField(
                        value = logSearch,
                        onValueChange = { logSearch = it },
                        placeholder = "筛选日志…",
                        modifier = Modifier.width(172.dp),
                        leading = { Icon(Icons.Rounded.Search, contentDescription = null, tint = c.quiet, modifier = Modifier.size(14.dp)) },
                    )
                    DesktopButton(if (logsPaused) "继续" else "暂停") {
                        if (!logsPaused) pausedSnapshot = runtime.logs
                        logsPaused = !logsPaused
                    }
                    DesktopButton("复制") {
                        val lines = if (logsPaused) pausedSnapshot else runtime.logs
                        if (lines.isEmpty()) {
                            toast.info("当前没有日志可复制")
                        } else {
                            runCatching { clipboard.setText(AnnotatedString(lines.joinToString("\n"))) }
                                .onSuccess { toast.success("已复制 ${lines.size} 条日志") }
                                .onFailure { toast.warning("剪贴板暂不可用") }
                        }
                    }
                    TextActionLink("清空", color = c.mid) {
                        pausedSnapshot = emptyList()
                        graph.controller.clearLogs()
                    }
                }
            } else if (tab == 3) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DesktopTextField(
                        value = compiledSearch,
                        onValueChange = { compiledSearch = it },
                        placeholder = s.tr("筛选配置关键词…", "Filter config…"),
                        modifier = Modifier.width(196.dp),
                        leading = { Icon(Icons.Rounded.Search, contentDescription = null, tint = c.quiet, modifier = Modifier.size(14.dp)) },
                    )
                    DesktopButton(s.tr("复制 JSON", "Copy JSON"), primary = true, enabled = compiledPrettyJson.isNotEmpty()) {
                        runCatching { clipboard.setText(AnnotatedString(compiledPrettyJson)) }
                            .onSuccess { toast.success("已复制编译后的 sing-box.json") }
                            .onFailure { toast.warning("剪贴板暂不可用") }
                    }
                }
            }
        }

        when (tab) {
            1 -> {
                val sourceLogs = if (logsPaused) pausedSnapshot else runtime.logs
                val q = logSearch.trim()
                val visibleLogs = remember(sourceLogs, logLevelFilter, q) {
                    sourceLogs.asReversed().filter { line ->
                        (logLevelFilter == "ALL" || classifyLogLevel(line) == logLevelFilter) &&
                            (q.isEmpty() || line.contains(q, ignoreCase = true))
                    }
                }
                SoftSurface(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    padding = PaddingValues(16.dp),
                ) {
                    if (visibleLogs.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                if (runtime.isRunning) "暂无匹配的内核日志" else "启动代理后将实时呈现内核日志",
                                style = WispDesktopType.caption,
                                color = c.quiet,
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            itemsIndexed(visibleLogs, key = { idx, line -> "$idx:${line.hashCode()}" }) { _, line ->
                                val lvl = classifyLogLevel(line)
                                val color = when (lvl) {
                                    "ERROR" -> c.red
                                    "WARN" -> c.amber
                                    "DEBUG" -> c.quiet
                                    else -> c.ink.copy(alpha = 0.88f)
                                }
                                Text(
                                    text = line,
                                    style = WispDesktopType.mono.copy(fontSize = 11.5.sp, lineHeight = 16.sp),
                                    color = color,
                                )
                            }
                        }
                    }
                }
            }

            0 -> {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // Compact, consumer-friendly Network Self-Check bar (expands cleanly only after running)
                    SoftSurface(
                        modifier = Modifier.fillMaxWidth(),
                        padding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
                    ) {
                        val rep = selfCheckReport
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    val statusColor = when {
                                        rep == null -> c.accent
                                        rep.hasError -> c.red
                                        rep.hasWarning -> c.amber
                                        else -> c.success
                                    }
                                    Box(Modifier.size(8.dp).clip(CircleShape).background(statusColor))
                                    Text("网络自检", style = WispDesktopType.bodyStrong, color = c.ink)
                                    Text(
                                        text = when {
                                            selfCheckRunning -> "正在检查连接状态…"
                                            rep == null -> "快速检查网络接管、线路连通与应用状态"
                                            rep.hasError -> "发现异常项"
                                            rep.hasWarning -> "发现可优化项"
                                            else -> "网络连接正常"
                                        },
                                        style = WispDesktopType.caption,
                                        color = when {
                                            rep == null || selfCheckRunning -> c.quiet
                                            rep.hasError -> c.red
                                            rep.hasWarning -> c.amber
                                            else -> c.success
                                        },
                                    )
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    if (rep != null && !selfCheckRunning) {
                                        TextActionLink("收起", color = c.quiet) { selfCheckReport = null }
                                    }
                                    DesktopButton(
                                        text = if (selfCheckRunning) "检查中" else if (rep == null) "开始检查" else "重新检查",
                                        primary = rep == null,
                                        accentSoft = rep != null,
                                        enabled = !selfCheckRunning,
                                        leading = if (selfCheckRunning) {
                                            { DesktopCometSpinner(size = 13.dp, color = c.accent, strokeWidth = 1.7.dp) }
                                        } else null,
                                        onClick = { triggerSelfCheck() },
                                    )
                                }
                            }

                            AnimatedVisibility(
                                visible = rep != null,
                                enter = expandVertically() + fadeIn(),
                                exit = shrinkVertically() + fadeOut(),
                            ) {
                                val current = rep ?: return@AnimatedVisibility
                                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                    Box(Modifier.fillMaxWidth().height(0.75.dp).background(c.surfaceBorder))
                                    current.items.forEachIndexed { idx, item ->
                                        if (idx > 0) Box(Modifier.fillMaxWidth().height(0.5.dp).background(c.surfaceBorder.copy(alpha = 0.6f)))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            val dotColor = when (item.severity) {
                                                SelfCheckSeverity.OK -> c.success
                                                SelfCheckSeverity.WARN -> c.amber
                                                SelfCheckSeverity.ERROR -> c.red
                                            }
                                            Box(Modifier.size(6.dp).clip(CircleShape).background(dotColor))
                                            Text(
                                                text = item.title,
                                                style = WispDesktopType.caption,
                                                color = c.mid,
                                                modifier = Modifier.width(72.dp),
                                            )
                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                                Text(item.summary, style = WispDesktopType.bodyMedium, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                if (item.advice.isNotBlank()) {
                                                    Text(item.advice, style = WispDesktopType.small, color = c.quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                }
                                            }
                                            if (item.fixAction != SelfCheckFixAction.NONE && item.fixLabel.isNotBlank()) {
                                                DesktopButton(item.fixLabel, accentSoft = true, enabled = !selfCheckRunning) {
                                                    triggerSelfCheck(item)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    SoftSurface(modifier = Modifier.fillMaxWidth(), padding = PaddingValues(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            DesktopTextField(
                                value = diagHost,
                                onValueChange = { diagHost = it },
                                placeholder = "目标域名（如 claude.ai、github.com）",
                                modifier = Modifier.weight(1.4f),
                            )
                            DesktopTextField(
                                value = diagProcess,
                                onValueChange = { diagProcess = it },
                                placeholder = "进程名（选填，如 chrome.exe）",
                                modifier = Modifier.weight(1f),
                            )
                            DesktopButton(
                                text = if (diagRunning) "诊断中" else "开始诊断",
                                primary = true,
                                enabled = !diagRunning && LocalNetworkOptions.host(diagHost) != null,
                                leading = if (diagRunning) {
                                    { DesktopCometSpinner(size = 13.dp, color = c.accent, strokeWidth = 1.7.dp) }
                                } else null,
                                onClick = {
                                    val host = LocalNetworkOptions.host(diagHost) ?: return@DesktopButton
                                    val proc = diagProcess.trim().takeIf { it.isNotEmpty() }
                                    diagRunning = true
                                    scope.launch {
                                        val report = withContext(Dispatchers.IO) {
                                            runChainDiagnostic(
                                                host = host,
                                                process = proc,
                                                settings = settings,
                                                policy = policy,
                                                profileState = profileState,
                                                sources = if (policy.needsRoutingSources) graph.profileStore.loadAllConfigs() else emptyMap(),
                                                runtime = runtime,
                                                runningMixedPort = graph.controller.runningMixedPort(),
                                            )
                                        }
                                        diagReport = report
                                        diagRunning = false
                                    }
                                },
                            )
                        }
                    }

                    SoftSurface(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 240.dp),
                        padding = PaddingValues(22.dp),
                    ) {
                        val rep = diagReport
                        if (rep == null) {
                            Box(Modifier.fillMaxWidth().heightIn(min = 196.dp), contentAlignment = Alignment.Center) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text("域名链路诊断", style = WispDesktopType.heading, color = c.ink)
                                    Text("输入任意域名，串联检查分流命中、解析记录、连接耗时与当前出口", style = WispDesktopType.caption, color = c.mid)
                                }
                            }
                        } else {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(rep.host, style = WispDesktopType.heading, color = c.ink)
                                    Text(
                                        text = if (rep.httpOk) "链路可达" else "链路异常",
                                        style = WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (rep.httpOk) c.success else c.red,
                                    )
                                }

                                DiagStepRow(
                                    step = "01",
                                    title = "分流规则命中",
                                    primary = rep.ruleTarget,
                                    detail = rep.ruleSummary,
                                    accentColor = c.accent,
                                )
                                Box(Modifier.fillMaxWidth().height(0.75.dp).background(c.surfaceBorder))
                                DiagStepRow(
                                    step = "02",
                                    title = "DNS 解析",
                                    primary = rep.dnsSummary,
                                    detail = "耗时 ${rep.dnsMs} ms",
                                    accentColor = c.ink,
                                )
                                Box(Modifier.fillMaxWidth().height(0.75.dp).background(c.surfaceBorder))
                                DiagStepRow(
                                    step = "03",
                                    title = "HTTPS 链路探测",
                                    primary = rep.httpSummary,
                                    detail = "握手与首包 ${rep.httpMs} ms",
                                    accentColor = if (rep.httpOk) c.success else c.red,
                                )
                                Box(Modifier.fillMaxWidth().height(0.75.dp).background(c.surfaceBorder))
                                DiagStepRow(
                                    step = "04",
                                    title = "当前出口归属",
                                    primary = rep.egressSummary,
                                    detail = if (runtime.isRunning) "代理端口 127.0.0.1:${settings.mixedPort}" else "未运行代理（直连测试）",
                                    accentColor = c.mid,
                                )
                            }
                        }
                    }
                }
            }

            2 -> {
                val activeIp = selectedLanIp ?: "127.0.0.1"
                val shareUri = buildLanProxyShareUri(activeIp, settings.mixedPort)
                Row(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    SoftSurface(modifier = Modifier.weight(1.2f).fillMaxHeight(), padding = PaddingValues(22.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(s.tr("允许局域网设备接入", "Allow LAN Connections"), style = WispDesktopType.bodyStrong, color = c.ink)
                                    Text(s.tr("开启后同一 Wi-Fi 下的手机或电脑可通过本机代理上网", "Share this proxy with phones and laptops on the same Wi-Fi"), style = WispDesktopType.caption, color = c.mid)
                                }
                                WispDesktopSwitch(
                                    checked = settings.allowLan,
                                    onCheckedChange = { on ->
                                        val res = graph.controller.saveAndReload { graph.settingsStore.update { it.copy(allowLan = on) } }
                                        scope.launch {
                                            if (res.await()) toast.info(if (on) "已开启局域网共享" else "已关闭局域网共享")
                                            else toast.error("保存局域网设置失败")
                                        }
                                    },
                                )
                            }

                            Box(Modifier.fillMaxWidth().height(0.75.dp).background(c.surfaceBorder))

                            if (lanIps.size > 1) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("选择局域网网卡", style = WispDesktopType.eyebrow, color = c.mid)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        lanIps.forEach { ip ->
                                            val sel = ip == activeIp
                                            val chipShape = RoundedCornerShape(9.dp)
                                            Text(
                                                text = ip,
                                                style = WispDesktopType.monoStrong,
                                                color = if (sel) c.accent else c.mid,
                                                modifier = Modifier
                                                    .clip(chipShape)
                                                    .background(if (sel) c.accentSoft else c.surfaceSubtle)
                                                    .border(0.75.dp, if (sel) c.accent.copy(alpha = 0.45f) else c.surfaceBorder, chipShape)
                                                    .pointerHoverIcon(PointerIcon.Hand)
                                                    .clickable { selectedLanIp = ip }
                                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                            )
                                        }
                                    }
                                }
                            }

                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(s.tr("服务器地址", "Server IP"), style = WispDesktopType.caption, color = c.mid)
                                    Text(activeIp, style = WispDesktopType.monoStrong, color = c.ink)
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(s.tr("混合端口（HTTP / SOCKS5）", "Mixed Port (HTTP / SOCKS5)"), style = WispDesktopType.caption, color = c.mid)
                                    Text("${settings.mixedPort}", style = WispDesktopType.monoStrong, color = c.ink)
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(s.tr("共享地址", "Proxy URI"), style = WispDesktopType.caption, color = c.mid)
                                    Text(shareUri, style = WispDesktopType.monoStrong, color = c.accent)
                                }
                            }

                            Spacer(Modifier.weight(1f))

                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                DesktopButton(
                                    text = s.tr("复制代理地址", "Copy Proxy URI"),
                                    primary = true,
                                    leading = { Icon(Icons.Outlined.ContentCopy, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp)) },
                                    onClick = {
                                        runCatching { clipboard.setText(AnnotatedString(shareUri)) }
                                            .onSuccess { toast.success(s.tr("已复制 $shareUri", "Copied $shareUri")) }
                                            .onFailure { toast.warning(s.tr("剪贴板暂不可用", "Clipboard unavailable")) }
                                    },
                                )
                                DesktopButton(s.tr("复制 IP:端口", "Copy IP:Port")) {
                                    val hp = "$activeIp:${settings.mixedPort}"
                                    runCatching { clipboard.setText(AnnotatedString(hp)) }
                                        .onSuccess { toast.success("已复制 $hp") }
                                        .onFailure { toast.warning("剪贴板暂不可用") }
                                }
                            }
                        }
                    }

                    SoftSurface(modifier = Modifier.width(320.dp).fillMaxHeight(), padding = PaddingValues(22.dp)) {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            DesktopQrCodePlate(content = shareUri, size = 212.dp)
                            Spacer(Modifier.height(16.dp))
                            Text(
                                text = if (settings.allowLan && runtime.isRunning) "局域网共享运行中" else "开启局域网共享并连接后可用",
                                style = WispDesktopType.bodyStrong,
                                color = if (settings.allowLan && runtime.isRunning) c.success else c.mid,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "同一局域网设备扫描二维码或填入地址即可接入",
                                style = WispDesktopType.small,
                                color = c.quiet,
                            )
                        }
                    }
                }
            }

            else -> {
                val preview = compiledPreview
                val failure = previewState.value?.exceptionOrNull()
                val jsonLines = remember(compiledPrettyJson, compiledSearch) {
                    val q = compiledSearch.trim()
                    val all = compiledPrettyJson.lines()
                    if (q.isEmpty()) all else all.filter { it.contains(q, ignoreCase = true) }
                }
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (preview != null) {
                        val modeNote = if (settings.mode == com.wisp.core.compile.ProxyMode.DIRECT) "直连模式未启动内核，以下按规则模式预览。" else ""
                        Text(modeNote + "预览包含节点凭据，不含会话控制接口。请勿公开分享。", style = WispDesktopType.caption, color = c.amber)
                    }
                    if (preview != null && preview.warnings.isNotEmpty()) {
                        SoftSurface(modifier = Modifier.fillMaxWidth(), padding = PaddingValues(14.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "编译转换与兼容提示（${preview.warnings.size}）",
                                    style = WispDesktopType.eyebrow,
                                    color = c.amber,
                                )
                                preview.warnings.take(8).forEach { w ->
                                    Text(
                                        text = "• [${w.code}] ${w.message}",
                                        style = WispDesktopType.caption,
                                        color = c.ink,
                                    )
                                }
                            }
                        }
                    }
                    SoftSurface(modifier = Modifier.weight(1f).fillMaxWidth(), padding = PaddingValues(16.dp)) {
                        when {
                            profileState.activeProfile == null -> {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text("导入配置后可实时预览最终编译的 sing-box.json", style = WispDesktopType.caption, color = c.quiet)
                                }
                            }
                            failure != null -> {
                                Text("配置编译失败：${failure.message.orEmpty()}", style = WispDesktopType.caption, color = c.red)
                            }
                            preview == null -> {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    DesktopCometSpinner(size = 18.dp, color = c.accent, strokeWidth = 2.dp)
                                }
                            }
                            else -> {
                                LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    items(jsonLines.size, key = { it }) { idx ->
                                        Text(
                                            text = jsonLines[idx],
                                            style = WispDesktopType.mono.copy(fontSize = 11.5.sp),
                                            color = c.ink,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagStepRow(
    step: String,
    title: String,
    primary: String,
    detail: String,
    accentColor: Color,
) {
    val c = LocalDesktopColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = step,
            style = WispDesktopType.monoStrong.copy(fontSize = 13.sp),
            color = c.quiet,
            modifier = Modifier.width(26.dp),
        )
        Column(Modifier.width(124.dp)) {
            Text(title, style = WispDesktopType.caption, color = c.mid)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(primary, style = WispDesktopType.bodyStrong, color = accentColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, style = WispDesktopType.small, color = c.quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun runChainDiagnostic(
    host: String,
    process: String?,
    settings: DesktopSettings,
    policy: DesktopPolicyState,
    profileState: DesktopProfileState,
    sources: Map<String, WispConfig>,
    runtime: DesktopRuntimeState,
    runningMixedPort: Int?,
): ChainDiagReport {
    val activeProfile = profileState.activeProfile
    val rulePair = if (activeProfile != null) {
        val preview = DesktopRulePreview(activeProfile, policy, sources)
        val res = preview.evaluate(settings, host, process)
        val exitNode = res.target?.let(preview::exit)
        val tgt = exitNode?.name ?: res.targetLabel.ifBlank { "代理" }
        val sum = res.source.ifBlank { "默认兜底路由" }
        tgt to sum
    } else {
        "未导入配置" to "请先导入节点配置"
    }

    val dnsStart = System.nanoTime()
    val dnsSummary = runCatching {
        val addrs = InetAddress.getAllByName(host).map { it.hostAddress }.distinct().take(3)
        if (addrs.isEmpty()) "无解析记录" else addrs.joinToString(", ")
    }.getOrElse { "解析失败（${it.message ?: "超时"}）" }
    val dnsMs = ((System.nanoTime() - dnsStart) / 1_000_000L).coerceAtLeast(1L)

    val httpStart = System.nanoTime()
    val builder = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .followRedirects(false)
    if (runningMixedPort != null) {
        builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", runningMixedPort)))
    }
    val httpRes = runCatching {
        builder.build().newCall(Request.Builder().url("https://$host/").head().build()).execute().use { resp ->
            true to "HTTP ${resp.code}"
        }
    }.getOrElse { err ->
        false to "连接失败（${err.javaClass.simpleName}）"
    }
    val httpMs = ((System.nanoTime() - httpStart) / 1_000_000L).coerceAtLeast(1L)

    val egressSummary = buildString {
        if (runtime.egress.countryCode.isNotBlank()) append(runtime.egress.countryCode).append("  ")
        if (runtime.egress.org.isNotBlank()) append(runtime.egress.org).append("  ")
        if (runtime.egress.ip.isNotBlank()) append(runtime.egress.ip)
    }.ifBlank { if (runtime.isRunning) "运行中（等待出口检测）" else "本机直连" }

    return ChainDiagReport(
        host = host,
        ruleSummary = rulePair.second,
        ruleTarget = rulePair.first,
        dnsSummary = dnsSummary,
        dnsMs = dnsMs,
        httpSummary = httpRes.second,
        httpMs = httpMs,
        httpOk = httpRes.first,
        egressSummary = egressSummary,
    )
}
