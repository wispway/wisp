package com.wisp.app.feature.home

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppSettings
import com.wisp.app.data.LanAddressResolver
import com.wisp.app.data.ProbeOutcome
import com.wisp.app.feature.proxy.generateQrBitmap
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LaterButton
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.StatusDot
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.ToggleRow
import com.wisp.app.ui.WispDraggableReorderPanel
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispLatencyBadge
import com.wisp.app.ui.WispLoadingRow
import com.wisp.app.ui.WispToggle
import com.wisp.app.ui.WispType
import com.wisp.app.ui.rowPressFeedback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class QuickServiceProbe(
    val id: String,
    val label: String,
    val url: String,
    val acceptAnyHttp: Boolean = false,
)

private val QUICK_SERVICE_PROBES = listOf(
    QuickServiceProbe("google", "Google", "https://www.gstatic.com/generate_204"),
    QuickServiceProbe("github", "GitHub", "https://api.github.com/zen", acceptAnyHttp = true),
    QuickServiceProbe("openai", "OpenAI", "https://api.openai.com/v1/models", acceptAnyHttp = true),
    QuickServiceProbe("youtube", "YouTube", "https://www.youtube.com/generate_204"),
)

private sealed interface QuickProbeResult {
    data object Idle : QuickProbeResult
    data object Testing : QuickProbeResult
    data class Ok(val ms: Int) : QuickProbeResult
    data object Failed : QuickProbeResult
}

/**
 * On-demand Service Status Mini-Card (`常用服务状态`, v2.2.0):
 * Pure tap-to-probe through the active proxy node (or direct when in Direct mode); zero background polling.
 */
@Composable
internal fun WispServiceProbesCard(
    graph: AppGraph,
    live: Boolean,
    direct: Boolean,
    onLongClick: (() -> Unit)? = null,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val results = remember { mutableStateMapOf<String, QuickProbeResult>() }
    var busy by remember { mutableStateOf(false) }

    fun runAll() {
        if (busy) return
        val nodeId = if (live && !direct) graph.controller.activeProxyForDiagnostics()?.nodeId else null
        if (!live && !direct) return
        busy = true
        QUICK_SERVICE_PROBES.forEach { results[it.id] = QuickProbeResult.Testing }
        scope.launch {
            try {
                coroutineScope {
                    QUICK_SERVICE_PROBES.map { target ->
                        async {
                            val outcome = if (nodeId != null) {
                                graph.nodeProbe.fetch(nodeId, target.url, timeoutMs = 4_500L, method = "HEAD", maxBodyBytes = 0)
                            } else {
                                graph.nodeProbe.fetchDirect(target.url, timeoutMs = 4_500L, method = "HEAD", maxBodyBytes = 0)
                            }
                            val res = when (outcome) {
                                is ProbeOutcome.Ok -> {
                                    val okStatus = if (target.acceptAnyHttp) outcome.response.status in 200..499
                                    else outcome.response.status in 200..399
                                    if (okStatus) QuickProbeResult.Ok(outcome.response.elapsedMs.toInt().coerceAtLeast(1))
                                    else QuickProbeResult.Failed
                                }
                                is ProbeOutcome.Failed -> QuickProbeResult.Failed
                            }
                            results[target.id] = res
                        }
                    }.awaitAll()
                }
            } finally {
                busy = false
            }
        }
    }

    Panel(padding = PaddingValues(0.dp), shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .then(
                        if (onLongClick != null) {
                            Modifier.rowPressFeedback(onClick = { if (live || direct) runAll() }, onLongClick = onLongClick)
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val s = com.wisp.app.ui.LocalAppStrings.current
                Icon(WispIcons.Globe, contentDescription = null, tint = c.mid, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(7.dp))
                Text(
                    s.tr("常用服务状态", "Service Reachability"),
                    style = WispType.bodyStrong.copy(fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold),
                    color = c.ink,
                    modifier = Modifier.weight(1f),
                )
                if (busy) {
                    SmallSpinner(size = 14.dp, color = c.accent)
                } else {
                    Text(
                        text = if (live || direct) s.tr("一键探活", "Test All") else s.tr("连接后可测", "Connect to test"),
                        style = WispType.badge,
                        color = if (live || direct) c.accent else c.quiet,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (live || direct) c.focus else c.neutralBg)
                            .then(if (live || direct) Modifier.rowPressFeedback(onClick = ::runAll) else Modifier)
                            .padding(horizontal = 9.dp, vertical = 3.5.dp),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                QUICK_SERVICE_PROBES.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        pair.forEach { target ->
                            val st = results[target.id] ?: QuickProbeResult.Idle
                            val tileShape = RoundedCornerShape(14.dp)
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(tileShape)
                                    .background(c.tile)
                                    .then(if (live || direct) Modifier.rowPressFeedback(onClick = ::runAll) else Modifier)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    target.label,
                                    style = WispType.label.copy(fontWeight = FontWeight.Medium),
                                    color = c.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                when (st) {
                                    QuickProbeResult.Testing -> WispLatencyBadge(delayMs = null, testing = true)
                                    is QuickProbeResult.Ok -> WispLatencyBadge(delayMs = st.ms)
                                    QuickProbeResult.Failed -> WispLatencyBadge(delayMs = null, down = true)
                                    QuickProbeResult.Idle -> Text("—", style = WispType.caption, color = c.quiet)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Quick LAN Proxy Sharing Card (`局域网共享`, v2.2.0):
 * Shows live LAN IPv4:Port, direct toggle, copy action, and 1-tap QR code sheet for nearby devices.
 */
@Composable
internal fun WispLanShareCard(
    graph: AppGraph,
    settings: AppSettings,
    live: Boolean,
    sheets: SheetController,
    onLongClick: (() -> Unit)? = null,
) {
    val c = LocalWispColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var lanIps by remember { mutableStateOf<List<String>>(emptyList()) }
    var toggling by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(settings.allowLan, live) {
        lanIps = withContext(Dispatchers.IO) { LanAddressResolver.localIpv4Addresses() }
    }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_400)
            copied = false
        }
    }

    val s = com.wisp.app.ui.LocalAppStrings.current
    val primaryIp = lanIps.firstOrNull()
    val port = settings.mixedPort
    val endpointText = primaryIp?.let { "$it:$port" } ?: s.tr("未检测到局域网 IP", "No LAN IP detected")

    Panel(padding = PaddingValues(0.dp), shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .then(
                        if (onLongClick != null) {
                            Modifier.rowPressFeedback(
                                onClick = {
                                    if (!toggling) {
                                        toggling = true
                                        scope.launch {
                                            graph.controller.saveNetworkSettings { it.copy(allowLan = !settings.allowLan) }
                                            toggling = false
                                        }
                                    }
                                },
                                onLongClick = onLongClick,
                            )
                        } else {
                            Modifier
                        },
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(WispIcons.Wifi, contentDescription = null, tint = if (settings.allowLan) c.accent else c.mid, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(7.dp))
                Text(
                    s.tr("局域网共享", "LAN Proxy Sharing"),
                    style = WispType.bodyStrong.copy(fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold),
                    color = c.ink,
                    modifier = Modifier.weight(1f),
                )
                if (toggling) {
                    SmallSpinner(size = 15.dp, color = c.accent)
                } else {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .rowPressFeedback(
                                onClick = {
                                    toggling = true
                                    scope.launch {
                                        graph.controller.saveNetworkSettings { it.copy(allowLan = !settings.allowLan) }
                                        toggling = false
                                    }
                                },
                                role = Role.Switch,
                                checked = settings.allowLan,
                                stateDescription = if (settings.allowLan) "已开启" else "已关闭",
                            )
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                    ) {
                        WispToggle(checked = settings.allowLan)
                    }
                }
            }
            Spacer(Modifier.height(9.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.tile)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusDot(
                            tone = when {
                                settings.allowLan && live && primaryIp != null -> StatusTone.SUCCESS
                                settings.allowLan -> StatusTone.ACCENT
                                else -> StatusTone.NEUTRAL
                            },
                            size = 6.dp,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            endpointText,
                            style = WispType.stat.copy(fontSize = 15.sp),
                            color = if (primaryIp != null) c.ink else c.mid,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (primaryIp != null) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "HTTP / SOCKS5",
                            style = WispType.caption.copy(fontSize = 11.5.sp),
                            color = c.mid,
                            maxLines = 1,
                        )
                    }
                }
                if (primaryIp != null) {
                    RowAction(
                        text = if (copied) s.tr("已复制", "Copied") else s.tr("复制", "Copy"),
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            if (runCatching { cm?.setPrimaryClip(ClipData.newPlainText("lan-proxy", endpointText)) }.isSuccess) {
                                copied = true
                            }
                        },
                    )
                    Spacer(Modifier.width(6.dp))
                    IconTool(
                        icon = WispIcons.QrCode,
                        label = s.tr("局域网二维码", "LAN QR Code"),
                        tint = c.accent,
                        onClick = {
                            sheets.open(SheetSpec("lan-share-qr") { ctl ->
                                LanShareQrSheet(ip = primaryIp, port = port, controller = ctl)
                            })
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun LanShareQrSheet(
    ip: String,
    port: Int,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val s = com.wisp.app.ui.LocalAppStrings.current
    val proxyUri = "http://$ip:$port"
    var bitmap by remember(proxyUri) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(proxyUri) {
        bitmap = withContext(Dispatchers.Default) { generateQrBitmap(proxyUri, 640) }
    }

    SheetHeader(
        title = s.tr("局域网共享", "LAN Proxy Sharing"),
        subtitle = s.tr("开启后允许同局域网设备接入", "Allow devices on the same LAN to connect"),
        controller = controller,
    )
    SheetPanel {
        Box(
            modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = bitmap
            if (bmp == null) {
                WispLoadingRow(s.tr("正在生成二维码…", "Generating QR code…"))
            } else {
                Box(
                    modifier = Modifier
                        .size(216.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color.White)
                        .border(0.5.dp, c.cardBorder, RoundedCornerShape(18.dp))
                        .padding(14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = s.tr("局域网代理二维码", "LAN proxy QR code"),
                        modifier = Modifier.size(188.dp),
                    )
                }
            }
        }
        InsetDivider(16.dp)
        SheetRow(title = s.tr("地址", "Address"), value = ip)
        InsetDivider(16.dp)
        SheetRow(title = s.tr("端口", "Port"), value = port.toString())
    }
}

/**
 * Modular Dashboard Card Drag-Reorder & Visibility Editor (`编排首页卡片`, v2.2.1):
 * Uses a 6-dot `⋮⋮` drag handle for vertical drag-to-reorder and per-module toggles.
 */
@Composable
fun DashboardLayoutSheet(
    graph: AppGraph,
    settings: AppSettings,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val s = com.wisp.app.ui.LocalAppStrings.current
    val scope = rememberCoroutineScope()
    val liveSettings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = settings)
    val order = remember(liveSettings.dashboardCardOrder) {
        AppSettings.normalizeDashboardOrder(liveSettings.dashboardCardOrder)
    }

    val moduleLabels = remember(s.isEnglish) {
        mapOf(
            AppSettings.MODULE_SPEED to s.tr("网络速率", "Network Speed"),
            AppSettings.MODULE_OUTBOUND to s.tr("出站模式", "Outbound Mode"),
            AppSettings.MODULE_BENTO_PRIMARY to s.tr("默认代理与配置", "Default Proxy & Profile"),
            AppSettings.MODULE_BENTO_SECONDARY to s.tr("连通性测试与今日用量", "Latency Test & Today"),
            AppSettings.MODULE_SERVICE_PROBES to s.tr("常用服务状态", "Service Reachability"),
            AppSettings.MODULE_LAN_SHARE to s.tr("局域网共享", "LAN Proxy Sharing"),
            AppSettings.MODULE_PINNED_SERVICES to s.tr("首页快捷服务", "Pinned Services"),
        )
    }

    SheetHeader(title = s.tr("编排首页卡片", "Dashboard Layout"), controller = controller)

    GroupTitle(s.tr("拖动排序与显示", "Order & Visibility"), top = 0.dp, bottom = 6.dp)
    WispDraggableReorderPanel(
        items = order,
        keyOf = { it },
        onCommitOrder = { next ->
            scope.launch { graph.settingsStore.setDashboardCardOrder(next) }
        },
    ) { key, _, dragHandle ->
        val visible = key !in liveSettings.hiddenDashboardCards
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .padding(start = 6.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            dragHandle()
            Spacer(Modifier.width(4.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    moduleLabels[key] ?: key,
                    style = WispType.bodyStrong,
                    color = if (visible) c.ink else c.mid,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (key == AppSettings.MODULE_SPEED) {
                    Text(
                        s.tr("连接后显示", "Shown while connected"),
                        style = WispType.caption,
                        color = c.quiet,
                        maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .rowPressFeedback(
                        onClick = {
                            val next = if (!visible) liveSettings.hiddenDashboardCards - key
                            else liveSettings.hiddenDashboardCards + key
                            scope.launch { graph.settingsStore.setHiddenDashboardCards(next) }
                        },
                        role = Role.Switch,
                        checked = visible,
                        stateDescription = if (visible) s.tr("已显示", "Visible") else s.tr("已隐藏", "Hidden"),
                    )
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            ) {
                WispToggle(checked = visible)
            }
        }
    }

    GroupTitle(s.tr("细节显示", "Details"), top = 14.dp, bottom = 6.dp)
    val detailToggles = listOf(
        AppSettings.CARD_HERO_EGRESS to s.tr("首页出口信息", "Hero Egress IP"),
        AppSettings.CARD_PROFILE to s.tr("当前配置卡片", "Profile Card"),
        AppSettings.CARD_CONNECTIVITY to s.tr("连通性测试卡片", "Latency Test Card"),
        AppSettings.CARD_USAGE to s.tr("今日用量卡片", "Today Usage Card"),
        AppSettings.CARD_LAST_SESSION to s.tr("待机上次会话", "Last Session Summary"),
    )
    SheetPanel {
        detailToggles.forEachIndexed { idx, (key, label) ->
            if (idx > 0) InsetDivider(16.dp)
            val visible = key !in liveSettings.hiddenDashboardCards
            ToggleRow(
                title = label,
                checked = visible,
                onChange = { show ->
                    val next = if (show) liveSettings.hiddenDashboardCards - key
                    else liveSettings.hiddenDashboardCards + key
                    scope.launch { graph.settingsStore.setHiddenDashboardCards(next) }
                },
            )
        }
    }

    val isCustom = order != AppSettings.DEFAULT_DASHBOARD_ORDER || liveSettings.hiddenDashboardCards.isNotEmpty()
    if (isCustom) {
        LaterButton(
            text = s.tr("恢复默认布局", "Reset Layout"),
            onClick = {
                scope.launch {
                    graph.settingsStore.setDashboardCardOrder(AppSettings.DEFAULT_DASHBOARD_ORDER)
                    graph.settingsStore.setHiddenDashboardCards(emptySet())
                }
            },
        )
    }
}
