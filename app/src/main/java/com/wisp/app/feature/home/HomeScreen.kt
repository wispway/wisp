package com.wisp.app.feature.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppSettings
import com.wisp.app.data.DefaultProxyResolver
import com.wisp.app.data.LastSessionSummary
import com.wisp.app.data.MissingNodeNotice
import com.wisp.app.data.ProfileSummary
import com.wisp.app.data.UsageAmount
import com.wisp.app.data.activeResourceWarnings
import com.wisp.app.feature.proxy.PolicyDirtyPanel
import com.wisp.app.feature.settings.QuickDiagnosisSheet
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.ConnectionHealth
import com.wisp.app.service.PauseDurations
import com.wisp.app.service.RunState
import com.wisp.app.service.UpdateUi
import com.wisp.app.service.connectionHealth
import com.wisp.app.service.formatBytes
import com.wisp.app.service.label
import com.wisp.app.ui.ActivityCard
import com.wisp.app.ui.Chevron
import com.wisp.app.ui.CloseButton
import com.wisp.app.ui.GlassStatusCapsule
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalWispAnimationsEnabled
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
import com.wisp.app.ui.StatusPill
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispRowMinHeight
import com.wisp.app.ui.WispType
import com.wisp.app.ui.formatTrafficAmount
import com.wisp.app.ui.relativeTime
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.WispConfig
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Surge 6-inspired modular Bento Home Dashboard (v1.2.0):
 * - Stopped: signature Slide/Tap-to-Start card + Last Session summary + 2-column Bento pair + quick controls.
 * - Running: start card folds into top-right Liquid Glass status capsule (● 运行中), revealing the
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
    val anims = LocalWispAnimationsEnabled.current
    val connectivity by graph.connectivityTester.ui.collectAsStateWithLifecycle()
    val traffic by graph.controller.traffic.collectAsStateWithLifecycle()
    val connTotal by graph.connections.total.collectAsStateWithLifecycle()
    val rawUsage by graph.usageStore.state.collectAsStateWithLifecycle()
    val usage = remember(rawUsage) { graph.usageStore.snapshot() }
    val nodePrefs by graph.nodePrefs.state.collectAsStateWithLifecycle()
    val nextPreview by graph.controller.nextLaunchPreview.collectAsStateWithLifecycle()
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
                    ?: "${summary?.name ?: config.name} · ${if (direct) "直连模式" else view.label}"
                SlideToStartCard(
                    subtitle = launchSubtitle,
                    onStart = { graph.controller.requestConnect() },
                )
            }

            // Surge 6 signature: Last Session summary when stopped!
            usage.lastSession?.takeIf { it.isValid }?.let { last ->
                Spacer(Modifier.height(12.dp))
                LastSessionCard(last)
            }
        } else {
            // Contextual exception strip (completely absent when healthy!)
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
                            Text("${summary?.name ?: config.name} · ${view.label}", style = WispType.caption, color = c.mid)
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

        // ---- Contextual Notices (only visible when actionable!)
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
                        if (isNotEmpty()) append(" · ")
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
                live && state.activeSceneName != null && state.activeSceneOverridden -> "${state.activeSceneName} · 已覆盖"
                live && state.activeSceneName != null -> "场景 · ${state.activeSceneName}"
                live -> state.recovery.networkLabel ?: "已连接网络"
                previewMatch?.sceneName != null -> "场景 · ${previewMatch.sceneName}"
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

        // ---- 3. Compact Control Card (de-duplicated while running so Activity stays the centerpiece)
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
    }
}

private data class FluidParticle(
    val laneY: Float,
    val phaseOffset: Float,
    val radiusDp: Float,
    val speedMul: Float,
    val brightness: Float,
    val driftAmpDp: Float,
    val driftFreq: Float,
)

private val WispWakeParticles: List<FluidParticle> = run {
    // Stratified 2D jittered field (5 height strata x 14 slots = 70 fluid micro-particles):
    // guarantees rich, full-height luminous coverage behind the thumb with zero diagonal banding or pixel grids.
    val rng = java.util.Random(20260515L)
    val rows = 5
    val cols = 14
    buildList(rows * cols) {
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val baseY = (r + 0.5f) / rows.toFloat()
                val jitterY = (rng.nextFloat() - 0.5f) * (0.78f / rows.toFloat())
                val basePhase = (c + rng.nextFloat()) / cols.toFloat()
                val sizeRoll = rng.nextFloat()
                add(
                    FluidParticle(
                        laneY = (0.10f + (baseY + jitterY).coerceIn(0f, 1f) * 0.80f),
                        phaseOffset = basePhase,
                        radiusDp = 1.05f + sizeRoll * sizeRoll * 2.35f, // mostly fine dust, some bright fuller orbs
                        speedMul = 0.65f + rng.nextFloat() * 0.75f,
                        brightness = 0.45f + rng.nextFloat() * 0.55f,
                        driftAmpDp = 0.8f + rng.nextFloat() * 2.0f,
                        driftFreq = 1.1f + rng.nextFloat() * 1.8f,
                    ),
                )
            }
        }
    }
}

/**
 * Wisp signature fluid micro-particle wake slider (v1.5.0).
 * Threshold stays at 62%; zero purple, zero retro pixel grids, zero animation frames while idle.
 */
@Composable
private fun SlideToStartCard(
    subtitle: String,
    onStart: () -> Unit,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val anims = LocalWispAnimationsEnabled.current
    var dragX by remember { mutableFloatStateOf(0f) }
    var rebound by remember { mutableStateOf<Job?>(null) }
    var launching by remember { mutableStateOf(false) }
    var midPulseDone by remember { mutableStateOf(false) }
    var crossedThreshold by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(22.dp)

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val totalOuterW = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val innerPadPx = with(density) { 10.dp.toPx() }
        val handleSize = 50.dp
        val insetDp = 3.dp
        val handlePx = with(density) { handleSize.toPx() }
        val insetPx = with(density) { insetDp.toPx() }
        val trackW = (totalOuterW - innerPadPx * 2f).coerceAtLeast(1f)
        val maxDragPx = (trackW - handlePx - insetPx * 2f).coerceAtLeast(1f)
        val progress = (dragX / maxDragPx).coerceIn(0f, 1f)
        val threshold = 0.62f
        val charged = launching || progress >= threshold

        // Continuous 4-stage color temperature spectrum (Ice Blue -> Electric Blue -> Aurora Cyan -> Surge Emerald; zero purple!)
        val iceBlue = Color(0xFF5EB4FF)
        val electricBlue = c.accent
        val auroraCyan = Color(0xFF00C7FF)
        val surgeEmerald = c.success
        val brightEmerald = Color(0xFF34E89E)

        val stageHeadColor = when {
            charged -> surgeEmerald
            progress < 0.30f -> lerp(iceBlue, electricBlue, (progress / 0.30f).coerceIn(0f, 1f))
            else -> lerp(electricBlue, auroraCyan, ((progress - 0.30f) / (threshold - 0.30f)).coerceIn(0f, 1f))
        }
        val stageTailColor = when {
            charged -> brightEmerald
            progress < 0.30f -> lerp(iceBlue.copy(alpha = 0.45f), electricBlue.copy(alpha = 0.72f), (progress / 0.30f).coerceIn(0f, 1f))
            else -> lerp(electricBlue, auroraCyan, ((progress - 0.30f) / (threshold - 0.30f)).coerceIn(0f, 1f))
        }

        val animatedHead by animateColorAsState(stageHeadColor, tween(if (anims) 110 else 0), label = "chargeHead")
        val animatedTail by animateColorAsState(stageTailColor, tween(if (anims) 110 else 0), label = "chargeTail")
        val handleScale by animateFloatAsState(
            targetValue = when {
                charged -> 1.07f
                progress > 0.05f -> 1f + progress * 0.06f
                else -> 1f
            },
            animationSpec = if (anims) spring(dampingRatio = 0.68f, stiffness = 520f) else tween(0),
            label = "handleScale",
        )
        val rimGlowAlpha = (progress * 1.15f).coerceIn(0f, 0.92f)
        val rimBrush = if (progress > 0.02f || launching) {
            Brush.horizontalGradient(
                colorStops = arrayOf(
                    0f to animatedHead.copy(alpha = rimGlowAlpha),
                    (progress.coerceIn(0.12f, 0.95f)) to animatedTail.copy(alpha = rimGlowAlpha * 0.85f),
                    1f to c.cardBorder,
                ),
            )
        } else {
            Brush.horizontalGradient(listOf(c.cardBorder, c.cardBorder))
        }

        fun resetDrag() {
            if (launching) return
            rebound?.cancel()
            if (!anims) dragX = 0f else rebound = scope.launch {
                animate(dragX, 0f, animationSpec = spring(dampingRatio = 0.80f, stiffness = 460f)) { x, _ ->
                    dragX = x.coerceAtLeast(0f)
                }
            }
        }

        fun launchConnection(tap: Boolean) {
            if (launching) return
            rebound?.cancel()
            launching = true
            if (tap) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            scope.launch {
                try {
                    if (anims) {
                        animate(dragX, maxDragPx, animationSpec = if (tap) tween(210, easing = FastOutSlowInEasing)
                            else spring(dampingRatio = 0.85f, stiffness = 620f)) { x, _ -> dragX = x.coerceIn(0f, maxDragPx) }
                    }
                    onStart()
                    delay(140L)
                } finally {
                    dragX = 0f
                    launching = false
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(c.panel)
                .border(if (progress > 0.05f || launching) 1.1.dp else 0.5.dp, rimBrush, shape)
                .drawBehind {
                    // Ambient outward energy diffusion glow inside card shell as charge builds
                    if (progress > 0.03f || launching) {
                        val glowX = innerPadPx + insetPx + dragX + handlePx * 0.5f
                        val glowRadius = size.height * (1.25f + progress * 1.15f)
                        val glowAlpha = (0.14f + progress * 0.34f).coerceIn(0f, if (c.dark) 0.48f else 0.30f)
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(animatedTail.copy(alpha = glowAlpha), Color.Transparent),
                                center = Offset(glowX, size.height * 0.5f),
                                radius = glowRadius,
                            ),
                            radius = glowRadius,
                            center = Offset(glowX, size.height * 0.5f),
                        )
                    }
                }
                .padding(horizontal = 10.dp, vertical = 10.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .background(if (c.dark) c.tile.copy(alpha = 0.68f) else c.fieldBg.copy(alpha = 0.76f))
                    .rowPressFeedback(onClick = { launchConnection(tap = true) }, role = Role.Button, stateDescription = "滑动或轻触连接")
                    .pointerInput(maxDragPx, anims) {
                        detectHorizontalDragGestures(
                            onDragStart = {
                                rebound?.cancel()
                                midPulseDone = false
                                crossedThreshold = false
                            },
                            onDragEnd = {
                                if (dragX >= maxDragPx * threshold) launchConnection(tap = false) else resetDrag()
                            },
                            onDragCancel = ::resetDrag,
                            onHorizontalDrag = { _, delta ->
                                if (launching) return@detectHorizontalDragGestures
                                val next = (dragX + delta).coerceIn(0f, maxDragPx)
                                val nextRatio = next / maxDragPx
                                if (nextRatio >= 0.30f && !midPulseDone) {
                                    midPulseDone = true
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                } else if (nextRatio < 0.25f) {
                                    midPulseDone = false
                                }
                                val nowCrossed = nextRatio >= threshold
                                if (nowCrossed && !crossedThreshold) {
                                    crossedThreshold = true
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                } else if (!nowCrossed && crossedThreshold) {
                                    crossedThreshold = false
                                }
                                dragX = next
                            },
                        )
                    },
                contentAlignment = Alignment.CenterStart,
            ) {
                // 1. Wisp Fluid Micro-Particle Wake + Translucent Luminous Energy Track (0 frames while idle!)
                val fillWidthPx = (insetPx + dragX + handlePx).coerceAtMost(trackW)
                if (progress > 0.005f || launching) {
                    val particlePhase = if (anims) {
                        rememberInfiniteTransition(label = "wispParticleWake").animateFloat(
                            initialValue = 0f,
                            targetValue = 1f,
                            animationSpec = infiniteRepeatable(tween(1350, easing = LinearEasing), RepeatMode.Restart),
                            label = "wakePhase",
                        ).value
                    } else 0.35f
                    val fillWidthDp = with(density) { fillWidthPx.toDp() }
                    val fillAlphaStart = if (c.dark) 0.14f + progress * 0.16f else 0.10f + progress * 0.12f
                    val fillAlphaEnd = if (c.dark) 0.46f + progress * 0.28f else 0.34f + progress * 0.26f
                    val wakeSpanPx = (insetPx + dragX + handlePx * 0.32f).coerceAtLeast(1f)
                    Box(
                        modifier = Modifier
                            .width(fillWidthDp)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(28.dp))
                            .drawBehind {
                                // Subtle frosted-energy underglow so chasing particles stand out crisply
                                drawRoundRect(
                                    brush = Brush.horizontalGradient(
                                        listOf(
                                            animatedHead.copy(alpha = fillAlphaStart.coerceAtMost(0.45f)),
                                            animatedTail.copy(alpha = fillAlphaEnd.coerceAtMost(0.76f)),
                                        ),
                                    ),
                                    cornerRadius = CornerRadius(size.height / 2f, size.height / 2f),
                                )
                                // Leading luminous crest hugging the trailing edge of the thumb
                                val crestCenterX = (wakeSpanPx + handlePx * 0.12f).coerceAtMost(size.width)
                                val crestRadius = size.height * (0.68f + progress * 0.34f)
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        colors = listOf(
                                            lerp(animatedTail, Color.White, if (charged) 0.42f else 0.24f)
                                                .copy(alpha = (0.32f + progress * 0.38f).coerceAtMost(0.72f)),
                                            Color.Transparent,
                                        ),
                                        center = Offset(crestCenterX, size.height * 0.5f),
                                        radius = crestRadius,
                                    ),
                                    radius = crestRadius,
                                    center = Offset(crestCenterX, size.height * 0.5f),
                                )
                                // Chasing fluid micro-particles: front-dense, back-sparse, bright near thumb, fading cleanly left
                                val activeIntensity = (0.28f + progress * 0.72f).coerceIn(0f, 1f)
                                val padY = size.height * 0.10f
                                val usableH = (size.height - padY * 2f).coerceAtLeast(1f)
                                for (p in WispWakeParticles) {
                                    val u = (p.phaseOffset + particlePhase * p.speedMul) % 1f
                                    // Exponent < 1 crowds particles naturally toward the thumb's wake front
                                    val xNorm = Math.pow(u.toDouble(), 0.68).toFloat()
                                    val px = xNorm * wakeSpanPx
                                    if (px < 2f || px > size.width) continue
                                    val proximity = Math.pow(xNorm.toDouble(), 1.45).toFloat()
                                    // Taper smoothly at the very left entry and right behind the thumb rim
                                    val edgeFade = ((1f - u) * 7.5f).coerceIn(0f, 1f)
                                    val alpha = (proximity * p.brightness * activeIntensity * edgeFade *
                                        if (c.dark) 1.05f else 0.92f).coerceIn(0f, 0.96f)
                                    if (alpha < 0.04f) continue

                                    val driftPx = kotlin.math.sin(
                                        (u * p.driftFreq * 6.283185f + particlePhase * 6.283185f).toDouble(),
                                    ).toFloat() * p.driftAmpDp.dp.toPx() * (0.4f + 0.6f * (1f - proximity))
                                    val py = (padY + p.laneY * usableH + driftPx).coerceIn(padY, size.height - padY)
                                    val baseRadius = p.radiusDp.dp.toPx() * (0.72f + proximity * 0.52f)
                                    val particleColor = lerp(animatedHead, animatedTail, xNorm)
                                    val coreColor = lerp(
                                        particleColor,
                                        Color.White,
                                        (0.22f + proximity * if (charged) 0.55f else 0.42f).coerceAtMost(0.80f),
                                    )
                                    // Soft radial micro-halo
                                    val haloR = baseRadius * 2.45f
                                    drawCircle(
                                        brush = Brush.radialGradient(
                                            colors = listOf(
                                                particleColor.copy(alpha = (alpha * 0.44f).coerceAtMost(0.46f)),
                                                Color.Transparent,
                                            ),
                                            center = Offset(px, py),
                                            radius = haloR,
                                        ),
                                        radius = haloR,
                                        center = Offset(px, py),
                                    )
                                    // Luminous crisp fluid orb core
                                    drawCircle(
                                        color = coreColor.copy(alpha = alpha),
                                        radius = baseRadius,
                                        center = Offset(px, py),
                                    )
                                }
                            },
                    )
                }

                // 2. Feathered Spatial Wipe Mask on compact 4-char headline ("滑动启动")
                val featherPx = with(density) { 32.dp.toPx() }
                val wipeEdgePx = insetPx + dragX + handlePx * 0.88f
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 66.dp, end = 16.dp)
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithContent {
                            drawContent()
                            if (progress > 0.005f || launching) {
                                val w = size.width.coerceAtLeast(1f)
                                val localStartOffset = with(density) { 66.dp.toPx() }
                                val localEdge = (wipeEdgePx - localStartOffset).coerceIn(0f, w + featherPx)
                                if (localEdge > 0.5f) {
                                    val clearStop = ((localEdge - featherPx) / w).coerceIn(0f, 1f)
                                    val solidStop = (localEdge / w).coerceIn(clearStop, 1f)
                                    if (clearStop >= 0.999f) {
                                        drawRect(color = Color.Transparent, blendMode = BlendMode.DstIn)
                                    } else {
                                        drawRect(
                                            brush = Brush.horizontalGradient(
                                                colorStops = arrayOf(
                                                    0f to Color.Transparent,
                                                    clearStop to Color.Transparent,
                                                    solidStop to Color.Black,
                                                    1f to Color.Black,
                                                ),
                                            ),
                                            blendMode = BlendMode.DstIn,
                                        )
                                    }
                                }
                            }
                        },
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = "滑动连接",
                        style = WispType.bodyStrong.copy(fontSize = 16.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.2.sp),
                        color = c.ink,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        subtitle,
                        style = WispType.caption,
                        color = c.mid,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                // 3. Charged Luminous Circular Handle with dynamic diffusion halo
                Box(
                    modifier = Modifier
                        .offset { IntOffset((insetPx + dragX).roundToInt(), 0) }
                        .graphicsLayer {
                            scaleX = handleScale
                            scaleY = handleScale
                        }
                        .size(handleSize)
                        .drawBehind {
                            if (progress > 0.06f || launching) {
                                val haloR = size.minDimension * (0.72f + progress * 0.42f)
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        colors = listOf(
                                            animatedTail.copy(alpha = (0.35f + progress * 0.45f).coerceAtMost(0.80f)),
                                            Color.Transparent,
                                        ),
                                        radius = haloR,
                                    ),
                                    radius = haloR,
                                )
                            }
                        }
                        .shadow(
                            elevation = if (charged) 12.dp else (6f + progress * 5f).dp,
                            shape = CircleShape,
                            ambientColor = animatedTail.copy(alpha = 0.55f),
                            spotColor = animatedTail.copy(alpha = 0.55f),
                        )
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    if (charged) brightEmerald else lerp(Color(0xFF42A5FF), auroraCyan, progress),
                                    animatedHead,
                                ),
                            ),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (charged) WispIcons.Check else WispIcons.ArrowRight,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(21.dp),
                    )
                }
            }
        }
    }
}

/** Surge 6-inspired Last Session summary card displayed cleanly while disconnected. */
@Composable
private fun LastSessionCard(last: LastSessionSummary) {
    val c = LocalWispColors.current
    Panel(padding = PaddingValues(0.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("上次会话", style = WispType.bodyStrong.copy(fontWeight = FontWeight.SemiBold), color = c.ink, modifier = Modifier.weight(1f))
                Text(
                    relativeTime(java.time.Instant.ofEpochMilli(last.endedAtMs).toString()),
                    style = WispType.caption,
                    color = c.quiet,
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1.1f)) {
                    Text("时长", style = WispType.caption, color = c.mid)
                    Spacer(Modifier.height(3.dp))
                    Text(formatCompactDuration(last.durationMs), style = WispType.stat, color = c.ink, maxLines = 1)
                }
                Column(Modifier.weight(1.1f)) {
                    Text("流量", style = WispType.caption, color = c.mid)
                    Spacer(Modifier.height(3.dp))
                    Text(formatBytes(last.totalBytes), style = WispType.stat, color = c.ink, maxLines = 1)
                    if (last.totalBytes > 0L) {
                        Spacer(Modifier.height(1.dp))
                        Text("↓${formatBytes(last.downBytes)}", style = WispType.caption.copy(fontSize = 11.sp), color = c.quiet, maxLines = 1)
                    }
                }
                Column(Modifier.weight(0.8f)) {
                    Text("峰值连接", style = WispType.caption, color = c.mid)
                    Spacer(Modifier.height(3.dp))
                    Text(last.peakConnections.toString(), style = WispType.stat, color = c.ink, maxLines = 1)
                }
            }
        }
    }
}

private fun formatCompactDuration(ms: Long): String {
    val sec = (ms / 1_000L).coerceAtLeast(1L)
    val h = sec / 3600L
    val m = (sec % 3600L) / 60L
    val s = sec % 60L
    return when {
        h > 0L -> "${h} 时 ${m} 分"
        m > 0L -> "${m} 分 ${s} 秒"
        else -> "${s} 秒"
    }
}

/** Left half of the 2-column Bento pair: Outbound Mode & active link overview. */
@Composable
private fun OutboundBentoCard(
    modeLabel: String,
    networkLabel: String,
    active: Boolean,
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
                Text("全局路由", style = WispType.caption.copy(fontWeight = FontWeight.Medium), color = c.mid, modifier = Modifier.weight(1f))
                Icon(WispIcons.Route, contentDescription = null, tint = c.accent, modifier = Modifier.size(16.dp))
            }
            Spacer(Modifier.height(10.dp))
            Text(
                modeLabel,
                style = WispType.metricLarge.copy(fontSize = 19.sp),
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(tone = if (active) StatusTone.SUCCESS else StatusTone.NEUTRAL, size = 6.dp)
                Spacer(Modifier.width(6.dp))
                Text(
                    networkLabel,
                    style = WispType.caption,
                    color = c.mid,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Right half of the 2-column Bento pair: Today's Usage with Surge-style down/up split bar. */
@Composable
private fun TodayUsageBentoCard(
    today: UsageAmount,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    val total = (today.up + today.down).coerceAtLeast(0L)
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
                Text("今日用量", style = WispType.caption.copy(fontWeight = FontWeight.Medium), color = c.mid, modifier = Modifier.weight(1f))
                Chevron()
            }
            Spacer(Modifier.height(10.dp))
            Text(
                formatBytes(total),
                style = WispType.metricLarge.copy(fontSize = 19.sp),
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(CircleShape)
                    .background(c.track),
            ) {
                if (total > 0L) {
                    Row(Modifier.fillMaxWidth().fillMaxHeight()) {
                        if (today.down > 0L) {
                            Box(Modifier.weight(today.down.toFloat()).fillMaxHeight().background(c.lineDown))
                        }
                        if (today.up > 0L) {
                            Box(Modifier.weight(today.up.toFloat()).fillMaxHeight().background(c.lineUp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MissingNodePanel(
    notice: MissingNodeNotice,
    onPick: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalWispColors.current
    Panel(padding = PaddingValues(0.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusDot(tone = StatusTone.WARN, size = 7.dp)
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Text("原节点「${notice.lostNodeName}」已下线", style = WispType.label.copy(fontWeight = FontWeight.SemiBold), color = c.warn, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("已自动切至 ${notice.fallbackLabel}", style = WispType.caption, color = c.mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            RowAction("改选", onClick = onPick)
            CloseButton(onClick = onDismiss)
        }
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
    onDiagnose: (() -> Unit)?,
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
                if (onDiagnose != null) RowAction("排查原因", onDiagnose)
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
