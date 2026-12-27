package com.wisp.desktop.ui.theme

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
import androidx.compose.ui.unit.sp
import java.util.Locale

/**
 * Wisp Desktop Design System (v3 Locked + Micro-Craft Refinement):
 * - Container nesting <= 1 layer (zero box-in-box, zero pill soup).
 * - Seamless 1px hairline splits on pure canvas with subtle ambient glow when connected.
 */
@Immutable
data class WispDesktopColors(
    val dark: Boolean,
    val bg: Color,
    val sidebar: Color,
    val subtle: Color,
    val hover: Color,
    val navActive: Color,
    val rowActive: Color,
    val cardBg: Color,
    val cardSelected: Color,
    val ink: Color,
    val mid: Color,
    val quiet: Color,
    val accent: Color,
    val accentSoft: Color,
    val hairline: Color,
    val hairlineSoft: Color,
    val success: Color,
    val amber: Color,
    val red: Color,
    val track: Color,
    val glowPrimary: Color,
    val glowSecondary: Color,
    val modalScrim: Color,
)

val LightDesktopColors = WispDesktopColors(
    dark = false,
    bg = Color(0xFFFFFFFF),
    sidebar = Color(0xFFF6F8FB),
    subtle = Color(0xFFF1F5F9),
    hover = Color(0x0A0F172A),
    navActive = Color(0x160066FF),
    rowActive = Color(0x0E0066FF),
    cardBg = Color(0xFFF9FBFD),
    cardSelected = Color(0x0C0066FF),
    ink = Color(0xFF0C1220),
    mid = Color(0xFF556173),
    quiet = Color(0xFF8C96A8),
    accent = Color(0xFF0066FF),
    accentSoft = Color(0x1E0066FF),
    hairline = Color(0x140F172A),
    hairlineSoft = Color(0x0E0F172A),
    success = Color(0xFF159947),
    amber = Color(0xFFD97706),
    red = Color(0xFFDC2626),
    track = Color(0xFFDFE5EE),
    glowPrimary = Color(0x160066FF),
    glowSecondary = Color(0x12159947),
    modalScrim = Color(0x450B111E),
)

val DarkDesktopColors = WispDesktopColors(
    dark = true,
    bg = Color(0xFF0B0D12),
    sidebar = Color(0xFF10131A),
    subtle = Color(0xFF171C26),
    hover = Color(0x0EFFFFFF),
    navActive = Color(0x26328EFF),
    rowActive = Color(0x1C328EFF),
    cardBg = Color(0xFF11151E),
    cardSelected = Color(0x1C328EFF),
    ink = Color(0xFFF2F5FA),
    mid = Color(0xFF919BB0),
    quiet = Color(0xFF606A7E),
    accent = Color(0xFF328EFF),
    accentSoft = Color(0x36328EFF),
    hairline = Color(0x16FFFFFF),
    hairlineSoft = Color(0x0EFFFFFF),
    success = Color(0xFF30D158),
    amber = Color(0xFFFF9F0A),
    red = Color(0xFFFF6961),
    track = Color(0xFF222836),
    glowPrimary = Color(0x28328EFF),
    glowSecondary = Color(0x1A30D158),
    modalScrim = Color(0x88000000),
)

val LocalDesktopColors = staticCompositionLocalOf { LightDesktopColors }

object WispDesktopType {
    private val base = TextStyle(fontFamily = FontFamily.SansSerif, color = Color.Unspecified)
    val hero = base.copy(fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp, lineHeight = 31.sp)
    val metric = base.copy(fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp, fontFeatureSettings = "tnum")
    val rate = base.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp, fontFeatureSettings = "tnum")
    val heading = base.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp)
    val topbar = base.copy(fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp)
    val body = base.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Normal, lineHeight = 19.sp)
    val bodyMedium = base.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Medium, lineHeight = 19.sp)
    val bodyStrong = base.copy(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, lineHeight = 19.sp)
    val eyebrow = base.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.25.sp)
    val caption = base.copy(fontSize = 12.sp, fontWeight = FontWeight.Normal, fontFeatureSettings = "tnum")
    val small = base.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum")
    val mono = base.copy(fontSize = 12.sp, fontFamily = FontFamily.Monospace, fontFeatureSettings = "tnum")
    val monoStrong = base.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, fontFeatureSettings = "tnum")
}

@Composable
fun WispDesktopTheme(
    darkOverride: Boolean? = null,
    content: @Composable () -> Unit,
) {
    val isDark = darkOverride ?: isSystemInDarkTheme()
    val colors = if (isDark) DarkDesktopColors else LightDesktopColors
    val m3Scheme = if (isDark) {
        darkColorScheme(
            primary = colors.accent,
            background = colors.bg,
            surface = colors.sidebar,
            onBackground = colors.ink,
            onSurface = colors.ink,
        )
    } else {
        lightColorScheme(
            primary = colors.accent,
            background = colors.bg,
            surface = colors.sidebar,
            onBackground = colors.ink,
            onSurface = colors.ink,
        )
    }
    CompositionLocalProvider(LocalDesktopColors provides colors) {
        MaterialTheme(colorScheme = m3Scheme, content = content)
    }
}

object DesktopFormat {
    fun bytes(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L).toDouble()
        return when {
            b >= 1_073_741_824.0 -> String.format(Locale.US, "%.2f GB", b / 1_073_741_824.0)
            b >= 1_048_576.0 -> String.format(Locale.US, "%.1f MB", b / 1_048_576.0)
            b >= 1_024.0 -> String.format(Locale.US, "%.0f KB", b / 1_024.0)
            else -> "${bytes.coerceAtLeast(0L)} B"
        }
    }

    fun rateParts(bps: Long): Pair<String, String> {
        val b = bps.coerceAtLeast(0L).toDouble()
        return when {
            b >= 1_048_576.0 -> String.format(Locale.US, "%.1f", b / 1_048_576.0) to "MB/s"
            b >= 1_024.0 -> String.format(Locale.US, "%.0f", b / 1_024.0) to "KB/s"
            else -> "${bps.coerceAtLeast(0L)}" to "B/s"
        }
    }

    fun rateCompact(bps: Long): String {
        val (v, u) = rateParts(bps)
        return "$v $u"
    }

    fun duration(elapsedMs: Long): String {
        val totalSec = (elapsedMs / 1000L).coerceAtLeast(0L)
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
    }

    fun shortDuration(elapsedMs: Long): String {
        val totalSec = (elapsedMs / 1000L).coerceAtLeast(0L)
        val m = totalSec / 60L
        val s = totalSec % 60L
        return String.format(Locale.US, "%02d:%02d", m, s)
    }

    fun regionCode(nodeName: String): String? = when (com.wisp.core.policy.NodeRegion.classify(nodeName)) {
        com.wisp.core.policy.NodeRegion.REGION_HK -> "HK"
        com.wisp.core.policy.NodeRegion.REGION_JP -> "JP"
        com.wisp.core.policy.NodeRegion.REGION_SG -> "SG"
        com.wisp.core.policy.NodeRegion.REGION_TW -> "TW"
        com.wisp.core.policy.NodeRegion.REGION_US -> "US"
        com.wisp.core.policy.NodeRegion.REGION_KR -> "KR"
        com.wisp.core.policy.NodeRegion.REGION_UK -> "GB"
        com.wisp.core.policy.NodeRegion.REGION_DE -> "DE"
        else -> null
    }

    /** Strips duplicated ISO country prefix (e.g. "🇯🇵 JP - 东京 01" -> "东京 01") when region code is shown beside it. */
    fun cleanNodeName(rawName: String, regionCode: String?): String {
        var name = rawName.trim()
        // Strip leading regional indicator flag code points (U+1F1E6..U+1F1FF)
        var offset = 0
        while (offset < name.length) {
            val cp = name.codePointAt(offset)
            if (cp in 0x1F1E6..0x1F1FF || Character.isWhitespace(cp)) {
                offset += Character.charCount(cp)
            } else {
                break
            }
        }
        if (offset > 0 && offset < name.length) {
            name = name.substring(offset).trim()
        }
        if (!regionCode.isNullOrBlank()) {
            val rx = Regex("^${Regex.escape(regionCode)}[\\s\\-_|·:]+", RegexOption.IGNORE_CASE)
            val stripped = name.replaceFirst(rx, "").trim()
            if (stripped.isNotEmpty()) name = stripped
        }
        return name
    }
}
