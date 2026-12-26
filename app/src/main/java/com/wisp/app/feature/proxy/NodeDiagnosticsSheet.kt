package com.wisp.app.feature.proxy

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.service.ConnPhase
import com.wisp.app.ui.ChoiceChip
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalWispAnimationsEnabled
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.WispTextField
import com.wisp.app.ui.WispType
import com.wisp.app.ui.effectiveMotionMs
import com.wisp.core.model.Node
import com.wisp.core.policy.BundledServiceCatalog
import com.wisp.core.policy.ServiceProbeStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Layered node testing sheet (v1.10.0):
 * - Tier 1 (Lightweight): HTTP latency burst + jitter/loss + exit IP/ISP/ASN + IPv4/IPv6 + service reachability.
 * - Tier 2 (Explicit on-demand): bounded download throughput (5 MB cap) + real SOCKS5 UDP relay check.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NodeDiagnosticsSheet(
    graph: AppGraph,
    profileId: String,
    node: Node,
    outboundTag: String,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val state by graph.controller.state.collectAsStateWithLifecycle()
    val testState by graph.nodeTestStore.state.collectAsStateWithLifecycle()
    val snap = remember(testState, profileId, node.id) { graph.nodeTestStore.snapshot(profileId, node.id) }
    val effectiveOutboundTag = remember(state.phase, state.runningProfileId, state.activeCustomGroups, profileId, node.id, outboundTag) {
        when {
            state.phase != ConnPhase.CONNECTED -> null
            state.runningProfileId == profileId -> outboundTag
            else -> state.activeCustomGroups.groups
                .asSequence()
                .flatMap { it.members.asSequence() }
                .firstOrNull { it.sourceProfileId == profileId && it.sourceNodeId == node.id }
                ?.outboundTag
        }
    }
    val canProbe = effectiveOutboundTag != null

    var busyStep by remember { mutableStateOf<String?>(null) }
    var probeProgress by remember { mutableFloatStateOf(0f) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }
    var liveMbps by remember { mutableStateOf<Double?>(null) }
    var selectedServices by remember { mutableStateOf(listOf("chatgpt", "youtube", "netflix", "github")) }
    var customUrl by rememberSaveable { mutableStateOf("") }
    var customResult by remember { mutableStateOf<String?>(null) }

    val catalog = remember { BundledServiceCatalog.data }
    val selectableServices = remember(catalog) {
        catalog.services.filter {
            it.id in setOf("chatgpt", "claude", "gemini", "youtube", "netflix", "disney", "github", "telegram")
        }
    }

    SheetHeader(title = "节点综合检测", subtitle = node.name, controller = controller)

    if (!canProbe) {
        SheetPanel {
            SheetRow(title = "请先连接当前配置", subtitle = "所有检测均通过该节点的独立测速通道发出")
        }
        Spacer(Modifier.height(12.dp))
    }

    SheetPanel {
        val latencyVal = when {
            snap?.avgLatencyMs != null -> buildString {
                append("${snap.avgLatencyMs} ms")
                snap.jitterMs?.let { append("  抖动 $it ms") }
                if (snap.lossPercent > 0) append("  丢包 ${snap.lossPercent}%")
            }
            snap != null && snap.lossPercent >= 100 -> "无响应"
            else -> "未检测"
        }
        SheetRow(title = "延迟与抖动", value = latencyVal)
        InsetDivider(16.dp)
        val exitVal = when {
            snap?.exitIp != null -> listOfNotNull(snap.exitRegion, snap.exitAsn).joinToString("  ").ifBlank { snap.exitIp!! }
            else -> "未检测"
        }
        SheetRow(
            title = "出口与 ASN",
            subtitle = listOfNotNull(snap?.exitIp, snap?.exitIsp).joinToString("  ").takeIf { it.isNotBlank() },
            value = exitVal,
        )
        InsetDivider(16.dp)
        val stackVal = when {
            snap?.ipv4Supported == null && snap?.ipv6Supported == null -> "未检测"
            else -> buildString {
                append("IPv4 ").append(if (snap.ipv4Supported == true) "通" else "不通")
                append("  IPv6 ").append(if (snap.ipv6Supported == true) "通" else "不通")
            }
        }
        SheetRow(title = "双栈支持", value = stackVal)
        InsetDivider(16.dp)
        val udpVal = when (snap?.udpSupported) {
            true -> "支持"
            false -> "不支持"
            null -> "未检测"
        }
        SheetRow(title = "UDP 转发", value = udpVal)
        InsetDivider(16.dp)
        val speedVal = when {
            liveMbps != null -> String.format(Locale.US, "%.1f Mbps", liveMbps)
            snap?.downloadMbps != null -> String.format(Locale.US, "%.1f Mbps", snap.downloadMbps)
            else -> "未测速"
        }
        SheetRow(title = "下载速度", value = speedVal)
    }

    Spacer(Modifier.height(12.dp))
    GroupTitle("服务连通性检测", top = 0.dp, bottom = 6.dp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        selectableServices.forEach { svc ->
            val st = snap?.serviceResults?.get(svc.id)
            val suffix = when (st) {
                ServiceProbeStatus.REACHABLE -> " 正常"
                ServiceProbeStatus.RESTRICTED -> " 受限"
                ServiceProbeStatus.UNREACHABLE -> " 不通"
                null -> ""
            }
            val on = svc.id in selectedServices
            ChoiceChip(
                text = "${svc.name}$suffix",
                selected = on,
                onClick = { selectedServices = if (on) selectedServices - svc.id else selectedServices + svc.id },
            )
        }
    }

    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalAlignment = Alignment.Bottom) {
        WispTextField(
            value = customUrl,
            onValueChange = { customUrl = it; customResult = null },
            label = "自定义网址检测",
            placeholder = "https://example.com",
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        RowAction(
            text = "检测",
            enabled = canProbe && busyStep == null && customUrl.trim().let {
                it.startsWith("https://", true) || it.startsWith("http://", true)
            },
            onClick = {
                val activeTag = effectiveOutboundTag ?: return@RowAction
                val targetUrl = customUrl.trim()
                busyStep = "检测指定网址"
                probeProgress = 0.35f
                scope.launch {
                    try {
                        val res = graph.nodeDiagnosticsEngine.probeServiceForNode(
                            profileId, node.id, activeTag, "custom:$targetUrl", targetUrl,
                        )
                        probeProgress = 1f
                        customResult = when (res) {
                            ServiceProbeStatus.REACHABLE -> "访问正常"
                            ServiceProbeStatus.RESTRICTED -> "访问受限或触发验证"
                            ServiceProbeStatus.UNREACHABLE -> "无法连接"
                        }
                        delay(180)
                    } finally {
                        busyStep = null
                        probeProgress = 0f
                    }
                }
            },
        )
    }
    if (customResult != null) {
        Text(customResult!!, style = WispType.caption, color = c.mid, modifier = Modifier.padding(top = 4.dp, start = 4.dp))
    }

    val isMainProbing = busyStep != null && busyStep != "下载测速中" && busyStep != "UDP 检测中"
    if (isMainProbing) {
        SoftProgressProbeBar(
            label = busyStep!!,
            progress = probeProgress,
            modifier = Modifier.padding(top = 14.dp),
        )
    } else {
        PrimaryButton(
            text = if (snap?.avgLatencyMs != null) "重新综合检测" else "开始轻量综合检测",
            enabled = canProbe && busyStep == null,
            onClick = {
                val activeTag = effectiveOutboundTag ?: return@PrimaryButton
                busyStep = "准备检测"
                probeProgress = 0.08f
                scope.launch {
                    try {
                        graph.nodeDiagnosticsEngine.runLightweightProbe(
                            profileId = profileId,
                            nodeId = node.id,
                            outboundTag = activeTag,
                            serviceIds = selectedServices,
                            checkExitAndStack = true,
                            onProgress = { frac, label ->
                                probeProgress = frac
                                busyStep = label
                            },
                        )
                        probeProgress = 1f
                        delay(240)
                    } finally {
                        busyStep = null
                        probeProgress = 0f
                    }
                }
            },
            modifier = Modifier.padding(top = 14.dp),
        )
    }

    Spacer(Modifier.height(8.dp))
    SheetPanel {
        val testingDownload = busyStep == "下载测速中"
        Column(Modifier.fillMaxWidth()) {
            SheetRow(
                title = "下载测速",
                subtitle = "上限 5 MB / 6 秒，仅手动触发以节省流量",
                value = if (testingDownload) (liveMbps?.let { String.format(Locale.US, "%.1f Mbps", it) } ?: "测速中") else "开始",
                valueColor = if (testingDownload) c.accent else c.mid,
                onClick = if (effectiveOutboundTag != null && busyStep == null) {
                    {
                        val activeTag = effectiveOutboundTag
                        busyStep = "下载测速中"
                        downloadProgress = 0.08f
                        liveMbps = null
                        scope.launch {
                            try {
                                graph.nodeDiagnosticsEngine.runDownloadSpeedTest(
                                    profileId = profileId,
                                    nodeId = node.id,
                                    outboundTag = activeTag,
                                    onProgressMbps = { liveMbps = it },
                                    onProgressFraction = { downloadProgress = it },
                                )
                                downloadProgress = 1f
                                delay(180)
                            } finally {
                                liveMbps = null
                                downloadProgress = 0f
                                busyStep = null
                            }
                        }
                    }
                } else null,
            )
            if (testingDownload) {
                SoftLinearProgressRail(
                    progress = downloadProgress,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                )
            }
        }
        InsetDivider(16.dp)
        val testingUdp = busyStep == "UDP 检测中"
        Column(Modifier.fillMaxWidth()) {
            SheetRow(
                title = "UDP 连通性检测",
                subtitle = "通过 SOCKS5 UDP 转发实测 DNS 响应",
                value = if (testingUdp) "检测中" else "开始",
                valueColor = if (testingUdp) c.accent else c.mid,
                onClick = if (effectiveOutboundTag != null && busyStep == null) {
                    {
                        val activeTag = effectiveOutboundTag
                        busyStep = "UDP 检测中"
                        scope.launch {
                            try {
                                graph.nodeDiagnosticsEngine.runUdpRelayProbe(profileId, node.id, activeTag)
                            } finally {
                                busyStep = null
                            }
                        }
                    }
                } else null,
            )
            if (testingUdp) {
                SoftLinearProgressRail(
                    progress = null,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                )
            }
        }
    }
}

/**
 * Calm, non-clashing soft mist fill progress button for active node diagnostics (v2.2.2):
 * - Neutral recessed surface + smooth soft-tinted fill advancing left-to-right to completion.
 * - Gentle traveling sheen keeps motion alive during longer network probes without percentages
 *   or harsh saturated blue blocks.
 */
@Composable
private fun SoftProgressProbeBar(
    label: String,
    progress: Float,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    val anims = LocalWispAnimationsEnabled.current
    val shape = RoundedCornerShape(14.dp)
    val smoothProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0.06f, 1f),
        animationSpec = tween(
            durationMillis = effectiveMotionMs(420, anims),
            easing = FastOutSlowInEasing,
        ),
        label = "probeMistProgress",
    )
    val sheenPhase = if (anims) {
        val inf = rememberInfiniteTransition(label = "probeMistSheen")
        val phase by inf.animateFloat(
            initialValue = -0.35f,
            targetValue = 1.35f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1_550, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "probeMistSheenX",
        )
        phase
    } else {
        -1f
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(c.track)
            .border(0.6.dp, c.cardBorder, shape),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.matchParentSize()) {
            val fillW = (size.width * smoothProgress).coerceIn(0f, size.width)
            if (fillW > 0f) {
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            c.accent.copy(alpha = if (c.dark) 0.16f else 0.11f),
                            c.accent.copy(alpha = if (c.dark) 0.25f else 0.18f),
                        ),
                        startX = 0f,
                        endX = fillW,
                    ),
                    size = size.copy(width = fillW),
                )
            }
            if (sheenPhase >= -0.35f) {
                val band = size.width * 0.34f
                val cx = size.width * sheenPhase
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color.Transparent,
                            (if (c.dark) Color.White else c.accent).copy(alpha = if (c.dark) 0.08f else 0.09f),
                            Color.Transparent,
                        ),
                        startX = cx - band,
                        endX = cx + band,
                    ),
                    size = size,
                )
            }
            // Whisper 2dp leading progress hairline along the bottom edge for clear left-to-right growth
            val railH = 2.dp.toPx()
            drawRect(
                color = c.accent.copy(alpha = if (c.dark) 0.42f else 0.34f),
                topLeft = Offset(0f, size.height - railH),
                size = size.copy(width = fillW, height = railH),
            )
        }
        Text(
            text = label,
            style = WispType.bodyStrong.copy(fontWeight = FontWeight.Medium),
            color = c.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
}

/** Delicate 2.5dp soft progress rail under Tier-2 on-demand probe rows (download / UDP). */
@Composable
private fun SoftLinearProgressRail(
    progress: Float?,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    val anims = LocalWispAnimationsEnabled.current
    val smooth by animateFloatAsState(
        targetValue = (progress ?: 0f).coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = effectiveMotionMs(260, anims), easing = FastOutSlowInEasing),
        label = "softRailProgress",
    )
    val sweep = if (progress == null && anims) {
        val inf = rememberInfiniteTransition(label = "softRailSweep")
        val x by inf.animateFloat(
            initialValue = -0.35f,
            targetValue = 1.35f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1_250, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "softRailSweepX",
        )
        x
    } else {
        0.5f
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(2.5.dp)
            .clip(CircleShape)
            .background(c.track),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            if (progress != null) {
                val w = (size.width * smooth).coerceIn(0f, size.width)
                drawRect(
                    color = c.accent.copy(alpha = if (c.dark) 0.48f else 0.38f),
                    size = size.copy(width = w),
                )
            } else {
                val band = size.width * 0.36f
                val cx = size.width * sweep
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color.Transparent,
                            c.accent.copy(alpha = if (c.dark) 0.45f else 0.34f),
                            Color.Transparent,
                        ),
                        startX = cx - band,
                        endX = cx + band,
                    ),
                )
            }
        }
    }
}
