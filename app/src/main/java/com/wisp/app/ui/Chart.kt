package com.wisp.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Surge 6-inspired bidirectional vertical-bar pulse graph (v1.2.0):
 * - Download bars grow upward in crisp brand blue; upload bars grow downward in warm amber.
 * - Both directions share a unified dynamic scale; null/zero slots rest cleanly as subtle baseline ticks.
 */
@Composable
fun TrafficGraph(
    up: List<Long?>,
    down: List<Long?>,
    maxBytesPerSec: Long,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    val label = "最近 60 秒的下载和上传脉冲速率"
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(84.dp)
            .semantics { contentDescription = label },
    ) {
        val w = size.width
        val h = size.height
        val base = h / 2f
        val areaH = base - 4.dp.toPx()
        val dash = PathEffect.dashPathEffect(floatArrayOf(2.5.dp.toPx(), 4.dp.toPx()), 0f)

        // Subtle peak reference guides above & below center horizon.
        drawLine(
            color = c.edge.copy(alpha = c.edge.alpha * 0.7f),
            start = Offset(0f, base - areaH),
            end = Offset(w, base - areaH),
            strokeWidth = 0.5.dp.toPx(),
            pathEffect = dash,
        )
        drawLine(
            color = c.edge.copy(alpha = c.edge.alpha * 0.7f),
            start = Offset(0f, base + areaH),
            end = Offset(w, base + areaH),
            strokeWidth = 0.5.dp.toPx(),
            pathEffect = dash,
        )

        val bars = CAPACITY
        val slotW = w / bars.toFloat()
        val barW = (slotW * 0.58f).coerceAtLeast(1.8.dp.toPx())
        val corner = CornerRadius(barW / 2f, barW / 2f)
        val count = maxOf(up.size, down.size).coerceAtMost(bars)
        val scaleMax = maxBytesPerSec.coerceAtLeast(1L).toFloat()
        val minBarH = 2.dp.toPx()
        val gapFromCenter = 1.dp.toPx()

        for (slot in 0 until bars) {
            val x = slot * slotW + (slotW - barW) / 2f
            val dataIdx = slot - (bars - count)
            val dVal = if (dataIdx in 0 until count) down.getOrNull(dataIdx) else null
            val uVal = if (dataIdx in 0 until count) up.getOrNull(dataIdx) else null

            val hasDown = maxBytesPerSec > 0L && dVal != null && dVal > 0L
            val hasUp = maxBytesPerSec > 0L && uVal != null && uVal > 0L

            if (!hasDown && !hasUp) {
                // Quiet Surge-style micro baseline tick dot so empty windows feel intentional and calibrated.
                drawCircle(
                    color = c.quiet.copy(alpha = if (c.dark) 0.28f else 0.24f),
                    radius = (barW * 0.32f).coerceAtLeast(0.8.dp.toPx()),
                    center = Offset(x + barW / 2f, base),
                )
            } else {
                if (hasDown) {
                    val mag = ((dVal!!.toFloat() / scaleMax) * (areaH - gapFromCenter)).coerceIn(minBarH, areaH - gapFromCenter)
                    drawRoundRect(
                        color = c.lineDown,
                        topLeft = Offset(x, base - gapFromCenter - mag),
                        size = Size(barW, mag),
                        cornerRadius = corner,
                    )
                }
                if (hasUp) {
                    val mag = ((uVal!!.toFloat() / scaleMax) * (areaH - gapFromCenter)).coerceIn(minBarH, areaH - gapFromCenter)
                    drawRoundRect(
                        color = c.lineUp,
                        topLeft = Offset(x, base + gapFromCenter),
                        size = Size(barW, mag),
                        cornerRadius = corner,
                    )
                }
            }
        }

        // Crisp 0.5dp center horizon.
        drawLine(
            color = c.edge,
            start = Offset(0f, base),
            end = Offset(w, base),
            strokeWidth = 0.5.dp.toPx(),
        )
    }
}

private const val CAPACITY = 48

/**
 * Smooth cubic-Bezier gradient area sparkline for Wisp 2.1's dual Upload / Download tiles.
 * Renders a serene hairline curve when idle (`maxVal == 0`) and fluidly scales on live traffic.
 */
@Composable
fun SmoothSparkline(
    samples: List<Long?>,
    color: Color,
    modifier: Modifier = Modifier,
    height: Dp = 36.dp,
) {
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height),
    ) {
        val w = size.width
        val h = size.height
        val count = 24
        val values = FloatArray(count) { i ->
            val idx = samples.size - count + i
            if (idx in samples.indices) (samples[idx] ?: 0L).coerceAtLeast(0L).toFloat() else 0f
        }
        val peak = values.maxOrNull()?.coerceAtLeast(0f) ?: 0f
        val topPad = 4.dp.toPx()
        val bottomPad = 2.dp.toPx()
        val usableH = (h - topPad - bottomPad).coerceAtLeast(2f)
        val baselineY = h - bottomPad

        if (peak <= 0f) {
            drawLine(
                color = color.copy(alpha = 0.24f),
                start = Offset(0f, baselineY - 1.dp.toPx()),
                end = Offset(w, baselineY - 1.dp.toPx()),
                strokeWidth = 1.4.dp.toPx(),
                cap = StrokeCap.Round,
            )
            return@Canvas
        }

        val stepX = w / (count - 1).coerceAtLeast(1).toFloat()
        val pts = Array(count) { i ->
            val norm = (values[i] / peak).coerceIn(0f, 1f)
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
