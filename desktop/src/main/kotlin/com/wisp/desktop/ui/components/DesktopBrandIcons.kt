package com.wisp.desktop.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.desktop.ui.theme.LocalDesktopColors
import java.util.Locale

private val GitHubOctocatVector: ImageVector by lazy {
    ImageVector.Builder(
        name = "GitHubOctocat",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        addPath(
            pathData = addPathNodes(
                "M12 2C6.48 2 2 6.58 2 12.26C2 16.8 4.87 20.64 8.84 21.99C9.34 22.08 9.52 21.77 9.52 21.5C9.52 21.26 9.51 20.47 9.51 19.62C6.73 20.24 6.14 18.41 6.14 18.41C5.68 17.22 5.03 16.91 5.03 16.91C4.12 16.28 5.1 16.29 5.1 16.29C6.1 16.36 6.63 17.34 6.63 17.34C7.52 18.9 8.97 18.45 9.54 18.19C9.63 17.53 9.89 17.08 10.17 16.82C7.95 16.56 5.62 15.69 5.62 11.77C5.62 10.65 6.01 9.74 6.65 9.03C6.55 8.77 6.2 7.72 6.75 6.31C6.75 6.31 7.59 6.04 9.5 7.36C10.3 7.13 11.15 7.02 12 7.02C12.85 7.02 13.7 7.13 14.5 7.36C16.41 6.04 17.25 6.31 17.25 6.31C17.8 7.72 17.45 8.77 17.35 9.03C17.99 9.74 18.38 10.65 18.38 11.77C18.38 15.7 16.04 16.56 13.82 16.81C14.18 17.13 14.5 17.75 14.5 18.71C14.5 20.08 14.49 21.18 14.49 21.5C14.49 21.77 14.67 22.09 15.18 21.99C19.14 20.64 22 16.8 22 12.26C22 6.58 17.52 2 12 2Z",
            ),
            fill = SolidColor(Color.Black),
        )
    }.build()
}

/**
 * Crisp vector brand marks for the 2x2 Connectivity Probe grid (Google, GitHub, OpenAI, YouTube).
 * Never falls back to crude uppercase alphabet tiles.
 */
@Composable
fun ConnectivityBrandIcon(
    probeName: String,
    size: Dp = 18.dp,
    modifier: Modifier = Modifier,
) {
    val c = LocalDesktopColors.current
    val key = probeName.trim().lowercase(Locale.US)
    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        when {
            key.contains("google") -> GoogleBrandMark(size)
            key.contains("github") -> Icon(
                imageVector = GitHubOctocatVector,
                contentDescription = "GitHub",
                tint = c.ink,
                modifier = Modifier.size(size),
            )
            key.contains("openai") || key.contains("gpt") -> OpenAIBrandMark(size, tint = c.ink)
            key.contains("youtube") -> YouTubeBrandMark(size)
            else -> Icon(
                imageVector = Icons.Rounded.Public,
                contentDescription = probeName,
                tint = c.mid,
                modifier = Modifier.size(size),
            )
        }
    }
}

@Composable
private fun GoogleBrandMark(size: Dp) {
    Canvas(Modifier.size(size)) {
        val strokeW = this.size.minDimension * 0.21f
        val inset = strokeW / 2f + 0.5.dp.toPx()
        val arcSize = Size(this.size.width - inset * 2, this.size.height - inset * 2)
        val topLeft = Offset(inset, inset)
        val stroke = Stroke(width = strokeW, cap = StrokeCap.Butt)

        // Red top-left to top-right
        drawArc(Color(0xFFEA4335), startAngle = 212f, sweepAngle = 104f, useCenter = false, topLeft = topLeft, size = arcSize, style = stroke)
        // Yellow left
        drawArc(Color(0xFFFBBC05), startAngle = 148f, sweepAngle = 66f, useCenter = false, topLeft = topLeft, size = arcSize, style = stroke)
        // Green bottom
        drawArc(Color(0xFF34A853), startAngle = 44f, sweepAngle = 106f, useCenter = false, topLeft = topLeft, size = arcSize, style = stroke)
        // Blue right-bottom arc + horizontal crossbar
        drawArc(Color(0xFF4285F4), startAngle = -6f, sweepAngle = 52f, useCenter = false, topLeft = topLeft, size = arcSize, style = stroke)
        val midY = this.size.height * 0.5f
        drawLine(
            color = Color(0xFF4285F4),
            start = Offset(this.size.width * 0.50f, midY),
            end = Offset(this.size.width - inset * 0.35f, midY),
            strokeWidth = strokeW * 0.94f,
            cap = StrokeCap.Butt,
        )
    }
}

@Composable
private fun OpenAIBrandMark(size: Dp, tint: Color) {
    Canvas(Modifier.size(size)) {
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val strokeW = (this.size.minDimension * 0.088f).coerceAtLeast(1.15f)
        val loopW = this.size.minDimension * 0.42f
        val loopH = this.size.minDimension * 0.30f
        val offsetY = -this.size.minDimension * 0.16f

        for (i in 0 until 6) {
            rotate(degrees = i * 60f, pivot = Offset(cx, cy)) {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(cx - loopW * 0.36f, cy + offsetY - loopH / 2f),
                    size = Size(loopW, loopH),
                    cornerRadius = CornerRadius(loopH * 0.5f, loopH * 0.5f),
                    style = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        }
    }
}

@Composable
private fun YouTubeBrandMark(size: Dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height * 0.72f
        val top = (this.size.height - h) / 2f
        drawRoundRect(
            color = Color(0xFFFF0033),
            topLeft = Offset(0f, top),
            size = Size(w, h),
            cornerRadius = CornerRadius(h * 0.28f, h * 0.28f),
        )
        val cx = w * 0.52f
        val cy = this.size.height * 0.5f
        val triR = h * 0.26f
        val play = Path().apply {
            moveTo(cx - triR * 0.65f, cy - triR * 0.85f)
            lineTo(cx + triR * 0.95f, cy)
            lineTo(cx - triR * 0.65f, cy + triR * 0.85f)
            close()
        }
        drawPath(play, color = Color.White)
    }
}

internal enum class ProxyGroupIconKind {
    AUTO_TEST,
    AI,
    MEDIA,
    GAMING,
    DIRECT,
    REJECT,
    SELECTOR,
    DEFAULT,
}

internal fun classifyProxyGroupIcon(group: Group): ProxyGroupIconKind {
    val n = group.name.trim().lowercase(Locale.US)
    return when {
        group.type == GroupType.URL_TEST || n.contains("自动") || n.contains("auto") || n.contains("测速") || n.contains("延迟") -> ProxyGroupIconKind.AUTO_TEST
        n.contains("ai") || n.contains("gpt") || n.contains("openai") || n.contains("claude") || n.contains("gemini") -> ProxyGroupIconKind.AI
        n.contains("流媒体") || n.contains("影音") || n.contains("视频") || n.contains("youtube") || n.contains("netflix") || n.contains("media") || n.contains("spotify") -> ProxyGroupIconKind.MEDIA
        n.contains("游戏") || n.contains("game") || n.contains("steam") -> ProxyGroupIconKind.GAMING
        n.contains("直连") || n.contains("国内") || n.contains("direct") || n.contains("china") -> ProxyGroupIconKind.DIRECT
        n.contains("拦截") || n.contains("广告") || n.contains("reject") || n.contains("block") -> ProxyGroupIconKind.REJECT
        n.contains("节点") || n.contains("选择") || n.contains("proxy") || n.contains("默认") || n.contains("主") -> ProxyGroupIconKind.SELECTOR
        else -> ProxyGroupIconKind.DEFAULT
    }
}

/**
 * Refined semantic vector badge for Proxy Groups Quick View (replaces crude single Chinese characters).
 */
@Composable
fun ProxyGroupSemanticIcon(
    group: Group,
    size: Dp = 28.dp,
    modifier: Modifier = Modifier,
) {
    val c = LocalDesktopColors.current
    val kind = classifyProxyGroupIcon(group)
    val (vector, tint) = when (kind) {
        ProxyGroupIconKind.AUTO_TEST -> Icons.Rounded.Bolt to c.amber
        ProxyGroupIconKind.AI -> Icons.Rounded.AutoAwesome to c.accent
        ProxyGroupIconKind.MEDIA -> Icons.Rounded.PlayArrow to Color(0xFFE11D48)
        ProxyGroupIconKind.GAMING -> Icons.Rounded.SportsEsports to c.success
        ProxyGroupIconKind.DIRECT -> Icons.Rounded.NearMe to c.success
        ProxyGroupIconKind.REJECT -> Icons.Rounded.Shield to c.red
        ProxyGroupIconKind.SELECTOR -> Icons.Rounded.Tune to c.accent
        ProxyGroupIconKind.DEFAULT -> Icons.Rounded.Public to c.mid
    }
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(tint.copy(alpha = if (c.dark) 0.16f else 0.10f))
            .border(0.75.dp, tint.copy(alpha = if (c.dark) 0.22f else 0.14f), shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = vector,
            contentDescription = group.name,
            tint = tint,
            modifier = Modifier.size(size * 0.56f),
        )
    }
}
