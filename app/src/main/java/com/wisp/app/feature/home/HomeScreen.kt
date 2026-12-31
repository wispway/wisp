package com.wisp.app.feature.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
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
import com.wisp.app.ui.AtmosphereState
import com.wisp.app.ui.Chevron
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.LocalWispAnimationsEnabled
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RoutingSheet
import com.wisp.app.ui.SchemeSheet
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.StatusDot
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispLatencyBadge
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispTopIconButton
import com.wisp.app.ui.WispType
import com.wisp.app.ui.formatTrafficAmount
import com.wisp.app.ui.relativeTime
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.Scheme
import kotlinx.coroutines.delay
import kotlin.math.ceil

/**
 * Wisp 2.1 Dashboard (`概览`):
 * - Airy header (`概览` + Pause & Settings gear; zero duplicate profile pill).
 * - Sculpted Wisp Hero Status Card with original concentric arc halo & single morphing Start/Stop button.
 * - Dual-sparkline Network Speed card + tactile 3-pill Outbound Mode card + Bento telemetry grid.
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
    val anims = LocalWispAnimationsEnabled.current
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
    val heroEgress by graph.heroEgress.state.collectAsStateWithLifecycle()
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

    val direct = (if (state.phase == ConnPhase.CONNECTED) state.activeMode ?: state.mode else state.mode) == ProxyMode.DIRECT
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

    val showHeroEgress = AppSettings.CARD_HERO_EGRESS !in hiddenCards
    val activeProxyForEgress = remember(live, direct, state.runningProfileId, state.groups, config) {
        if (live && !direct) graph.controller.activeProxyForDiagnostics() else null
    }
    val egressKey = remember(live, direct, state.runningProfileId, state.startedAtMs, activeProxyForEgress?.nodeId) {
        if (live && !direct && activeProxyForEgress != null) {
            "${state.runningProfileId}|${state.startedAtMs}|${activeProxyForEgress.nodeId}"
        } else null
    }
    LaunchedEffect(egressKey, showHeroEgress) {
        if (egressKey == null) {
            graph.heroEgress.clear()
        } else if (showHeroEgress && activeProxyForEgress != null) {
            graph.heroEgress.ensureLoaded(egressKey, activeProxyForEgress.nodeId)
        }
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

    fun openDashboardLayout() {
        sheets.open(SheetSpec("dashboard-layout-editor") { ctl ->
            DashboardLayoutSheet(graph = graph, settings = settings, controller = ctl)
        })
    }

    fun openDashboardLayoutFromLongPress() {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        openDashboardLayout()
    }

    fun openQuickPause() {
        sheets.open(SheetSpec("quick-pause") { ctl ->
            QuickPauseSheet(graph, ctl)
        })
    }

    Box(Modifier.fillMaxSize()) {
        WispPage(
            title = "",
            atmosphere = atmosphere,
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            val s = com.wisp.app.ui.LocalAppStrings.current
            // ---- Airy Top Header: Clean Title (left) + Dashboard Layout, Expert Core & Settings Gear (right)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .padding(top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (config != null) s.navOverview else "Wisp",
                    style = WispType.title,
                    color = c.ink,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (config != null) {
                        WispTopIconButton(
                            icon = WispIcons.GridView,
                            contentDescription = s.tr("编排首页卡片", "Customize dashboard"),
                            onClick = ::openDashboardLayout,
                            tint = c.mid,
                        )
                    }
                    com.wisp.app.ui.WispExpertToggleButton(
                        active = settings.expertMode,
                        onClick = {
                            val next = !settings.expertMode
                            graph.scope.launch { graph.settingsStore.setExpertMode(next) }
                        },
                    )
                    WispTopIconButton(
                        icon = WispIcons.Gear,
                        contentDescription = s.settingsTitle,
                        onClick = onOpenSettings,
                        tint = c.ink,
                    )
                }
            }

            val account by graph.accountStore.state.collectAsStateWithLifecycle()
            val endpoint = if (account.deviceId.isBlank()) null else graph.cloudService.effectiveBaseUrl(account)
            var announcements by remember(endpoint) { mutableStateOf<List<com.wisp.app.service.cloud.CloudAnnouncement>>(emptyList()) }
            LaunchedEffect(endpoint) {
                if (endpoint != null) announcements = graph.cloudService.fetchAnnouncements(endpoint)
            }
            val activeAnnouncement = remember(endpoint, announcements, settings.dismissedAnnouncementKeys) {
                announcements.firstOrNull { it.dismissKey(endpoint.orEmpty()) !in settings.dismissedAnnouncementKeys }
            }
            if (activeAnnouncement != null) {
                val tone = when (activeAnnouncement.level.lowercase()) {
                    "critical", "warn" -> StatusTone.WARN
                    else -> StatusTone.ACCENT
                }
                Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusDot(tone = tone, size = 7.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(activeAnnouncement.title, style = WispType.bodyStrong, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (activeAnnouncement.body.isNotBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(activeAnnouncement.body, style = WispType.caption, color = c.mid, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        RowAction(s.tr("知道了", "Got it"), onClick = {
                            val key = activeAnnouncement.dismissKey(endpoint.orEmpty())
                            graph.scope.launch { runCatching { graph.settingsStore.dismissAnnouncement(key) } }
                        })
                    }
                }
            }

            // ---- Empty State (no profiles yet)
            if (config == null) {
                Panel(padding = PaddingValues(0.dp)) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 20.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StatusDot(tone = StatusTone.ACCENT, size = 8.dp)
                            Spacer(Modifier.width(9.dp))
                            Text(s.tr("开始使用 Wisp", "Get Started with Wisp"), style = WispType.heroTitle, color = c.ink)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(s.tr("导入订阅、节点链接或本地配置文件即可启动", "Import a subscription, share link, or local config to begin"), style = WispType.label, color = c.mid)
                    }
                }
                GroupTitle(s.tr("导入配置", "Import Profile"), top = 16.dp)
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
            val schemeLabel = when {
                live && state.activeSceneName != null -> s.tr("场景 · ${state.activeSceneName}", "Scene · ${state.activeSceneName}")
                previewMatch?.sceneName != null -> s.tr("场景 · ${previewMatch.sceneName}", "Scene · ${previewMatch.sceneName}")
                activeMode == ProxyMode.RULE -> com.wisp.app.ui.AppLang.schemeLabel(currentScheme, s.isEnglish)
                activeMode == ProxyMode.GLOBAL -> s.tr("全局代理", "Global Proxy")
                else -> s.tr("系统直连", "Direct")
            }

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

            // ---- Live health issue banner (silent when healthy)
            if (live && health != ConnectionHealth.HEALTHY && health != ConnectionHealth.CHECKING) {
                val issueText = when (health) {
                    ConnectionHealth.WAITING_NETWORK -> state.recovery.statusText ?: s.tr("等待网络恢复", "Waiting for network")
                    ConnectionHealth.RECOVERING -> s.tr("正在恢复连接", "Reconnecting…")
                    ConnectionHealth.UNCONFIRMED -> s.tr("未能确认代理连接", "Proxy connectivity unconfirmed")
                    ConnectionHealth.RECOVERY_FAILED -> s.tr("连接恢复未完成", "Recovery incomplete")
                    else -> ""
                }
                Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusDot(tone = StatusTone.WARN, size = 7.dp)
                        Spacer(Modifier.width(9.dp))
                        Text(issueText, style = WispType.label.copy(fontWeight = FontWeight.Medium), color = c.warn, modifier = Modifier.weight(1f))
                        when (health) {
                            ConnectionHealth.RECOVERING -> SmallSpinner(color = c.warn, size = 16.dp)
                            ConnectionHealth.WAITING_NETWORK -> RowAction(s.tr("排查原因", "Diagnose"), onClick = ::openQuickDiagnosis)
                            ConnectionHealth.UNCONFIRMED, ConnectionHealth.RECOVERY_FAILED -> {
                                RowAction(s.tr("排查原因", "Diagnose"), onClick = ::openQuickDiagnosis)
                                Spacer(Modifier.width(12.dp))
                                RowAction(s.tr("重试", "Retry"), onClick = { graph.controller.recoverNow() })
                            }
                            else -> Unit
                        }
                    }
                }
            }

            // ---- 1. Wisp Original Hero Status Card (single Start/Stop control + concentric arc halo)
            val pauseRem = if (paused) {
                val untilMs = state.pausedUntilMs ?: now
                PauseDurations.formatRemaining((untilMs - now).coerceAtLeast(0L))
            } else null
            val lastSession = usage.lastSession?.takeIf { it.isValid && AppSettings.CARD_LAST_SESSION !in hiddenCards }
            val matchedEgress = heroEgress.info?.takeIf { egressKey != null && heroEgress.key == egressKey }

            WispHeroStatusCard(
                live = live,
                busy = busy,
                paused = paused,
                direct = direct,
                statusTone = statusTone,
                elapsedMs = state.startedAtMs?.let { (now - it).coerceAtLeast(0L) } ?: 0L,
                pauseRemaining = pauseRem,
                connections = connTotal,
                activeNodeName = view.label,
                activeLatency = selectedSpeed,
                schemeLabel = schemeLabel,
                nodeCount = config.nodes.size,
                egress = matchedEgress,
                showEgress = showHeroEgress,
                lastSession = lastSession,
                onToggleConnection = {
                    if (paused) graph.controller.resumeFromPause()
                    else graph.controller.toggleConnection()
                },
                onCancelPause = { graph.controller.cancelPause() },
                onOpenEgress = {
                    sheets.open(SheetSpec("egress-lookup") { ctl ->
                        EgressLookupSheet(graph, ctl)
                    })
                },
                onOpenConnections = { onOpenConnections(0) },
                onOpenPause = ::openQuickPause,
            )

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
                        RowAction(s.tr("知道了", "Got it"), color = c.mid, onClick = { graph.controller.dismissSceneNotice() })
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
                        RowAction(s.tr("知道了", "Got it"), color = c.mid, onClick = { graph.controller.dismissMissingAttachedNotice() })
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
                        if (err.code.isNotBlank()) append(s.tr("错误码 ${err.code}", "Code ${err.code}"))
                        if (!err.detail.isNullOrBlank()) {
                            if (isNotEmpty()) append("  ")
                            append(err.detail)
                        }
                    },
                    onDiagnose = if (live) ::openQuickDiagnosis else null,
                    dismiss = { graph.controller.dismissError() },
                )
            }

            // ---- 2..N. Reorderable Modular Dashboard Sections (v2.2.0)
            val orderedModules = remember(settings.dashboardCardOrder) {
                AppSettings.normalizeDashboardOrder(settings.dashboardCardOrder)
            }
            val showProfileCard = AppSettings.CARD_PROFILE !in hiddenCards
            val showConnCard = AppSettings.CARD_CONNECTIVITY !in hiddenCards
            val showUsageCard = AppSettings.CARD_USAGE !in hiddenCards

            orderedModules.forEach { moduleKey ->
                if (moduleKey in hiddenCards) return@forEach
                when (moduleKey) {
                    AppSettings.MODULE_SPEED -> {
                        AnimatedVisibility(
                            visible = live,
                            enter = if (anims) {
                                expandVertically(
                                    animationSpec = spring(dampingRatio = 0.86f, stiffness = 360f),
                                    expandFrom = Alignment.Top,
                                ) + fadeIn(tween(260))
                            } else {
                                EnterTransition.None
                            },
                            exit = if (anims) {
                                shrinkVertically(
                                    animationSpec = tween(220),
                                    shrinkTowards = Alignment.Top,
                                ) + fadeOut(tween(160))
                            } else {
                                ExitTransition.None
                            },
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                Spacer(Modifier.height(12.dp))
                                WispNetworkSpeedCard(
                                    traffic = traffic,
                                    todayUsage = usage.day,
                                    live = live,
                                    connections = connTotal,
                                    onOpenActivity = { onOpenConnections(0) },
                                    onLongClick = ::openDashboardLayoutFromLongPress,
                                )
                            }
                        }
                    }
                    AppSettings.MODULE_OUTBOUND -> {
                        Spacer(Modifier.height(12.dp))
                        WispOutboundModeCard(
                            activeMode = activeMode,
                            schemeBadge = if (activeMode == ProxyMode.RULE || state.activeSceneName != null || previewMatch?.sceneName != null) schemeLabel else null,
                            onSelectMode = { target ->
                                if (target != state.mode) graph.controller.setMode(target)
                            },
                            onOpenScheme = {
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
                            },
                            onLongClick = ::openDashboardLayoutFromLongPress,
                        )
                    }
                    AppSettings.MODULE_BENTO_PRIMARY -> {
                        Spacer(Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            DefaultProxyBentoCard(
                                label = view.label,
                                subtitle = if (favCount > 0) s.tr("已收藏 $favCount 个", "$favCount starred") else (if (view.isAuto) s.tr("自动优选", "Auto-select") else s.tr("默认出口", "Default exit")),
                                speedState = selectedSpeed,
                                onClick = {
                                    if (view.canQuickPick || view.singleNodeId != null) onPickDefault() else onOpenProxy(view.complex)
                                },
                                onLongClick = ::openDashboardLayoutFromLongPress,
                                modifier = Modifier.weight(1f),
                            )
                            if (showProfileCard) {
                                ProfileStatusBentoCard(
                                    summary = summary,
                                    config = config,
                                    update = summary?.let { state.updates[it.id] },
                                    onClick = ::openQuickProfiles,
                                    onRefresh = { summary?.let { graph.controller.updateProfileFromUi(it.id) } },
                                    onLongClick = ::openDashboardLayoutFromLongPress,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                    AppSettings.MODULE_BENTO_SECONDARY -> {
                        if (showConnCard || showUsageCard) {
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (showConnCard) {
                                    ConnectivityBentoCard(
                                        connectivity = connectivity,
                                        onTestAll = { graph.connectivityTester.testAll() },
                                        onOpenDetails = {
                                            sheets.open(SheetSpec("home-connectivity", scrollsOwnContent = true) { ctl ->
                                                ConnectivityDetailSheet(graph, ctl)
                                            })
                                        },
                                        onLongClick = ::openDashboardLayoutFromLongPress,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                if (showUsageCard) {
                                    TodayUsageBentoCard(
                                        today = usage.day,
                                        onClick = { onOpenConnections(2) },
                                        onLongClick = ::openDashboardLayoutFromLongPress,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                    AppSettings.MODULE_SERVICE_PROBES -> {
                        Spacer(Modifier.height(12.dp))
                        WispServiceProbesCard(
                            graph = graph,
                            live = live,
                            direct = direct,
                            onLongClick = ::openDashboardLayoutFromLongPress,
                        )
                    }
                    AppSettings.MODULE_LAN_SHARE -> {
                        Spacer(Modifier.height(12.dp))
                        WispLanShareCard(
                            graph = graph,
                            settings = settings,
                            live = live,
                            sheets = sheets,
                            onLongClick = ::openDashboardLayoutFromLongPress,
                        )
                    }
                    AppSettings.MODULE_PINNED_SERVICES -> {
                        if (pinnedServices.isNotEmpty()) {
                            GroupTitle(s.tr("快捷服务", "Pinned Services"), top = 14.dp, bottom = 6.dp)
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
                                            } else s.tr("跟随规则", "Follow rules")
                                            Panel(
                                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                                padding = PaddingValues(0.dp),
                                            ) {
                                                Column(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .fillMaxHeight()
                                                        .rowPressFeedback(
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
                                                            onLongClick = ::openDashboardLayoutFromLongPress,
                                                        )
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
        }
    }
}

@Composable
private fun DefaultProxyBentoCard(
    label: String,
    subtitle: String,
    speedState: SpeedState?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
) {
    val c = LocalWispColors.current
    val s = com.wisp.app.ui.LocalAppStrings.current
    WispBentoMetricCard(
        title = s.tr("默认代理", "Default Proxy"),
        headline = label,
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier,
        headerTrailing = {
            when (speedState) {
                is SpeedState.Success -> WispLatencyBadge(delayMs = speedState.delayMs)
                is SpeedState.Failed -> WispLatencyBadge(delayMs = null, down = true)
                is SpeedState.Testing -> WispLatencyBadge(delayMs = null, testing = true)
                else -> Icon(WispIcons.NodesOutline, contentDescription = null, tint = c.accent, modifier = Modifier.size(16.dp))
            }
        },
        footer = {
            Text(
                subtitle,
                style = WispType.caption,
                color = c.mid,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

@Composable
private fun ConnectivityBentoCard(
    connectivity: com.wisp.app.data.ConnectivityUiState,
    onTestAll: () -> Unit,
    onOpenDetails: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
) {
    val c = LocalWispColors.current
    val s = com.wisp.app.ui.LocalAppStrings.current
    val bento = com.wisp.app.ui.connectivityBentoDisplay(connectivity, s.isEnglish)
    WispBentoMetricCard(
        title = s.tr("连通性测试", "Latency Test"),
        headline = bento.headline,
        headlineColor = when {
            bento.running -> c.accent
            bento.warnHeadline -> c.warn
            else -> c.ink
        },
        onClick = { if (bento.running || bento.hasResult) onOpenDetails() else onTestAll() },
        onLongClick = onLongClick,
        modifier = modifier,
        headerTrailing = {
            if (bento.running) {
                SmallSpinner(size = 14.dp, color = c.accent)
            } else {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .rowPressFeedback(onClick = onTestAll, stateDescription = s.tr("测试全部节点", "Test all nodes")),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        WispIcons.Refresh,
                        contentDescription = s.tr("测试全部节点", "Test all nodes"),
                        tint = if (bento.warnHeadline) c.warn else c.accent,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        },
        footer = {
            if (bento.subline.isNotEmpty()) {
                Text(
                    text = bento.subline,
                    style = WispType.caption,
                    color = if (bento.warnSubline) c.warn else c.mid,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
    )
}

/**
 * Unified Profile & Subscription Bento Card aligned with the Swiss 2x2 Bento grid (v2.2.2).
 */
@Composable
private fun ProfileStatusBentoCard(
    summary: ProfileSummary?,
    config: WispConfig,
    update: com.wisp.app.service.UpdateUi?,
    onClick: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
) {
    val c = LocalWispColors.current
    val s = com.wisp.app.ui.LocalAppStrings.current
    val isSub = !summary?.sourceUrl.isNullOrBlank()
    val busy = update?.busy == true
    val failed = update?.ok == false
    val info = summary?.userinfo
    val nowSec = System.currentTimeMillis() / 1000L
    val expired = isSub && info?.hasExpire == true && info.expireEpochSec != null && info.expireEpochSec <= nowSec
    val daysLeft = if (isSub && info?.hasExpire == true && info.expireEpochSec != null && info.expireEpochSec > nowSec) {
        ceil((info.expireEpochSec - nowSec) / 86_400.0).toInt().coerceAtLeast(1)
    } else null

    val usedFraction = if (isSub && info?.hasQuota == true && info.total != null && info.total > 0L && info.usedBytes != null) {
        (info.usedBytes!!.toDouble() / info.total.toDouble()).coerceIn(0.0, 1.0).toFloat()
    } else null

    val profileTitle = summary?.name ?: config.name
    val metaLine = when {
        busy -> s.tr("正在更新…", "Updating…")
        failed -> s.tr("更新失败", "Update failed")
        expired -> s.tr("订阅已到期", "Expired")
        isSub && info?.hasQuota == true && info.exhausted -> s.tr("流量已用尽", "Quota exceeded")
        summary?.pendingUpdate != null -> s.tr("更新待应用", "Update ready")
        daysLeft != null -> s.tr("剩 $daysLeft 天 · ${config.nodes.size} 节点", "${daysLeft}d left · ${config.nodes.size} nodes")
        isSub -> s.tr("${config.nodes.size} 节点 · ${relativeTime(summary?.lastSuccessAt ?: summary?.updatedAt, en = false)}", "${config.nodes.size} nodes · ${relativeTime(summary?.lastSuccessAt ?: summary?.updatedAt, en = true)}")
        else -> s.tr("${config.nodes.size} 节点 · 本地配置", "${config.nodes.size} nodes · Local")
    }

    WispBentoMetricCard(
        title = s.tr("配置", "Profile"),
        headline = profileTitle,
        headlineColor = if (failed || expired || info?.exhausted == true) c.warn else c.ink,
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier,
        headerTrailing = {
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
                        Icon(
                            WispIcons.Refresh,
                            contentDescription = s.tr("更新订阅", "Update subscription"),
                            tint = if (failed) c.warn else c.accent,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            } else {
                Chevron()
            }
        },
        footer = {
            if (usedFraction != null && info?.remainingBytes != null) {
                val warnQuota = usedFraction > 0.88f
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.Bottom) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            s.tr("余 ${formatTrafficAmount(info.remainingBytes!!)}", "${formatTrafficAmount(info.remainingBytes!!)} left"),
                            style = WispType.caption.copy(fontSize = 11.sp),
                            color = if (warnQuota) c.warn else c.mid,
                            maxLines = 1,
                            modifier = Modifier.weight(1f),
                        )
                        if (daysLeft != null) {
                            Text(
                                s.tr("${daysLeft}天", "${daysLeft}d"),
                                style = WispType.caption.copy(fontSize = 11.sp),
                                color = c.quiet,
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(c.track),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth((1f - usedFraction).coerceIn(0.02f, 1f))
                                .fillMaxHeight()
                                .background(if (warnQuota) c.warn else c.accent),
                        )
                    }
                }
            } else {
                Text(
                    metaLine,
                    style = WispType.caption,
                    color = if (failed || expired) c.warn else c.mid,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
    )
}
