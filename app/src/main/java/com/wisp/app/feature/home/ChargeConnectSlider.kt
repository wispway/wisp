package com.wisp.app.feature.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.app.ui.LocalWispAnimationsEnabled
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispType
import com.wisp.app.ui.rowPressFeedback
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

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
                        radiusDp = 1.05f + sizeRoll * sizeRoll * 2.35f,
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
 * Wisp signature fluid micro-particle wake slider (v1.5.0, modularized in v1.8.0).
 * Threshold stays at 62%; zero purple, zero retro pixel grids, zero animation frames while idle.
 */
@Composable
internal fun SlideToStartCard(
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
                        animate(
                            dragX,
                            maxDragPx,
                            animationSpec = if (tap) tween(210, easing = FastOutSlowInEasing)
                            else spring(dampingRatio = 0.85f, stiffness = 620f),
                        ) { x, _ -> dragX = x.coerceIn(0f, maxDragPx) }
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
                                drawRoundRect(
                                    brush = Brush.horizontalGradient(
                                        listOf(
                                            animatedHead.copy(alpha = fillAlphaStart.coerceAtMost(0.45f)),
                                            animatedTail.copy(alpha = fillAlphaEnd.coerceAtMost(0.76f)),
                                        ),
                                    ),
                                    cornerRadius = CornerRadius(size.height / 2f, size.height / 2f),
                                )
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
                                val activeIntensity = (0.28f + progress * 0.72f).coerceIn(0f, 1f)
                                val padY = size.height * 0.10f
                                val usableH = (size.height - padY * 2f).coerceAtLeast(1f)
                                for (p in WispWakeParticles) {
                                    val u = (p.phaseOffset + particlePhase * p.speedMul) % 1f
                                    val xNorm = Math.pow(u.toDouble(), 0.68).toFloat()
                                    val px = xNorm * wakeSpanPx
                                    if (px < 2f || px > size.width) continue
                                    val proximity = Math.pow(xNorm.toDouble(), 1.45).toFloat()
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
                                    drawCircle(
                                        color = coreColor.copy(alpha = alpha),
                                        radius = baseRadius,
                                        center = Offset(px, py),
                                    )
                                }
                            },
                    )
                }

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
