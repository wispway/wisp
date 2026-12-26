package com.wisp.app.feature.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.app.data.EgressInfo
import com.wisp.app.data.LastSessionSummary
import com.wisp.app.data.SpeedState
import com.wisp.app.data.TrafficHistory
import com.wisp.app.data.TrafficSnapshot
import com.wisp.app.data.UsageAmount
import com.wisp.app.service.formatBytes
import com.wisp.app.ui.Chevron
import com.wisp.app.ui.LocalWispAnimationsEnabled
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.Pressable
import com.wisp.app.ui.SmoothSparkline
import com.wisp.app.ui.StatusDot
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispType
import com.wisp.app.ui.effectiveMotionMs
import com.wisp.app.ui.formatDurationHms
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.compile.ProxyMode

/**
 * Wisp 2.1 Original Hero Status Card ("Aura Arc" centerpiece):
 * - Single sculpted Start/Stop control anchored inside the right atmospheric arc zone.
 * - Left column maintains consistent rhythm across Idle, Connecting, Live (with optional exit IP), and Paused.
 */
@Composable
internal fun WispHeroStatusCard(
    live: Boolean,
    busy: Boolean,
    paused: Boolean,
    direct: Boolean,
    statusTone: StatusTone,
    elapsedMs: Long,
    pauseRemaining: String?,
    connections: Int,
    activeNodeName: String,
    activeLatency: SpeedState?,
    schemeLabel: String,
    nodeCount: Int,
    egress: EgressInfo?,
    showEgress: Boolean,
    lastSession: LastSessionSummary?,
    onToggleConnection: () -> Unit,
    onCancelPause: () -> Unit,
    onOpenEgress: () -> Unit,
    onOpenConnections: () -> Unit,
) {
    val c = LocalWispColors.current
    val anims = LocalWispAnimationsEnabled.current
    val dur = effectiveMotionMs(320, anims)
    val cardShape = RoundedCornerShape(24.dp)

    val statusText = when {
        paused -> "已暂停"
        busy -> "连接中"
        live && direct -> "直连中"
        live -> "运行中"
        direct -> "直连"
        else -> "待机"
    }
    val statusPillBg = when {
        paused -> c.warnBg
        live -> c.successBg
        busy -> c.focus
        else -> c.neutralBg
    }
    val statusPillFg = when {
        paused -> c.warn
        live -> c.success
        busy -> c.accent
        else -> c.mid
    }

    val backdropTintTarget = when {
        paused -> c.warn
        live -> c.success
        busy -> c.accent
        else -> c.accent
    }
    val backdropTint by animateColorAsState(backdropTintTarget, tween(dur), label = "heroBackdropColor")
    val expansion by animateFloatAsState(
        targetValue = if (live || busy) 1f else 0f,
        animationSpec = tween(dur),
        label = "heroBackdropExpand",
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(c.panel)
            .border(0.5.dp, c.cardBorder, cardShape),
    ) {
        // Wisp original concentric orbital arc backdrop behind the right-side hero control.
        Canvas(modifier = Modifier.matchParentSize()) {
            val cx = size.width - 52.dp.toPx()
            val cy = size.height * 0.5f
            val baseScale = 1f + 0.08f * expansion
            val washAlpha = when {
                live || paused -> if (c.dark) 0.16f else 0.12f
                busy -> if (c.dark) 0.14f else 0.10f
                else -> if (c.dark) 0.08f else 0.065f
            }
            val arcAlpha = when {
                live || paused -> if (c.dark) 0.22f else 0.18f
                else -> if (c.dark) 0.11f else 0.10f
            }

            // Sweeping atmospheric tonal wash anchored around the Start/Stop control
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        backdropTint.copy(alpha = washAlpha * 1.35f),
                        backdropTint.copy(alpha = washAlpha * 0.55f),
                        Color.Transparent,
                    ),
                    center = Offset(cx, cy),
                    radius = size.width * 0.62f * baseScale,
                ),
                radius = size.width * 0.62f * baseScale,
                center = Offset(cx, cy),
            )

            // Soft inner translucent disc
            drawCircle(
                color = backdropTint.copy(alpha = washAlpha * 0.72f),
                radius = 52.dp.toPx() * baseScale,
                center = Offset(cx, cy),
            )

            // Three concentric orbital hairline arcs (Wisp signature atmosphere)
            val stroke = Stroke(width = 1.dp.toPx())
            drawCircle(
                color = backdropTint.copy(alpha = arcAlpha),
                radius = 52.dp.toPx() * baseScale,
                center = Offset(cx, cy),
                style = stroke,
            )
            drawCircle(
                color = backdropTint.copy(alpha = arcAlpha * 0.65f),
                radius = 82.dp.toPx() * baseScale,
                center = Offset(cx, cy),
                style = stroke,
            )
            drawCircle(
                color = backdropTint.copy(alpha = arcAlpha * 0.35f),
                radius = 114.dp.toPx() * baseScale,
                center = Offset(cx, cy),
                style = stroke,
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                // Row 1: Compact status header
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        WispIcons.PulseOutline,
                        contentDescription = null,
                        tint = c.mid,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        "状态",
                        style = WispType.caption.copy(fontWeight = FontWeight.Medium),
                        color = c.mid,
                    )
                    Spacer(Modifier.width(8.dp))
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(statusPillBg)
                            .padding(horizontal = 8.dp, vertical = 2.5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusDot(tone = statusTone, size = 6.dp)
                        Spacer(Modifier.width(5.dp))
                        Text(
                            statusText,
                            style = WispType.badge.copy(fontSize = 10.5.sp),
                            color = statusPillFg,
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))

                // Row 2: Focal Hero Display
                when {
                    paused -> {
                        Text(
                            pauseRemaining ?: "暂停中",
                            style = WispType.rate.copy(fontSize = 24.sp),
                            color = c.ink,
                            maxLines = 1,
                        )
                        Spacer(Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("到期自动恢复", style = WispType.caption, color = c.mid)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "取消暂停",
                                style = WispType.caption.copy(fontWeight = FontWeight.SemiBold),
                                color = c.accent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .rowPressFeedback(onClick = onCancelPause)
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                        }
                    }
                    busy -> {
                        Text(
                            "正在连接",
                            style = WispType.metricLarge.copy(fontSize = 22.sp),
                            color = c.ink,
                            maxLines = 1,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            activeNodeName,
                            style = WispType.caption,
                            color = c.mid,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    live && !direct && showEgress && egress != null -> {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .rowPressFeedback(onClick = onOpenEgress)
                                .padding(vertical = 1.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(c.tile)
                                    .border(0.5.dp, c.cardBorder, RoundedCornerShape(11.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    egress.shortCode,
                                    style = WispType.badge.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Bold),
                                    color = c.ink,
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f, fill = false)) {
                                Text(
                                    egress.ip,
                                    style = WispType.metricLarge.copy(fontSize = 19.sp),
                                    color = c.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(2.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        egress.locationLabel,
                                        style = WispType.caption,
                                        color = c.mid,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    val ms = (activeLatency as? SpeedState.Success)?.delayMs ?: egress.latencyMs
                                    if (ms > 0) {
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(if (ms < 220) c.successBg else c.focus)
                                                .padding(horizontal = 6.dp, vertical = 1.5.dp),
                                        ) {
                                            Text(
                                                "$ms ms",
                                                style = WispType.badge.copy(fontSize = 10.sp),
                                                color = if (ms < 220) c.success else c.accent,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    live -> {
                        Text(
                            formatDurationHms(elapsedMs),
                            style = WispType.rate.copy(fontSize = 25.sp),
                            color = c.ink,
                            maxLines = 1,
                        )
                        Spacer(Modifier.height(3.dp))
                        val delaySuffix = (activeLatency as? SpeedState.Success)?.delayMs?.let { " · $it ms" }.orEmpty()
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .then(if (!direct) Modifier.rowPressFeedback(onClick = onOpenEgress) else Modifier),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "$activeNodeName$delaySuffix",
                                style = WispType.caption,
                                color = c.mid,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    else -> {
                        Text(
                            if (direct) "当前直连" else "准备就绪",
                            style = WispType.metricLarge.copy(fontSize = 22.sp),
                            color = c.ink,
                            maxLines = 1,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            activeNodeName,
                            style = WispType.caption,
                            color = c.mid,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Row 3: Two compact aligned metadata columns
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    when {
                        live && !direct && showEgress && egress != null -> {
                            HeroMetaColumn(
                                label = "运行时间",
                                value = formatDurationHms(elapsedMs),
                                modifier = Modifier.weight(0.95f),
                            )
                            HeroMetaColumn(
                                label = if (egress.isp.isNotBlank()) "运营商" else "活动连接",
                                value = egress.isp.ifBlank { connections.toString() },
                                modifier = Modifier
                                    .weight(1.2f)
                                    .rowPressFeedback(onClick = onOpenConnections),
                            )
                        }
                        live -> {
                            HeroMetaColumn(
                                label = "活动连接",
                                value = connections.toString(),
                                modifier = Modifier
                                    .weight(0.9f)
                                    .rowPressFeedback(onClick = onOpenConnections),
                            )
                            HeroMetaColumn(
                                label = "分流方案",
                                value = schemeLabel,
                                modifier = Modifier.weight(1.1f),
                            )
                        }
                        lastSession != null -> {
                            HeroMetaColumn(
                                label = "上次时长",
                                value = formatCompactDuration(lastSession.durationMs),
                                modifier = Modifier.weight(0.95f),
                            )
                            HeroMetaColumn(
                                label = "上次流量",
                                value = formatBytes(lastSession.totalBytes),
                                modifier = Modifier.weight(1.1f),
                            )
                        }
                        else -> {
                            HeroMetaColumn(
                                label = "可用节点",
                                value = "$nodeCount 个",
                                modifier = Modifier.weight(0.95f),
                            )
                            HeroMetaColumn(
                                label = "分流方案",
                                value = schemeLabel,
                                modifier = Modifier.weight(1.1f),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.width(12.dp))

            // Single Sculptural Morphing Start/Stop Hero Action Button
            WispHeroActionButton(
                live = live,
                busy = busy,
                paused = paused,
                onClick = onToggleConnection,
            )
        }
    }
}

@Composable
private fun HeroMetaColumn(label: String, value: String, modifier: Modifier = Modifier) {
    val c = LocalWispColors.current
    Column(modifier) {
        Text(
            label,
            style = WispType.caption.copy(fontSize = 11.sp),
            color = c.quiet,
            maxLines = 1,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            value,
            style = WispType.stat.copy(fontSize = 14.sp),
            color = c.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun WispHeroActionButton(
    live: Boolean,
    busy: Boolean,
    paused: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalWispColors.current
    val haptic = LocalHapticFeedback.current
    val anims = LocalWispAnimationsEnabled.current
    val dur = effectiveMotionMs(260, anims)

    val containerTarget = when {
        paused -> c.warn
        live -> c.success
        else -> c.accent
    }
    val contentTarget = when {
        paused || live -> Color.White
        else -> c.onAccent
    }
    val containerColor by animateColorAsState(containerTarget, tween(dur), label = "heroBtnBg")
    val contentColor by animateColorAsState(contentTarget, tween(dur), label = "heroBtnFg")
    // Smooth geometric morph: full circle in idle -> refined squircle when connected
    val cornerRadius by animateDpAsState(
        targetValue = if (live && !paused) 22.dp else 34.dp,
        animationSpec = tween(dur),
        label = "heroBtnRadius",
    )
    val shape = RoundedCornerShape(cornerRadius)
    val labelText = when {
        paused -> "恢复连接"
        busy -> "正在连接"
        live -> "断开连接"
        else -> "启动连接"
    }

    Pressable(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onClick()
        },
        role = Role.Button,
        stateDescription = labelText,
        modifier = Modifier
            .size(68.dp)
            .shadow(
                elevation = if (c.dark) 12.dp else 10.dp,
                shape = shape,
                ambientColor = containerColor.copy(alpha = 0.34f),
                spotColor = containerColor.copy(alpha = 0.42f),
            )
            .clip(shape)
            .background(containerColor)
            .border(0.75.dp, Color.White.copy(alpha = if (c.dark) 0.16f else 0.32f), shape)
            .semantics { contentDescription = labelText },
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            AnimatedContent(
                targetState = Triple(live, busy, paused),
                transitionSpec = {
                    if (!anims) fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                    else (fadeIn(tween(180)) + scaleIn(tween(180), initialScale = 0.82f)) togetherWith
                        (fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.82f))
                },
                label = "heroBtnIcon",
            ) { (isLive, isBusy, isPaused) ->
                when {
                    isBusy && !isLive -> CircularProgressIndicator(
                        modifier = Modifier.size(26.dp),
                        color = contentColor,
                        strokeWidth = 2.6.dp,
                        trackColor = contentColor.copy(alpha = 0.24f),
                    )
                    isLive && !isPaused -> Icon(
                        WispIcons.Stop,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(26.dp),
                    )
                    else -> Icon(
                        WispIcons.PlaySolid,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
        }
    }
}

/**
 * Dual-sparkline Network Speed Card inspired by FlClash's calm recessed Upload/Download tiles.
 */
@Composable
internal fun WispNetworkSpeedCard(
    traffic: TrafficSnapshot,
    todayUsage: UsageAmount,
    live: Boolean,
    connections: Int,
    onOpenActivity: () -> Unit,
) {
    val c = LocalWispColors.current
    val (upNum, upUnit) = TrafficHistory.formatRate((if (live) traffic.latestUp else null) ?: 0L)
    val (dnNum, dnUnit) = TrafficHistory.formatRate((if (live) traffic.latestDown else null) ?: 0L)

    Panel(padding = PaddingValues(0.dp), shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .rowPressFeedback(onClick = onOpenActivity)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(WispIcons.Gauge, contentDescription = null, tint = c.mid, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(7.dp))
                Text(
                    "网络速率",
                    style = WispType.bodyStrong.copy(fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold),
                    color = c.ink,
                    modifier = Modifier.weight(1f),
                )
                if (live && connections > 0) {
                    Text(
                        "$connections 连接",
                        style = WispType.caption,
                        color = c.mid,
                    )
                    Spacer(Modifier.width(4.dp))
                }
                Chevron()
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SpeedSparkTile(
                    label = "↑ 上传",
                    rateNumber = upNum,
                    rateUnit = upUnit,
                    totalText = "今日 ${formatBytes(todayUsage.up)}",
                    samples = if (live) traffic.up else emptyList(),
                    accentColor = c.lineUp,
                    dimmed = !live,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
                SpeedSparkTile(
                    label = "↓ 下载",
                    rateNumber = dnNum,
                    rateUnit = dnUnit,
                    totalText = "今日 ${formatBytes(todayUsage.down)}",
                    samples = if (live) traffic.down else emptyList(),
                    accentColor = c.lineDown,
                    dimmed = !live,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        }
    }
}

@Composable
private fun SpeedSparkTile(
    label: String,
    rateNumber: String,
    rateUnit: String,
    totalText: String,
    samples: List<Long?>,
    accentColor: Color,
    dimmed: Boolean,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    val tileShape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .clip(tileShape)
            .background(c.tile)
            .padding(top = 11.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.padding(horizontal = 12.dp)) {
            Text(
                label,
                style = WispType.caption.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Medium),
                color = if (dimmed) c.mid else accentColor,
            )
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    rateNumber,
                    style = WispType.metricLarge.copy(fontSize = 20.sp),
                    color = if (dimmed) c.mid else c.ink,
                    maxLines = 1,
                )
                Spacer(Modifier.width(3.dp))
                Text(
                    rateUnit,
                    style = WispType.unit.copy(fontSize = 10.5.sp),
                    color = c.mid,
                    modifier = Modifier.padding(bottom = 2.5.dp),
                )
            }
            Spacer(Modifier.height(2.dp))
            Text(
                totalText,
                style = WispType.caption.copy(fontSize = 11.sp),
                color = c.quiet,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(6.dp))
        SmoothSparkline(
            samples = samples,
            color = accentColor,
            height = 34.dp,
        )
    }
}

/**
 * Tactile 3-button Outbound Mode Card with solid accent highlight on the active mode.
 */
@Composable
internal fun WispOutboundModeCard(
    activeMode: ProxyMode,
    schemeBadge: String?,
    onSelectMode: (ProxyMode) -> Unit,
    onOpenScheme: () -> Unit,
) {
    val c = LocalWispColors.current
    val items = listOf(
        Triple(ProxyMode.RULE, "规则", WispIcons.RoutingOutline),
        Triple(ProxyMode.GLOBAL, "全局", WispIcons.Globe),
        Triple(ProxyMode.DIRECT, "直连", WispIcons.ArrowRight),
    )

    Panel(padding = PaddingValues(0.dp), shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(WispIcons.Route, contentDescription = null, tint = c.mid, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(7.dp))
                Text(
                    "出站模式",
                    style = WispType.bodyStrong.copy(fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold),
                    color = c.ink,
                    modifier = Modifier.weight(1f),
                )
                if (!schemeBadge.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(c.focus)
                            .rowPressFeedback(onClick = onOpenScheme)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(schemeBadge, style = WispType.badge, color = c.accent, maxLines = 1)
                    }
                }
            }
            Spacer(Modifier.height(11.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items.forEachIndexed { idx, (mode, label, icon) ->
                    val selected = activeMode == mode
                    val shape = when (idx) {
                        0 -> RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp, topEnd = 10.dp, bottomEnd = 10.dp)
                        items.lastIndex -> RoundedCornerShape(topStart = 10.dp, bottomStart = 10.dp, topEnd = 16.dp, bottomEnd = 16.dp)
                        else -> RoundedCornerShape(10.dp)
                    }
                    ModePillButton(
                        label = label,
                        icon = icon,
                        selected = selected,
                        shape = shape,
                        onClick = { onSelectMode(mode) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun ModePillButton(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    val anims = LocalWispAnimationsEnabled.current
    val dur = effectiveMotionMs(180, anims)
    val bg by animateColorAsState(if (selected) c.accent else c.tile, tween(dur), label = "modeBg")
    val fg by animateColorAsState(if (selected) c.onAccent else c.ink, tween(dur), label = "modeFg")

    Pressable(
        onClick = onClick,
        role = Role.RadioButton,
        stateDescription = if (selected) "已选中" else "未选中",
        modifier = modifier
            .heightIn(min = 52.dp)
            .clip(shape)
            .background(bg),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (selected) fg else c.mid,
                modifier = Modifier.size(17.dp),
            )
            Spacer(Modifier.height(3.dp))
            Text(
                label,
                style = WispType.caption.copy(
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = fg,
                maxLines = 1,
            )
        }
    }
}
