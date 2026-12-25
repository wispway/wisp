package com.wisp.app.feature.home

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppSettings
import com.wisp.app.data.DefaultProxyResolver
import com.wisp.app.data.ProfileSummary
import com.wisp.app.data.activeResourceWarnings
import com.wisp.app.feature.proxy.PolicyDirtyPanel
import com.wisp.app.feature.settings.QuickDiagnosisSheet
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.ConnectionHealth
import com.wisp.app.service.PauseDurations
import com.wisp.app.service.RunState
import com.wisp.app.service.UpdateUi
import com.wisp.app.service.connectionHealth
import com.wisp.app.service.label
import com.wisp.app.ui.ActivityCard
import com.wisp.app.ui.Chevron
import com.wisp.app.ui.CloseButton
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.Pressable
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.RowSymbol
import com.wisp.app.ui.RoutingSheet
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.StatusDot
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispRowMinHeight
import com.wisp.app.ui.WispToggle
import com.wisp.app.ui.WispType
import com.wisp.app.ui.formatTrafficAmount
import com.wisp.app.ui.relativeTime
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.WispConfig
import kotlinx.coroutines.delay

@Composable
fun HomeScreen(
    graph: AppGraph,
    state: RunState,
    config: WispConfig?,
    summary: ProfileSummary?,
    settings: AppSettings,
    sheets: SheetController,
    onOpenProfiles: () -> Unit,
    onOpenConnections: () -> Unit,
    onOpenProxy: (showGroups: Boolean) -> Unit,
    onPickDefault: () -> Unit,
    onImport: (HomeImport) -> Unit,
) {
    val c = LocalWispColors.current
    val haptic = LocalHapticFeedback.current
    val connectivity by graph.connectivityTester.ui.collectAsStateWithLifecycle()
    val traffic by graph.controller.traffic.collectAsStateWithLifecycle()
    val connTotal by graph.connections.total.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.phase, state.pausedUntilMs) {
        while (state.phase != ConnPhase.DISCONNECTED || state.isPaused) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }

    val direct = state.mode == ProxyMode.DIRECT
    val live = state.phase == ConnPhase.CONNECTED
    val busy = state.phase == ConnPhase.CONNECTING
    val paused = state.isPaused
    val health = state.connectionHealth()
    val status = when {
        paused -> "已暂停"
        direct && state.phase == ConnPhase.DISCONNECTED -> "直连"
        busy -> "连接中"
        live && health == ConnectionHealth.WAITING_NETWORK -> "无网络"
        live && health == ConnectionHealth.RECOVERING -> "恢复中"
        live && health == ConnectionHealth.CHECKING -> "确认中"
        live && health == ConnectionHealth.UNCONFIRMED -> "待确认"
        live && health == ConnectionHealth.RECOVERY_FAILED -> "恢复未完成"
        live -> "已连接"
        else -> "未连接"
    }
    val checked = !(direct && state.phase == ConnPhase.DISCONNECTED) && (live || busy)
    val statusTone = when {
        paused -> StatusTone.WARN
        live && health == ConnectionHealth.CHECKING -> StatusTone.ACCENT
        live && health != ConnectionHealth.HEALTHY -> StatusTone.WARN
        checked -> StatusTone.ACCENT
        else -> StatusTone.NEUTRAL
    }

    WispPage(
        title = "Wisp",
        backgroundTint = true,
    ) {
        if (config == null) {
            Panel(padding = PaddingValues(0.dp)) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusDot(tone = StatusTone.NEUTRAL, size = 8.dp)
                        Spacer(Modifier.width(9.dp))
                        Text("尚未配置节点", style = WispType.heroTitle, color = c.ink)
                    }
                    Spacer(Modifier.height(5.dp))
                    Text("导入订阅、链接或本地文件即可开始连接", style = WispType.label, color = c.mid)
                }
            }
            GroupTitle("导入配置", top = 16.dp)
            Panel(padding = PaddingValues(0.dp)) {
                ImportOptions(onPick = onImport)
            }
            return@WispPage
        }

        val view = remember(config, state.groups, settings.savedSelections) {
            DefaultProxyResolver.view(config, state.groups, settings.savedSelections[config.id].orEmpty())
        }
        val nodeId = view.selectedNodeId ?: if (view.complex) {
            DefaultProxyResolver.resolveNodeDown(config, state.groups, settings.savedSelections[config.id].orEmpty(), config.defaultProxy)
        } else null
        val selectedNode = nodeId?.let { id -> config.nodes.firstOrNull { it.id == id } }

        fun openQuickDiagnosis() {
            sheets.open(SheetSpec("home-quick-diagnosis") { ctl ->
                QuickDiagnosisSheet(
                    graph = graph,
                    config = config,
                    summary = summary,
                    controller = ctl,
                    onSwitchNode = {
                        if (view.canQuickPick || view.singleNodeId != null) onPickDefault()
                        else onOpenProxy(view.complex)
                    },
                    onRefreshSubscription = {
                        summary?.let { graph.controller.updateProfileFromUi(it.id) }
                    },
                    onRetryConnect = {
                        if (state.phase == ConnPhase.CONNECTED) graph.controller.recoverNow()
                        else graph.controller.toggleConnection()
                    },
                    onOpenProfiles = onOpenProfiles,
                )
            })
        }

        val heroSubline = when {
            paused -> {
                val untilMs = state.pausedUntilMs ?: now
                "剩余 ${PauseDurations.formatRemaining((untilMs - now).coerceAtLeast(0L))} 自动恢复"
            }
            direct -> "${summary?.name ?: config.name} · 直连模式"
            else -> "${summary?.name ?: config.name} · ${view.label}"
        }

        // Unified Signature Connection Hero Card: anchors Home in both disconnected & connected states.
        Panel(padding = PaddingValues(0.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        HeroStatusIndicator(tone = statusTone, active = live && health == ConnectionHealth.HEALTHY)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            status,
                            style = WispType.heroTitle,
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(5.dp))
                    Text(
                        heroSubline,
                        style = WispType.label,
                        color = if (paused) c.warn else c.mid,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(14.dp))
                Pressable(
                    onClick = {
                        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                        graph.controller.toggleConnection()
                    },
                    role = Role.Switch,
                    checked = checked,
                    stateDescription = status,
                    modifier = Modifier.semantics { this.role = Role.Switch },
                ) {
                    WispToggle(checked = checked, large = true)
                }
            }

            // Contextual action strip: completely absent when healthy; surfaces direct recovery or diagnosis on issues.
            if (paused) {
                RowDivider(indent = 18.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("代理已临时暂停", style = WispType.label, color = c.warn, modifier = Modifier.weight(1f))
                    RowAction("立即恢复", onClick = { graph.controller.resumeFromPause() })
                    IconTool(WispIcons.Close, "取消暂停", onClick = { graph.controller.cancelPause() }, tint = c.mid)
                }
            } else if (live && health != ConnectionHealth.HEALTHY && health != ConnectionHealth.CHECKING) {
                RowDivider(indent = 18.dp)
                val issueText = when (health) {
                    ConnectionHealth.WAITING_NETWORK -> state.recovery.statusText ?: "等待网络恢复"
                    ConnectionHealth.RECOVERING -> "正在恢复连接"
                    ConnectionHealth.UNCONFIRMED -> "未能确认代理连接"
                    ConnectionHealth.RECOVERY_FAILED -> "连接恢复未完成"
                    else -> ""
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(issueText, style = WispType.label, color = c.warn, modifier = Modifier.weight(1f))
                    when (health) {
                        ConnectionHealth.RECOVERING -> SmallSpinner(color = c.warn, size = 16.dp)
                        ConnectionHealth.WAITING_NETWORK -> RowAction("排查原因", onClick = ::openQuickDiagnosis)
                        ConnectionHealth.UNCONFIRMED, ConnectionHealth.RECOVERY_FAILED -> {
                            RowAction("排查原因", onClick = ::openQuickDiagnosis)
                            Spacer(Modifier.width(12.dp))
                            RowAction("重试", onClick = { graph.controller.recoverNow() })
                        }
                        else -> Unit
                    }
                }
            }

            // Seamless live telemetry unfolding inside the unified Hero Card while connected.
            val anims = com.wisp.app.ui.LocalWispAnimationsEnabled.current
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
                    RowDivider(indent = 16.dp)
                    ActivityCard(
                        traffic = traffic,
                        elapsedMs = state.startedAtMs?.let { (now - it).coerceAtLeast(0) } ?: 0L,
                        connections = connTotal,
                        latency = selectedNode?.let { connectivity.stateFor(config.id, it) },
                        showStrip = true,
                        embedded = true,
                        onOpenConnections = onOpenConnections,
                        canTestLatency = !connectivity.running,
                        onTestLatency = nodeId?.let { id -> { graph.connectivityTester.testNode(config.id, id) } },
                    )
                }
            }
        }

        if (live && (state.policyDirty || state.nodeDirty)) {
            Spacer(Modifier.height(14.dp))
            PolicyDirtyPanel(graph)
        }
        state.error?.let { err ->
            Spacer(Modifier.height(12.dp))
            ErrorPanel(
                title = err.title,
                hint = err.hint,
                detail = buildString {
                    if (err.code.isNotBlank()) append("错误码 ${err.code}")
                    if (!err.detail.isNullOrBlank()) {
                        if (isNotEmpty()) append(" · ")
                        append(err.detail)
                    }
                },
                onDiagnose = ::openQuickDiagnosis,
                dismiss = { graph.controller.dismissError() },
            )
        }

        Spacer(Modifier.height(14.dp))
        Panel(padding = PaddingValues(0.dp)) {
            WispRow(
                title = "全局路由",
                value = state.mode.label(),
                leading = { RowSymbol(WispIcons.Route, tint = c.accent) },
                onClick = {
                    sheets.open(SheetSpec("home-route") { ctl -> RoutingSheet(graph, config.id, ctl) })
                },
            )
            InsetDivider(start = 52.dp)
            WispRow(
                title = "默认代理",
                value = view.label,
                leading = { RowSymbol(WispIcons.NodesOutline, tint = c.accent) },
                onClick = {
                    if (view.canQuickPick || view.singleNodeId != null) onPickDefault() else onOpenProxy(view.complex)
                },
            )
            InsetDivider(start = 52.dp)
            ConnectivityTestRow(
                connectivity = connectivity,
                latencyVisible = live && nodeId != null,
                onTestAll = { graph.connectivityTester.testAll() },
                onOpenDetails = {
                    sheets.open(SheetSpec("home-connectivity", scrollsOwnContent = true) { ctl ->
                        ConnectivityDetailSheet(graph, ctl)
                    })
                },
            )
            InsetDivider(start = 52.dp)
            ConfigRow(
                summary = summary,
                config = config,
                update = summary?.let { state.updates[it.id] },
                onOpenProfiles = onOpenProfiles,
                onRefresh = { summary?.let { graph.controller.updateProfileFromUi(it.id) } },
                onRetryResources = { summary?.let { graph.controller.retryResourcesFromUi(it.id) } },
            )
        }
    }
}

@Composable
private fun HeroStatusIndicator(tone: StatusTone, active: Boolean) {
    val c = LocalWispColors.current
    val halo = when (tone) {
        StatusTone.ACCENT -> c.accent.copy(alpha = if (active) 0.16f else 0.10f)
        StatusTone.WARN -> c.warn.copy(alpha = 0.16f)
        StatusTone.DANGER -> c.red.copy(alpha = 0.16f)
        StatusTone.NEUTRAL -> c.neutralBg
    }
    Box(
        modifier = Modifier
            .size(18.dp)
            .clip(CircleShape)
            .background(halo),
        contentAlignment = Alignment.Center,
    ) {
        StatusDot(tone = tone, size = 8.dp)
    }
}

/** Before a result exists the whole row starts the same test. */
@Composable
private fun ConnectivityTestRow(
    connectivity: com.wisp.app.data.ConnectivityUiState,
    latencyVisible: Boolean,
    onTestAll: () -> Unit,
    onOpenDetails: () -> Unit,
) {
    val c = LocalWispColors.current
    val display = com.wisp.app.ui.connectivityRowDisplay(connectivity, latencyVisible)
    val addressFailed = connectivity.addresses.values.any { it is com.wisp.app.data.AddressCheckState.Failed }
    val showIssue = !display.running && (addressFailed || connectivity.probeError != null)
    Row(
        Modifier.fillMaxWidth().heightIn(min = WispRowMinHeight)
            .rowPressFeedback(if (display.running) onOpenDetails else onTestAll)
            .padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowSymbol(WispIcons.Gauge, tint = c.accent)
        Spacer(Modifier.width(12.dp))
        Text("连通性测试", style = WispType.bodyStrong, color = c.ink, modifier = Modifier.weight(1f))
        if (display.text != null) {
            Box(
                modifier = Modifier
                    .heightIn(min = WispRowMinHeight)
                    .rowPressFeedback(onOpenDetails)
                    .semantics {
                        contentDescription = display.contentDescription + if (addressFailed) "，订阅地址异常" else ""
                    },
            ) {
                Row(
                    Modifier.heightIn(min = WispRowMinHeight).padding(start = 8.dp, end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        display.text,
                        style = WispType.value.copy(fontWeight = FontWeight.Medium),
                        color = when {
                            display.running -> c.accent
                            showIssue || display.text == "未测得" -> c.warn
                            else -> c.ink
                        },
                        maxLines = 1,
                        softWrap = false,
                    )
                    Spacer(Modifier.width(4.dp))
                    Chevron()
                }
            }
        }
    }
}

enum class HomeImport { ADD, SCAN, PHOTO, URL, PASTE, FILE }

@Composable
fun ImportOptions(onPick: (HomeImport) -> Unit) {
    val c = LocalWispColors.current
    val items = listOf(
        "扫描二维码" to HomeImport.SCAN,
        "从相册识别二维码" to HomeImport.PHOTO,
        "订阅地址" to HomeImport.URL,
        "从剪贴板导入" to HomeImport.PASTE,
        "选择文件" to HomeImport.FILE,
    )
    Column(Modifier.fillMaxWidth()) {
        items.forEachIndexed { i, (label, kind) ->
            if (i > 0) InsetDivider(16.dp)
            Pressable(
                onClick = { onPick(kind) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(label, style = WispType.bodyStrong.copy(color = c.accent), modifier = Modifier.weight(1f))
                    Chevron()
                }
            }
        }
    }
}

/** Current config row merged with subscription status and a single refresh button. */
@Composable
private fun ConfigRow(
    summary: ProfileSummary?,
    config: WispConfig,
    update: UpdateUi?,
    onOpenProfiles: () -> Unit,
    onRefresh: () -> Unit,
    onRetryResources: () -> Unit,
) {
    val c = LocalWispColors.current
    val isSubscription = !summary?.sourceUrl.isNullOrBlank()
    val busy = update?.busy == true
    val failed = update?.ok == false
    val pending = summary?.pendingUpdate != null
    val hasResourceIssue = summary != null && summary.activeResourceWarnings().isNotEmpty()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = WispRowMinHeight)
            .rowPressFeedback(onOpenProfiles)
            .padding(start = 16.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowSymbol(WispIcons.FolderOutline, tint = c.mid)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                summary?.name ?: config.name,
                style = WispType.bodyStrong,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            val (line, color) = when {
                failed -> (update?.failureText ?: "更新失败，已保留当前配置") to c.warn
                busy -> "正在更新…" to c.mid
                pending -> "后台更新待应用" to c.accent
                hasResourceIssue -> "部分资源需要处理" to c.warn
                else -> configSubline(summary, isSubscription) to c.mid
            }
            Text(line, style = WispType.caption, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        when {
            isSubscription && busy -> Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                SmallSpinner(color = c.accent, size = 16.dp)
            }
            isSubscription && failed -> IconTool(WispIcons.Refresh, "重试更新", onRefresh)
            isSubscription -> IconTool(WispIcons.Refresh, "更新订阅", onRefresh)
            hasResourceIssue -> IconTool(WispIcons.Refresh, "重试资源", onRetryResources)
            else -> Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) { Chevron() }
        }
    }
}

private fun configSubline(summary: ProfileSummary?, isSubscription: Boolean): String {
    if (summary == null) return ""
    val parts = mutableListOf<String>()
    val userinfo = summary.userinfo
    if (isSubscription && userinfo != null) {
        if (userinfo.hasExpire && userinfo.expireEpochSec!! <= System.currentTimeMillis() / 1000L) {
            parts += "订阅已到期"
        } else if (userinfo.hasQuota && userinfo.exhausted) {
            parts += "流量已用尽"
        } else if (userinfo.hasQuota) {
            userinfo.remainingBytes?.let { parts += "剩余 ${formatTrafficAmount(it)}" }
        }
    }
    val whenText = relativeTime(summary.lastSuccessAt ?: summary.updatedAt)
    if (parts.isEmpty()) return if (isSubscription) "更新于 $whenText" else "本地配置 · $whenText"
    return "${parts.first()} · $whenText"
}

@Composable
private fun ErrorPanel(
    title: String,
    hint: String,
    detail: String,
    onDiagnose: () -> Unit,
    dismiss: () -> Unit,
) {
    val c = LocalWispColors.current
    var expanded by remember(title, detail) { mutableStateOf(false) }
    Panel(padding = PaddingValues(0.dp)) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(tone = StatusTone.WARN, size = 7.dp)
                Spacer(Modifier.width(9.dp))
                Text(title, style = WispType.bodyStrong, color = c.warn, modifier = Modifier.weight(1f))
                RowAction("排查原因", onDiagnose)
                CloseButton(dismiss)
            }
            if (hint.isNotBlank() && hint != title) {
                Text(hint, style = WispType.label, color = c.mid, modifier = Modifier.padding(end = 8.dp))
            }
            if (detail.isNotBlank()) {
                RowAction(if (expanded) "收起详情" else "查看详情", { expanded = !expanded }, color = c.mid)
            }
            if (expanded && detail.isNotBlank()) {
                Text(detail, style = WispType.caption, color = c.mid, modifier = Modifier.padding(end = 8.dp))
            }
        }
    }
}
