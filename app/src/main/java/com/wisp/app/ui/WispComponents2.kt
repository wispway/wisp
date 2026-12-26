package com.wisp.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * FlClash-inspired morphing tactile Start/Stop FAB with Wisp's signature restraint (v2.0.0):
 * - Always within 1-thumb reach on Dashboard; 1-tap Start / Stop / Resume.
 * - Morphs smoothly across Idle (Brand Accent + Play), Connecting (Progress Ring),
 *   Live (Restrained Emerald + Stop), and Paused (Warm Amber + Play).
 */
@Composable
fun WispStartStopFab(
    live: Boolean,
    busy: Boolean,
    paused: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    val haptic = LocalHapticFeedback.current
    val anims = LocalWispAnimationsEnabled.current
    val dur = effectiveMotionMs(220, anims)

    val containerTarget = when {
        paused -> c.warn
        live -> c.success
        else -> c.accent
    }
    val contentTarget = when {
        paused -> Color.White
        live -> Color.White
        else -> c.onAccent
    }
    val containerColor by animateColorAsState(containerTarget, tween(dur), label = "fabBg")
    val contentColor by animateColorAsState(contentTarget, tween(dur), label = "fabFg")
    val shape = RoundedCornerShape(20.dp)
    val labelText = when {
        paused -> "恢复连接"
        busy -> "正在连接"
        live -> "断开连接"
        else -> "启动连接"
    }

    Pressable(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onClick()
        },
        role = Role.Button,
        stateDescription = labelText,
        modifier = modifier
            .size(58.dp)
            .shadow(
                elevation = if (c.dark) 12.dp else 10.dp,
                shape = shape,
                ambientColor = containerColor.copy(alpha = 0.35f),
                spotColor = containerColor.copy(alpha = 0.40f),
            )
            .clip(shape)
            .background(containerColor)
            .border(0.75.dp, Color.White.copy(alpha = if (c.dark) 0.16f else 0.34f), shape)
            .semantics { contentDescription = labelText },
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            AnimatedContent(
                targetState = Triple(live, busy, paused),
                transitionSpec = {
                    if (!anims) fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                    else (fadeIn(tween(160)) + scaleIn(tween(160), initialScale = 0.84f)) togetherWith
                        (fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.84f))
                },
                label = "fabIcon",
            ) { (isLive, isBusy, isPaused) ->
                when {
                    isBusy && !isLive -> CircularProgressIndicator(
                        modifier = Modifier.size(23.dp),
                        color = contentColor,
                        strokeWidth = 2.4.dp,
                        trackColor = contentColor.copy(alpha = 0.24f),
                    )
                    isLive && !isPaused -> Icon(
                        WispIcons.Stop,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(24.dp),
                    )
                    else -> Icon(
                        WispIcons.PlaySolid,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
    }
}

/** Surge 6-inspired top-left Profile Switcher Pill for the Dashboard app bar. */
@Composable
fun WispTopProfilePill(
    name: String,
    statusTone: StatusTone,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    val shape = CircleShape
    Pressable(
        onClick = onClick,
        role = Role.Button,
        stateDescription = "切换或管理配置",
        modifier = modifier
            .heightIn(min = 40.dp)
            .widthIn(max = 220.dp)
            .clip(shape)
            .background(c.panel)
            .border(0.5.dp, c.cardBorder, shape),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusDot(tone = statusTone, size = 7.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                text = name,
                style = WispType.bodyStrong.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(5.dp))
            Icon(
                WispIcons.ChevronDown,
                contentDescription = null,
                tint = c.mid,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

/** Crisp 40dp tonal circular icon button used in top app bars (Settings gear, Ping, Density, Pause). */
@Composable
fun WispTopIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = LocalWispColors.current.ink,
    active: Boolean = false,
    enabled: Boolean = true,
) {
    val c = LocalWispColors.current
    val shape = CircleShape
    val bg = if (active) c.focus else c.panel
    val border = if (active) c.accent.copy(alpha = 0.28f) else c.cardBorder
    val fg = if (active) c.accent else tint
    Pressable(
        onClick = onClick,
        enabled = enabled,
        role = Role.Button,
        stateDescription = contentDescription,
        modifier = modifier
            .size(40.dp)
            .clip(shape)
            .background(bg)
            .border(0.5.dp, border, shape)
            .semantics { this.contentDescription = contentDescription },
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (enabled) fg else fg.copy(alpha = 0.42f),
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

/** Semantic latency badge shared by Proxies grid, compact list and Dashboard. */
@Composable
fun WispLatencyBadge(
    delayMs: Int?,
    down: Boolean = false,
    testing: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    when {
        testing -> SmallSpinner(size = 12.dp, color = c.accent, modifier = modifier)
        down -> Text(
            text = "不可达",
            style = WispType.badge.copy(fontSize = 10.5.sp),
            color = c.warn,
            maxLines = 1,
            modifier = modifier,
        )
        delayMs != null -> {
            val fg = when {
                delayMs < 180 -> c.success
                delayMs < 450 -> c.accent
                else -> c.warn
            }
            Text(
                text = "$delayMs ms",
                style = WispType.badge.copy(fontSize = 11.sp),
                color = fg,
                maxLines = 1,
                modifier = modifier,
            )
        }
    }
}

val LocalInFullScreenRoute = staticCompositionLocalOf { false }

/**
 * Full-screen pushed route surface that hosts any heavy Wisp editor or diagnostic flow
 * with edge-to-edge system bar insets, full IME keyboard resize, and native Back handling.
 */
@Composable
fun WispFullScreenRouteSurface(
    onBack: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalWispColors.current
    val pad = LocalPageHorizontalPadding.current
    BackHandler(onBack = onBack)
    CompositionLocalProvider(
        LocalInFullScreenRoute provides true,
        LocalPanelColor provides c.panel,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(c.paper)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = pad, vertical = 10.dp)
                .padding(bottom = 24.dp),
            content = content,
        )
    }
}

/**
 * Full-screen pushed route container for heavy editors & diagnostics (v2.0.0).
 * Replaces cramped multi-level bottom sheets with true Android full-canvas ergonomics + IME support.
 */
@Composable
fun WispFullScreenEditorScaffold(
    title: String,
    subtitle: String? = null,
    onBack: () -> Unit,
    actions: (@Composable RowScope.() -> Unit)? = null,
    bottomBar: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalWispColors.current
    val pad = LocalPageHorizontalPadding.current
    BackHandler(onBack = onBack)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.paper)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = pad, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WispTopIconButton(
                icon = WispIcons.Back,
                contentDescription = "返回",
                onClick = onBack,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = WispType.heroTitle,
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        subtitle,
                        style = WispType.caption,
                        color = c.mid,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (actions != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    content = actions,
                )
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = pad)
                .padding(top = 4.dp, bottom = 20.dp),
            content = content,
        )
        if (bottomBar != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.paper)
                    .border(0.5.dp, c.edge)
                    .padding(horizontal = pad, vertical = 12.dp),
            ) {
                bottomBar()
            }
        }
    }
}
