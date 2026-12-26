package com.wisp.app.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppSettings
import com.wisp.app.data.DefaultProxyResolver
import com.wisp.app.data.ProfileSummary
import com.wisp.app.data.SpeedState
import com.wisp.app.feature.profiles.ImportKind
import com.wisp.app.feature.proxy.PolicyDirtyPanel
import com.wisp.app.feature.settings.QuickDiagnosisSheet
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.ConnectionHealth
import com.wisp.app.service.PauseDurations
import com.wisp.app.service.RunState
import com.wisp.app.service.connectionHealth
import com.wisp.app.ui.ActivityCard
import com.wisp.app.ui.AtmosphereState
import com.wisp.app.ui.Chevron
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.RoutingSheet
import com.wisp.app.ui.SchemeSheet
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.StatusDot
import com.wisp.app.ui.StatusPill
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispLatencyBadge
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.WispTopIconButton
import com.wisp.app.ui.WispTopProfilePill
import com.wisp.app.ui.WispType
import com.wisp.app.ui.formatTrafficAmount
import com.wisp.app.ui.relativeTime
import com.wisp.app.ui.rowPressFeedback
import com.wisp.app.service.formatBytes
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.Scheme
import kotlinx.coroutines.delay

/**
 * Wisp 2.0 Dashboard (`概览`):
 * - Living ambient atmosphere canvas that shifts calmly by connection state.
 * - Top bar: Surge-style Profile Switcher Pill (left) + Pause & Settings Gear (right).
 * - Direct 1-tap Start/Stop morphing FAB anchored in thumb reach.
 * - Direct 1-tap Outbound Mode switcher (`规则 / 全局 / 直连`) + customizable 2-column Bento grid.
 */
@Composable
fun HomeScreen(
    graph: AppGraph,
    state: RunState,
    config: WispConfig?,
    summary: ProfileSummary?,
    settings: AppSettings,
    sheets: SheetController,
    onOpenProfiles: (ImportKind?) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenConnections: (section: Int) -> Unit,
    onOpenProxy: (showGroups: Boolean) -> Unit,
    onPickDefault: () -> Unit,
    onImport: (HomeImport) -> Unit,
) {
    val c = LocalWispColors.current
    val connectivity by graph.connectivityTester.ui.collectAsStateWithLifecycle()
    val traffic by graph.controller.traffic.collectAsStateWithLifecycle()
    val connTotal by graph.connections.total.collectAsStateWithLifecycle()
    val rawUsage by graph.usageStore.state.collectAsStateWithLifecycle()
    val usage = remember(rawUsage) { graph.usageStore.snapshot() }
    val nodePrefs by graph.nodePrefs.state.collectAsStateWithLifecycle()
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val policyDataState by graph.policyDataUpdater.state.collectAsStateWithLifecycle()
    val nextPreview by graph.controller.nextLaunchPreview.collectAsStateWithLifecycle()
    val hiddenCards = settings.hiddenDashboardCards

    val serviceCatalog = remember(policyDataState.version, policyDataState.servicesCount) {
        com.wisp.core.policy.BundledServiceCatalog.data
    }
    val pinnedServices = remember(policyState.servicePolicies, policyState.profileServices, config?.id, serviceCatalog) {
        policyState.servicePoliciesFor(config?.id.orEmpty()).values
            .filter { it.pinnedOnHome }
            .mapNotNull { sp -> serviceCatalog.byId(sp.serviceId)?.let { def -> def to sp } }
            .take(4)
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
    val statusTone = when {
        paused -> StatusTone.WARN
        busy -> StatusTone.ACCENT
        live && health == ConnectionHealth.HEALTHY -> StatusTone.SUCCESS
        live && health == ConnectionHealth.CHECKING -> StatusTone.ACCENT
        live -> StatusTone.WARN
        else -> StatusTone.NEUTRAL
    }
    val atmosphere = when {
        paused || (live && health != ConnectionHealth.HEALTHY && health != ConnectionHealth.CHECKING) -> AtmosphereState.WARN
        live -> AtmosphereState.LIVE
        busy -> AtmosphereState.CONNECTING
        else -> AtmosphereState.IDLE
    }

    fun openQuickProfiles() {
        sheets.open(SheetSpec("quick-profiles") { ctl ->
            QuickProfileSheet(
                graph = graph,
                controller = ctl,
                onManageProfiles = onOpenProfiles,
            )
        })
    }

    Box(Modifier.fillMaxSize()) {
        WispPage(
            title = "",
            atmosphere = atmosphere,
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            // ---- Top Command Bar: Profile Switcher Pill (left) + Pause & Settings Gear (right)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .padding(top = 10.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (config != null) {
                    WispTopProfilePill(
                        name = summary?.name ?: config.name,
                        statusTone = statusTone,
                        onClick = ::openQuickProfiles,
                    )
                } else {
                    Text("Wisp", style = WispType.title, color = c.ink)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (config != null && live) {
                        WispTopIconButton(
                            icon = WispIcons.Pause,
                            contentDescription = "临时暂停",
                            onClick = {
                                sheets.open(SheetSpec("quick-pause") { ctl ->
                                    QuickPauseSheet(graph, ctl)
                                })
                            },
                            tint = c.mid,
                        )
                    }
                    WispTopIconButton(
                        icon = WispIcons.Gear,
                        contentDescription = "设置",
                        onClick = onOpenSettings,
                        tint = c.ink,
                    )
                }
            }

            // ---- Empty State (no profiles yet)
            if (config == null) {
                Panel(padding = PaddingValues(0.dp)) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 20.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StatusDot(tone = StatusTone.ACCENT, size = 8.dp)
                            Spacer(Modifier.width(9.dp))
                            Text("开始使用 Wisp", style = WispType.heroTitle, color = c.ink)
                        }
                        Spacer(Modifier.height(6.dp))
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
            val selectedSpeed = selectedNode?.let { connectivity.stateFor(config.id, it) }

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
                        onOpenProfiles = { onOpenProfiles(null) },
                    )
                })
            }

            // ---- 1. Hero Card: Live Activity Telemetry / Paused / Connecting / Ready Overview
            if (live) {
                if (health != ConnectionHealth.HEALTHY && health != ConnectionHealth.CHECKING) {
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
                ActivityCard(
                    traffic = traffic,
                    elapsedMs = state.startedAtMs?.let { (now - it).coerceAtLeast(0) } ?: 0L,
                    connections = connTotal,
                    latency = selectedSpeed,
                    showStrip = true,
                    onOpenConnections = { onOpenConnections(0) },
                    canTestLatency = !connectivity.running,
                    onTestLatency = nodeId?.let { id -> { graph.connectivityTester.testNode(config.id, id) } },
                )
            } else if (busy) {
                Panel(padding = PaddingValues(0.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SmallSpinner(size = 20.dp)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text("正在建立连接", style = WispType.heroTitle.copy(fontSize = 17.sp), color = c.ink)
                            Spacer(Modifier.height(3.dp))
                            Text("${summary?.name ?: config.name}  ${view.label}", style = WispType.caption, color = c.mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        RowAction("取消", color = c.mid, onClick = { graph.controller.disconnect() })
                    }
                }
            } else if (paused) {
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
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 42.dp)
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
                                    .heightIn(min = 42.dp)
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
                // Unified Standby Network Activity Card (matches live ActivityCard visual language, zero duplicate play button)
                val preview = nextPreview?.takeIf { it.profileId == config.id }
                val standbyBadge = when {
                    preview?.sceneName != null -> "场景 · ${preview.sceneName}"
                    direct -> "直连模式"
                    else -> Scheme.label(preview?.scheme ?: summary?.scheme)
                }
                val lastSession = usage.lastSession?.takeIf { it.isValid && AppSettings.CARD_LAST_SESSION !in hiddenCards }
                StandbyActivityCard(
                    statusLabel = if (direct) "当前直连" else "未连接",
                    badgeText = standbyBadge,
                    nodeCount = config.nodes.size,
                    lastSession = lastSession,
                    onOpenStats = { onOpenConnections(1) },
                )
            }

            // ---- Contextual Notices
            state.missingNodeNotice?.takeIf { it.profileId == config.id }?.let { notice ->
                Spacer(Modifier.height(10.dp))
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
                Spacer(Modifier.height(10.dp))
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
                Spacer(Modifier.height(10.dp))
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
                Spacer(Modifier.height(10.dp))
                PolicyDirtyPanel(graph)
            }
            state.error?.let { err ->
                Spacer(Modifier.height(10.dp))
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

            // ---- 2. FlClash-style Direct 1-Tap Outbound Mode Card
            Spacer(Modifier.height(12.dp))
            val previewMatch = nextPreview?.takeIf { !live && it.profileId == config.id }
            val activeMode = when {
                live -> state.activeMode ?: state.mode
                previewMatch?.sceneName != null -> previewMatch.mode
                else -> state.mode
            }
            val currentScheme = Scheme.normalize(
                (if (live) state.appliedPolicy?.scheme ?: state.activeScheme else previewMatch?.scheme)
                    ?: summary?.scheme,
            )
            val modeContextBadge = when {
                live && state.activeSceneName != null -> "场景 · ${state.activeSceneName}"
                previewMatch?.sceneName != null -> "场景 · ${previewMatch.sceneName}"
                activeMode == ProxyMode.RULE -> Scheme.label(currentScheme)
                activeMode == ProxyMode.GLOBAL -> "全局接管"
                else -> "系统直连"
            }
            Panel(padding = PaddingValues(0.dp)) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "出站模式",
                            style = WispType.caption.copy(fontWeight = FontWeight.SemiBold),
                            color = c.mid,
                            modifier = Modifier.weight(1f),
                        )
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(c.focus)
                                .rowPressFeedback(onClick = {
                                    if (activeMode == ProxyMode.RULE && state.activeSceneName == null) {
                                        sheets.open(SheetSpec("home-scheme") { ctl ->
                                            SchemeSheet(
                                                current = currentScheme,
                                                reload = live,
                                                onSelect = { chosen ->
                                                    ctl.close()
                                                    graph.controller.setScheme(config.id, chosen)
                                                },
                                                controller = ctl,
                                            )
                                        })
                                    } else {
                                        sheets.open(SheetSpec("home-route") { ctl -> RoutingSheet(graph, config.id, ctl) })
                                    }
                                })
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                modeContextBadge,
                                style = WispType.badge,
                                color = c.accent,
                                maxLines = 1,
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    val modeOptions = listOf(ProxyMode.RULE, ProxyMode.GLOBAL, ProxyMode.DIRECT)
                    WispSegment(
                        options = listOf("规则", "全局", "直连"),
                        selectedIndex = modeOptions.indexOf(activeMode).coerceAtLeast(0),
                        onSelect = { idx ->
                            val target = modeOptions[idx]
                            if (target != state.mode) graph.controller.setMode(target)
                        },
                    )
                }
            }

            // ---- 3. Modular 2-Column Bento Telemetry & Control Grid
            val showUsage = AppSettings.CARD_USAGE !in hiddenCards
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DefaultProxyBentoCard(
                    label = view.label,
                    subtitle = if (favCount > 0) "已收藏 $favCount 个" else (if (view.isAuto) "自动优选" else "当前默认出口"),
                    speedState = selectedSpeed,
                    onClick = {
                        if (view.canQuickPick || view.singleNodeId != null) onPickDefault() else onOpenProxy(view.complex)
                    },
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
                if (showUsage) {
                    TodayUsageBentoCard(
                        today = usage.day,
                        onClick = { onOpenConnections(1) },
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
            }

            val showConnCard = AppSettings.CARD_CONNECTIVITY !in hiddenCards
            val showProfileCard = AppSettings.CARD_PROFILE !in hiddenCards
            if (showConnCard || showProfileCard) {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (showConnCard) {
                        ConnectivityBentoCard(
                            connectivity = connectivity,
                            latencyVisible = live && nodeId != null,
                            onTestAll = { graph.connectivityTester.testAll() },
                            onOpenDetails = {
                                sheets.open(SheetSpec("home-connectivity", scrollsOwnContent = true) { ctl ->
                                    ConnectivityDetailSheet(graph, ctl)
                                })
                            },
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                    if (showProfileCard) {
                        ProfileStatusBentoCard(
                            summary = summary,
                            config = config,
                            update = summary?.let { state.updates[it.id] },
                            onClick = ::openQuickProfiles,
                            onRefresh = { summary?.let { graph.controller.updateProfileFromUi(it.id) } },
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                }
            }

            // ---- 4. Pinned Services Mini-Grid (up to 4 services)
            if (AppSettings.CARD_PINNED_SERVICES !in hiddenCards && pinnedServices.isNotEmpty()) {
                GroupTitle("快捷服务", top = 14.dp, bottom = 6.dp)
                val attachedRefs = policyState.policyFor(config.id).attachedNodes
                val rows = pinnedServices.chunked(2)
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    rows.forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            pair.forEach { (def, sp) ->
                                val targetLbl = if (sp.isActive) {
                                    com.wisp.app.feature.proxy.policyTargetLabel(
                                        config, sp.target, attachedRefs, policyState.customGroups, policyState.proxyChains,
                                    )
                                } else "跟随规则"
                                Panel(
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                    padding = PaddingValues(0.dp),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .fillMaxHeight()
                                            .rowPressFeedback(onClick = {
                                                sheets.open(SheetSpec("home-service-${def.id}") { ctl ->
                                                    com.wisp.app.feature.proxy.ServiceDetailSheet(
                                                        graph = graph,
                                                        profileId = config.id,
                                                        config = config,
                                                        def = def,
                                                        controller = ctl,
                                                    )
                                                })
                                            })
                                            .padding(horizontal = 14.dp, vertical = 12.dp),
                                        verticalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            def.name,
                                            style = WispType.bodyStrong,
                                            color = c.ink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            targetLbl,
                                            style = WispType.caption.copy(fontWeight = FontWeight.Medium),
                                            color = if (sp.isActive) c.accent else c.mid,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

/**
 * Calm standby counterpart to live [ActivityCard]: preserves identical card geometry & tabular
 * rhythm when disconnected (zero duplicate play trigger, zero layout jump on connect).
 */
@Composable
private fun StandbyActivityCard(
    statusLabel: String,
    badgeText: String,
    nodeCount: Int,
    lastSession: com.wisp.app.data.LastSessionSummary?,
    onOpenStats: () -> Unit,
) {
    val c = LocalWispColors.current
    Panel(padding = PaddingValues(0.dp)) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .rowPressFeedback(onClick = onOpenStats)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusDot(tone = StatusTone.NEUTRAL, size = 7.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    statusLabel,
                    style = WispType.bodyStrong.copy(fontWeight = FontWeight.SemiBold),
                    color = c.ink,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    badgeText,
                    style = WispType.caption,
                    color = c.mid,
                    maxLines = 1,
                )
                Spacer(Modifier.width(4.dp))
                Chevron()
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(top = 2.dp, bottom = 12.dp),
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    StandbyRateColumn(label = "↓ 下载", labelColor = c.accent.copy(alpha = 0.72f), modifier = Modifier.weight(1f))
                    StandbyRateColumn(label = "↑ 上传", labelColor = c.uploadLabel.copy(alpha = 0.72f), modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(12.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .clip(CircleShape)
                        .background(c.track),
                )
            }
            RowDivider(indent = 16.dp)
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (lastSession != null) {
                    StandbyMetricCell(
                        label = "上次时长",
                        value = formatCompactDuration(lastSession.durationMs),
                        modifier = Modifier.weight(1.1f),
                    )
                    StandbyMetricCell(
                        label = "上次流量",
                        value = formatBytes(lastSession.totalBytes),
                        modifier = Modifier.weight(1.1f),
                    )
                    StandbyMetricCell(
                        label = "结束时间",
                        value = relativeTime(java.time.Instant.ofEpochMilli(lastSession.endedAtMs).toString()),
                        modifier = Modifier.weight(0.95f),
                    )
                } else {
                    StandbyMetricCell(
                        label = "可用节点",
                        value = "$nodeCount 个",
                        modifier = Modifier.weight(1f),
                    )
                    StandbyMetricCell(
                        label = "当前方案",
                        value = badgeText,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun StandbyRateColumn(label: String, labelColor: Color, modifier: Modifier = Modifier) {
    val c = LocalWispColors.current
    Column(modifier) {
        Text(label, style = WispType.caption.copy(fontWeight = FontWeight.Medium), color = labelColor)
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text("0.0", style = WispType.rate, color = c.quiet)
            Spacer(Modifier.width(4.dp))
            Text("KB/S", style = WispType.unit, color = c.quiet, modifier = Modifier.padding(bottom = 4.dp))
        }
    }
}

@Composable
private fun StandbyMetricCell(label: String, value: String, modifier: Modifier = Modifier) {
    val c = LocalWispColors.current
    Column(modifier) {
        Text(label, style = WispType.caption.copy(fontSize = 11.5.sp), color = c.mid, maxLines = 1)
        Spacer(Modifier.height(2.dp))
        Text(value, style = WispType.stat.copy(fontSize = 14.5.sp), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun DefaultProxyBentoCard(
    label: String,
    subtitle: String,
    speedState: SpeedState?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    Panel(modifier = modifier, padding = PaddingValues(0.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .rowPressFeedback(onClick = onClick)
                .padding(horizontal = 15.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("默认代理", style = WispType.caption.copy(fontWeight = FontWeight.Medium), color = c.mid, modifier = Modifier.weight(1f))
                when (speedState) {
                    is SpeedState.Success -> WispLatencyBadge(delayMs = speedState.delayMs)
                    is SpeedState.Failed -> WispLatencyBadge(delayMs = null, down = true)
                    is SpeedState.Testing -> WispLatencyBadge(delayMs = null, testing = true)
                    else -> Icon(WispIcons.NodesOutline, contentDescription = null, tint = c.accent, modifier = Modifier.size(16.dp))
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                label,
                style = WispType.heroTitle.copy(fontSize = 17.sp),
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(5.dp))
            Text(
                subtitle,
                style = WispType.caption,
                color = c.mid,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ConnectivityBentoCard(
    connectivity: com.wisp.app.data.ConnectivityUiState,
    latencyVisible: Boolean,
    onTestAll: () -> Unit,
    onOpenDetails: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    val display = com.wisp.app.ui.connectivityRowDisplay(connectivity, latencyVisible)
    val addressFailed = connectivity.addresses.values.any { it is com.wisp.app.data.AddressCheckState.Failed }
    val hasResult = display.text != null
    Panel(modifier = modifier, padding = PaddingValues(0.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .rowPressFeedback(onClick = {
                    if (display.running || hasResult) onOpenDetails() else onTestAll()
                })
                .padding(horizontal = 15.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("连通性测试", style = WispType.caption.copy(fontWeight = FontWeight.Medium), color = c.mid, modifier = Modifier.weight(1f))
                if (display.running) {
                    SmallSpinner(size = 14.dp, color = c.accent)
                } else {
                    Icon(WispIcons.Gauge, contentDescription = null, tint = c.accent, modifier = Modifier.size(16.dp))
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = display.text ?: "一键测试",
                style = WispType.heroTitle.copy(fontSize = 17.sp),
                color = when {
                    display.running -> c.accent
                    addressFailed || connectivity.probeError != null || display.text == "未测得" -> c.warn
                    else -> c.ink
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(5.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = when {
                        display.running -> "点击查看进度"
                        hasResult -> "查看明细"
                        else -> "测试全部节点"
                    },
                    style = WispType.caption,
                    color = c.mid,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                if (hasResult && !display.running) {
                    Text(
                        text = "重测",
                        style = WispType.badge,
                        color = c.accent,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(c.focus)
                            .rowPressFeedback(onClick = onTestAll)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ProfileStatusBentoCard(
    summary: ProfileSummary?,
    config: WispConfig,
    update: com.wisp.app.service.UpdateUi?,
    onClick: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    val isSub = !summary?.sourceUrl.isNullOrBlank()
    val busy = update?.busy == true
    val failed = update?.ok == false
    val info = summary?.userinfo
    val quotaFraction = if (isSub && info?.hasQuota == true && info.total != null && info.total > 0L && info.remainingBytes != null) {
        (info.remainingBytes!!.toDouble() / info.total.toDouble()).coerceIn(0.0, 1.0).toFloat()
    } else null

    val headline = when {
        busy -> "正在更新"
        failed -> "更新失败"
        isSub && info?.hasExpire == true && info.expireEpochSec!! <= System.currentTimeMillis() / 1000L -> "已到期"
        isSub && info?.hasQuota == true && info.exhausted -> "流量已尽"
        isSub && info?.hasQuota == true && info.remainingBytes != null -> formatTrafficAmount(info.remainingBytes!!)
        else -> "${config.nodes.size} 节点"
    }
    val sub = when {
        summary?.pendingUpdate != null -> "更新待应用"
        isSub -> relativeTime(summary?.lastSuccessAt ?: summary?.updatedAt)
        else -> "本地配置"
    }

    Panel(modifier = modifier, padding = PaddingValues(0.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .rowPressFeedback(onClick = onClick)
                .padding(horizontal = 15.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (isSub && info?.hasQuota == true) "订阅余量" else "当前配置",
                    style = WispType.caption.copy(fontWeight = FontWeight.Medium),
                    color = c.mid,
                    modifier = Modifier.weight(1f),
                )
                if (isSub) {
                    if (busy) {
                        SmallSpinner(size = 14.dp, color = c.accent)
                    } else {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .rowPressFeedback(onClick = onRefresh),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(WispIcons.Refresh, contentDescription = "更新订阅", tint = if (failed) c.warn else c.accent, modifier = Modifier.size(15.dp))
                        }
                    }
                } else {
                    Chevron()
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                headline,
                style = WispType.heroTitle.copy(fontSize = 17.sp),
                color = if (failed || headline == "已到期" || headline == "流量已尽") c.warn else c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            if (quotaFraction != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(c.track),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(quotaFraction)
                            .fillMaxHeight()
                            .background(if (quotaFraction < 0.12f) c.warn else c.accent),
                    )
                }
            } else {
                Text(sub, style = WispType.caption, color = c.mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
