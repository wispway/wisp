package com.wisp.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * Surge-style dual-direction smooth throughput area graph (PRD §3.3, v0.8.0 visual craft):
 * - Download renders as a smooth blue curve + soft gradient fill above the thin center baseline.
 * - Upload renders as a smooth warm-amber curve + soft gradient fill below the baseline.
 * - Both directions share one scale; null measurement gaps break the path honestly (never padded).
 */
@Composable
fun TrafficGraph(
    up: List<Long?>,
    down: List<Long?>,
    maxBytesPerSec: Long,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    val label = "最近 60 秒的下载和上传速率"
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(80.dp)
            .semantics { contentDescription = label },
    ) {
        val w = size.width
        val h = size.height
        val base = h / 2f
        val areaH = base - 5.dp.toPx()
        val dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx()), 0f)

        // Subtle peak reference hairlines above & below baseline.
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

        val count = maxOf(up.size, down.size).coerceAtMost(CAPACITY)
        // Skip stroking a flat zero baseline when idle so the horizon hairline stays calm and clean.
        if (count > 0 && maxBytesPerSec > 0L) {
            val step = w / (CAPACITY - 1).coerceAtLeast(1).toFloat()
            val scaleMax = maxBytesPerSec.coerceAtLeast(1L).toFloat()
            val strokeW = 1.6.dp.toPx()

            fun drawSeries(values: List<Long?>, upward: Boolean, color: Color) {
                val segments = mutableListOf<MutableList<Offset>>()
                var current = mutableListOf<Offset>()
                for (i in 0 until count) {
                    val v = values.getOrNull(i)
                    if (v == null) {
                        if (current.isNotEmpty()) {
                            segments += current
                            current = mutableListOf()
                        }
                        continue
                    }
                    val slotIndex = CAPACITY - count + i
                    val x = slotIndex * step
                    val mag = ((v.toFloat() / scaleMax) * areaH).coerceIn(0f, areaH)
                    val y = if (upward) base - mag else base + mag
                    current += Offset(x, y)
                }
                if (current.isNotEmpty()) segments += current

                val fillBrush = if (upward) {
                    Brush.verticalGradient(
                        colors = listOf(color.copy(alpha = if (c.dark) 0.32f else 0.22f), color.copy(alpha = 0.01f)),
                        startY = base - areaH,
                        endY = base,
                    )
                } else {
                    Brush.verticalGradient(
                        colors = listOf(color.copy(alpha = 0.01f), color.copy(alpha = if (c.dark) 0.28f else 0.18f)),
                        startY = base,
                        endY = base + areaH,
                    )
                }

                for (pts in segments) {
                    if (pts.all { kotlin.math.abs(it.y - base) < 0.5f }) continue
                    if (pts.size == 1) {
                        val p = pts[0]
                        drawLine(color = color, start = Offset(p.x, base), end = p, strokeWidth = strokeW, cap = StrokeCap.Round)
                        continue
                    }
                    val strokePath = Path().apply {
                        moveTo(pts[0].x, pts[0].y)
                        for (k in 0 until pts.lastIndex) {
                            val p0 = pts[k]
                            val p1 = pts[k + 1]
                            val cx = (p0.x + p1.x) * 0.5f
                            cubicTo(cx, p0.y, cx, p1.y, p1.x, p1.y)
                        }
                    }
                    val fillPath = Path().apply {
                        addPath(strokePath)
                        lineTo(pts.last().x, base)
                        lineTo(pts.first().x, base)
                        close()
                    }
                    drawPath(path = fillPath, brush = fillBrush)
                    drawPath(
                        path = strokePath,
                        color = color,
                        style = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }
            }

            drawSeries(down, upward = true, color = c.lineDown)
            drawSeries(up, upward = false, color = c.lineUp)
        }

        // Crisp 0.5dp center baseline separating download and upload.
        drawLine(
            color = c.edge,
            start = Offset(0f, base),
            end = Offset(w, base),
            strokeWidth = 0.5.dp.toPx(),
        )
    }
}

private const val CAPACITY = 60
