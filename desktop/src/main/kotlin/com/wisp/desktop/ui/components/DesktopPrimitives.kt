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
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.wisp.desktop.data.TrafficSample
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.WispDesktopType
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Strictly 1-layer soft tonal rounded container (replaces harsh 1px gridlines).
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
            .clip(shape)
            .background(c.surface)
            .border(1.dp, c.surfaceBorder, shape)
            .padding(padding),
        content = content,
    )
}

/**
 * macOS-style sliding rounded segmented control with crisp elevated active thumb.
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
    val trackShape = RoundedCornerShape(11.dp)
    val thumbShape = RoundedCornerShape(8.5.dp)

    Row(
        modifier = modifier
            .clip(trackShape)
            .background(c.segTrack)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEach { (value, label) ->
            val isSel = value == selected
            val interaction = remember { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            val textColor by animateColorAsState(
                when {
                    isSel -> c.ink
                    hovered -> c.ink.copy(alpha = 0.85f)
                    else -> c.mid
                },
                tween(130),
            )
            Box(
                modifier = Modifier
                    .then(if (fillWidth) Modifier.weight(1f) else Modifier)
                    .then(
                        if (isSel) {
                            Modifier
                                .shadow(
                                    elevation = if (c.dark) 3.dp else 2.5.dp,
                                    shape = thumbShape,
                                    ambientColor = Color.Black.copy(alpha = if (c.dark) 0.45f else 0.14f),
                                    spotColor = Color.Black.copy(alpha = if (c.dark) 0.45f else 0.14f),
                                )
                                .clip(thumbShape)
                                .background(c.segThumb)
                                .border(
                                    width = 0.75.dp,
                                    color = if (c.dark) Color.White.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.9f),
                                    shape = thumbShape,
                                )
                        } else {
                            Modifier.clip(thumbShape)
                        },
                    )
                    .pointerHoverIcon(PointerIcon.Hand)
                    .hoverable(interaction)
                    .clickable(interactionSource = interaction, indication = null) { onSelect(value) }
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

/**
 * Wisp's signature 8-petal ceramic Bloom Seal with sculpted satin sheen & ambient glow shadow.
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

    val topCol by animateColorAsState(
        targetValue = when {
            running || busy -> Color(0xFF3394FF)
            c.dark -> Color(0xFF2B3448)
            else -> Color(0xFFFFFFFF)
        },
        animationSpec = tween(220),
    )
    val botCol by animateColorAsState(
        targetValue = when {
            running || busy -> Color(0xFF004AD1)
            c.dark -> Color(0xFF1F2636)
            else -> Color(0xFFE6EDF7)
        },
        animationSpec = tween(220),
    )
    val iconColor by animateColorAsState(
        targetValue = when {
            running || busy -> Color.White
            c.dark -> Color(0xFFE5ECF8)
            else -> Color(0xFF1E293B)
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
            val baseR = this.size.minDimension * 0.405f
            val rotRad = Math.toRadians(if (running || busy) slowRot.toDouble() else 11.0).toFloat()

            // Soft luminous ambient shadow underneath the seal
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

            // Delicate outer petal halo
            val haloR = baseR * (1.13f + if (running || busy) 0.025f * breathe else 0f)
            val haloPath = buildPetalPath(cx, cy, haloR, lobes = 8, depth = 0.060f, rotRad = -rotRad * 0.5f)
            drawPath(
                path = haloPath,
                color = when {
                    running || busy -> c.accent.copy(alpha = 0.24f + 0.12f * breathe)
                    hovered -> c.accent.copy(alpha = 0.22f)
                    c.dark -> Color.White.copy(alpha = 0.10f)
                    else -> Color(0x160F172A)
                },
                style = Stroke(width = 1.2.dp.toPx()),
            )

            // Sculpted 8-petal body with ceramic vertical gradient
            val sealPath = buildPetalPath(cx, cy, baseR, lobes = 8, depth = 0.084f, rotRad = rotRad)
            drawPath(
                path = sealPath,
                brush = Brush.verticalGradient(listOf(topCol, botCol)),
            )
            drawPath(
                path = sealPath,
                color = Color.White.copy(alpha = if (running || busy) 0.34f else if (c.dark) 0.14f else 0.72f),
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

/** Velvety dual-line Bezier traffic sparkline (zero harsh reference gridlines). */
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

        val pts = if (samples.size >= 2) samples else List(24) { TrafficSample(0L, 0L) }
        val maxVal = pts.maxOf { maxOf(it.downBps, it.upBps) }.coerceAtLeast(64 * 1024L).toFloat() * 1.15f
        val stepX = (w - 10f) / (pts.size - 1).coerceAtLeast(1)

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
                listOf(c.accent.copy(alpha = if (c.dark) 0.26f else 0.17f), Color.Transparent),
                startY = padTop,
                endY = h - padBottom,
            ),
        )
        drawPath(downPath, color = c.accent, style = Stroke(width = 2.3.dp.toPx(), cap = StrokeCap.Round))

        val (upPath, upEnd) = buildLine { it.upBps }
        drawPath(upPath, color = c.amber, style = Stroke(width = 1.75.dp.toPx(), cap = StrokeCap.Round))

        drawCircle(c.accent.copy(alpha = 0.22f), radius = 7.dp.toPx(), center = downEnd)
        drawCircle(c.accent, radius = 3.5.dp.toPx(), center = downEnd)
        drawCircle(c.amber, radius = 2.6.dp.toPx(), center = upEnd)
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
    val track by animateColorAsState(if (checked) c.accent else c.track, tween(160))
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
            .background(c.surface)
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
            .border(0.75.dp, Color.White.copy(alpha = 0.22f), shape)
        accentSoft -> Modifier.background(if (hovered) c.accentSoft.copy(alpha = c.accentSoft.alpha * 1.35f) else c.accentSoft)
        danger -> Modifier.background(if (hovered) c.red.copy(alpha = 0.16f) else c.red.copy(alpha = 0.10f))
        else -> Modifier
            .background(if (hovered) c.surfaceHover else c.surface)
            .border(1.dp, c.surfaceBorder, shape)
    }

    val fg = when {
        !enabled -> c.quiet
        primary -> Color.White
        accentSoft -> c.accent
        danger -> c.red
        else -> c.ink
    }
    Row(
        modifier = modifier
            .clip(shape)
            .then(bgModifier)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .hoverable(interaction)
            .clickable(enabled = enabled, interactionSource = interaction, indication = null, onClick = onClick)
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
