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
import com.wisp.app.data.AppSettings

/**
 * Wisp Design System 2.0 tokens:
 * Fuses Surge 6's spatial restraint & OLED clarity with FlClash's 3-tier tonal hierarchy
 * (Canvas -> Surface -> Elevated Tile) and curated, professional accent palettes.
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
    /** v2.0.0 ambient atmosphere tints for live/idle/warn dashboard backdrop. */
    val liveGlowA: Color = Color(0x2E16A34A),
    val liveGlowB: Color = Color(0x280066FF),
    val warnGlowA: Color = Color(0x2AD97706),
    val navSurface: Color = Color(0xF5FFFFFF),
    val navBorder: Color = Color(0x160F172A),
)

private data class AccentPalette(
    val lightAccent: Color,
    val darkAccent: Color,
    val lightOnAccent: Color = Color.White,
    val darkOnAccent: Color = Color.White,
    val lightTintA: Color,
    val lightTintB: Color,
    val darkTintA: Color,
    val darkTintB: Color,
)

private fun accentPaletteFor(key: String?): AccentPalette = when (key) {
    AppSettings.ACCENT_CYAN -> AccentPalette(
        lightAccent = Color(0xFF0284C7),
        darkAccent = Color(0xFF22D3EE),
        darkOnAccent = Color(0xFF04222A),
        lightTintA = Color(0x2A38BDF8),
        lightTintB = Color(0x1E67E8F9),
        darkTintA = Color(0x360891B2),
        darkTintB = Color(0x20155E75),
    )
    AppSettings.ACCENT_SLATE -> AccentPalette(
        lightAccent = Color(0xFF1E293B),
        darkAccent = Color(0xFFE2E8F0),
        darkOnAccent = Color(0xFF0B0D12),
        lightTintA = Color(0x1C64748B),
        lightTintB = Color(0x1494A3B8),
        darkTintA = Color(0x26475569),
        darkTintB = Color(0x1A1E293B),
    )
    AppSettings.ACCENT_AMBER -> AccentPalette(
        lightAccent = Color(0xFFB45309),
        darkAccent = Color(0xFFF59E0B),
        darkOnAccent = Color(0xFF1F1302),
        lightTintA = Color(0x26F59E0B),
        lightTintB = Color(0x1AFCD34D),
        darkTintA = Color(0x30B45309),
        darkTintB = Color(0x1E78350F),
    )
    else -> AccentPalette(
        lightAccent = Color(0xFF0066FF),
        darkAccent = Color(0xFF2E8BFF),
        lightTintA = Color(0x2E74B4FF),
        lightTintB = Color(0x1CA8D2FF),
        darkTintA = Color(0x3C0B57D0),
        darkTintB = Color(0x220D2A66),
    )
}

fun buildLightWispColors(accentKey: String? = AppSettings.ACCENT_BLUE): WispColors {
    val a = accentPaletteFor(accentKey)
    val accent = a.lightAccent
    return WispColors(
        dark = false,
        paper = Color(0xFFEEF2F7),
        ink = Color(0xFF0C111B),
        mid = Color(0xFF5B6475),
        quiet = Color(0xFF8892A4),
        accent = accent,
        panel = Color(0xFFFFFFFF),
        tile = Color(0xFFF4F7FB),
        tileSelected = accent.copy(alpha = 0.11f),
        edge = Color(0x140F172A),
        cardBorder = Color(0x0D0F172A),
        press = Color(0x0B0F172A),
        sheetBg = Color(0xFFEEF2F7),
        sheetCard = Color(0xFFFFFFFF),
        fieldBg = Color(0xFFE5EAF2),
        track = Color(0xFFE3E8F1),
        selected = Color(0xFFFFFFFF),
        lineDown = accent,
        lineUp = Color(0xFFF59E0B),
        success = Color(0xFF16A34A),
        successBg = Color(0x1716A34A),
        warn = Color(0xFFC26408),
        warnBg = Color(0x18F59E0B),
        red = Color(0xFFDC2626),
        redBg = Color(0x16EF4444),
        neutralBg = Color(0x0C0F172A),
        glass = Color(0xF5FFFFFF),
        lip = Color(0xF0FFFFFF),
        focus = accent.copy(alpha = 0.10f),
        mark = Color(0xFF0F172A),
        uploadLabel = Color(0xFFD97706),
        onAccent = a.lightOnAccent,
        scrim = Color(0x4A070D1D),
        tintA = a.lightTintA,
        tintB = a.lightTintB,
        toggleTrack = Color(0x5294A3B8),
        toggleOn = accent,
        liveGlowA = Color(0x2810B981),
        liveGlowB = a.lightTintA,
        warnGlowA = Color(0x26F59E0B),
        navSurface = Color(0xF7FFFFFF),
        navBorder = Color(0x140F172A),
    )
}

fun buildDarkWispColors(accentKey: String? = AppSettings.ACCENT_BLUE): WispColors {
    val a = accentPaletteFor(accentKey)
    val accent = a.darkAccent
    return WispColors(
        dark = true,
        paper = Color(0xFF000000),
        ink = Color(0xFFF4F7FC),
        mid = Color(0xFF949CAD),
        quiet = Color(0xFF6B7385),
        accent = accent,
        panel = Color(0xFF14161A),
        tile = Color(0xFF1E2127),
        tileSelected = accent.copy(alpha = 0.19f),
        edge = Color(0x1AFFFFFF),
        cardBorder = Color(0x14FFFFFF),
        press = Color(0x15FFFFFF),
        sheetBg = Color(0xFF0D0F13),
        sheetCard = Color(0xFF16191F),
        fieldBg = Color(0xFF20242B),
        track = Color(0xFF22262E),
        selected = Color(0xFF313641),
        lineDown = accent,
        lineUp = Color(0xFFFF9F0A),
        success = Color(0xFF30D158),
        successBg = Color(0x2230D158),
        warn = Color(0xFFFFA940),
        warnBg = Color(0x22FF9F0A),
        red = Color(0xFFFF6961),
        redBg = Color(0x22FF453A),
        neutralBg = Color(0x16FFFFFF),
        glass = Color(0xEB15181E),
        lip = Color(0x22FFFFFF),
        focus = accent.copy(alpha = 0.18f),
        mark = Color(0xFFF4F7FC),
        uploadLabel = Color(0xFFFFA940),
        onAccent = a.darkOnAccent,
        scrim = Color(0x82000000),
        tintA = a.darkTintA,
        tintB = a.darkTintB,
        toggleTrack = Color(0x5A64748B),
        toggleOn = accent,
        liveGlowA = Color(0x3610B981),
        liveGlowB = a.darkTintA,
        warnGlowA = Color(0x30D97706),
        navSurface = Color(0xF215181F),
        navBorder = Color(0x22FFFFFF),
    )
}

val LightWispColors = buildLightWispColors()
val DarkWispColors = buildDarkWispColors()

val LocalWispColors = staticCompositionLocalOf { LightWispColors }

/** Allows sheets to elevate panel fill cleanly over sheetBg in dark mode. */
val LocalPanelColor = staticCompositionLocalOf<Color?> { null }

object WispType {
    private val base = TextStyle(fontFamily = FontFamily.SansSerif, color = Color.Unspecified)

    val title = base.copy(fontSize = 27.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp, lineHeight = 33.sp)
    val heroTitle = base.copy(fontSize = 19.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.1).sp, lineHeight = 25.sp)
    val sheetTitle = base.copy(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp, lineHeight = 24.sp)
    val groupLabel = base.copy(fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.25.sp, lineHeight = 17.sp)
    val body = base.copy(fontSize = 15.5.sp, fontWeight = FontWeight.Normal, lineHeight = 22.sp)
    val bodyStrong = base.copy(fontSize = 15.5.sp, fontWeight = FontWeight.Medium, lineHeight = 22.sp)
    val value = base.copy(fontSize = 14.5.sp, fontWeight = FontWeight.Normal, lineHeight = 20.sp, fontFeatureSettings = "tnum")
    val label = base.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Normal, lineHeight = 19.sp)
    val caption = base.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Normal, lineHeight = 17.sp, fontFeatureSettings = "tnum")
    val badge = base.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.2.sp, lineHeight = 14.sp, fontFeatureSettings = "tnum")
    val nav = base.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium, lineHeight = 14.sp)
    val rate = base.copy(fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp, lineHeight = 31.sp, fontFeatureSettings = "tnum")
    val metricLarge = base.copy(fontSize = 21.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp, lineHeight = 26.sp, fontFeatureSettings = "tnum")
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
fun WispTheme(
    darkOverride: Boolean? = null,
    accentKey: String? = AppSettings.ACCENT_BLUE,
    content: @Composable () -> Unit,
) {
    val dark = darkOverride ?: isSystemInDarkTheme()
    val colors = if (dark) buildDarkWispColors(accentKey) else buildLightWispColors(accentKey)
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
