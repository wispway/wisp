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
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.sp
import java.io.File
import java.util.Locale

/**
 * Wisp Desktop Visual Contract v4:
 * - Undecorated rounded window shell over soft cool-mist backdrop + inset floating rounded canvas.
 * - Zero hairline gridlines: strictly <= 1 layer soft tonal surfaces with generous spacing.
 * - Native Windows modern UI typography (Microsoft YaHei / Cascadia Mono) with safe fallback.
 */
@Immutable
data class WispDesktopColors(
    val dark: Boolean,
    val shell: Color,
    val shellBorder: Color,
    val canvas: Color,
    val canvasBorder: Color,
    val surface: Color,
    val surfaceHover: Color,
    val surfaceBorder: Color,
    val heroRunningStart: Color,
    val heroRunningMid: Color,
    val heroRunningEnd: Color,
    val heroIdleStart: Color,
    val heroIdleEnd: Color,
    val heroBorder: Color,
    val segTrack: Color,
    val segThumb: Color,
    val navActive: Color,
    val accountBg: Color,
    val profilePickBg: Color,
    val nodeBg: Color,
    val nodeSelStart: Color,
    val nodeSelEnd: Color,
    val nodeSelRing: Color,
    val rowHover: Color,
    val rowActive: Color,
    val ink: Color,
    val mid: Color,
    val quiet: Color,
    val accent: Color,
    val accentTop: Color,
    val accentBot: Color,
    val accentSoft: Color,
    val success: Color,
    val successSoft: Color,
    val amber: Color,
    val red: Color,
    val track: Color,
    val modalScrim: Color,
)

val LightDesktopColors = WispDesktopColors(
    dark = false,
    shell = Color(0xFFECEFF5),
    shellBorder = Color(0xCCFFFFFF),
    canvas = Color(0xFFFFFFFF),
    canvasBorder = Color(0x0E0F172A),
    surface = Color(0xFFF5F7FB),
    surfaceHover = Color(0xFFEDF1F8),
    surfaceBorder = Color(0x0A0F172A),
    heroRunningStart = Color(0xFFF3F8FF),
    heroRunningMid = Color(0xFFF7FAFF),
    heroRunningEnd = Color(0xFFF4F9F7),
    heroIdleStart = Color(0xFFF6F8FC),
    heroIdleEnd = Color(0xFFF3F6FB),
    heroBorder = Color(0x170066FF),
    segTrack = Color(0xFFE7ECF4),
    segThumb = Color(0xFFFFFFFF),
    navActive = Color(0xFFFFFFFF),
    accountBg = Color(0xFFFFFFFF),
    profilePickBg = Color(0x0A0F172A),
    nodeBg = Color(0xFFF6F8FC),
    nodeSelStart = Color(0xFFEFF6FF),
    nodeSelEnd = Color(0xFFF6FAFF),
    nodeSelRing = Color(0x8C0066FF),
    rowHover = Color(0x090F172A),
    rowActive = Color(0x120066FF),
    ink = Color(0xFF111827),
    mid = Color(0xFF5A6578),
    quiet = Color(0xFF8D97A8),
    accent = Color(0xFF0066FF),
    accentTop = Color(0xFF2882FF),
    accentBot = Color(0xFF0060F0),
    accentSoft = Color(0x1A0066FF),
    success = Color(0xFF16A34A),
    successSoft = Color(0x1E16A34A),
    amber = Color(0xFFE08209),
    red = Color(0xFFE11D48),
    track = Color(0xFFE2E8F0),
    modalScrim = Color(0x4A0B111E),
)

val DarkDesktopColors = WispDesktopColors(
    dark = true,
    shell = Color(0xFF0D1017),
    shellBorder = Color(0x16FFFFFF),
    canvas = Color(0xFF131823),
    canvasBorder = Color(0x12FFFFFF),
    surface = Color(0xFF1A202E),
    surfaceHover = Color(0xFF222A3C),
    surfaceBorder = Color(0x0CFFFFFF),
    heroRunningStart = Color(0xFF162238),
    heroRunningMid = Color(0xFF171E2E),
    heroRunningEnd = Color(0xFF152324),
    heroIdleStart = Color(0xFF1A202E),
    heroIdleEnd = Color(0xFF171C28),
    heroBorder = Color(0x2A3892FF),
    segTrack = Color(0xFF10141E),
    segThumb = Color(0xFF252E42),
    navActive = Color(0xFF1C2333),
    accountBg = Color(0xFF171C28),
    profilePickBg = Color(0x0BFFFFFF),
    nodeBg = Color(0xFF1A202E),
    nodeSelStart = Color(0xFF172742),
    nodeSelEnd = Color(0xFF192234),
    nodeSelRing = Color(0x9E3892FF),
    rowHover = Color(0x0BFFFFFF),
    rowActive = Color(0x203892FF),
    ink = Color(0xFFF3F6FB),
    mid = Color(0xFF94A0B8),
    quiet = Color(0xFF647088),
    accent = Color(0xFF3892FF),
    accentTop = Color(0xFF4B9EFF),
    accentBot = Color(0xFF247DF2),
    accentSoft = Color(0x2E3892FF),
    success = Color(0xFF34D399),
    successSoft = Color(0x2834D399),
    amber = Color(0xFFFBBF24),
    red = Color(0xFFFB7185),
    track = Color(0xFF262F42),
    modalScrim = Color(0x88000000),
)

val LocalDesktopColors = staticCompositionLocalOf { LightDesktopColors }

object WispDesktopFonts {
    private val winFontsDir: File = File(System.getenv("WINDIR")?.takeIf { it.isNotBlank() } ?: "C:\\Windows", "Fonts")

    val ui: FontFamily by lazy { loadUiFamily() }
    val mono: FontFamily by lazy { loadMonoFamily() }

    private fun loadUiFamily(): FontFamily = runCatching {
        val regular = File(winFontsDir, "msyh.ttc").takeIf { it.isFile }
        val semiBold = File(winFontsDir, "msyhsb.ttc").takeIf { it.isFile }
        val bold = File(winFontsDir, "msyhbd.ttc").takeIf { it.isFile }
        val fonts = buildList {
            if (regular != null) {
                add(Font(regular, FontWeight.Normal))
                add(Font(regular, FontWeight.Medium))
            }
            if (semiBold != null) {
                add(Font(semiBold, FontWeight.SemiBold))
            } else if (bold != null) {
                add(Font(bold, FontWeight.SemiBold))
            }
            if (bold != null) {
                add(Font(bold, FontWeight.Bold))
                add(Font(bold, FontWeight.ExtraBold))
            }
        }
        if (fonts.isNotEmpty()) FontFamily(fonts) else FontFamily.SansSerif
    }.getOrDefault(FontFamily.SansSerif)

    private fun loadMonoFamily(): FontFamily = runCatching {
        val cascadia = File(winFontsDir, "CascadiaMono.ttf").takeIf { it.isFile }
        val consola = File(winFontsDir, "consola.ttf").takeIf { it.isFile }
        val consolaBold = File(winFontsDir, "consolab.ttf").takeIf { it.isFile }
        val fonts = buildList {
            when {
                cascadia != null -> {
                    add(Font(cascadia, FontWeight.Normal))
                    add(Font(cascadia, FontWeight.Medium))
                    add(Font(cascadia, FontWeight.SemiBold))
                    add(Font(cascadia, FontWeight.Bold))
                }
                consola != null -> {
                    add(Font(consola, FontWeight.Normal))
                    add(Font(consola, FontWeight.Medium))
                    add(Font(consolaBold ?: consola, FontWeight.SemiBold))
                    add(Font(consolaBold ?: consola, FontWeight.Bold))
                }
            }
        }
        if (fonts.isNotEmpty()) FontFamily(fonts) else FontFamily.Monospace
    }.getOrDefault(FontFamily.Monospace)
}

object WispDesktopType {
    private val base get() = TextStyle(fontFamily = WispDesktopFonts.ui, color = Color.Unspecified)
    val hero get() = base.copy(fontSize = 25.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.55).sp, lineHeight = 31.sp)
    val metric get() = base.copy(fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp, fontFeatureSettings = "tnum")
    val rate get() = base.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.45).sp, fontFeatureSettings = "tnum")
    val heading get() = base.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp)
    val topbar get() = base.copy(fontSize = 15.5.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.25).sp)
    val body get() = base.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Normal, lineHeight = 19.sp)
    val bodyMedium get() = base.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Medium, lineHeight = 19.sp)
    val bodyStrong get() = base.copy(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, lineHeight = 19.sp)
    val eyebrow get() = base.copy(fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.1.sp)
    val caption get() = base.copy(fontSize = 12.sp, fontWeight = FontWeight.Normal, fontFeatureSettings = "tnum")
    val small get() = base.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum")
    val mono get() = TextStyle(fontFamily = WispDesktopFonts.mono, fontSize = 12.sp, fontFeatureSettings = "tnum", color = Color.Unspecified)
    val monoStrong get() = TextStyle(fontFamily = WispDesktopFonts.mono, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum", color = Color.Unspecified)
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
            background = colors.shell,
            surface = colors.canvas,
            onBackground = colors.ink,
            onSurface = colors.ink,
        )
    } else {
        lightColorScheme(
            primary = colors.accent,
            background = colors.shell,
            surface = colors.canvas,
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
