package com.wisp.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/**
 * Ambient tonal atmosphere state for the Dashboard canvas (v2.0.0):
 * Inspired by FlClash's living backdrop + Surge's architectural restraint.
 * Zero idle animation ticks; transitions smoothly only when connection state shifts.
 */
enum class AtmosphereState {
    IDLE,
    CONNECTING,
    LIVE,
    WARN,
}

@Composable
fun AmbientAtmosphereBackdrop(
    state: AtmosphereState,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    val anims = LocalWispAnimationsEnabled.current
    val duration = effectiveMotionMs(420, anims)

    val targetPrimary = when (state) {
        AtmosphereState.LIVE -> c.liveGlowA
        AtmosphereState.CONNECTING -> c.accent.copy(alpha = if (c.dark) 0.28f else 0.20f)
        AtmosphereState.WARN -> c.warnGlowA
        AtmosphereState.IDLE -> c.tintA.copy(alpha = c.tintA.alpha * 0.72f)
    }
    val targetSecondary = when (state) {
        AtmosphereState.LIVE -> c.liveGlowB
        AtmosphereState.CONNECTING -> c.tintB
        AtmosphereState.WARN -> c.warnGlowA.copy(alpha = c.warnGlowA.alpha * 0.55f)
        AtmosphereState.IDLE -> c.tintB.copy(alpha = c.tintB.alpha * 0.65f)
    }

    val glowA by animateColorAsState(targetPrimary, tween(duration), label = "atmoA")
    val glowB by animateColorAsState(targetSecondary, tween(duration), label = "atmoB")

    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        // Primary top-right atmospheric wash
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(glowA, Color.Transparent),
                center = Offset(w * 0.86f, h * 0.05f),
                radius = maxOf(w * 0.98f, h * 0.36f),
            ),
        )
        // Secondary top-left subtle counterbalance wash
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(glowB, Color.Transparent),
                center = Offset(w * 0.12f, h * 0.14f),
                radius = maxOf(w * 0.78f, h * 0.28f),
            ),
        )
    }
}
