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
 * Shared design tokens (v1.2.0 Surge-inspired spatial depth & precision craft).
 * Cool alabaster / true OLED black canvas, elevated charcoal cards (#1C1C1E), nested sub-tiles
 * (#2C2C2E), vivid brand blue, warm amber upload/warnings, and restrained emerald live status.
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
    val tile: Color,
    val tileSelected: Color,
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
    val success: Color,
    val successBg: Color,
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
    paper = Color(0xFFF2F4F8),
    ink = Color(0xFF0D1017),
    mid = Color(0xFF636B7A),
    quiet = Color(0xFF8B92A1),
    accent = Color(0xFF007AFF),
    panel = Color(0xFFFFFFFF),
    tile = Color(0xFFF3F5FA),
    tileSelected = Color(0x19007AFF),
    edge = Color(0x120F172A),
    cardBorder = Color(0x0B0F172A),
    press = Color(0x0A0F172A),
    sheetBg = Color(0xFFF2F4F8),
    sheetCard = Color(0xFFFFFFFF),
    fieldBg = Color(0xFFE8ECF3),
    track = Color(0xFFE6EAF2),
    selected = Color(0xFFFFFFFF),
    lineDown = Color(0xFF007AFF),
    lineUp = Color(0xFFFF9500),
    success = Color(0xFF28B94E),
    successBg = Color(0x1734C759),
    warn = Color(0xFFC26408),
    warnBg = Color(0x16FF9500),
    red = Color(0xFFD63636),
    redBg = Color(0x16FF3B30),
    neutralBg = Color(0x0C0F172A),
    glass = Color(0xF5FFFFFF),
    lip = Color(0xF0FFFFFF),
    focus = Color(0x16007AFF),
    mark = Color(0xFF131720),
    uploadLabel = Color(0xFFD4720B),
    onAccent = Color(0xFFFFFFFF),
    scrim = Color(0x42070D21),
    tintA = Color(0x328AC2FF),
    tintB = Color(0x1EBAD8FF),
    toggleTrack = Color(0x529FA5B5),
    toggleOn = Color(0xFF007AFF),
)

val DarkWispColors = WispColors(
    dark = true,
    paper = Color(0xFF000000),
    ink = Color(0xFFF5F7FB),
    mid = Color(0xFF989EAD),
    quiet = Color(0xFF727888),
    accent = Color(0xFF0A84FF),
    panel = Color(0xFF1C1C1E),
    tile = Color(0xFF2C2C2E),
    tileSelected = Color(0x330A84FF),
    edge = Color(0x18FFFFFF),
    cardBorder = Color(0x13FFFFFF),
    press = Color(0x14FFFFFF),
    sheetBg = Color(0xFF101116),
    sheetCard = Color(0xFF1C1C1E),
    fieldBg = Color(0xFF26262A),
    track = Color(0xFF26272C),
    selected = Color(0xFF3A3A3F),
    lineDown = Color(0xFF0A84FF),
    lineUp = Color(0xFFFF9F0A),
    success = Color(0xFF30D158),
    successBg = Color(0x2430D158),
    warn = Color(0xFFFFA940),
    warnBg = Color(0x22FF9F0A),
    red = Color(0xFFFF6961),
    redBg = Color(0x22FF453A),
    neutralBg = Color(0x16FFFFFF),
    glass = Color(0xE61C1C20),
    lip = Color(0x20FFFFFF),
    focus = Color(0x280A84FF),
    mark = Color(0xFFF5F7FB),
    uploadLabel = Color(0xFFFFA940),
    onAccent = Color(0xFFFFFFFF),
    scrim = Color(0x7A000000),
    tintA = Color(0x380A4EB8),
    tintB = Color(0x1E0D285E),
    toggleTrack = Color(0x5A8E93A2),
    toggleOn = Color(0xFF0A84FF),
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
    val badge = base.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.2.sp, lineHeight = 14.sp, fontFeatureSettings = "tnum")
    val nav = base.copy(fontSize = 10.5.sp, fontWeight = FontWeight.Medium, lineHeight = 13.sp)
    val rate = base.copy(fontSize = 27.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp, lineHeight = 32.sp, fontFeatureSettings = "tnum")
    val metricLarge = base.copy(fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp, lineHeight = 27.sp, fontFeatureSettings = "tnum")
    val unit = base.copy(fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.4.sp, fontFeatureSettings = "tnum")
    val stat = base.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp, lineHeight = 21.sp, fontFeatureSettings = "tnum")
    val duration = base.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp, lineHeight = 21.sp, fontFeatureSettings = "tnum")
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
