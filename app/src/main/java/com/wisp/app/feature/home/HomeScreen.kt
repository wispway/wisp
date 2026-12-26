package com.wisp.app.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppSettings
import com.wisp.app.data.DefaultProxyResolver
import com.wisp.app.data.ProfileSummary
import com.wisp.app.feature.proxy.PolicyDirtyPanel
import com.wisp.app.feature.settings.QuickDiagnosisSheet
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.ConnectionHealth
import com.wisp.app.service.PauseDurations
import com.wisp.app.service.RunState
import com.wisp.app.service.connectionHealth
import com.wisp.app.service.label
import com.wisp.app.ui.ActivityCard
import com.wisp.app.ui.GlassStatusCapsule
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowSymbol
import com.wisp.app.ui.RoutingSheet
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.StatusDot
import com.wisp.app.ui.StatusPill
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispType
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.WispConfig
import kotlinx.coroutines.delay

/**
 * Surge 6-inspired modular Bento Home Dashboard (v1.2.0, slimmed in v1.8.0):
 * - Stopped: signature Slide/Tap-to-Start card + Last Session summary + 2-column Bento pair + quick controls.
 * - Running: start card folds into top-right Liquid Glass status capsule, revealing the
 *   bidirectional vertical-bar Activity card + 2-column Bento telemetry pair + compact controls.
 */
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
    val rawUsage by graph.usageStore.state.collectAsStateWithLifecycle()
    val usage = remember(rawUsage) { graph.usageStore.snapshot() }
    val nodePrefs by graph.nodePrefs.state.collectAsStateWithLifecycle()
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val policyDataState by graph.policyDataUpdater.state.collectAsStateWithLifecycle()
    val nextPreview by graph.controller.nextLaunchPreview.collectAsStateWithLifecycle()
    val serviceCatalog = remember(policyDataState.version, policyDataState.servicesCount) {
        com.wisp.core.policy.BundledServiceCatalog.data
    }
    val pinnedServices = remember(policyState.servicePolicies, policyState.profileServices, config?.id, serviceCatalog) {
        policyState.servicePoliciesFor(config?.id.orEmpty()).values
            .filter { it.pinnedOnHome }
            .mapNotNull { sp -> serviceCatalog.byId(sp.serviceId)?.let { def -> def to sp } }
            .take(2)
    }
    val favCount = remember(nodePrefs) {
        nodePrefs.profiles.values.sumOf { map -> map.values.count { it.favorite } }
    }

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
        busy -> "连接中"
        live && health == ConnectionHealth.WAITING_NETWORK -> "无网络"
        live && health == ConnectionHealth.RECOVERING -> "恢复中"
        live && health == ConnectionHealth.CHECKING -> "确认中"
        live && health == ConnectionHealth.UNCONFIRMED -> "待确认"
        live && health == ConnectionHealth.RECOVERY_FAILED -> "恢复未完成"
        live -> "运行中"
        direct -> "直连"
        else -> "未连接"
    }
    val statusTone = when {
        paused -> StatusTone.WARN
        busy -> StatusTone.ACCENT
        live && health == ConnectionHealth.HEALTHY -> StatusTone.SUCCESS
        live && health == ConnectionHealth.CHECKING -> StatusTone.ACCENT
        live -> StatusTone.WARN
        else -> StatusTone.NEUTRAL
    }
    val showTopCapsule = config != null && (live || busy || paused)

    WispPage(
        title = "Wisp",
        backgroundTint = true,
        actions = if (showTopCapsule) {
            {
                GlassStatusCapsule(
                    text = status,
                    tone = statusTone,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        graph.controller.toggleConnection()
                    },
                )
            }
        } else null,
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
                    Text("导入订阅、节点链接或本地配置文件即可启动", style = WispType.label, color = c.mid)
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
                    controller = ctl,
                    onSwitchNode = {
                        if (view.canQuickPick || view.singleNodeId != null) onPickDefault()
                        else onOpenProxy(view.complex)
                    },
                    onRefreshSubscription = {
                        summary?.let { graph.controller.updateProfileFromUi(it.id) }
                    },
                    onOpenProfiles = onOpenProfiles,
                )
            })
        }

        // ---- 1. Stopped / Paused Hero vs Live Telemetry
        if (!live && !busy) {
            if (paused) {
                val untilMs = state.pausedUntilMs ?: now
                val remaining = PauseDurations.formatRemaining((untilMs - now).coerceAtLeast(0L))
                Panel(padding = PaddingValues(0.dp)) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StatusDot(tone = StatusTone.WARN, size = 8.dp)
                            Spacer(Modifier.width(9.dp))
                            Text("代理已临时暂停", style = WispType.heroTitle, color = c.ink, modifier = Modifier.weight(1f))
                            StatusPill(text = remaining, tone = StatusTone.WARN)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text("倒计时结束后将自动恢复当前配置连接", style = WispType.label, color = c.mid)
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(c.focus)
                                    .rowPressFeedback(onClick = { graph.controller.resumeFromPause() }),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("立即恢复", style = WispType.label.copy(fontWeight = FontWeight.SemiBold), color = c.accent)
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(c.tile)
                                    .rowPressFeedback(onClick = { graph.controller.cancelPause() }),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("取消暂停", style = WispType.label.copy(fontWeight = FontWeight.Medium), color = c.ink)
                            }
                        }
                    }
                }
            } else {
                val launchSubtitle = nextPreview?.takeIf { it.profileId == config.id }?.heroSubtitle
                    ?: "${summary?.name ?: config.name}  ${if (direct) "直连模式" else view.label}"
                SlideToStartCard(
                    subtitle = launchSubtitle,
                    onStart = { graph.controller.requestConnect() },
                )
            }

            usage.lastSession?.takeIf { it.isValid }?.let { last ->
                Spacer(Modifier.height(12.dp))
                LastSessionCard(last)
            }
        } else {
            if (live && health != ConnectionHealth.HEALTHY && health != ConnectionHealth.CHECKING) {
                val issueText = when (health) {
                    ConnectionHealth.WAITING_NETWORK -> state.recovery.statusText ?: "等待网络恢复"
                    ConnectionHealth.RECOVERING -> "正在恢复连接"
                    ConnectionHealth.UNCONFIRMED -> "未能确认代理连接"
                    ConnectionHealth.RECOVERY_FAILED -> "连接恢复未完成"
                    else -> ""
                }
                Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusDot(tone = StatusTone.WARN, size = 7.dp)
                        Spacer(Modifier.width(9.dp))
                        Text(issueText, style = WispType.label.copy(fontWeight = FontWeight.Medium), color = c.warn, modifier = Modifier.weight(1f))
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
            }

            if (busy && !live) {
                Panel(padding = PaddingValues(0.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SmallSpinner(size = 18.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("正在建立连接", style = WispType.bodyStrong, color = c.ink)
                            Spacer(Modifier.height(2.dp))
                            Text("${summary?.name ?: config.name}  ${view.label}", style = WispType.caption, color = c.mid)
                        }
                    }
                }
            } else {
                ActivityCard(
                    traffic = traffic,
                    elapsedMs = state.startedAtMs?.let { (now - it).coerceAtLeast(0) } ?: 0L,
                    connections = connTotal,
                    latency = selectedNode?.let { connectivity.stateFor(config.id, it) },
                    showStrip = true,
                    onOpenConnections = onOpenConnections,
                    canTestLatency = !connectivity.running,
                    onTestLatency = nodeId?.let { id -> { graph.connectivityTester.testNode(config.id, id) } },
                )
            }
        }

        // ---- Contextual Notices
        state.missingNodeNotice?.takeIf { it.profileId == config.id }?.let { notice ->
            Spacer(Modifier.height(12.dp))
            MissingNodePanel(
                notice = notice,
                onPick = {
                    graph.controller.dismissMissingNodeNotice()
                    if (notice.groupId != config.defaultProxy) onOpenProxy(true)
                    else if (view.canQuickPick || view.singleNodeId != null) onPickDefault() else onOpenProxy(view.complex)
                },
                onDismiss = { graph.controller.dismissMissingNodeNotice() },
            )
        }
        state.activeSceneNotice?.let { msg ->
            Spacer(Modifier.height(12.dp))
            Panel(padding = PaddingValues(0.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot(tone = StatusTone.WARN, size = 7.dp)
                    Spacer(Modifier.width(9.dp))
                    Text(msg, style = WispType.caption, color = c.warn, modifier = Modifier.weight(1f), maxLines = 2)
                    RowAction("知道了", color = c.mid, onClick = { graph.controller.dismissSceneNotice() })
                }
            }
        }
        state.missingAttachedNotice?.let { msg ->
            Spacer(Modifier.height(12.dp))
            Panel(padding = PaddingValues(0.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot(tone = StatusTone.WARN, size = 7.dp)
                    Spacer(Modifier.width(9.dp))
                    Text(msg, style = WispType.caption, color = c.warn, modifier = Modifier.weight(1f), maxLines = 2)
                    RowAction("知道了", color = c.mid, onClick = { graph.controller.dismissMissingAttachedNotice() })
                }
            }
        }
        if (live && (state.policyDirty || state.nodeDirty)) {
            Spacer(Modifier.height(12.dp))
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
                        if (isNotEmpty()) append("  ")
                        append(err.detail)
                    }
                },
                onDiagnose = if (live) ::openQuickDiagnosis else null,
                dismiss = { graph.controller.dismissError() },
            )
        }

        // ---- 2. Surge 6 2-Column Bento Telemetry & Control Pair
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val previewMatch = nextPreview?.takeIf { !live && it.profileId == config.id }
            val routeSub = when {
                live && state.activeSceneName != null && state.activeSceneOverridden -> "${state.activeSceneName}  已覆盖"
                live && state.activeSceneName != null -> "场景  ${state.activeSceneName}"
                live -> state.recovery.networkLabel ?: "已连接网络"
                previewMatch?.sceneName != null -> "场景  ${previewMatch.sceneName}"
                else -> summary?.name ?: config.name
            }
            val bentoMode = when {
                live -> state.activeMode ?: state.mode
                previewMatch?.sceneName != null -> previewMatch.mode
                else -> state.mode
            }
            OutboundBentoCard(
                modeLabel = "${bentoMode.label()}模式",
                networkLabel = routeSub,
                active = live,
                onClick = {
                    sheets.open(SheetSpec("home-route") { ctl -> RoutingSheet(graph, config.id, ctl) })
                },
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            TodayUsageBentoCard(
                today = usage.day,
                onClick = onOpenConnections,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
        }

        // ---- 3. Compact Control Card
        Spacer(Modifier.height(12.dp))
        Panel(padding = PaddingValues(0.dp)) {
            WispRow(
                title = "默认代理",
                subtitle = if (favCount > 0) "已收藏 $favCount 个常用节点" else null,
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
            if (!live) {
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

        if (pinnedServices.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Panel(padding = PaddingValues(0.dp)) {
                val attachedRefs = policyState.policyFor(config.id).attachedNodes
                pinnedServices.forEachIndexed { idx, (def, sp) ->
                    if (idx > 0) InsetDivider(start = 52.dp)
                    val targetLbl = if (sp.isActive) {
                        com.wisp.app.feature.proxy.policyTargetLabel(
                            config, sp.target, attachedRefs, policyState.customGroups, policyState.proxyChains,
                        )
                    } else "跟随规则"
                    WispRow(
                        title = def.name,
                        value = targetLbl,
                        valueColor = if (sp.isActive) c.accent else c.mid,
                        leading = { RowSymbol(WispIcons.Route, tint = c.accent) },
                        onClick = {
                            sheets.open(SheetSpec("home-service-${def.id}") { ctl ->
                                com.wisp.app.feature.proxy.ServiceDetailSheet(
                                    graph = graph,
                                    profileId = config.id,
                                    config = config,
                                    def = def,
                                    controller = ctl,
                                )
                            })
                        },
                    )
                }
            }
        }
    }
}
