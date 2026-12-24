package com.wisp.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * Last-60-seconds traffic chart (PRD §3.3): blue bars above the baseline for download,
 * orange bars below for upload, drawn on one shared scale. Null samples are skipped so gaps
 * stay visible instead of being padded with fake zeros. Bars fade with age, like the prototype.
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
            .height(76.dp)
            .semantics { contentDescription = label },
    ) {
        val count = maxOf(up.size, down.size).coerceAtMost(CAPACITY)
        if (count <= 0) return@Canvas
        val w = size.width
        val h = size.height
        val slot = w / CAPACITY.toFloat()
        val barW = (slot * 0.66f).coerceAtLeast(1.2f)
        val base = h / 2f
        val scaleMax = maxBytesPerSec.coerceAtLeast(1L).toFloat()
        // Headroom so bars never touch the panel edges.
        val barArea = base - 3.dp.toPx()
        val radius = CornerRadius(barW * 0.45f, barW * 0.45f)
        for (i in 0 until count) {
            val slotIndex = CAPACITY - count + i
            val x = slotIndex * slot + (slot - barW) / 2f
            val alpha = (1f - (count - 1 - i) / 120f).coerceIn(0.25f, 1f)
            down.getOrNull(i)?.let { v ->
                val len = (v / scaleMax) * barArea
                if (len > 0.5f) {
                    drawRoundRect(
                        color = c.lineDown.copy(alpha = alpha),
                        topLeft = Offset(x, base - 1.5f - len),
                        size = Size(barW, len),
                        cornerRadius = radius,
                    )
                }
            }
            up.getOrNull(i)?.let { v ->
                val len = (v / scaleMax) * barArea
                if (len > 0.5f) {
                    drawRoundRect(
                        color = c.lineUp.copy(alpha = alpha),
                        topLeft = Offset(x, base + 1.5f),
                        size = Size(barW, len),
                        cornerRadius = radius,
                    )
                }
            }
        }
        // Thin baseline separates the two directions.
        drawLine(
            color = c.edge,
            start = Offset(0f, base),
            end = Offset(w, base),
            strokeWidth = 1.dp.toPx(),
        )
    }
}

private const val CAPACITY = 60
