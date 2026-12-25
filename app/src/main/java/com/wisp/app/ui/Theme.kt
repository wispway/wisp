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

/**
 * Shared design tokens (PRD §3.4, v0.8.0 precision craft).
 * Cool grey / white light canvas and true OLED charcoal dark canvas; blue primary, never green.
 */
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
    val cardBorder: Color,
    val press: Color,
    val sheetBg: Color,
    val sheetCard: Color,
    val fieldBg: Color,
    val track: Color,
    val selected: Color,
    val lineDown: Color,
    val lineUp: Color,
    val warn: Color,
    val warnBg: Color,
    val red: Color,
    val redBg: Color,
    val neutralBg: Color,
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
    paper = Color(0xFFF3F4F8),
    ink = Color(0xFF0D1017),
    mid = Color(0xFF646B7A),
    quiet = Color(0xFF8B92A1),
    accent = Color(0xFF0A6CFF),
    panel = Color(0xFFFFFFFF),
    edge = Color(0x120F172A),
    cardBorder = Color(0x0B0F172A),
    press = Color(0x0A0F172A),
    sheetBg = Color(0xFFF3F4F8),
    sheetCard = Color(0xFFFFFFFF),
    fieldBg = Color(0xFFE9ECF2),
    track = Color(0xFFE7EAF0),
    selected = Color(0xFFFFFFFF),
    lineDown = Color(0xFF0A78FF),
    lineUp = Color(0xFFEF8324),
    warn = Color(0xFFB35D07),
    warnBg = Color(0x14E0821B),
    red = Color(0xFFC83434),
    redBg = Color(0x14D94343),
    neutralBg = Color(0x0C0F172A),
    glass = Color(0xF5FFFFFF),
    lip = Color(0xF0FFFFFF),
    focus = Color(0x140A6CFF),
    mark = Color(0xFF131720),
    uploadLabel = Color(0xFFC0610B),
    onAccent = Color(0xFFFFFFFF),
    scrim = Color(0x42070D21),
    tintA = Color(0x368CC2FF),
    tintB = Color(0x1FBBD8FF),
    toggleTrack = Color(0x529FA5B5),
    toggleOn = Color(0xFF0A6CFF),
)

val DarkWispColors = WispColors(
    dark = true,
    paper = Color(0xFF000000),
    ink = Color(0xFFF5F7FB),
    mid = Color(0xFF989EAD),
    quiet = Color(0xFF787E8F),
    accent = Color(0xFF4DA3FF),
    panel = Color(0xFF14161D),
    edge = Color(0x16FFFFFF),
    cardBorder = Color(0x12FFFFFF),
    press = Color(0x12FFFFFF),
    sheetBg = Color(0xFF0E1016),
    sheetCard = Color(0xFF181B23),
    fieldBg = Color(0xFF1F222C),
    track = Color(0xFF21242E),
    selected = Color(0xFF313544),
    lineDown = Color(0xFF479DFF),
    lineUp = Color(0xFFFB9D4B),
    warn = Color(0xFFFFAD5C),
    warnBg = Color(0x1FFFA94D),
    red = Color(0xFFFF7575),
    redBg = Color(0x1FFF6B6B),
    neutralBg = Color(0x14FFFFFF),
    glass = Color(0xE6161820),
    lip = Color(0x1FFFFFFF),
    focus = Color(0x224DA3FF),
    mark = Color(0xFFF5F7FB),
    uploadLabel = Color(0xFFFFAA5C),
    onAccent = Color(0xFFFFFFFF),
    scrim = Color(0x7A000000),
    tintA = Color(0x3A0B4BB8),
    tintB = Color(0x1E0D285E),
    toggleTrack = Color(0x5A8E93A2),
    toggleOn = Color(0xFF2582FF),
)

val LocalWispColors = staticCompositionLocalOf { LightWispColors }

/** Allows sheets to elevate panel fill cleanly over sheetBg in dark mode. */
val LocalPanelColor = staticCompositionLocalOf<Color?> { null }

object WispType {
    private val base = TextStyle(fontFamily = FontFamily.SansSerif, color = Color.Unspecified)

    val title = base.copy(fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.sp, lineHeight = 34.sp)
    val heroTitle = base.copy(fontSize = 19.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp, lineHeight = 25.sp)
    val sheetTitle = base.copy(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp, lineHeight = 24.sp)
    val groupLabel = base.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.2.sp, lineHeight = 17.sp)
    val body = base.copy(fontSize = 15.5.sp, fontWeight = FontWeight.Normal, lineHeight = 22.sp)
    val bodyStrong = base.copy(fontSize = 15.5.sp, fontWeight = FontWeight.Medium, lineHeight = 22.sp)
    val value = base.copy(fontSize = 14.5.sp, fontWeight = FontWeight.Normal, lineHeight = 20.sp, fontFeatureSettings = "tnum")
    val label = base.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Normal, lineHeight = 19.sp)
    val caption = base.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Normal, lineHeight = 17.sp, fontFeatureSettings = "tnum")
    val badge = base.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Medium, lineHeight = 15.sp, fontFeatureSettings = "tnum")
    val nav = base.copy(fontSize = 10.5.sp, fontWeight = FontWeight.Medium, lineHeight = 13.sp)
    val rate = base.copy(fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp, lineHeight = 34.sp, fontFeatureSettings = "tnum")
    val unit = base.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp, fontFeatureSettings = "tnum")
    val stat = base.copy(fontSize = 16.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp, lineHeight = 22.sp, fontFeatureSettings = "tnum")
    val duration = base.copy(fontSize = 16.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp, lineHeight = 22.sp, fontFeatureSettings = "tnum")
    val mono = base.copy(fontSize = 12.5.sp, fontFamily = FontFamily.Monospace, lineHeight = 18.sp)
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
