package com.wisp.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Design tokens from docs/preview/style.css (PRD §3.4). Blue / cool grey only, never green. */
@Immutable
data class WispColors(
    val dark: Boolean,
    val paper: Color,
    val ink: Color,
    val mid: Color,
    val quiet: Color,
    val accent: Color,
    val panel: Color,
    val edge: Color,
    val track: Color,
    val selected: Color,
    val lineDown: Color,
    val lineUp: Color,
    val warn: Color,
    val red: Color,
    val glass: Color,
    val lip: Color,
    val focus: Color,
    val mark: Color,
    val uploadLabel: Color,
    val onAccent: Color,
    val scrim: Color,
    val tintA: Color,
    val tintB: Color,
    val toggleTrack: Color,
    val toggleOn: Color,
)

val LightWispColors = WispColors(
    dark = false,
    paper = Color(0xFFF2F3F8),
    ink = Color(0xFF101117),
    mid = Color(0xFF606470),
    quiet = Color(0xFF777D88),
    accent = Color(0xFF0969D7),
    panel = Color(0xFFFFFFFF),
    edge = Color(0x17171F35),
    track = Color(0xFFEDEDF1),
    selected = Color(0xFFFFFFFF),
    lineDown = Color(0xFF1684FC),
    lineUp = Color(0xFFF58A28),
    warn = Color(0xFF99550B),
    red = Color(0xFFBA3636),
    glass = Color(0xFFFFFFFF),
    lip = Color(0xEDFFFFFF),
    focus = Color(0x15166ADF),
    mark = Color(0xFF171A22),
    uploadLabel = Color(0xFFB95B06),
    onAccent = Color(0xFFFFFFFF),
    scrim = Color(0x45070D21),
    tintA = Color(0xAFBAD8FF),
    tintB = Color(0x9CD4D9FA),
    toggleTrack = Color(0x65A5A8B4),
    toggleOn = Color(0xFF1178ED),
)

val DarkWispColors = WispColors(
    dark = true,
    paper = Color(0xFF0B0C10),
    ink = Color(0xFFF9F9FD),
    mid = Color(0xFFADB0BC),
    quiet = Color(0xFFA3A6B1),
    accent = Color(0xFF5AA8FF),
    panel = Color(0xFF1D1E24),
    edge = Color(0x1CECEDFF),
    track = Color(0xFF323339),
    selected = Color(0xFF353842),
    lineDown = Color(0xFF4098FF),
    lineUp = Color(0xFFFCA14E),
    warn = Color(0xFFFFB26B),
    red = Color(0xFFFF8585),
    glass = Color(0xFF24262D),
    lip = Color(0x24FFFFFF),
    focus = Color(0x245193FF),
    mark = Color(0xFFF7F8FF),
    uploadLabel = Color(0xFFFFAD61),
    onAccent = Color(0xFFFFFFFF),
    scrim = Color(0x80070D21),
    tintA = Color(0x78003D8B),
    tintB = Color(0xA6202F5D),
    toggleTrack = Color(0x65A5A8B4),
    toggleOn = Color(0xFF1178ED),
)

val LocalWispColors = staticCompositionLocalOf { LightWispColors }

object WispType {
    private val base = TextStyle(fontFamily = FontFamily.SansSerif, color = Color.Unspecified)

    val title = base.copy(fontSize = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1.28).sp, lineHeight = 40.sp)
    val sheetTitle = base.copy(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, lineHeight = 28.sp)
    val groupLabel = base.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium, lineHeight = 20.sp)
    val body = base.copy(fontSize = 16.sp, fontWeight = FontWeight.Normal, lineHeight = 24.sp)
    val bodyStrong = base.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium, lineHeight = 24.sp)
    val value = base.copy(fontSize = 15.sp, fontWeight = FontWeight.Normal, lineHeight = 22.sp, fontFeatureSettings = "tnum")
    val label = base.copy(fontSize = 14.sp, fontWeight = FontWeight.Normal, lineHeight = 20.sp)
    val caption = base.copy(fontSize = 13.sp, fontWeight = FontWeight.Normal, lineHeight = 19.sp, fontFeatureSettings = "tnum")
    val nav = base.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium, lineHeight = 16.sp)
    val rate = base.copy(fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.9).sp, lineHeight = 35.sp, fontFeatureSettings = "tnum")
    val unit = base.copy(fontSize = 16.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.sp, fontFeatureSettings = "tnum")
    val stat = base.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp, lineHeight = 24.sp, fontFeatureSettings = "tnum")
    val duration = base.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.sp, lineHeight = 24.sp, fontFeatureSettings = "tnum")
    val mono = base.copy(fontSize = 13.sp, fontFamily = FontFamily.Monospace, lineHeight = 19.sp)
}

/** Shared spacing and shape tokens so pages keep one rhythm at any font scale. */
object WispSpace {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 20.dp
    val xxl = 24.dp
}

/** [darkOverride] null follows the system; true/false pins the appearance from Settings. */
@Composable
fun WispTheme(darkOverride: Boolean? = null, content: @Composable () -> Unit) {
    val dark = darkOverride ?: isSystemInDarkTheme()
    val colors = if (dark) DarkWispColors else LightWispColors
    val scheme = if (dark) {
        darkColorScheme(
            primary = colors.accent,
            onPrimary = colors.onAccent,
            background = colors.paper,
            onBackground = colors.ink,
            surface = colors.panel,
            onSurface = colors.ink,
            onSurfaceVariant = colors.mid,
            error = colors.red,
            outline = colors.quiet,
        )
    } else {
        lightColorScheme(
            primary = colors.accent,
            onPrimary = colors.onAccent,
            background = colors.paper,
            onBackground = colors.ink,
            surface = colors.panel,
            onSurface = colors.ink,
            onSurfaceVariant = colors.mid,
            error = colors.red,
            outline = colors.quiet,
        )
    }
    val animationsEnabled = rememberWispAnimationsEnabled()
    CompositionLocalProvider(
        LocalWispColors provides colors,
        LocalWispAnimationsEnabled provides animationsEnabled,
    ) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
