package com.wisp.app.ui

import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext

val LocalWispAnimationsEnabled = staticCompositionLocalOf { true }

/** Pure rule shared by motion helpers: system animator duration scale 0 disables UI animation. */
fun animatorScaleEnabled(scale: Float): Boolean = scale > 0f

/** Pure helper for finite motion duration: returns 0 when the user disabled animations. */
fun effectiveMotionMs(baseMs: Int, enabled: Boolean): Int = if (enabled) baseMs else 0

fun readAnimatorScale(context: Context): Float = runCatching {
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
}.getOrDefault(1f)

/** Observes system animator-duration-scale changes (including developer options / accessibility). */
@Composable
fun rememberWispAnimationsEnabled(): Boolean {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(animatorScaleEnabled(readAnimatorScale(context))) }
    DisposableEffect(context) {
        val resolver: ContentResolver = context.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                enabled = animatorScaleEnabled(readAnimatorScale(context))
            }
        }
        runCatching {
            resolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
                false,
                observer,
            )
        }
        onDispose { runCatching { resolver.unregisterContentObserver(observer) } }
    }
    return enabled
}

fun wispSpringSpec(enabled: Boolean, stiffness: Float = 560f, dampingRatio: Float = 0.9f): AnimationSpec<Float> =
    if (enabled) spring(stiffness = stiffness, dampingRatio = dampingRatio) else snap()
