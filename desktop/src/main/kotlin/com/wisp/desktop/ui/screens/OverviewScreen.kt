package com.wisp.desktop.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.GroupType
import com.wisp.desktop.data.ConnectivityProbe
import com.wisp.desktop.data.DesktopProfileState
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.data.EnginePhase
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.runtime.WindowsPrivilege
import com.wisp.desktop.ui.components.ConnectivityBrandIcon
import com.wisp.desktop.ui.components.DesktopButton
import com.wisp.desktop.ui.components.DesktopCometSpinner
import com.wisp.desktop.ui.components.LocalDesktopToast
import com.wisp.desktop.ui.components.ProxyGroupSemanticIcon
import com.wisp.desktop.ui.components.SlidingSegmentedControl
import com.wisp.desktop.ui.components.SoftSurface
import com.wisp.desktop.ui.components.StackedDualSpeedStream
import com.wisp.desktop.ui.components.TextActionLink
import com.wisp.desktop.ui.components.WindowsAppBadge
import com.wisp.desktop.ui.components.WispBloomSealButton
import com.wisp.desktop.ui.components.WispBrandMark
import com.wisp.desktop.ui.components.WispDesktopSwitch
import com.wisp.desktop.ui.theme.DesktopFormat
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.LocalDesktopStrings
import com.wisp.desktop.ui.theme.WispDesktopType
import kotlinx.coroutines.delay

// The split covers the runtime's recent connection sample, not the daily total.
internal fun recentProxyPercent(proxyBytes: Long, directBytes: Long): Int? {
    val proxy = proxyBytes.coerceAtLeast(0L).toDouble()
    val total = proxy + directBytes.coerceAtLeast(0L)
    return if (total == 0.0) null else (100.0 * proxy / total).toInt()
}

// The engine aggregates the last 200 connections, including *all* rejects,
// not just ad-block rules. Session totals are reported independently.
internal fun DesktopRuntimeState.recentUsageStats() = listOf(
    "近期代理" to DesktopFormat.bytes(proxyBytes),
    "近期直连" to DesktopFormat.bytes(directBytes),
    "近期拦截" to "$blockedCount 次",
)

@Composable
fun OverviewScreen(
    graph: DesktopAppGraph,
    settings: DesktopSettings,
    profileState: DesktopProfileState,
    runtime: DesktopRuntimeState,
    onOpenProxies: (String?) -> Unit,
    onOpenActivity: () -> Unit,
    onOpenImportProfile: () -> Unit,
    onOpenDiagnostics: () -> Unit = {},
) {
    val c = LocalDesktopColors.current
    val s = LocalDesktopStrings.current
    val toast = LocalDesktopToast.current
    val scope = rememberCoroutineScope()
    val account by graph.accountStore.state.collectAsState()
    val endpoint = graph.cloudService.effectiveBaseUrl(account)
    var announcements by remember(endpoint) { mutableStateOf<List<com.wisp.desktop.cloud.DesktopAnnouncement>>(emptyList()) }
    LaunchedEffect(endpoint) {
        if (endpoint != null) announcements = graph.cloudService.fetchAnnouncements(endpoint)
    }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(runtime.isRunning) {
        while (runtime.isRunning) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }
    var dismissedErrorSeq by remember { mutableStateOf(-1L) }
    var expandedGroupId by remember(profileState.activeProfileId) { mutableStateOf<String?>(null) }

    val activeProfile = profileState.activeProfile
    if (activeProfile == null && !runtime.isRunning && runtime.connections.isEmpty() && runtime.lastError.isNullOrBlank()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 28.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            SoftSurface(
                modifier = Modifier.width(440.dp),
                radius = 20.dp,
                padding = PaddingValues(horizontal = 32.dp, vertical = 34.dp),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    WispBrandMark(size = 52.dp)
                    Text(
                        text = s.tr("导入你的第一个订阅", "Import your first profile"),
                        style = WispDesktopType.heading,
                        color = c.ink,
                    )
                    Text(
                        text = s.tr(
                            "支持 Clash、sing-box 订阅链接及常见节点分享链接，导入后即可一键连接。",
                            "Supports Clash, sing-box subscriptions, and share links. Connect in one click.",
                        ),
                        style = WispDesktopType.caption,
                        color = c.mid,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(4.dp))
                    DesktopButton(
                        text = s.tr("导入订阅或链接", "Import Profile or Link"),
                        primary = true,
                        onClick = onOpenImportProfile,
                    )
                }
            }
        }
        return
    }
    val activeGroup = activeProfile?.config?.groups?.firstOrNull { it.id == activeProfile.config.defaultProxy }
        ?: activeProfile?.config?.groups?.firstOrNull()
    val selectedId = if (activeProfile != null && activeGroup != null) {
        activeGroup.selectedMember(activeProfile.meta.selections)
    } else {
        activeProfile?.config?.nodes?.firstOrNull()?.id
    }
    val activeNode = activeProfile?.config?.nodes?.firstOrNull { it.id == selectedId }
    val activeSubgroup = activeProfile?.config?.groups?.firstOrNull { it.id == selectedId }
    val nodeRegion: String = activeNode?.let { DesktopFormat.regionCode(it.name) } ?: runtime.egress.countryCode
    val cleanNodeTitle = activeNode?.let { DesktopFormat.cleanNodeName(it.name, nodeRegion.ifBlank { null }) }
        ?: activeSubgroup?.name ?: activeProfile?.meta?.name ?: "尚未导入配置"
    val activeDelay = activeNode?.let { runtime.nodeDelays[it.id] }?.takeIf { it > 0 }

    val heroShape = RoundedCornerShape(18.dp)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, top = 2.dp, bottom = 22.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val activeAnnouncement = remember(endpoint, announcements, settings.dismissedAnnouncementKeys) {
            announcements.firstOrNull { it.dismissKey(endpoint.orEmpty()) !in settings.dismissedAnnouncementKeys }
        }
        if (activeAnnouncement != null) {
            val toneColor = when (activeAnnouncement.level.lowercase()) {
                "critical" -> c.red
                "warn" -> c.amber
                else -> c.accent
            }
            val annShape = RoundedCornerShape(12.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(annShape)
                    .background(toneColor.copy(alpha = if (c.dark) 0.14f else 0.08f))
                    .border(0.85.dp, toneColor.copy(alpha = 0.28f), annShape)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(toneColor))
                Column(Modifier.weight(1f)) {
                    Text(activeAnnouncement.title, style = WispDesktopType.bodyStrong, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (activeAnnouncement.body.isNotBlank()) {
                        Text(activeAnnouncement.body, style = WispDesktopType.caption, color = c.mid, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                TextActionLink(s.tr("关闭", "Dismiss"), color = c.mid) {
                    val key = activeAnnouncement.dismissKey(endpoint.orEmpty())
                    graph.scope.launch {
                        graph.settingsStore.update { cur ->
                            val next = cur.dismissedAnnouncementKeys + key
                            cur.copy(dismissedAnnouncementKeys = if (next.size > 64) next.toList().takeLast(64).toSet() else next)
                        }
                    }
                }
            }
        }

        // Persistent Inline Error & Recovery Banner (never disappears after 4s like a toast)
        val persistentError = runtime.lastError?.takeIf {
            it.isNotBlank() && (runtime.phase == EnginePhase.ERROR || runtime.errorSequence != dismissedErrorSeq)
        }
        if (persistentError != null) {
            val errShape = RoundedCornerShape(14.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(errShape)
                    .background(c.red.copy(alpha = if (c.dark) 0.14f else 0.08f))
                    .border(0.85.dp, c.red.copy(alpha = 0.30f), errShape)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(c.red))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = s.tr("连接未就绪", "Connection issue"),
                        style = WispDesktopType.bodyStrong,
                        color = c.red,
                    )
                    Text(
                        text = persistentError,
                        style = WispDesktopType.caption,
                        color = c.ink,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (activeProfile != null) {
                    DesktopButton(
                        text = s.tr("重试连接", "Retry"),
                        primary = true,
                        enabled = !runtime.isBusy,
                        onClick = { graph.controller.setRunning(true) },
                    )
                }
                TextActionLink(s.tr("诊断排查", "Diagnostics"), color = c.accent, onClick = onOpenDiagnostics)
                if (runtime.phase != EnginePhase.ERROR) {
                    TextActionLink(s.tr("忽略", "Dismiss"), color = c.mid) {
                        dismissedErrorSeq = runtime.errorSequence
                    }
                }
            }
        }

        // 1. Fluid-Horizon Hero Stage (Organic S-wave left-deep / right-light tonal split, zero nested boxes)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .shadow(
                    elevation = if (c.dark) 4.dp else 3.dp,
                    shape = heroShape,
                    ambientColor = Color.Black.copy(alpha = if (c.dark) 0.36f else 0.065f),
                    spotColor = Color.Black.copy(alpha = if (c.dark) 0.36f else 0.065f),
                )
                .clip(heroShape)
                .border(1.dp, if (runtime.isRunning) c.heroBorder else c.surfaceBorder, heroShape),
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val w = size.width
                val h = size.height
                drawRect(color = c.heroRightBg)

                val topX = if (runtime.isRunning) w * 0.555f else w * 0.63f
                val botX = if (runtime.isRunning) w * 0.495f else w * 0.57f
                val leftZone = Path().apply {
                    moveTo(0f, 0f)
                    lineTo(topX, 0f)
                    cubicTo(
                        topX - w * 0.032f, h * 0.36f,
                        botX + w * 0.032f, h * 0.64f,
                        botX, h,
                    )
                    lineTo(0f, h)
                    close()
                }
                val leftBrush = if (runtime.isRunning) {
                    Brush.linearGradient(listOf(c.heroRunningStart, c.heroRunningMid, c.heroRunningEnd))
                } else {
                    Brush.linearGradient(listOf(c.heroIdleStart, c.heroIdleEnd))
                }
                drawPath(path = leftZone, brush = leftBrush)

                val seam = Path().apply {
                    moveTo(topX, 0f)
                    cubicTo(
                        topX - w * 0.032f, h * 0.36f,
                        botX + w * 0.032f, h * 0.64f,
                        botX, h,
                    )
                }
                drawPath(
                    path = seam,
                    color = if (runtime.isRunning) c.heroWaveSeam else c.surfaceBorder,
                    style = Stroke(width = 1.1.dp.toPx(), cap = StrokeCap.Round),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Left deeper mist stage: Bloom Seal + Status + Node Identity
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    modifier = Modifier
                        .weight(if (runtime.isRunning) 1.12f else 1.48f)
                        .padding(start = 24.dp, end = 20.dp, top = 20.dp, bottom = 20.dp),
                ) {
                    WispBloomSealButton(
                        running = runtime.isRunning,
                        busy = runtime.isBusy,
                        onClick = {
                            if (activeProfile == null) onOpenImportProfile()
                            else graph.controller.setRunning(!runtime.isRunning)
                        },
                        size = 66.dp,
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            val statusColor = when (runtime.phase) {
                                EnginePhase.RUNNING -> c.success
                                EnginePhase.STARTING, EnginePhase.STOPPING -> c.accent
                                EnginePhase.ERROR -> c.red
                                EnginePhase.STOPPED -> c.quiet
                            }
                            Box(Modifier.size(6.5.dp).clip(CircleShape).background(statusColor))
                            val statusText = when (runtime.phase) {
                                EnginePhase.RUNNING -> s.statusRunning
                                EnginePhase.STARTING -> s.statusConnecting
                                EnginePhase.STOPPING -> s.statusDisconnecting
                                EnginePhase.ERROR -> s.statusError
                                EnginePhase.STOPPED -> if (activeProfile == null) s.statusPendingImport else s.statusReady
                            }
                            Text(
                                text = statusText,
                                style = WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold),
                                color = if (runtime.phase == EnginePhase.STOPPED) c.mid else statusColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (runtime.isRunning && runtime.startedAtMs > 0L) {
                                Text(
                                    text = DesktopFormat.duration(nowMs - runtime.startedAtMs),
                                    style = WispDesktopType.caption,
                                    color = c.quiet,
                                )
                            }
                        }

                        Text(
                            text = cleanNodeTitle,
                            style = WispDesktopType.hero,
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            if (nodeRegion.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(c.surface)
                                        .border(0.8.dp, c.surfaceBorder, RoundedCornerShape(6.dp))
                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                ) {
                                    Text(nodeRegion, style = WispDesktopType.monoStrong, color = c.ink)
                                }
                            }
                            if (activeDelay != null) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Box(Modifier.size(5.5.dp).clip(CircleShape).background(c.success))
                                    Text(
                                        "${activeDelay} ms",
                                        style = WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold),
                                        color = c.success,
                                    )
                                }
                            }
                            val isp = runtime.egress.org.takeIf { it.isNotBlank() }
                            val ip = runtime.egress.ip.takeIf { it.isNotBlank() }
                            if (isp != null || ip != null) {
                                if (isp != null) {
                                    Text(
                                        isp,
                                        style = WispDesktopType.caption.copy(fontWeight = FontWeight.Medium),
                                        color = c.ink.copy(alpha = 0.85f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (ip != null) {
                                    Text(
                                        ip,
                                        style = WispDesktopType.mono,
                                        color = c.mid,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            } else if (activeNode != null) {
                                Text(
                                    activeNode.type.uppercase(),
                                    style = WispDesktopType.mono,
                                    color = c.mid,
                                )
                                Text(
                                    "${activeProfile?.meta?.name.orEmpty()}  ${activeProfile?.meta?.nodeCount ?: 0} 节点",
                                    style = WispDesktopType.caption,
                                    color = c.quiet,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            } else if (activeProfile != null) {
                                TextActionLink("查看策略组 ›", onClick = { onOpenProxies(activeSubgroup?.id) })
                            } else {
                                TextActionLink("导入订阅或节点链接 ›", onClick = onOpenImportProfile)
                            }
                        }
                    }
                }

                // Right luminous stage: Stacked 2-row Download/Upload + Dual Sparkline (zero cumulative clutter)
                if (runtime.isRunning) {
                    val (upV, upU) = DesktopFormat.rateParts(runtime.upBps)
                    val (downV, downU) = DesktopFormat.rateParts(runtime.downBps)
                    val warmingUp = runtime.trafficHistory.isEmpty()
                    val upSamples = remember(runtime.trafficHistory) { runtime.trafficHistory.map { it.upBps } }
                    val downSamples = remember(runtime.trafficHistory) { runtime.trafficHistory.map { it.downBps } }

                    StackedDualSpeedStream(
                        downLabel = "↓ ${s.download}",
                        downNumber = downV,
                        downUnit = downU,
                        upLabel = "↑ ${s.upload}",
                        upNumber = upV,
                        upUnit = upU,
                        downSamples = downSamples,
                        upSamples = upSamples,
                        downColor = c.accent,
                        upColor = c.amber,
                        warmingUp = warmingUp,
                        modifier = Modifier
                            .weight(0.92f)
                            .fillMaxHeight()
                            .padding(start = 6.dp),
                    )
                } else {
                    val takeover = when {
                        settings.tunEnabled && settings.systemProxy -> "TUN + 系统代理"
                        settings.tunEnabled -> "TUN 网卡"
                        settings.systemProxy -> "系统代理"
                        else -> "仅本地端口"
                    }
                    val modeName = when (settings.mode) {
                        ProxyMode.RULE -> "智能分流"
                        ProxyMode.GLOBAL -> "全局代理"
                        ProxyMode.DIRECT -> "直连模式"
                    }
                    Column(
                        modifier = Modifier
                            .weight(0.9f)
                            .padding(start = 28.dp, end = 24.dp, top = 20.dp, bottom = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        HeroIdleRow("本地端口", "127.0.0.1:${settings.mixedPort}", mono = true)
                        HeroIdleRow("接管方式", takeover)
                        HeroIdleRow("出站模式", modeName)
                    }
                }
            }
        }

        // 2. Row 2: Compact Control Strip (Outbound Mode + System Proxy + TUN)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SoftSurface(
                modifier = Modifier.weight(1.3f).fillMaxHeight(),
                radius = 14.dp,
                padding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("出站模式", style = WispDesktopType.bodyStrong, color = c.ink)
                    SlidingSegmentedControl(
                        items = listOf(
                            ProxyMode.RULE to "智能",
                            ProxyMode.GLOBAL to "全局",
                            ProxyMode.DIRECT to "直连",
                        ),
                        selected = settings.mode,
                        onSelect = { graph.controller.setMode(it) },
                    )
                }
            }

            SoftSurface(
                modifier = Modifier.weight(0.95f).fillMaxHeight(),
                radius = 14.dp,
                padding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().fillMaxHeight(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(s.systemProxy, style = WispDesktopType.bodyStrong, color = c.ink)
                        Text(settings.mixedPort.toString(), style = WispDesktopType.mono, color = c.quiet)
                    }
                    WispDesktopSwitch(
                        checked = settings.systemProxy,
                        onCheckedChange = { graph.controller.setSystemProxy(it) },
                    )
                }
            }

            val elevated = remember { WindowsPrivilege.isElevated() }
            SoftSurface(
                modifier = Modifier.weight(0.95f).fillMaxHeight(),
                radius = 14.dp,
                padding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().fillMaxHeight(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(s.tunVirtualNic, style = WispDesktopType.bodyStrong, color = c.ink)
                        if (!elevated && !runtime.tunServiceInstalled) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                TextActionLink(
                                    text = "安装服务",
                                    onClick = {
                                        scope.launch {
                                            graph.tunService.installService()
                                                .onSuccess {
                                                    graph.controller.refreshTunServiceStatus()
                                                    toast.success("TUN 服务已就绪，可直接开启")
                                                }
                                                .onFailure { toast.warning(it.message ?: "安装 TUN 服务失败") }
                                        }
                                    },
                                )
                                TextActionLink(
                                    text = s.relaunchAdmin,
                                    color = c.mid,
                                    onClick = {
                                        WindowsPrivilege.relaunchElevated()
                                            .onSuccess {
                                                graph.shutdownBlocking()
                                                kotlin.system.exitProcess(0)
                                            }
                                            .onFailure { toast.warning(it.message ?: s.tunNeedsAdmin) }
                                    },
                                )
                            }
                        }
                    }
                    WispDesktopSwitch(
                        checked = settings.tunEnabled,
                        onCheckedChange = { enable ->
                            if (!WindowsPrivilege.canSetTun(enable, elevated, runtime.tunServiceInstalled)) {
                                toast.warning("开启 TUN 需先安装 TUN 服务或以管理员身份运行")
                            } else {
                                graph.controller.setTunEnabled(enable)
                            }
                        },
                    )
                }
            }
        }

        // 3. Row 3: 3-Column Elevated Bento (Connectivity 2x2 / Session Usage / Active Profile)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Card 1: 连通性测试 (2x2 Micro-Grid with Calibrated HTTPS Latency Thresholds)
            SoftSurface(
                modifier = Modifier.weight(1.12f).fillMaxHeight(),
                padding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(s.connectivityTest, style = WispDesktopType.eyebrow, color = c.mid)
                    TextActionLink(s.testLatency, onClick = { graph.controller.runConnectivityProbes() })
                }

                val rows = remember(runtime.probes) { runtime.probes.chunked(2) }
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    rows.forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            pair.forEach { probe ->
                                ConnectivityMicroTile(
                                    probe = probe,
                                    onClick = { graph.controller.runConnectivityProbes() },
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                )
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }

            // Card 2: 会话用量
            SoftSurface(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                padding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
            ) {
                val totalBytes = (runtime.totalDownloadBytes + runtime.totalUploadBytes).coerceAtLeast(0L)
                val proxyShare = recentProxyPercent(runtime.proxyBytes, runtime.directBytes)

                Row(
                    Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(s.sessionUsage, style = WispDesktopType.eyebrow, color = c.mid)
                    Text(
                        text = if (runtime.coreMemoryBytes > 0L) "${s.memoryPrefix} ${DesktopFormat.bytes(runtime.coreMemoryBytes)}" else if (runtime.isRunning) s.statusRunning else s.statusReady,
                        style = WispDesktopType.small,
                        color = c.quiet,
                    )
                }

                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(DesktopFormat.bytes(totalBytes), style = WispDesktopType.metric, color = c.ink)
                    Text(
                        text = if (proxyShare != null) "近期代理 $proxyShare%" else if (runtime.isRunning) "统计中" else "待连接",
                        style = WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = if (proxyShare != null || runtime.isRunning) c.accent else c.quiet,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp, bottom = 14.dp)
                        .height(7.dp)
                        .clip(CircleShape)
                        .background(c.track),
                ) {
                    val pFrac = ((proxyShare ?: 0) / 100f).coerceIn(0f, 1f)
                    if (pFrac > 0f) {
                        Box(
                            Modifier
                                .fillMaxHeight()
                                .weight(pFrac)
                                .clip(CircleShape)
                                .background(Brush.horizontalGradient(listOf(c.accentTop, c.accentBot))),
                        )
                    }
                    val dFrac = (1f - pFrac).coerceAtLeast(0.001f)
                    Box(Modifier.fillMaxHeight().weight(dFrac))
                }

                Spacer(Modifier.weight(1f))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    val stats = runtime.recentUsageStats()
                    stats.forEachIndexed { index, (label, value) ->
                        UsageMiniStat(label, value, alignEnd = index == stats.lastIndex)
                    }
                }
            }

            // Card 3: 当前配置
            SoftSurface(
                modifier = Modifier.weight(0.92f).fillMaxHeight(),
                padding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("当前配置", style = WispDesktopType.eyebrow, color = c.mid)
                    TextActionLink("切换 ›", onClick = onOpenImportProfile)
                }

                Text(
                    text = activeProfile?.meta?.name ?: "未导入配置",
                    style = WispDesktopType.heading.copy(fontSize = 17.sp),
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (activeProfile != null) "默认出站  $cleanNodeTitle" else "导入订阅或节点链接即可启动",
                    style = WispDesktopType.caption,
                    color = c.mid,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                Spacer(Modifier.weight(1f))

                val quota = activeProfile?.meta?.quota
                if (quota != null && (quota.hasQuota || quota.hasExpire)) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (quota.hasQuota) {
                            val ratio = quota.usedRatio
                            val usedStr = DesktopFormat.bytes(quota.usedBytes ?: 0L)
                            val totalStr = DesktopFormat.bytes(quota.total ?: 0L)
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("$usedStr / $totalStr", style = WispDesktopType.small, color = c.mid)
                                quota.remainingDays()?.let { d ->
                                    Text(
                                        text = s.formatDaysLeft(d),
                                        style = WispDesktopType.small,
                                        color = if (d <= 3L) c.amber else c.quiet,
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(CircleShape)
                                    .background(c.track),
                            ) {
                                if (ratio > 0f) {
                                    Box(
                                        Modifier
                                            .fillMaxHeight()
                                            .weight(ratio.coerceAtLeast(0.02f))
                                            .clip(CircleShape)
                                            .background(if (ratio > 0.9f) c.amber else c.accent),
                                    )
                                }
                                val rem = (1f - ratio).coerceAtLeast(0.001f)
                                Box(Modifier.fillMaxHeight().weight(rem))
                            }
                        } else {
                            quota.remainingDays()?.let { d ->
                                Text(
                                    text = s.formatDaysLeft(d),
                                    style = WispDesktopType.small,
                                    color = if (d <= 3L) c.amber else c.quiet,
                                )
                            }
                        }
                    }
                } else {
                    Spacer(Modifier.height(14.dp))
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = activeProfile?.let { "${it.meta.nodeCount} 个可用节点" } ?: "0 个节点",
                        style = WispDesktopType.caption,
                        color = c.quiet,
                    )
                    if (activeNode != null) {
                        Text(
                            text = activeNode.type.uppercase(),
                            style = WispDesktopType.monoStrong,
                            color = if (runtime.isRunning) c.success else c.accent,
                        )
                    }
                }
            }
        }

        // 4. Row 4: 2:1 Bottom Split (Recent Connections with Restrained App Icons + Proxy Groups Quick View)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SoftSurface(
                modifier = Modifier.weight(1.75f).fillMaxHeight(),
                padding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(s.recentConnections, style = WispDesktopType.eyebrow, color = c.mid)
                        if (runtime.connections.isNotEmpty()) {
                            Text(
                                text = "${runtime.connections.size} ${s.activeUnit}",
                                style = WispDesktopType.small,
                                color = c.quiet,
                            )
                        }
                    }
                    TextActionLink(s.viewAll, onClick = onOpenActivity)
                }

                val rows = (if (runtime.connections.isNotEmpty()) runtime.connections else runtime.recentHistory).take(6)
                if (rows.isEmpty()) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 40.dp), contentAlignment = Alignment.Center) {
                        Text(
                            text = if (runtime.isRunning) "暂无活跃连接" else "启动代理后，此处将实时呈现连接活动",
                            style = WispDesktopType.caption,
                            color = c.quiet,
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        rows.forEach { conn ->
                            val hoverSrc = remember { MutableInteractionSource() }
                            val hovered by hoverSrc.collectIsHoveredAsState()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(if (hovered) c.rowHover else Color.Transparent)
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .hoverable(hoverSrc)
                                    .clickable(interactionSource = hoverSrc, indication = null, onClick = onOpenActivity)
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1.2f),
                                ) {
                                    WindowsAppBadge(
                                        processName = conn.process,
                                        processPath = conn.processPath,
                                        size = 20.dp,
                                    )
                                    Text(
                                        text = conn.process,
                                        style = WispDesktopType.monoStrong,
                                        color = c.ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                Text(
                                    text = conn.host,
                                    style = WispDesktopType.body,
                                    color = c.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1.35f),
                                )
                                Text(
                                    text = DesktopFormat.formatRuleLabel(conn.rule, conn.rulePayload),
                                    style = WispDesktopType.caption,
                                    color = c.quiet,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(0.8f),
                                )
                                val outColor = when {
                                    conn.isReject -> c.red
                                    conn.isDirect -> c.mid
                                    else -> c.accent
                                }
                                val outLabel = when {
                                    conn.isReject -> "拦截"
                                    conn.isDirect -> "直连"
                                    else -> conn.displayOutbound
                                }
                                Text(
                                    text = outLabel,
                                    style = if (conn.isDirect) WispDesktopType.body else WispDesktopType.bodyStrong,
                                    color = outColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(0.95f),
                                )
                                Text(
                                    text = DesktopFormat.bytes(conn.downloadBytes + conn.uploadBytes),
                                    style = WispDesktopType.bodyStrong,
                                    color = if (conn.isReject) c.quiet else c.ink,
                                    textAlign = TextAlign.End,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.width(70.dp),
                                )
                            }
                        }
                    }
                }
            }

            // Right: 策略组快览
            SoftSurface(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                padding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(s.proxyGroupsQuick, style = WispDesktopType.eyebrow, color = c.mid)
                    TextActionLink(s.tr("全部 ›", "All ›"), onClick = { onOpenProxies(null) })
                }

                val groups = activeProfile?.config?.groups.orEmpty().take(4)
                val nodesById = remember(activeProfile?.config?.nodes) {
                    activeProfile?.config?.nodes.orEmpty().associateBy { it.id }
                }
                val groupsById = remember(activeProfile?.config?.groups) {
                    activeProfile?.config?.groups.orEmpty().associateBy { it.id }
                }

                if (groups.isEmpty()) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 40.dp), contentAlignment = Alignment.Center) {
                        Text(s.tr("暂无策略组", "No proxy groups"), style = WispDesktopType.caption, color = c.quiet)
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        groups.forEach { group ->
                            val targetId = group.selectedMember(activeProfile?.meta?.selections.orEmpty())
                            val targetLabel = targetId?.let { id ->
                                nodesById[id]?.let { DesktopFormat.cleanNodeName(it.name, DesktopFormat.regionCode(it.name)) }
                                    ?: groupsById[id]?.name
                                    ?: DesktopFormat.resolveOutboundTag(id, emptyMap(), emptyMap())
                            } ?: if (group.type == GroupType.URL_TEST) s.tr("自动测速选择", "Auto lowest latency") else s.tr("未选择", "None")
                            val canInlinePick = group.type == GroupType.SELECT && group.members.size > 1 && activeProfile != null
                            val isExpanded = canInlinePick && expandedGroupId == group.id
                            val hover = remember(group.id) { MutableInteractionSource() }
                            val hovered by hover.collectIsHoveredAsState()
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(if (hovered && !isExpanded) c.rowHover else c.surfaceSubtle)
                                    .border(0.75.dp, if (isExpanded) c.accent.copy(alpha = 0.45f) else c.surfaceBorder, RoundedCornerShape(11.dp)),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .hoverable(hover)
                                        .clickable(interactionSource = hover, indication = null) {
                                            if (canInlinePick) {
                                                expandedGroupId = if (isExpanded) null else group.id
                                            } else {
                                                onOpenProxies(group.id)
                                            }
                                        }
                                        .padding(horizontal = 11.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    ProxyGroupSemanticIcon(group = group, size = 28.dp)
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                        Text(
                                            text = group.name,
                                            style = WispDesktopType.bodyStrong,
                                            color = c.ink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = targetLabel,
                                            style = WispDesktopType.small,
                                            color = c.mid,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Text(
                                        text = if (isExpanded) "▾" else "›",
                                        style = WispDesktopType.bodyStrong,
                                        color = if (isExpanded) c.accent else c.quiet,
                                    )
                                }
                                AnimatedVisibility(
                                    visible = isExpanded,
                                    enter = expandVertically() + fadeIn(),
                                    exit = shrinkVertically() + fadeOut(),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 10.dp, end = 10.dp, bottom = 9.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Box(Modifier.fillMaxWidth().height(0.75.dp).background(c.surfaceBorder))
                                        Spacer(Modifier.height(2.dp))
                                        group.members.take(6).forEach { memberId ->
                                            val memberName = nodesById[memberId]?.let {
                                                DesktopFormat.cleanNodeName(it.name, DesktopFormat.regionCode(it.name))
                                            } ?: groupsById[memberId]?.name
                                                ?: DesktopFormat.resolveOutboundTag(memberId, emptyMap(), emptyMap())
                                            val selected = memberId == targetId
                                            val delayMs = runtime.nodeDelays[memberId]?.takeIf { it > 0 }
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(7.dp))
                                                    .background(if (selected) c.accentSoft else Color.Transparent)
                                                    .pointerHoverIcon(PointerIcon.Hand)
                                                    .clickable {
                                                        if (!selected && activeProfile != null) {
                                                            graph.controller.selectNode(activeProfile.meta, group.id, memberId)
                                                        }
                                                        expandedGroupId = null
                                                    }
                                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(
                                                    text = memberName,
                                                    style = if (selected) WispDesktopType.small.copy(fontWeight = FontWeight.SemiBold) else WispDesktopType.small,
                                                    color = if (selected) c.accent else c.ink,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                if (delayMs != null) {
                                                    Text(
                                                        text = "${delayMs}ms",
                                                        style = WispDesktopType.mono.copy(fontSize = 10.5.sp),
                                                        color = if (delayMs < 180) c.success else if (delayMs < 420) c.amber else c.red,
                                                    )
                                                }
                                            }
                                        }
                                        if (group.members.size > 6) {
                                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                                                TextActionLink(
                                                    text = s.tr("查看全部 ${group.members.size} 个 ›", "All ${group.members.size} ›"),
                                                    color = c.accent,
                                                    onClick = { onOpenProxies(group.id) },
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
    }
}

@Composable
private fun ConnectivityMicroTile(
    probe: ConnectivityProbe,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalDesktopColors.current
    val hover = remember(probe.name) { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val (valText, valColor) = when {
        probe.testing -> "检测中" to c.accent
        probe.failed -> "超时" to c.quiet
        probe.latencyMs != null -> "${probe.latencyMs} ms" to when {
            probe.latencyMs < 280 -> c.success
            probe.latencyMs < 650 -> c.accent
            probe.latencyMs < 1200 -> c.amber
            else -> c.red
        }
        else -> "—" to c.quiet
    }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (hovered) c.rowHover else c.surfaceSubtle)
            .border(0.75.dp, c.surfaceBorder, RoundedCornerShape(10.dp))
            .pointerHoverIcon(PointerIcon.Hand)
            .hoverable(hover)
            .clickable(interactionSource = hover, indication = null, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f),
        ) {
            ConnectivityBrandIcon(probeName = probe.name, size = 18.dp)
            Text(
                text = probe.name,
                style = WispDesktopType.caption.copy(fontWeight = FontWeight.Medium),
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(6.dp))
        if (probe.testing) {
            DesktopCometSpinner(
                size = 12.dp, color = c.accent, strokeWidth = 1.6.dp,
                modifier = Modifier.semantics { stateDescription = valText },
            )
        } else {
            Text(
                text = valText,
                style = WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold),
                color = valColor,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun HeroIdleRow(label: String, value: String, mono: Boolean = false) {
    val c = LocalDesktopColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = WispDesktopType.small, color = c.quiet)
        Text(
            value,
            style = if (mono) WispDesktopType.monoStrong else WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold),
            color = c.ink,
        )
    }
}

@Composable
private fun UsageMiniStat(label: String, value: String, alignEnd: Boolean = false) {
    val c = LocalDesktopColors.current
    Column(
        horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(label, style = WispDesktopType.small, color = c.quiet)
        Text(value, style = WispDesktopType.bodyStrong, color = c.ink)
    }
}
