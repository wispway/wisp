package com.wisp.desktop.ui.components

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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.wisp.desktop.data.TrafficSample
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.WispDesktopType
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Wisp's signature 8-petal ceramic Bloom Seal (`r(θ) = R * (1 + d*(0.88*cos(8θ) - 0.12*cos(16θ)))`),
 * adapted for desktop top-left hero focal anchor with subtle breathing aura and hover micro-spring.
 */
@Composable
fun WispBloomSealButton(
    running: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
    size: Dp = 60.dp,
    modifier: Modifier = Modifier,
) {
    val c = LocalDesktopColors.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()

    val scale by animateFloatAsState(
        targetValue = if (hovered) 1.045f else 1f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 360f),
    )
    val inf = rememberInfiniteTransition()
    val slowRot by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(if (busy) 3200 else 28000, easing = LinearEasing)),
    )
    val breathe by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
    )

    val fillColor by animateColorAsState(
        targetValue = when {
            running || busy -> c.accent
            c.dark -> Color(0xFF202634)
            else -> Color(0xFFE7EDF6)
        },
        animationSpec = tween(220),
    )
    val iconColor by animateColorAsState(
        targetValue = when {
            running || busy -> Color.White
            c.dark -> Color(0xFFDCE4F2)
            else -> c.ink
        },
        animationSpec = tween(220),
    )

    Box(
        modifier = modifier
            .size(size)
            .scale(scale)
            .pointerHoverIcon(PointerIcon.Hand)
            .hoverable(interaction)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val cx = this.size.width / 2f
            val cy = this.size.height / 2f
            val baseR = this.size.minDimension * 0.42f
            val rotRad = Math.toRadians(if (running || busy) slowRot.toDouble() else 11.0).toFloat()

            // Delicate outer halo when running or hovered
            if (running || busy || hovered) {
                val haloR = baseR * (1.13f + 0.03f * breathe)
                val haloPath = buildPetalPath(cx, cy, haloR, lobes = 8, depth = 0.062f, rotRad = -rotRad * 0.5f)
                drawPath(
                    path = haloPath,
                    color = c.accent.copy(alpha = if (running || busy) (0.20f + 0.12f * breathe) else 0.18f),
                    style = Stroke(width = 1.2.dp.toPx()),
                )
            }

            // Sculpted 8-petal body
            val sealPath = buildPetalPath(cx, cy, baseR, lobes = 8, depth = 0.084f, rotRad = rotRad)
            drawPath(path = sealPath, color = fillColor)

            // Ceramic satin sheen
            drawPath(
                path = sealPath,
                brush = Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = if (running || busy) 0.28f else 0.36f),
                        Color.Transparent,
                        Color.Black.copy(alpha = if (running || busy) 0.14f else 0.06f),
                    ),
                ),
            )
            drawPath(
                path = sealPath,
                color = Color.White.copy(alpha = if (c.dark) 0.16f else 0.38f),
                style = Stroke(width = 0.9.dp.toPx()),
            )

            // Inner delicate petal rim when active
            if (running || busy) {
                val inner = buildPetalPath(cx, cy, baseR * 0.82f, lobes = 8, depth = 0.056f, rotRad = rotRad)
                drawPath(
                    path = inner,
                    color = Color.White.copy(alpha = 0.22f),
                    style = Stroke(width = 0.9.dp.toPx()),
                )
            }

            // Crisp Pause (running) or Play (stopped) glyph
            if (running || busy) {
                val barW = this.size.minDimension * 0.072f
                val barH = this.size.minDimension * 0.27f
                val gap = this.size.minDimension * 0.072f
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
                val r = this.size.minDimension * 0.145f
                val play = Path().apply {
                    moveTo(cx - r * 0.55f, cy - r * 0.88f)
                    lineTo(cx + r * 0.98f, cy)
                    lineTo(cx - r * 0.55f, cy + r * 0.88f)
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

/** Smooth dual-line Bezier traffic sparkline (Cobalt download + Amber upload) with glowing end-cap dot. */
@Composable
fun TrafficSparkline(
    samples: List<TrafficSample>,
    modifier: Modifier = Modifier,
) {
    val c = LocalDesktopColors.current
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val padTop = 8.dp.toPx()
        val padBottom = 6.dp.toPx()
        val usableH = (h - padTop - padBottom).coerceAtLeast(1f)

        // Subtle dashed reference hairlines
        val dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx()))
        for (frac in listOf(0.22f, 0.58f)) {
            val y = padTop + usableH * frac
            drawLine(c.hairlineSoft, Offset(0f, y), Offset(w - 6f, y), strokeWidth = 1f, pathEffect = dash)
        }
        drawLine(c.hairlineSoft, Offset(0f, h - padBottom), Offset(w - 6f, h - padBottom), strokeWidth = 1f)

        val pts = if (samples.size >= 2) samples else List(24) { TrafficSample(0L, 0L) }
        val maxVal = pts.maxOf { maxOf(it.downBps, it.upBps) }.coerceAtLeast(64 * 1024L).toFloat() * 1.15f
        val stepX = (w - 8f) / (pts.size - 1).coerceAtLeast(1)

        fun buildLine(selector: (TrafficSample) -> Long): Pair<Path, Offset> {
            val path = Path()
            var last = Offset(0f, h - padBottom)
            pts.forEachIndexed { idx, s ->
                val x = idx * stepX
                val ratio = (selector(s).toFloat() / maxVal).coerceIn(0f, 1f)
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

        val (downPath, downEnd) = buildLine { it.downBps }
        val fillPath = Path().apply {
            addPath(downPath)
            lineTo(downEnd.x, h - padBottom)
            lineTo(0f, h - padBottom)
            close()
        }
        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                listOf(c.accent.copy(alpha = if (c.dark) 0.24f else 0.16f), Color.Transparent),
                startY = padTop,
                endY = h - padBottom,
            ),
        )
        drawPath(downPath, color = c.accent, style = Stroke(width = 2.1.dp.toPx(), cap = StrokeCap.Round))

        val (upPath, upEnd) = buildLine { it.upBps }
        drawPath(upPath, color = c.amber, style = Stroke(width = 1.65.dp.toPx(), cap = StrokeCap.Round))

        // Glowing live end-cap dots
        drawCircle(c.accent.copy(alpha = 0.24f), radius = 6.dp.toPx(), center = downEnd)
        drawCircle(c.accent, radius = 3.2.dp.toPx(), center = downEnd)
        drawCircle(c.amber, radius = 2.5.dp.toPx(), center = upEnd)
    }
}

@Composable
fun HairlineH(modifier: Modifier = Modifier, soft: Boolean = false) {
    val c = LocalDesktopColors.current
    Box(modifier.fillMaxWidth().height(1.dp).background(if (soft) c.hairlineSoft else c.hairline))
}

@Composable
fun HairlineV(modifier: Modifier = Modifier, soft: Boolean = false) {
    val c = LocalDesktopColors.current
    Box(modifier.fillMaxHeight().width(1.dp).background(if (soft) c.hairlineSoft else c.hairline))
}

/** Crisp macOS-style minimal toggle switch (zero clutter). */
@Composable
fun WispDesktopSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val c = LocalDesktopColors.current
    val track by animateColorAsState(if (checked) c.accent else c.track, tween(160))
    val thumbX by animateDpAsState(if (checked) 16.dp else 2.dp, spring(dampingRatio = 0.78f, stiffness = 420f))
    val interaction = remember { MutableInteractionSource() }

    Box(
        modifier = Modifier
            .size(width = 34.dp, height = 19.dp)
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
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

/** Minimal underline text tab (replaces noisy pill buttons). */
@Composable
fun UnderlineTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    count: String? = null,
    verticalPadding: Dp = 12.dp,
) {
    val c = LocalDesktopColors.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val textColor by animateColorAsState(
        when {
            selected -> c.ink
            hovered -> c.ink.copy(alpha = 0.85f)
            else -> c.mid
        },
        tween(130),
    )

    Column(
        modifier = Modifier
            .pointerHoverIcon(PointerIcon.Hand)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier = Modifier.padding(top = verticalPadding, bottom = verticalPadding - 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = label,
                style = if (selected) WispDesktopType.bodyStrong else WispDesktopType.bodyMedium,
                color = textColor,
            )
            if (!count.isNullOrBlank()) {
                Text(
                    text = count,
                    style = WispDesktopType.caption,
                    color = if (selected) c.accent.copy(alpha = 0.85f) else c.quiet,
                )
            }
        }
        Box(
            Modifier
                .width(if (selected) 24.dp else 0.dp)
                .height(2.dp)
                .clip(CircleShape)
                .background(if (selected) c.accent else Color.Transparent),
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
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(c.subtle)
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        leading?.invoke()
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(placeholder, style = WispDesktopType.caption, color = c.quiet)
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
    danger: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg by animateColorAsState(
        when {
            !enabled -> c.subtle.copy(alpha = 0.6f)
            primary -> if (hovered) c.accent.copy(alpha = 0.90f) else c.accent
            danger -> if (hovered) c.red.copy(alpha = 0.16f) else c.red.copy(alpha = 0.10f)
            else -> if (hovered) c.hover else c.subtle
        },
        tween(120),
    )
    val fg = when {
        !enabled -> c.quiet
        primary -> Color.White
        danger -> c.red
        else -> c.ink
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .hoverable(interaction)
            .clickable(enabled = enabled, interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = WispDesktopType.bodyStrong.copy(fontWeight = FontWeight.SemiBold), color = fg)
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
        color = if (hovered) base.copy(alpha = 0.78f) else base,
        modifier = modifier
            .pointerHoverIcon(PointerIcon.Hand)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(vertical = 2.dp, horizontal = 2.dp),
    )
}
