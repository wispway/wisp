package com.wisp.app.data

import android.content.Context
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import kotlin.math.roundToInt

/** One launchable/visible app entry used by per-app scope and per-app policy lists. */
data class AppEntry(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap?,
    val launchable: Boolean = true,
)

/**
 * Installed apps visible to the user, Wisp itself excluded. Called on an IO dispatcher;
 * failures degrade to an empty list instead of crashing the picker.
 */
fun loadInstalledApps(context: Context): List<AppEntry> {
    val pm = context.packageManager
    val self = context.packageName
    val px = (36f * runCatching { context.resources.displayMetrics.density }.getOrDefault(2f))
        .roundToInt().coerceIn(72, 144)
    val result = mutableListOf<AppEntry>()
    runCatching {
        val installed = pm.getInstalledApplications(0)
        for (info in installed) {
            if (info.packageName == self) continue
            if (!info.enabled) continue
            val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName)
            val icon = runCatching { info.loadIcon(pm).toBitmap(px, px).asImageBitmap() }.getOrNull()
            val launchable = runCatching { pm.getLaunchIntentForPackage(info.packageName) != null }.getOrDefault(false)
            result += AppEntry(info.packageName, label, icon, launchable)
        }
    }
    return result.sortedBy { it.label.lowercase() }
}
