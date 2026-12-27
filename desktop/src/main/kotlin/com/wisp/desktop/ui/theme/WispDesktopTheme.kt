package com.wisp.desktop.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.sp
import com.wisp.core.compile.Compiler
import com.wisp.core.policy.BundledServiceCatalog
import com.wisp.desktop.data.DesktopSettings
import java.io.File
import java.util.Locale

/**
 * Wisp Desktop Visual Contract v5 — Liquid Glass & Smooth Theme Transitions:
 * - Animated 280ms Light <-> Dark color crossfade across all surface/ink/glass tokens.
 * - Specular top-edge glass bevels, translucent hover lens, and native Windows 11 DWM rounded shell.
 * - Windows modern UI typography (Microsoft YaHei / Cascadia Mono) with safe fallback.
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
    val surfaceSubtle: Color,
    val surfaceBorder: Color,
    val glassSpecularTop: Color,
    val glassSpecularBot: Color,
    val glassLens: Color,
    val glassTileBg: Color,
    val heroRunningStart: Color,
    val heroRunningMid: Color,
    val heroRunningEnd: Color,
    val heroIdleStart: Color,
    val heroIdleEnd: Color,
    val heroRightBg: Color,
    val heroWaveSeam: Color,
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

private data class DesktopAccentSpec(
    val lightAccent: Color,
    val lightAccentTop: Color,
    val lightAccentBot: Color,
    val lightHeroStart: Color,
    val lightHeroMid: Color,
    val lightHeroEnd: Color,
    val lightNodeSelStart: Color,
    val lightNodeSelEnd: Color,
    val darkAccent: Color,
    val darkAccentTop: Color,
    val darkAccentBot: Color,
    val darkHeroStart: Color,
    val darkHeroMid: Color,
    val darkHeroEnd: Color,
    val darkNodeSelStart: Color,
    val darkNodeSelEnd: Color,
)

private fun desktopAccentFor(key: String?): DesktopAccentSpec = when (key) {
    DesktopSettings.ACCENT_CYAN -> DesktopAccentSpec(
        lightAccent = Color(0xFF0284C7),
        lightAccentTop = Color(0xFF1EA1E6),
        lightAccentBot = Color(0xFF0369A1),
        lightHeroStart = Color(0xFFE0F4FD),
        lightHeroMid = Color(0xFFEBF7FE),
        lightHeroEnd = Color(0xFFF3FBFF),
        lightNodeSelStart = Color(0xFFE5F6FE),
        lightNodeSelEnd = Color(0xFFF4FBFF),
        darkAccent = Color(0xFF22D3EE),
        darkAccentTop = Color(0xFF38E1F9),
        darkAccentBot = Color(0xFF0891B2),
        darkHeroStart = Color(0xFF122C3A),
        darkHeroMid = Color(0xFF112330),
        darkHeroEnd = Color(0xFF111D28),
        darkNodeSelStart = Color(0xFF122E3D),
        darkNodeSelEnd = Color(0xFF132431),
    )
    DesktopSettings.ACCENT_SLATE -> DesktopAccentSpec(
        lightAccent = Color(0xFF1E293B),
        lightAccentTop = Color(0xFF334155),
        lightAccentBot = Color(0xFF0F172A),
        lightHeroStart = Color(0xFFE7ECF3),
        lightHeroMid = Color(0xFFEEF2F7),
        lightHeroEnd = Color(0xFFF5F7FA),
        lightNodeSelStart = Color(0xFFECEFF4),
        lightNodeSelEnd = Color(0xFFF6F8FB),
        darkAccent = Color(0xFFCBD5E1),
        darkAccentTop = Color(0xFFE2E8F0),
        darkAccentBot = Color(0xFF94A3B8),
        darkHeroStart = Color(0xFF212836),
        darkHeroMid = Color(0xFF1B212E),
        darkHeroEnd = Color(0xFF161C27),
        darkNodeSelStart = Color(0xFF222A39),
        darkNodeSelEnd = Color(0xFF1B2230),
    )
    DesktopSettings.ACCENT_AMBER -> DesktopAccentSpec(
        lightAccent = Color(0xFFB45309),
        lightAccentTop = Color(0xFFD97706),
        lightAccentBot = Color(0xFF92400E),
        lightHeroStart = Color(0xFFFDF1DE),
        lightHeroMid = Color(0xFFFEF6E9),
        lightHeroEnd = Color(0xFFFFFAF2),
        lightNodeSelStart = Color(0xFFFEF3E1),
        lightNodeSelEnd = Color(0xFFFFFBF4),
        darkAccent = Color(0xFFF59E0B),
        darkAccentTop = Color(0xFFFBBF24),
        darkAccentBot = Color(0xFFD97706),
        darkHeroStart = Color(0xFF2E2213),
        darkHeroMid = Color(0xFF241C14),
        darkHeroEnd = Color(0xFF1C1815),
        darkNodeSelStart = Color(0xFF312414),
        darkNodeSelEnd = Color(0xFF241D15),
    )
    else -> DesktopAccentSpec(
        lightAccent = Color(0xFF0066FF),
        lightAccentTop = Color(0xFF2B84FF),
        lightAccentBot = Color(0xFF005EEB),
        lightHeroStart = Color(0xFFE4EFFE),
        lightHeroMid = Color(0xFFECF4FF),
        lightHeroEnd = Color(0xFFF4F8FF),
        lightNodeSelStart = Color(0xFFECF4FF),
        lightNodeSelEnd = Color(0xFFF7FAFF),
        darkAccent = Color(0xFF3892FF),
        darkAccentTop = Color(0xFF4FA2FF),
        darkAccentBot = Color(0xFF227AF0),
        darkHeroStart = Color(0xFF1A2845),
        darkHeroMid = Color(0xFF152037),
        darkHeroEnd = Color(0xFF131B2D),
        darkNodeSelStart = Color(0xFF182A49),
        darkNodeSelEnd = Color(0xFF162136),
    )
}

fun buildLightDesktopColors(accentKey: String? = DesktopSettings.ACCENT_BLUE): WispDesktopColors {
    val a = desktopAccentFor(accentKey)
    return WispDesktopColors(
        dark = false,
        shell = Color(0xFFE8EDF5),
        shellBorder = Color(0xCCFFFFFF),
        canvas = Color(0xFFF2F4F8),
        canvasBorder = Color(0x120F172A),
        surface = Color(0xFFFFFFFF),
        surfaceHover = Color(0xFFF8FAFE),
        surfaceSubtle = Color(0xFFF4F6FA),
        surfaceBorder = Color(0x100F172A),
        glassSpecularTop = Color(0xD9FFFFFF),
        glassSpecularBot = Color(0x0E0F172A),
        glassLens = Color(0x99FFFFFF),
        glassTileBg = Color(0xE8FFFFFF),
        heroRunningStart = a.lightHeroStart,
        heroRunningMid = a.lightHeroMid,
        heroRunningEnd = a.lightHeroEnd,
        heroIdleStart = Color(0xFFEBEFF7),
        heroIdleEnd = Color(0xFFF2F5FA),
        heroRightBg = Color(0xFFFFFFFF),
        heroWaveSeam = a.lightAccent.copy(alpha = 0.16f),
        heroBorder = a.lightAccent.copy(alpha = 0.14f),
        segTrack = Color(0xFFE9EEF5),
        segThumb = Color(0xFFFFFFFF),
        navActive = Color(0xFFFFFFFF),
        accountBg = Color(0xFFFFFFFF),
        profilePickBg = Color(0xD4FFFFFF),
        nodeBg = Color(0xFFFFFFFF),
        nodeSelStart = a.lightNodeSelStart,
        nodeSelEnd = a.lightNodeSelEnd,
        nodeSelRing = a.lightAccent.copy(alpha = 0.58f),
        rowHover = Color(0x0A0F172A),
        rowActive = a.lightAccent.copy(alpha = 0.08f),
        ink = Color(0xFF111827),
        mid = Color(0xFF5A6578),
        quiet = Color(0xFF8B95A7),
        accent = a.lightAccent,
        accentTop = a.lightAccentTop,
        accentBot = a.lightAccentBot,
        accentSoft = a.lightAccent.copy(alpha = 0.10f),
        success = Color(0xFF16A34A),
        successSoft = Color(0x1E16A34A),
        amber = Color(0xFFD97706),
        red = Color(0xFFE11D48),
        track = Color(0xFFE2E8F0),
        modalScrim = Color(0x4A0B111E),
    )
}

fun buildDarkDesktopColors(accentKey: String? = DesktopSettings.ACCENT_BLUE): WispDesktopColors {
    val a = desktopAccentFor(accentKey)
    return WispDesktopColors(
        dark = true,
        shell = Color(0xFF0A0D14),
        shellBorder = Color(0x18FFFFFF),
        canvas = Color(0xFF0E121B),
        canvasBorder = Color(0x14FFFFFF),
        surface = Color(0xFF161B27),
        surfaceHover = Color(0xFF1D2434),
        surfaceSubtle = Color(0xFF1D2433),
        surfaceBorder = Color(0x12FFFFFF),
        glassSpecularTop = Color(0x22FFFFFF),
        glassSpecularBot = Color(0x06FFFFFF),
        glassLens = Color(0x14FFFFFF),
        glassTileBg = Color(0x16FFFFFF),
        heroRunningStart = a.darkHeroStart,
        heroRunningMid = a.darkHeroMid,
        heroRunningEnd = a.darkHeroEnd,
        heroIdleStart = Color(0xFF1B2231),
        heroIdleEnd = Color(0xFF171D2B),
        heroRightBg = Color(0xFF161B27),
        heroWaveSeam = a.darkAccent.copy(alpha = 0.22f),
        heroBorder = a.darkAccent.copy(alpha = 0.20f),
        segTrack = Color(0xFF10141E),
        segThumb = Color(0xFF232C40),
        navActive = Color(0xFF1C2334),
        accountBg = Color(0xFF161B27),
        profilePickBg = Color(0x16FFFFFF),
        nodeBg = Color(0xFF161B27),
        nodeSelStart = a.darkNodeSelStart,
        nodeSelEnd = a.darkNodeSelEnd,
        nodeSelRing = a.darkAccent.copy(alpha = 0.64f),
        rowHover = Color(0x0DFFFFFF),
        rowActive = a.darkAccent.copy(alpha = 0.14f),
        ink = Color(0xFFF3F6FB),
        mid = Color(0xFF94A0B8),
        quiet = Color(0xFF647088),
        accent = a.darkAccent,
        accentTop = a.darkAccentTop,
        accentBot = a.darkAccentBot,
        accentSoft = a.darkAccent.copy(alpha = 0.18f),
        success = Color(0xFF34D399),
        successSoft = Color(0x2834D399),
        amber = Color(0xFFFBBF24),
        red = Color(0xFFFB7185),
        track = Color(0xFF262F42),
        modalScrim = Color(0x88000000),
    )
}

val LightDesktopColors = buildLightDesktopColors()
val DarkDesktopColors = buildDarkDesktopColors()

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
    val rate get() = base.copy(fontSize = 18.5.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp, fontFeatureSettings = "tnum")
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
private fun animColor(target: Color): Color {
    val v by animateColorAsState(target, tween(280, easing = FastOutSlowInEasing))
    return v
}

@Composable
fun WispDesktopTheme(
    darkOverride: Boolean? = null,
    accentKey: String? = DesktopSettings.ACCENT_BLUE,
    content: @Composable () -> Unit,
) {
    val isDark = darkOverride ?: isSystemInDarkTheme()
    val t = if (isDark) buildDarkDesktopColors(accentKey) else buildLightDesktopColors(accentKey)
    val colors = WispDesktopColors(
        dark = isDark,
        shell = animColor(t.shell),
        shellBorder = animColor(t.shellBorder),
        canvas = animColor(t.canvas),
        canvasBorder = animColor(t.canvasBorder),
        surface = animColor(t.surface),
        surfaceHover = animColor(t.surfaceHover),
        surfaceSubtle = animColor(t.surfaceSubtle),
        surfaceBorder = animColor(t.surfaceBorder),
        glassSpecularTop = animColor(t.glassSpecularTop),
        glassSpecularBot = animColor(t.glassSpecularBot),
        glassLens = animColor(t.glassLens),
        glassTileBg = animColor(t.glassTileBg),
        heroRunningStart = animColor(t.heroRunningStart),
        heroRunningMid = animColor(t.heroRunningMid),
        heroRunningEnd = animColor(t.heroRunningEnd),
        heroIdleStart = animColor(t.heroIdleStart),
        heroIdleEnd = animColor(t.heroIdleEnd),
        heroRightBg = animColor(t.heroRightBg),
        heroWaveSeam = animColor(t.heroWaveSeam),
        heroBorder = animColor(t.heroBorder),
        segTrack = animColor(t.segTrack),
        segThumb = animColor(t.segThumb),
        navActive = animColor(t.navActive),
        accountBg = animColor(t.accountBg),
        profilePickBg = animColor(t.profilePickBg),
        nodeBg = animColor(t.nodeBg),
        nodeSelStart = animColor(t.nodeSelStart),
        nodeSelEnd = animColor(t.nodeSelEnd),
        nodeSelRing = animColor(t.nodeSelRing),
        rowHover = animColor(t.rowHover),
        rowActive = animColor(t.rowActive),
        ink = animColor(t.ink),
        mid = animColor(t.mid),
        quiet = animColor(t.quiet),
        accent = animColor(t.accent),
        accentTop = animColor(t.accentTop),
        accentBot = animColor(t.accentBot),
        accentSoft = animColor(t.accentSoft),
        success = animColor(t.success),
        successSoft = animColor(t.successSoft),
        amber = animColor(t.amber),
        red = animColor(t.red),
        track = animColor(t.track),
        modalScrim = animColor(t.modalScrim),
    )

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

    /** Translates internal sing-box / compiled tags (`n_...`, `g_default`, `direct`, `reject`) into clean labels. */
    fun resolveOutboundTag(
        tag: String,
        nodeNames: Map<String, String>,
        groupNames: Map<String, String>,
    ): String {
        val clean = tag.trim()
        if (clean.isEmpty()) return "直连"
        return when {
            clean.equals("direct", ignoreCase = true) -> "直连"
            clean.equals("reject", ignoreCase = true) || clean.equals("block", ignoreCase = true) -> "拦截"
            clean in nodeNames -> {
                val raw = nodeNames.getValue(clean)
                cleanNodeName(raw, regionCode(raw))
            }
            clean in groupNames -> groupNames.getValue(clean)
            clean == "g_default" -> "节点选择"
            clean == "g_auto" -> "自动选择"
            else -> clean
        }
    }

    /** Formats raw sing-box rule identifiers (`final`, `domain_suffix`, `rule_set`, etc.) into readable Chinese labels. */
    fun formatRuleLabel(rawRule: String, payload: String = ""): String {
        val condition = rawRule.substringBefore(" => ").trim()
        val r = condition.substringBefore('=').trim().lowercase(Locale.US)
        return when {
            r.isEmpty() || r == "final" || r == "default" || r == "match" -> "默认路由"
            r == "rule_set" || r == "ruleset" -> {
                val tag = condition.substringAfter('=', payload).trim().lowercase(Locale.US)
                when (tag) {
                    Compiler.POLICY_AD_BLOCK_TAG, "wisp_ad_reject" -> "广告拦截"
                    Compiler.POLICY_DOMESTIC_DOMAINS_TAG, Compiler.POLICY_DOMESTIC_IPS_TAG, Compiler.GEOSITE_CN_TAG -> "国内直连"
                    else -> if (tag.startsWith(Compiler.SERVICE_RULESET_TAG_PREFIX)) {
                        val service = BundledServiceCatalog.data.byId(tag.removePrefix(Compiler.SERVICE_RULESET_TAG_PREFIX))
                        service?.category ?: "规则集"
                    } else "规则集"
                }
            }
            r == "domain" || r == "domain_suffix" -> "域名规则"
            r == "domain_keyword" -> "关键词"
            r == "ip_cidr" || r == "source_ip_cidr" -> "IP 规则"
            r == "process_name" || r == "process_path" -> "应用分流"
            r == "geosite" -> "分流服务"
            r == "geoip" -> "地区路由"
            r == "protocol" -> "协议规则"
            r == "port" -> "端口规则"
            else -> condition
        }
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

    /** Generates ready-to-paste terminal proxy environment commands for PowerShell, CMD, or Bash/Zsh. */
    fun terminalProxyCommand(shell: String, port: Int): String {
        val safePort = port.coerceIn(1024, 65535)
        val url = "http://127.0.0.1:$safePort"
        return when (shell.lowercase(Locale.US)) {
            // CMD includes whitespace before && in an unquoted SET value.
            "cmd" -> """set "HTTP_PROXY=$url" && set "HTTPS_PROXY=$url""""
            "bash" -> "export http_proxy=$url https_proxy=$url all_proxy=socks5://127.0.0.1:$safePort"
            else -> "\$env:HTTP_PROXY=\"$url\"; \$env:HTTPS_PROXY=\"$url\""
        }
    }
}
