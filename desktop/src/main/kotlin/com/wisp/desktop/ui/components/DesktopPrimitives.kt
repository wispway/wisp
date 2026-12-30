package com.wisp.desktop.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import com.wisp.desktop.data.TrafficSample
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.WispDesktopType
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Official Wisp Cobalt Squircle Brand Mark (matches Android launcher & Desktop `.ico` 1:1).
 */
@Composable
fun WispBrandMark(
    size: Dp = 28.dp,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val corner = CornerRadius(w * 0.27f, h * 0.27f)
        drawRoundRect(
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFF4DA8FF), Color(0xFF136FE8), Color(0xFF0A48B8)),
                start = Offset(0f, 0f),
                end = Offset(w, h),
            ),
            cornerRadius = corner,
        )
        drawRoundRect(
            brush = Brush.verticalGradient(
                listOf(Color.White.copy(alpha = 0.34f), Color.Transparent, Color.Black.copy(alpha = 0.12f)),
            ),
            cornerRadius = corner,
        )
        drawRoundRect(
            color = Color.White.copy(alpha = 0.36f),
            cornerRadius = corner,
            style = Stroke(width = (w * 0.032f).coerceAtLeast(0.8f)),
        )

        // Android ic_launcher_foreground vector W + spark dot mapped cleanly to [0..w]
        val scale = (w / 108f) * 2.55f
        val ox = (23.4f / 108f) * w
        val oy = (24.2f / 108f) * h
        fun pt(vx: Float, vy: Float) = Offset(ox + vx * scale, oy + vy * scale)

        val wPath = Path().apply {
            val p0 = pt(4.3f, 6.8f)
            val p1 = pt(7.6f, 17.6f)
            val p2 = pt(12.0f, 10.2f)
            val p3 = pt(16.4f, 17.6f)
            val p4 = pt(19.7f, 6.8f)
            moveTo(p0.x, p0.y)
            lineTo(p1.x, p1.y)
            lineTo(p2.x, p2.y)
            lineTo(p3.x, p3.y)
            lineTo(p4.x, p4.y)
        }
        drawPath(
            path = wPath,
            color = Color.White,
            style = Stroke(
                width = 2.95f * scale,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
        drawCircle(
            color = Color.White,
            radius = 1.45f * scale,
            center = pt(19.35f, 3.65f),
        )
    }
}

/**
 * Strictly 1-layer luminous elevated card on the cool mist canvas with crisp specular edge & soft lift.
 */
@Composable
fun SoftSurface(
    modifier: Modifier = Modifier,
    radius: Dp = 16.dp,
    padding: PaddingValues = PaddingValues(horizontal = 20.dp, vertical = 18.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalDesktopColors.current
    val shape = RoundedCornerShape(radius)
    Column(
        modifier = modifier
            .shadow(
                elevation = if (c.dark) 3.dp else 2.5.dp,
                shape = shape,
                ambientColor = Color.Black.copy(alpha = if (c.dark) 0.34f else 0.06f),
                spotColor = Color.Black.copy(alpha = if (c.dark) 0.34f else 0.06f),
            )
            .clip(shape)
            .background(c.surface)
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(listOf(c.glassSpecularTop, c.surfaceBorder)),
                shape = shape,
            )
            .padding(padding),
        content = content,
    )
}

/**
 * macOS-style sliding rounded segmented control with a physics-driven gliding Liquid-Glass thumb pill.
 */
@Composable
fun <T> SlidingSegmentedControl(
    items: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    fillWidth: Boolean = false,
) {
    val c = LocalDesktopColors.current
    val density = LocalDensity.current
    val trackShape = RoundedCornerShape(11.dp)
    val thumbShape = RoundedCornerShape(8.5.dp)

    val selectedIndex = items.indexOfFirst { it.first == selected }
    val bounds = remember(items.size) { mutableStateMapOf<Int, Pair<Float, IntSize>>() }
    val target = bounds[selectedIndex]

    Box(
        modifier = modifier
            .clip(trackShape)
            .background(c.segTrack)
            .border(0.75.dp, c.surfaceBorder, trackShape)
            .padding(3.dp),
    ) {
        // Start at the first measured selection, not at an invented zero-width preset.
        if (target != null && target.second.width > 0) {
            val thumbX by animateFloatAsState(
                targetValue = target.first,
                animationSpec = spring(dampingRatio = 0.78f, stiffness = 430f),
            )
            val thumbW by animateFloatAsState(
                targetValue = target.second.width.toFloat(),
                animationSpec = spring(dampingRatio = 0.80f, stiffness = 430f),
            )
            val hDp = with(density) { target.second.height.toDp() }
            val wDp = with(density) { thumbW.coerceAtLeast(0f).toDp() }
            Box(
                modifier = Modifier
                    // positionInParent already includes the Row's RTL placement.
                    .align(AbsoluteAlignment.TopLeft)
                    .absoluteOffset { IntOffset(thumbX.roundToInt(), 0) }
                    .width(wDp)
                    .height(hDp)
                    .shadow(
                        elevation = if (c.dark) 3.5.dp else 2.5.dp,
                        shape = thumbShape,
                        ambientColor = Color.Black.copy(alpha = if (c.dark) 0.45f else 0.14f),
                        spotColor = Color.Black.copy(alpha = if (c.dark) 0.45f else 0.14f),
                    )
                    .clip(thumbShape)
                    .background(c.segThumb)
                    .border(
                        width = 0.85.dp,
                        brush = Brush.verticalGradient(listOf(c.glassSpecularTop, c.glassSpecularBot)),
                        shape = thumbShape,
                    ),
            )
        }

        Row(
            modifier = if (fillWidth) Modifier.fillMaxWidth() else Modifier,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEachIndexed { idx, (value, label) ->
                val isSel = idx == selectedIndex
                val interaction = remember { MutableInteractionSource() }
                val hovered by interaction.collectIsHoveredAsState()
                val pressed by interaction.collectIsPressedAsState()
                val scale by animateFloatAsState(
                    targetValue = if (pressed) 0.96f else 1f,
                    animationSpec = spring(dampingRatio = 0.65f, stiffness = 520f),
                )
                val textColor by animateColorAsState(
                    when {
                        isSel -> c.ink
                        hovered -> c.ink.copy(alpha = 0.88f)
                        else -> c.mid
                    },
                    tween(140),
                )
                Box(
                    modifier = Modifier
                        .then(if (fillWidth) Modifier.weight(1f) else Modifier)
                        .onGloballyPositioned { coords ->
                            bounds[idx] = coords.positionInParent().x to coords.size
                        }
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(interactionSource = interaction, indication = null) { onSelect(value) }
                        .scale(scale)
                        .clip(thumbShape)
                        .background(if (!isSel && hovered) c.rowHover else Color.Transparent)
                        .padding(horizontal = if (fillWidth) 6.dp else 14.dp, vertical = 6.5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = if (isSel) WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold) else WispDesktopType.caption.copy(fontWeight = FontWeight.Medium),
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Wisp's signature 8-petal ceramic Bloom Seal with sculpted satin sheen, hover spring, & tactile press.
 */
@Composable
fun WispBloomSealButton(
    running: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
    size: Dp = 70.dp,
    modifier: Modifier = Modifier,
) {
    val c = LocalDesktopColors.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()

    val scale by animateFloatAsState(
        targetValue = when {
            pressed -> 0.94f
            hovered -> 1.045f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.68f, stiffness = 400f),
    )
    // Compose 1.7 does not restart an infinite animation for a spec-only change.
    // Recreate it at the busy/running boundary and don't schedule frames while idle.
    val rotation = if (running || busy) key(busy) {
        rememberInfiniteTransition().animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(if (busy) 3200 else 28000, easing = LinearEasing)),
        )
    } else null
    val pulse = if (running || busy) {
        rememberInfiniteTransition().animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(2400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        )
    } else null

    val topCol by animateColorAsState(
        targetValue = when {
            running || busy -> c.accentTop
            c.dark -> Color(0xFF2B3448)
            else -> Color(0xFFFFFFFF)
        },
        animationSpec = tween(260),
    )
    val botCol by animateColorAsState(
        targetValue = when {
            running || busy -> c.accentBot
            c.dark -> Color(0xFF1F2636)
            else -> Color(0xFFE6EDF7)
        },
        animationSpec = tween(260),
    )
    val iconColor by animateColorAsState(
        targetValue = when {
            running || busy -> if (c.dark && c.accentTop.red > 0.7f && c.accentTop.green > 0.7f && c.accentTop.blue > 0.7f) Color(0xFF0E121B) else Color.White
            c.dark -> Color(0xFFE5ECF8)
            else -> Color(0xFF1E293B)
        },
        animationSpec = tween(260),
    )

    Box(
        modifier = modifier
            .size(size)
            .pointerHoverIcon(if (busy) PointerIcon.Default else PointerIcon.Hand)
            .clickable(enabled = !busy, interactionSource = interaction, indication = null, onClick = onClick)
            .scale(scale),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val cx = this.size.width / 2f
            val cy = this.size.height / 2f
            val baseR = this.size.minDimension * 0.405f
            val rotRad = Math.toRadians(rotation?.value?.toDouble() ?: 11.0).toFloat()
            val breathe = pulse?.value ?: 0f

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        if (running || busy) c.accent.copy(alpha = 0.28f + 0.08f * breathe)
                        else Color.Black.copy(alpha = if (c.dark) 0.34f else 0.10f),
                        Color.Transparent,
                    ),
                    center = Offset(cx, cy + 4.dp.toPx()),
                    radius = baseR * 1.38f,
                ),
                center = Offset(cx, cy + 4.dp.toPx()),
                radius = baseR * 1.38f,
            )

            val haloR = baseR * (1.13f + if (running || busy) 0.025f * breathe else 0f)
            val haloPath = buildPetalPath(cx, cy, haloR, lobes = 8, depth = 0.060f, rotRad = -rotRad * 0.5f)
            drawPath(
                path = haloPath,
                color = when {
                    running || busy -> c.accent.copy(alpha = 0.24f + 0.12f * breathe)
                    hovered -> c.accent.copy(alpha = 0.24f)
                    c.dark -> Color.White.copy(alpha = 0.10f)
                    else -> Color(0x160F172A)
                },
                style = Stroke(width = 1.2.dp.toPx()),
            )

            val sealPath = buildPetalPath(cx, cy, baseR, lobes = 8, depth = 0.084f, rotRad = rotRad)
            drawPath(
                path = sealPath,
                brush = Brush.verticalGradient(listOf(topCol, botCol)),
            )
            drawPath(
                path = sealPath,
                color = Color.White.copy(alpha = if (running || busy) 0.34f else if (c.dark) 0.16f else 0.72f),
                style = Stroke(width = 1.dp.toPx()),
            )

            if (running || busy) {
                val inner = buildPetalPath(cx, cy, baseR * 0.81f, lobes = 8, depth = 0.056f, rotRad = rotRad)
                drawPath(
                    path = inner,
                    color = Color.White.copy(alpha = 0.24f),
                    style = Stroke(width = 0.9.dp.toPx()),
                )
            }

            if (running || busy) {
                val barW = this.size.minDimension * 0.068f
                val barH = this.size.minDimension * 0.26f
                val gap = this.size.minDimension * 0.068f
                val radius = CornerRadius(barW * 0.45f, barW * 0.45f)
                drawRoundRect(
                    color = iconColor,
                    topLeft = Offset(cx - gap / 2f - barW, cy - barH / 2f),
                    size = Size(barW, barH),
                    cornerRadius = radius,
                )
                drawRoundRect(
                    color = iconColor,
                    topLeft = Offset(cx + gap / 2f, cy - barH / 2f),
                    size = Size(barW, barH),
                    cornerRadius = radius,
                )
            } else {
                val r = this.size.minDimension * 0.14f
                val play = Path().apply {
                    moveTo(cx - r * 0.52f, cy - r * 0.88f)
                    lineTo(cx + r * 0.98f, cy)
                    lineTo(cx - r * 0.52f, cy + r * 0.88f)
                    close()
                }
                drawPath(play, color = iconColor)
            }
        }
    }
}

private fun buildPetalPath(
    cx: Float,
    cy: Float,
    baseRadius: Float,
    lobes: Int,
    depth: Float,
    rotRad: Float,
): Path {
    val samples = 128
    val twoPi = (2.0 * PI).toFloat()
    val path = Path()
    for (i in 0 until samples) {
        val theta = twoPi * i / samples
        val r = baseRadius * (1f + depth * (0.88f * cos(lobes * theta) - 0.12f * cos(2 * lobes * theta)))
        val x = cx + r * cos(theta + rotRad)
        val y = cy + r * sin(theta + rotRad)
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    return path
}

/**
 * Smooth single-series cubic-Bezier gradient sparkline aligned 1:1 with Android's `SmoothSparkline`.
 * Renders a serene hairline curve when idle and fluidly scales with animated ceiling on live traffic.
 */
@Composable
fun DesktopSmoothSparkline(
    samples: List<Long>,
    color: Color,
    modifier: Modifier = Modifier,
    height: Dp = 32.dp,
) {
    val count = 24
    val values = remember(samples) {
        FloatArray(count) { i ->
            val idx = samples.size - count + i
            if (idx in samples.indices) samples[idx].coerceAtLeast(0L).toFloat() else 0f
        }
    }
    val rawPeak = remember(values) { values.maxOrNull()?.coerceAtLeast(0f) ?: 0f }
    val smoothPeak by animateFloatAsState(
        targetValue = maxOf(rawPeak, 16f * 1024f) * 1.15f,
        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
    )

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height),
    ) {
        val w = size.width
        val h = size.height
        val topPad = 4.dp.toPx()
        val bottomPad = 2.dp.toPx()
        val usableH = (h - topPad - bottomPad).coerceAtLeast(2f)
        val baselineY = h - bottomPad

        if (rawPeak <= 0f) {
            drawLine(
                color = color.copy(alpha = 0.24f),
                start = Offset(0f, baselineY - 1.dp.toPx()),
                end = Offset(w, baselineY - 1.dp.toPx()),
                strokeWidth = 1.4.dp.toPx(),
                cap = StrokeCap.Round,
            )
            return@Canvas
        }

        val smoothed = FloatArray(count) { i ->
            val prev = values[(i - 1).coerceAtLeast(0)]
            val cur = values[i]
            val next = values[(i + 1).coerceAtMost(count - 1)]
            0.22f * prev + 0.56f * cur + 0.22f * next
        }

        val stepX = w / (count - 1).coerceAtLeast(1).toFloat()
        // An upward jump can outrun the tween. Keep distinct high samples
        // distinct instead of clipping them all to the top of the chart.
        val ceiling = maxOf(rawPeak, smoothPeak)
        val pts = Array(count) { i ->
            val norm = (smoothed[i] / ceiling).coerceIn(0f, 1f)
            Offset(i * stepX, baselineY - norm * usableH)
        }

        val strokePath = Path().apply {
            moveTo(pts[0].x, pts[0].y)
            for (i in 0 until count - 1) {
                val p0 = pts[i]
                val p1 = pts[i + 1]
                val midX = (p0.x + p1.x) / 2f
                cubicTo(midX, p0.y, midX, p1.y, p1.x, p1.y)
            }
        }

        val fillPath = Path().apply {
            addPath(strokePath)
            lineTo(w, h)
            lineTo(0f, h)
            close()
        }

        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                colors = listOf(color.copy(alpha = 0.24f), color.copy(alpha = 0.02f)),
                startY = topPad,
                endY = h,
            ),
        )
        drawPath(
            path = strokePath,
            color = color,
            style = Stroke(
                width = 1.8.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
    }
}

/**
 * Borderless flowing upload/download stream designed for the luminous right half of the Fluid-Horizon Hero.
 * Zero nested card box; gradient sparkline glides cleanly along the bottom contour.
 */
@Composable
fun FluidSpeedStream(
    label: String,
    rateNumber: String,
    rateUnit: String,
    totalText: String,
    samples: List<Long>,
    accentColor: Color,
    warmingUp: Boolean,
    modifier: Modifier = Modifier,
) {
    val c = LocalDesktopColors.current
    val shimmerAlpha = if (warmingUp) {
        val inf = rememberInfiniteTransition()
        val a by inf.animateFloat(
            initialValue = 0.36f,
            targetValue = 0.82f,
            animationSpec = infiniteRepeatable(tween(820, easing = LinearEasing), RepeatMode.Reverse),
        )
        a
    } else 0.6f

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = label,
                    style = WispDesktopType.small.copy(fontWeight = FontWeight.SemiBold),
                    color = accentColor,
                )
                Text(
                    text = totalText,
                    style = WispDesktopType.small,
                    color = c.quiet,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(5.dp))
            AnimatedContent(
                targetState = warmingUp,
                transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(140)) },
            ) { isWarming ->
                if (isWarming) {
                    Box(Modifier.height(28.dp).fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                        Box(
                            Modifier
                                .width(72.dp)
                                .height(15.dp)
                                .clip(RoundedCornerShape(7.5.dp))
                                .background(c.track.copy(alpha = shimmerAlpha)),
                        )
                    }
                } else {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = rateNumber,
                            style = WispDesktopType.rate.copy(fontSize = 21.sp),
                            color = c.ink,
                            maxLines = 1,
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = rateUnit,
                            style = WispDesktopType.small,
                            color = c.mid,
                            modifier = Modifier.padding(bottom = 2.5.dp),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        if (warmingUp) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(36.dp)
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(CircleShape)
                        .background(accentColor.copy(alpha = 0.25f * shimmerAlpha)),
                )
            }
        } else {
            DesktopSmoothSparkline(
                samples = samples,
                color = accentColor,
                height = 36.dp,
            )
        }
    }
}

/**
 * Dual-series smooth cubic-Bezier sparkline overlaying Download (accent) and Upload (amber)
 * cleanly along the bottom contour of the stacked speed panel.
 */
@Composable
fun DesktopDualSparkline(
    downSamples: List<Long>,
    upSamples: List<Long>,
    downColor: Color,
    upColor: Color,
    modifier: Modifier = Modifier,
    height: Dp = 32.dp,
) {
    val count = 24
    val downVals = remember(downSamples) {
        FloatArray(count) { i ->
            val idx = downSamples.size - count + i
            if (idx in downSamples.indices) downSamples[idx].coerceAtLeast(0L).toFloat() else 0f
        }
    }
    val upVals = remember(upSamples) {
        FloatArray(count) { i ->
            val idx = upSamples.size - count + i
            if (idx in upSamples.indices) upSamples[idx].coerceAtLeast(0L).toFloat() else 0f
        }
    }
    val rawPeak = remember(downVals, upVals) {
        maxOf(downVals.maxOrNull() ?: 0f, upVals.maxOrNull() ?: 0f).coerceAtLeast(0f)
    }
    val smoothPeak by animateFloatAsState(
        targetValue = maxOf(rawPeak, 16f * 1024f) * 1.15f,
        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
    )

    Canvas(modifier = modifier.fillMaxWidth().height(height)) {
        val w = size.width
        val h = size.height
        val topPad = 4.dp.toPx()
        val bottomPad = 2.dp.toPx()
        val usableH = (h - topPad - bottomPad).coerceAtLeast(2f)
        val baselineY = h - bottomPad

        if (rawPeak <= 0f) {
            drawLine(
                color = downColor.copy(alpha = 0.22f),
                start = Offset(0f, baselineY - 1.dp.toPx()),
                end = Offset(w, baselineY - 1.dp.toPx()),
                strokeWidth = 1.4.dp.toPx(),
                cap = StrokeCap.Round,
            )
            return@Canvas
        }

        val stepX = w / (count - 1).coerceAtLeast(1).toFloat()
        val ceiling = maxOf(rawPeak, smoothPeak)

        fun buildSmoothPath(values: FloatArray): Path {
            val smoothed = FloatArray(count) { i ->
                val prev = values[(i - 1).coerceAtLeast(0)]
                val cur = values[i]
                val next = values[(i + 1).coerceAtMost(count - 1)]
                0.22f * prev + 0.56f * cur + 0.22f * next
            }
            val pts = Array(count) { i ->
                val norm = (smoothed[i] / ceiling).coerceIn(0f, 1f)
                Offset(i * stepX, baselineY - norm * usableH)
            }
            return Path().apply {
                moveTo(pts[0].x, pts[0].y)
                for (i in 0 until count - 1) {
                    val p0 = pts[i]
                    val p1 = pts[i + 1]
                    val midX = (p0.x + p1.x) / 2f
                    cubicTo(midX, p0.y, midX, p1.y, p1.x, p1.y)
                }
            }
        }

        val downStroke = buildSmoothPath(downVals)
        val downFill = Path().apply {
            addPath(downStroke)
            lineTo(w, h)
            lineTo(0f, h)
            close()
        }
        drawPath(
            path = downFill,
            brush = Brush.verticalGradient(
                colors = listOf(downColor.copy(alpha = 0.20f), downColor.copy(alpha = 0.01f)),
                startY = topPad,
                endY = h,
            ),
        )
        drawPath(
            path = downStroke,
            color = downColor,
            style = Stroke(width = 1.85.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )

        val upStroke = buildSmoothPath(upVals)
        drawPath(
            path = upStroke,
            color = upColor.copy(alpha = 0.88f),
            style = Stroke(width = 1.55.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/**
 * Stacked 2-row Download / Upload speed display with dual-curve bottom sparkline (zero cumulative clutter).
 */
@Composable
fun StackedDualSpeedStream(
    downLabel: String,
    downNumber: String,
    downUnit: String,
    upLabel: String,
    upNumber: String,
    upUnit: String,
    downSamples: List<Long>,
    upSamples: List<Long>,
    downColor: Color,
    upColor: Color,
    warmingUp: Boolean,
    modifier: Modifier = Modifier,
) {
    val c = LocalDesktopColors.current
    val shimmerAlpha = if (warmingUp) {
        val inf = rememberInfiniteTransition()
        val a by inf.animateFloat(
            initialValue = 0.36f,
            targetValue = 0.82f,
            animationSpec = infiniteRepeatable(tween(820, easing = LinearEasing), RepeatMode.Reverse),
        )
        a
    } else 0.6f

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier.padding(start = 22.dp, end = 22.dp, top = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StackedSpeedLine(
                label = downLabel,
                rateNumber = downNumber,
                rateUnit = downUnit,
                accentColor = downColor,
                warmingUp = warmingUp,
                shimmerAlpha = shimmerAlpha,
            )
            StackedSpeedLine(
                label = upLabel,
                rateNumber = upNumber,
                rateUnit = upUnit,
                accentColor = upColor,
                warmingUp = warmingUp,
                shimmerAlpha = shimmerAlpha,
            )
        }
        Spacer(Modifier.height(6.dp))
        if (warmingUp) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(32.dp)
                    .padding(horizontal = 22.dp, vertical = 14.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(CircleShape)
                        .background(downColor.copy(alpha = 0.24f * shimmerAlpha)),
                )
            }
        } else {
            DesktopDualSparkline(
                downSamples = downSamples,
                upSamples = upSamples,
                downColor = downColor,
                upColor = upColor,
                height = 32.dp,
            )
        }
    }
}

@Composable
private fun StackedSpeedLine(
    label: String,
    rateNumber: String,
    rateUnit: String,
    accentColor: Color,
    warmingUp: Boolean,
    shimmerAlpha: Float,
) {
    val c = LocalDesktopColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold),
            color = accentColor,
        )
        AnimatedContent(
            targetState = warmingUp,
            transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(140)) },
        ) { isWarming ->
            if (isWarming) {
                Box(
                    Modifier
                        .width(68.dp)
                        .height(16.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(c.track.copy(alpha = shimmerAlpha)),
                )
            } else {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = rateNumber,
                        style = WispDesktopType.rate.copy(fontSize = 19.sp),
                        color = c.ink,
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = rateUnit,
                        style = WispDesktopType.small,
                        color = c.mid,
                        modifier = Modifier.padding(bottom = 2.dp),
                    )
                }
            }
        }
    }
}

/**
 * Android-aligned Upload / Download live speed card with flush-bottom gradient sparkline,
 * cumulative session total, and calm shimmer warmup state.
 */
@Composable
fun DesktopSpeedSparkTile(
    label: String,
    rateNumber: String,
    rateUnit: String,
    totalText: String,
    samples: List<Long>,
    accentColor: Color,
    warmingUp: Boolean,
    modifier: Modifier = Modifier,
) {
    val c = LocalDesktopColors.current
    val shape = RoundedCornerShape(14.dp)
    val shimmerAlpha = if (warmingUp) {
        val inf = rememberInfiniteTransition()
        val a by inf.animateFloat(
            initialValue = 0.36f,
            targetValue = 0.82f,
            animationSpec = infiniteRepeatable(tween(820, easing = LinearEasing), RepeatMode.Reverse),
        )
        a
    } else 0.6f

    Column(
        modifier = modifier
            .clip(shape)
            .background(c.glassTileBg)
            .border(
                width = 0.85.dp,
                brush = Brush.verticalGradient(listOf(c.glassSpecularTop, c.glassSpecularBot)),
                shape = shape,
            )
            .padding(top = 10.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.padding(horizontal = 12.dp)) {
            Text(
                text = label,
                style = WispDesktopType.small.copy(fontWeight = FontWeight.SemiBold),
                color = accentColor,
            )
            Spacer(Modifier.height(3.dp))
            AnimatedContent(
                targetState = warmingUp,
                transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(140)) },
            ) { isWarming ->
                if (isWarming) {
                    Box(Modifier.height(24.dp).fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                        Box(
                            Modifier
                                .width(64.dp)
                                .height(14.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .background(c.track.copy(alpha = shimmerAlpha)),
                        )
                    }
                } else {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = rateNumber,
                            style = WispDesktopType.rate,
                            color = c.ink,
                            maxLines = 1,
                        )
                        Spacer(Modifier.width(3.dp))
                        Text(
                            text = rateUnit,
                            style = WispDesktopType.small,
                            color = c.mid,
                            modifier = Modifier.padding(bottom = 2.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = totalText,
                style = WispDesktopType.small,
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
                    .height(32.dp)
                    .padding(horizontal = 12.dp, vertical = 14.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(CircleShape)
                        .background(accentColor.copy(alpha = 0.25f * shimmerAlpha)),
                )
            }
        } else {
            DesktopSmoothSparkline(
                samples = samples,
                color = accentColor,
                height = 32.dp,
            )
        }
    }
}

/**
 * Liquid-silk dual-line traffic waveform (retained for compatibility).
 */
@Composable
fun TrafficSparkline(
    samples: List<TrafficSample>,
    modifier: Modifier = Modifier,
) {
    val c = LocalDesktopColors.current
    val padded = remember(samples) {
        val targetSize = 36
        if (samples.size >= targetSize) samples.takeLast(targetSize)
        else List(targetSize - samples.size) { TrafficSample(0L, 0L) } + samples
    }
    val rawMax = remember(padded) {
        padded.maxOf { maxOf(it.downBps, it.upBps) }.coerceAtLeast(32L * 1024L).toFloat() * 1.25f
    }
    val smoothMax by animateFloatAsState(
        targetValue = rawMax,
        animationSpec = tween(durationMillis = 480, easing = FastOutSlowInEasing),
    )

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val padTop = 8.dp.toPx()
        val padBottom = 6.dp.toPx()
        val usableH = (h - padTop - padBottom).coerceAtLeast(1f)
        val stepX = (w - 10f) / (padded.size - 1).coerceAtLeast(1)

        // Ultra-faint frosted horizon guide
        drawLine(
            color = c.ink.copy(alpha = if (c.dark) 0.06f else 0.05f),
            start = Offset(0f, h - padBottom),
            end = Offset(w - 8f, h - padBottom),
            strokeWidth = 1f,
        )

        fun smoothSeries(selector: (TrafficSample) -> Long): FloatArray {
            val raw = FloatArray(padded.size) { selector(padded[it]).toFloat() }
            val out = FloatArray(raw.size)
            for (i in raw.indices) {
                val prev = raw[(i - 1).coerceAtLeast(0)]
                val cur = raw[i]
                val next = raw[(i + 1).coerceAtMost(raw.lastIndex)]
                out[i] = 0.22f * prev + 0.56f * cur + 0.22f * next
            }
            return out
        }

        fun buildLine(values: FloatArray): Pair<Path, Offset> {
            val path = Path()
            var last = Offset(0f, h - padBottom)
            values.forEachIndexed { idx, v ->
                val x = idx * stepX
                val ratio = (v / smoothMax.coerceAtLeast(1f)).coerceIn(0f, 1f)
                val y = h - padBottom - ratio * usableH
                val cur = Offset(x, y)
                if (idx == 0) {
                    path.moveTo(cur.x, cur.y)
                } else {
                    val midX = (last.x + cur.x) / 2f
                    path.cubicTo(midX, last.y, midX, cur.y, cur.x, cur.y)
                }
                last = cur
            }
            return path to last
        }

        val (downPath, downEnd) = buildLine(smoothSeries { it.downBps })
        val fillPath = Path().apply {
            addPath(downPath)
            lineTo(downEnd.x, h - padBottom)
            lineTo(0f, h - padBottom)
            close()
        }
        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                listOf(c.accent.copy(alpha = if (c.dark) 0.28f else 0.18f), Color.Transparent),
                startY = padTop,
                endY = h - padBottom,
            ),
        )
        drawPath(downPath, color = c.accent, style = Stroke(width = 2.1.dp.toPx(), cap = StrokeCap.Round))

        val (upPath, upEnd) = buildLine(smoothSeries { it.upBps })
        drawPath(upPath, color = c.amber.copy(alpha = 0.90f), style = Stroke(width = 1.65.dp.toPx(), cap = StrokeCap.Round))

        drawCircle(c.accent.copy(alpha = 0.22f), radius = 6.dp.toPx(), center = downEnd)
        drawCircle(c.accent, radius = 3.dp.toPx(), center = downEnd)
        drawCircle(c.amber, radius = 2.4.dp.toPx(), center = upEnd)
    }
}

/** Tactile macOS-style pill toggle switch with subtle knob shadow. */
@Composable
fun WispDesktopSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val c = LocalDesktopColors.current
    val track by animateColorAsState(if (checked) c.accent else c.track, tween(180))
    val thumbX by animateDpAsState(if (checked) 18.dp else 2.5.dp, spring(dampingRatio = 0.76f, stiffness = 420f))
    val interaction = remember { MutableInteractionSource() }

    Box(
        modifier = Modifier
            .size(width = 36.dp, height = 20.dp)
            .clip(CircleShape)
            .background(track.copy(alpha = if (enabled) 1f else 0.45f))
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .clickable(enabled = enabled, interactionSource = interaction, indication = null) {
                onCheckedChange(!checked)
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbX)
                .size(15.dp)
                .shadow(2.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.25f), spotColor = Color.Black.copy(alpha = 0.25f))
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

@Composable
fun DesktopTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    leading: (@Composable () -> Unit)? = null,
) {
    val c = LocalDesktopColors.current
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(c.surfaceSubtle)
            .border(1.dp, c.surfaceBorder, shape)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        leading?.invoke()
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(placeholder, style = WispDesktopType.caption, color = c.quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = singleLine,
                visualTransformation = visualTransformation,
                textStyle = WispDesktopType.body.copy(color = c.ink),
                cursorBrush = SolidColor(c.accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
fun DesktopButton(
    text: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    accentSoft: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.97f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 520f),
    )
    val shape = RoundedCornerShape(11.dp)

    val bgModifier = when {
        !enabled -> Modifier.background(c.surface.copy(alpha = 0.6f))
        primary -> Modifier
            .shadow(
                elevation = if (hovered) 6.dp else 4.dp,
                shape = shape,
                ambientColor = c.accent.copy(alpha = 0.30f),
                spotColor = c.accent.copy(alpha = 0.30f),
            )
            .background(
                Brush.verticalGradient(
                    listOf(
                        if (hovered) c.accentTop.copy(alpha = 0.94f) else c.accentTop,
                        if (hovered) c.accentBot.copy(alpha = 0.94f) else c.accentBot,
                    ),
                ),
            )
            .border(0.85.dp, Color.White.copy(alpha = 0.24f), shape)
        accentSoft -> Modifier.background(if (hovered) c.accentSoft.copy(alpha = c.accentSoft.alpha * 1.35f) else c.accentSoft)
        danger -> Modifier.background(if (hovered) c.red.copy(alpha = 0.16f) else c.red.copy(alpha = 0.10f))
        else -> Modifier
            .background(if (hovered) c.surfaceHover else c.surface)
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(listOf(c.glassSpecularTop, c.glassSpecularBot)),
                shape = shape,
            )
    }

    val isLightAccent = c.accent.red * 0.299f + c.accent.green * 0.587f + c.accent.blue * 0.114f > 0.68f
    val fg = when {
        !enabled -> c.quiet
        primary -> if (isLightAccent) Color(0xFF0E121B) else Color.White
        accentSoft -> c.accent
        danger -> c.red
        else -> c.ink
    }
    Row(
        modifier = modifier
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .clickable(enabled = enabled, interactionSource = interaction, indication = null, onClick = onClick)
            .scale(scale)
            .clip(shape)
            .then(bgModifier)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke()
        Text(text, style = WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold), color = fg, maxLines = 1)
    }
}

@Composable
fun TextActionLink(
    text: String,
    color: Color? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val base = color ?: c.accent
    Text(
        text = text,
        style = WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold),
        color = if (hovered) base.copy(alpha = 0.72f) else base,
        modifier = modifier
            .pointerHoverIcon(PointerIcon.Hand)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(vertical = 2.dp, horizontal = 3.dp),
    )
}

/**
 * Crisp hollow comet-arc spinner matching Wisp's restraint language across Android & Desktop.
 * Zero solid fill center and zero heavy track ring.
 */
@Composable
fun DesktopCometSpinner(
    size: Dp = 14.dp,
    color: Color = LocalDesktopColors.current.accent,
    strokeWidth: Dp = 1.8.dp,
    modifier: Modifier = Modifier,
) {
    val inf = rememberInfiniteTransition(label = "desktopComet")
    val angle = inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(820, easing = LinearEasing), RepeatMode.Restart),
        label = "cometAngle",
    )
    Canvas(modifier = modifier.size(size)) {
        val stroke = Stroke(width = strokeWidth.toPx(), cap = StrokeCap.Round)
        val brush = Brush.sweepGradient(
            0.0f to Color.Transparent,
            0.22f to Color.Transparent,
            0.68f to color.copy(alpha = 0.42f),
            1.0f to color,
        )
        rotate(degrees = angle.value) {
            drawArc(
                brush = brush,
                startAngle = 25f,
                sweepAngle = 275f,
                useCenter = false,
                style = stroke,
            )
        }
    }
}

/**
 * Custom Precision-Core Microchip Icon for Standard <-> Expert Mode switching.
 * Zero extra pills/frames; animates smoothly with damped spring core bloom & 90° micro-turn.
 */
@Composable
fun ExpertCoreIcon(
    active: Boolean,
    tint: Color,
    size: Dp = 17.dp,
    modifier: Modifier = Modifier,
) {
    val activeProgress = animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 340f),
        label = "expertCoreProgress",
    )
    val spinDeg = animateFloatAsState(
        targetValue = if (active) 90f else 0f,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = 280f),
        label = "expertCoreSpin",
    )
    Canvas(modifier = modifier.size(size)) {
        val p = activeProgress.value.coerceIn(0f, 1f)
        val w = this.size.width
        val h = this.size.height
        val sw = (1.45.dp.toPx()).coerceAtLeast(1.2f)
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)

        rotate(degrees = spinDeg.value) {
            // Outer microchip squircle
            val pad = w * 0.21f
            val bodySize = w - pad * 2f
            val cr = bodySize * 0.24f
            drawRoundRect(
                color = tint,
                topLeft = Offset(pad, pad),
                size = Size(bodySize, bodySize),
                cornerRadius = CornerRadius(cr, cr),
                style = stroke,
            )

            // 8 symmetric micro-pins (2 per edge)
            val pinLen = w * 0.13f
            val o1 = w * 0.37f
            val o2 = w * 0.63f
            // top & bottom
            drawLine(tint, Offset(o1, pad - pinLen), Offset(o1, pad), strokeWidth = sw, cap = StrokeCap.Round)
            drawLine(tint, Offset(o2, pad - pinLen), Offset(o2, pad), strokeWidth = sw, cap = StrokeCap.Round)
            drawLine(tint, Offset(o1, h - pad), Offset(o1, h - pad + pinLen), strokeWidth = sw, cap = StrokeCap.Round)
            drawLine(tint, Offset(o2, h - pad), Offset(o2, h - pad + pinLen), strokeWidth = sw, cap = StrokeCap.Round)
            // left & right
            drawLine(tint, Offset(pad - pinLen, o1), Offset(pad, o1), strokeWidth = sw, cap = StrokeCap.Round)
            drawLine(tint, Offset(pad - pinLen, o2), Offset(pad, o2), strokeWidth = sw, cap = StrokeCap.Round)
            drawLine(tint, Offset(w - pad, o1), Offset(w - pad + pinLen, o1), strokeWidth = sw, cap = StrokeCap.Round)
            drawLine(tint, Offset(w - pad, o2), Offset(w - pad + pinLen, o2), strokeWidth = sw, cap = StrokeCap.Round)

            // Center precision core: hollow hairline when standard, blooms solid when expert
            val corePad = w * 0.36f
            val coreSize = w - corePad * 2f
            if (p > 0.02f) {
                val fillSize = coreSize * (0.45f + 0.55f * p)
                val fillOff = (w - fillSize) / 2f
                drawRoundRect(
                    color = tint.copy(alpha = 0.22f + 0.78f * p),
                    topLeft = Offset(fillOff, fillOff),
                    size = Size(fillSize, fillSize),
                    cornerRadius = CornerRadius(fillSize * 0.28f, fillSize * 0.28f),
                )
            } else {
                drawRoundRect(
                    color = tint.copy(alpha = 0.55f),
                    topLeft = Offset(corePad, corePad),
                    size = Size(coreSize, coreSize),
                    cornerRadius = CornerRadius(coreSize * 0.28f, coreSize * 0.28f),
                    style = Stroke(width = sw * 0.8f),
                )
            }
        }
    }
}
