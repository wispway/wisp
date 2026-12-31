package com.wisp.app.feature.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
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
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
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
 * Builds a C-infinity smooth scalloped petal path ("Wisp Bloom Seal"):
 * r(θ) = R * (1 + depth * (0.88 * cos(nθ) - 0.12 * cos(2nθ)))
 * Produces broad, cushioned ceramic petals with clean organic valleys and zero sharp corners.
 */
internal fun buildWispPetalPath(
    cx: Float,
    cy: Float,
    baseRadius: Float,
    lobes: Int,
    depth: Float,
    rotationRad: Float = 0f,
    target: Path = Path(),
): Path {
    target.reset()
    if (baseRadius <= 0f || lobes <= 0) return target
    val samples = maxOf(lobes * 14, 96)
    val twoPi = (2.0 * PI).toFloat()
    val xs = FloatArray(samples)
    val ys = FloatArray(samples)
    for (i in 0 until samples) {
        val theta = twoPi * i / samples
        val wave = 0.88f * cos(lobes * theta) - 0.12f * cos(2f * lobes * theta)
        val r = baseRadius * (1f + depth * wave)
        val a = theta + rotationRad
        xs[i] = cx + r * cos(a)
        ys[i] = cy + r * sin(a)
    }
    val startX = (xs[samples - 1] + xs[0]) * 0.5f
    val startY = (ys[samples - 1] + ys[0]) * 0.5f
    target.moveTo(startX, startY)
    for (i in 0 until samples) {
        val next = (i + 1) % samples
        val midX = (xs[i] + xs[next]) * 0.5f
        val midY = (ys[i] + ys[next]) * 0.5f
        target.quadraticTo(xs[i], ys[i], midX, midY)
    }
    target.close()
    return target
}

/**
 * Wisp 2.1 Original Hero Status Card (Option A — Swiss Instrument Plate + Eccentric Corner Bloom):
 * - Unified 3-row left-aligned instrument grid across Idle, Connecting, Live, and Paused (zero height jump, zero standby bloat).
 * - Dual-layer living scalloped petal backdrop anchored eccentrically to the lower-right corner.
 * - Single sculpted 8-petal morphing Start/Stop seal harmonized with the active accent palette.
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
    onOpenPause: (() -> Unit)? = null,
) {
    val c = LocalWispColors.current
    val s = com.wisp.app.ui.LocalAppStrings.current
    val anims = LocalWispAnimationsEnabled.current
    val dur = effectiveMotionMs(320, anims)
    val cardShape = RoundedCornerShape(24.dp)

    val statusText = when {
        paused -> s.tr("已暂停", "Paused")
        busy -> s.tr("连接中", "Connecting")
        live && direct -> s.tr("直连中", "Direct")
        live -> s.tr("运行中", "Running")
        direct -> s.tr("直连", "Direct")
        else -> s.tr("待机", "Ready")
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
        else -> c.accent
    }
    val backdropTint by animateColorAsState(backdropTintTarget, tween(dur), label = "heroBackdropColor")
    val bloomProgress by animateFloatAsState(
        targetValue = if (live || busy) 1f else 0f,
        animationSpec = if (!anims) tween(0) else spring(
            dampingRatio = 0.72f,
            stiffness = 210f,
        ),
        label = "heroPetalBloom",
    )

    // Living counter-drifting airflow motion — ONLY composed while live or connecting (zero idle wakeups).
    val liveDrift = if ((live || busy) && anims) {
        val inf = rememberInfiniteTransition(label = "wispPetalDrift")
        val frontAngle by inf.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = if (busy) 12_000 else 38_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "frontPetalDrift",
        )
        val backAngle by inf.animateFloat(
            initialValue = 360f,
            targetValue = 0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = if (busy) 9_500 else 26_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "backPetalDrift",
        )
        val breath by inf.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 4_200, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "petalBreath",
        )
        Triple(frontAngle, backAngle, breath)
    } else {
        Triple(0f, 0f, 0f)
    }

    val backVeilPath = remember { Path() }
    val frontPetalPath = remember { Path() }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(c.panel)
            .border(0.5.dp, c.cardBorder, cardShape),
    ) {
        // Wisp original eccentric lower-right diagonal dual-layer living scalloped petal backdrop.
        Canvas(modifier = Modifier.matchParentSize()) {
            val cx = size.width - 36.dp.toPx()
            val cy = size.height * 0.88f
            val p = bloomProgress.coerceIn(0f, 1.2f)
            val breathScale = 1f + 0.032f * liveDrift.third * p.coerceIn(0f, 1f)

            // Layer 1 (Back): Broad 6-petal counter-drifting whisper veil anchored diagonally lower-right
            val backRadius = 152.dp.toPx() * (0.78f + 0.24f * p) * breathScale
            val backRotRad = ((-26f - 14f * p + liveDrift.second) * PI / 180.0).toFloat()
            val backAlpha = if (c.dark) (0.045f + 0.105f * p.coerceIn(0f, 1f)) else (0.030f + 0.075f * p.coerceIn(0f, 1f))
            buildWispPetalPath(
                cx = cx - 10.dp.toPx(),
                cy = cy - 14.dp.toPx(),
                baseRadius = backRadius,
                lobes = 6,
                depth = 0.082f,
                rotationRad = backRotRad,
                target = backVeilPath,
            )
            drawPath(
                path = backVeilPath,
                brush = Brush.radialGradient(
                    colors = listOf(
                        backdropTint.copy(alpha = backAlpha * 1.35f),
                        backdropTint.copy(alpha = backAlpha * 0.55f),
                        Color.Transparent,
                    ),
                    center = Offset(cx - 10.dp.toPx(), cy - 14.dp.toPx()),
                    radius = backRadius * 1.12f,
                ),
            )

            // Layer 2 (Front): Sculpted 10-petal diagonal silhouette emerging from lower-right corner
            val frontRadius = 114.dp.toPx() * (0.82f + 0.20f * p) * (1f + 0.018f * liveDrift.third * p.coerceIn(0f, 1f))
            val frontRotRad = ((16f + 22f * p + liveDrift.first) * PI / 180.0).toFloat()
            val frontStartAlpha = if (c.dark) (0.095f + 0.160f * p.coerceIn(0f, 1f)) else (0.065f + 0.115f * p.coerceIn(0f, 1f))
            val frontEndAlpha = if (c.dark) (0.035f + 0.065f * p.coerceIn(0f, 1f)) else (0.020f + 0.045f * p.coerceIn(0f, 1f))
            buildWispPetalPath(
                cx = cx,
                cy = cy,
                baseRadius = frontRadius,
                lobes = 10,
                depth = 0.068f,
                rotationRad = frontRotRad,
                target = frontPetalPath,
            )
            drawPath(
                path = frontPetalPath,
                brush = Brush.linearGradient(
                    colors = listOf(
                        backdropTint.copy(alpha = frontStartAlpha),
                        backdropTint.copy(alpha = frontEndAlpha),
                    ),
                    start = Offset(cx - frontRadius, cy - frontRadius),
                    end = Offset(size.width, size.height),
                ),
            )
            drawPath(
                path = frontPetalPath,
                color = backdropTint.copy(alpha = if (c.dark) 0.18f * p.coerceIn(0.35f, 1f) else 0.12f * p.coerceIn(0.35f, 1f)),
                style = Stroke(width = 0.95.dp.toPx()),
            )
        }

        val liveEgress = egress?.takeIf { live && !direct && showEgress }
        val displayLatencyMs = when {
            liveEgress != null -> (activeLatency as? SpeedState.Success)?.delayMs ?: liveEgress.latencyMs
            live && !direct -> (activeLatency as? SpeedState.Success)?.delayMs ?: 0
            else -> 0
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 16.dp, top = 16.dp, bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                // Row 1: Unified Swiss Instrument Status & Micro-Plate Strip
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(statusPillBg)
                            .then(
                                if (live && !paused && onOpenPause != null) {
                                    Modifier.rowPressFeedback(
                                        onClick = onOpenPause,
                                        stateDescription = s.tr("临时暂停", "Pause"),
                                    )
                                } else {
                                    Modifier
                                },
                            )
                            .padding(horizontal = 9.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusDot(tone = statusTone, size = 6.dp)
                        Spacer(Modifier.width(5.dp))
                        Text(
                            statusText,
                            style = WispType.badge.copy(fontSize = 11.sp),
                            color = statusPillFg,
                        )
                    }
                    if (displayLatencyMs > 0) {
                        val msColor = when {
                            displayLatencyMs < 220 -> c.success
                            displayLatencyMs < 450 -> c.accent
                            else -> c.warn
                        }
                        Text(
                            "$displayLatencyMs ms",
                            style = WispType.caption.copy(
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = msColor,
                            maxLines = 1,
                        )
                    }
                    if (paused) {
                        Text(
                            s.tr("取消暂停", "Resume"),
                            style = WispType.caption.copy(fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold),
                            color = c.accent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .rowPressFeedback(onClick = onCancelPause)
                                .padding(horizontal = 5.dp, vertical = 2.dp),
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))

                // Row 2: Single Crisp Focal Headline (identical rhythm across every state; zero extra subline)
                when {
                    paused -> Text(
                        pauseRemaining ?: s.tr("暂停中", "Paused"),
                        style = WispType.rate.copy(fontSize = 23.sp),
                        color = c.ink,
                        maxLines = 1,
                    )
                    busy -> Text(
                        s.tr("正在连接", "Connecting"),
                        style = WispType.metricLarge.copy(fontSize = 22.sp),
                        color = c.ink,
                        maxLines = 1,
                    )
                    liveEgress != null -> Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .rowPressFeedback(onClick = onOpenEgress),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            liveEgress.ip,
                            style = WispType.rate.copy(fontSize = 22.sp, letterSpacing = (-0.45).sp),
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(c.neutralBg)
                                .padding(horizontal = 7.dp, vertical = 2.5.dp),
                        ) {
                            Text(
                                liveEgress.shortCode,
                                style = WispType.mono.copy(
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.6.sp,
                                    lineHeight = 14.sp,
                                ),
                                color = c.ink,
                                maxLines = 1,
                            )
                        }
                    }
                    live -> Text(
                        formatDurationHms(elapsedMs),
                        style = WispType.rate.copy(fontSize = 24.sp),
                        color = c.ink,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .then(if (!direct) Modifier.rowPressFeedback(onClick = onOpenEgress) else Modifier),
                    )
                    else -> Text(
                        if (direct) s.tr("当前直连", "Direct Mode") else s.tr("准备就绪", "Ready"),
                        style = WispType.metricLarge.copy(fontSize = 22.sp),
                        color = c.ink,
                        maxLines = 1,
                    )
                }

                Spacer(Modifier.height(14.dp))

                // Row 3: Two compact aligned metadata columns
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    when {
                        paused -> {
                            HeroMetaColumn(
                                label = s.tr("恢复方式", "Auto Resume"),
                                value = s.tr("到期自动恢复", "On timer"),
                                modifier = Modifier.weight(1.1f),
                            )
                            HeroMetaColumn(
                                label = s.tr("分流方案", "Scheme"),
                                value = schemeLabel,
                                modifier = Modifier.weight(0.95f),
                            )
                        }
                        busy -> {
                            HeroMetaColumn(
                                label = s.tr("目标节点", "Target Node"),
                                value = activeNodeName,
                                modifier = Modifier.weight(1.15f),
                            )
                            HeroMetaColumn(
                                label = s.tr("分流方案", "Scheme"),
                                value = schemeLabel,
                                modifier = Modifier.weight(0.9f),
                            )
                        }
                        liveEgress != null -> {
                            HeroMetaColumn(
                                label = s.tr("运行时间", "Uptime"),
                                value = formatDurationHms(elapsedMs),
                                modifier = Modifier.weight(0.95f),
                            )
                            HeroMetaColumn(
                                label = if (liveEgress.isp.isNotBlank()) s.tr("运营商", "ISP") else s.tr("活动连接", "Active"),
                                value = liveEgress.isp.ifBlank { connections.toString() },
                                modifier = Modifier
                                    .weight(1.2f)
                                    .rowPressFeedback(onClick = onOpenConnections),
                            )
                        }
                        live -> {
                            HeroMetaColumn(
                                label = s.tr("活动连接", "Active"),
                                value = connections.toString(),
                                modifier = Modifier
                                    .weight(0.9f)
                                    .rowPressFeedback(onClick = onOpenConnections),
                            )
                            HeroMetaColumn(
                                label = s.tr("分流方案", "Scheme"),
                                value = schemeLabel,
                                modifier = Modifier.weight(1.1f),
                            )
                        }
                        lastSession != null -> {
                            HeroMetaColumn(
                                label = s.tr("上次时长", "Last Duration"),
                                value = formatCompactDuration(lastSession.durationMs, s.isEnglish),
                                modifier = Modifier.weight(0.95f),
                            )
                            HeroMetaColumn(
                                label = s.tr("上次流量", "Last Traffic"),
                                value = formatBytes(lastSession.totalBytes),
                                modifier = Modifier.weight(1.1f),
                            )
                        }
                        else -> {
                            HeroMetaColumn(
                                label = s.tr("可用节点", "Nodes"),
                                value = s.tr("$nodeCount 个", "$nodeCount"),
                                modifier = Modifier.weight(0.95f),
                            )
                            HeroMetaColumn(
                                label = s.tr("分流方案", "Scheme"),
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
                onLongClick = if (live && !paused) onOpenPause else null,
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
    onLongClick: (() -> Unit)? = null,
) {
    val c = LocalWispColors.current
    val haptic = LocalHapticFeedback.current
    val anims = LocalWispAnimationsEnabled.current
    val dur = effectiveMotionMs(280, anims)

    // Harmonized with the active Wisp accent theme (status pill carries emerald live indicator).
    val containerTarget = when {
        paused -> c.warn
        else -> c.accent
    }
    val contentTarget = when {
        paused -> Color.White
        else -> c.onAccent
    }
    val containerColor by animateColorAsState(containerTarget, tween(dur), label = "heroBtnBg")
    val contentColor by animateColorAsState(contentTarget, tween(dur), label = "heroBtnFg")

    // Organic spring morph: soft cushioned seal (idle) -> plump 8-petal Wisp Bloom Seal (live)
    val morph by animateFloatAsState(
        targetValue = when {
            live && !paused -> 1f
            busy -> 0.72f
            else -> 0f
        },
        animationSpec = if (!anims) tween(0) else spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = 240f,
        ),
        label = "heroSealMorph",
    )

    // Gentle living rotation while connecting or running (zero ticks when idle or animations off)
    val sealSpinDeg = if ((live || busy) && !paused && anims) {
        val inf = rememberInfiniteTransition(label = "heroSealSpin")
        val deg by inf.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = if (busy) 6_000 else 32_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "heroSealSpinDeg",
        )
        deg
    } else {
        0f
    }

    val labelText = when {
        paused -> com.wisp.app.ui.AppLang.tr("恢复连接", "Resume")
        busy -> com.wisp.app.ui.AppLang.tr("正在连接", "Connecting")
        live -> com.wisp.app.ui.AppLang.tr("断开连接", "Disconnect")
        else -> com.wisp.app.ui.AppLang.tr("启动连接", "Connect")
    }

    val shadowPath = remember { Path() }
    val sealPath = remember { Path() }
    val innerRimPath = remember { Path() }

    Pressable(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onClick()
        },
        onLongClick = onLongClick?.let { cb ->
            {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                cb()
            }
        },
        role = Role.Button,
        stateDescription = labelText,
        modifier = Modifier
            .size(78.dp)
            .clip(CircleShape)
            .semantics { contentDescription = labelText },
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val cx = size.width * 0.5f
                val cy = size.height * 0.5f
                val m = morph.coerceIn(0f, 1.15f)
                val depth = 0.032f + 0.056f * m.coerceIn(0f, 1f)
                val baseR = size.minDimension * (0.388f + 0.024f * m.coerceIn(0f, 1f))
                val rotRad = ((22.5f * m + sealSpinDeg) * PI / 180.0).toFloat()

                // Soft colored shadow petal below for ceramic depth
                buildWispPetalPath(
                    cx = cx,
                    cy = cy + 2.5.dp.toPx(),
                    baseRadius = baseR * 1.035f,
                    lobes = 8,
                    depth = depth,
                    rotationRad = rotRad,
                    target = shadowPath,
                )
                drawPath(
                    path = shadowPath,
                    color = containerColor.copy(alpha = if (c.dark) 0.28f else 0.24f),
                )

                // Sculpted 8-petal Wisp ceramic seal body
                buildWispPetalPath(
                    cx = cx,
                    cy = cy,
                    baseRadius = baseR,
                    lobes = 8,
                    depth = depth,
                    rotationRad = rotRad,
                    target = sealPath,
                )
                drawPath(path = sealPath, color = containerColor)

                // Subtle top-to-bottom dimensional satin sheen
                drawPath(
                    path = sealPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = if (c.dark) 0.14f else 0.18f),
                            Color.Transparent,
                            Color.Black.copy(alpha = if (c.dark) 0.16f else 0.10f),
                        ),
                        startY = cy - baseR,
                        endY = cy + baseR,
                    ),
                )

                // Crisp outer hairline + delicate inner petal halo when active
                drawPath(
                    path = sealPath,
                    color = Color.White.copy(alpha = if (c.dark) 0.18f else 0.34f),
                    style = Stroke(width = 0.9.dp.toPx()),
                )
                if (m > 0.1f) {
                    buildWispPetalPath(
                        cx = cx,
                        cy = cy,
                        baseRadius = baseR * 0.84f,
                        lobes = 8,
                        depth = depth * 0.72f,
                        rotationRad = rotRad,
                        target = innerRimPath,
                    )
                    drawPath(
                        path = innerRimPath,
                        color = contentColor.copy(alpha = 0.18f * m.coerceIn(0f, 1f)),
                        style = Stroke(width = 1.dp.toPx()),
                    )
                }
            }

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
                        modifier = Modifier.size(25.dp),
                        color = contentColor,
                        strokeWidth = 2.6.dp,
                        trackColor = contentColor.copy(alpha = 0.24f),
                    )
                    isLive && !isPaused -> Icon(
                        WispIcons.Stop,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(24.dp),
                    )
                    else -> Icon(
                        WispIcons.PlaySolid,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(27.dp),
                    )
                }
            }
        }
    }
}

/**
 * Dual-sparkline Network Speed Card inspired by FlClash's calm recessed Upload/Download tiles.
 * Shows a subtle warm-up breathing shimmer while awaiting the first live sample after connect
 * (zero idle animations once samples arrive or while disconnected).
 */
@Composable
internal fun WispNetworkSpeedCard(
    traffic: TrafficSnapshot,
    todayUsage: UsageAmount,
    live: Boolean,
    connections: Int,
    onOpenActivity: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val c = LocalWispColors.current
    val s = com.wisp.app.ui.LocalAppStrings.current
    val anims = LocalWispAnimationsEnabled.current
    val warmingUp = live && traffic.up.all { it == null } && traffic.down.all { it == null }
    val shimmerAlpha = if (warmingUp && anims) {
        val inf = rememberInfiniteTransition(label = "speedWarmup")
        val a by inf.animateFloat(
            initialValue = 0.36f,
            targetValue = 0.86f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 820, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "speedWarmupAlpha",
        )
        a
    } else {
        0.60f
    }

    val (upNum, upUnit) = TrafficHistory.formatRate((if (live) traffic.latestUp else null) ?: 0L)
    val (dnNum, dnUnit) = TrafficHistory.formatRate((if (live) traffic.latestDown else null) ?: 0L)

    Panel(padding = PaddingValues(0.dp), shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .rowPressFeedback(onClick = onOpenActivity, onLongClick = onLongClick)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(WispIcons.Gauge, contentDescription = null, tint = c.mid, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(7.dp))
                Text(
                    s.tr("网络速率", "Network Speed"),
                    style = WispType.bodyStrong.copy(fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold),
                    color = c.ink,
                    modifier = Modifier.weight(1f),
                )
                if (live && connections > 0) {
                    Text(
                        s.tr("$connections 连接", "$connections active"),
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
                    label = s.tr("↑ 上传", "↑ Upload"),
                    rateNumber = upNum,
                    rateUnit = upUnit,
                    totalText = s.tr("今日 ${formatBytes(todayUsage.up)}", "Today ${formatBytes(todayUsage.up)}"),
                    samples = if (live) traffic.up else emptyList(),
                    accentColor = c.lineUp,
                    dimmed = !live,
                    warmingUp = warmingUp,
                    shimmerAlpha = shimmerAlpha,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
                SpeedSparkTile(
                    label = s.tr("↓ 下载", "↓ Download"),
                    rateNumber = dnNum,
                    rateUnit = dnUnit,
                    totalText = s.tr("今日 ${formatBytes(todayUsage.down)}", "Today ${formatBytes(todayUsage.down)}"),
                    samples = if (live) traffic.down else emptyList(),
                    accentColor = c.lineDown,
                    dimmed = !live,
                    warmingUp = warmingUp,
                    shimmerAlpha = shimmerAlpha,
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
    warmingUp: Boolean,
    shimmerAlpha: Float,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    val anims = LocalWispAnimationsEnabled.current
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
            AnimatedContent(
                targetState = warmingUp,
                transitionSpec = {
                    if (!anims) fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                    else fadeIn(tween(220)) togetherWith fadeOut(tween(150))
                },
                label = "speedRateWarmup",
            ) { isWarming ->
                if (isWarming) {
                    Box(
                        modifier = Modifier
                            .height(25.dp)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Box(
                            modifier = Modifier
                                .width(66.dp)
                                .height(16.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(c.track.copy(alpha = shimmerAlpha)),
                        )
                    }
                } else {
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
                }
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
        if (warmingUp) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
                    .padding(horizontal = 12.dp, vertical = 14.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(CircleShape)
                        .background(accentColor.copy(alpha = 0.24f * shimmerAlpha)),
                )
            }
        } else {
            SmoothSparkline(
                samples = samples,
                color = accentColor,
                height = 34.dp,
            )
        }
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
    onLongClick: (() -> Unit)? = null,
) {
    val c = LocalWispColors.current
    val s = com.wisp.app.ui.LocalAppStrings.current
    val items = listOf(
        Triple(ProxyMode.RULE, s.modeRule, WispIcons.RoutingOutline),
        Triple(ProxyMode.GLOBAL, s.modeGlobal, WispIcons.Globe),
        Triple(ProxyMode.DIRECT, s.modeDirect, WispIcons.ArrowRight),
    )

    Panel(padding = PaddingValues(0.dp), shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .then(
                        if (onLongClick != null) {
                            Modifier.rowPressFeedback(onClick = onOpenScheme, onLongClick = onLongClick)
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(WispIcons.Route, contentDescription = null, tint = c.mid, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(7.dp))
                Text(
                    s.tr("出站模式", "Outbound Mode"),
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
