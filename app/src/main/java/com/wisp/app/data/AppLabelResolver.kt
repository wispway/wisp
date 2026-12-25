package com.wisp.app.data

import android.content.Context
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/** Cached app display name + crisp density-scaled icon for connection and policy lists. */
data class AppIdentity(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap? = null,
)

/**
 * Background, cached package-label and icon resolver shared by connection lists, app detail sheets
 * and policy views (PRD §3.8 B, §3.9).
 *
 * - Never blocks UI composition.
 * - Caches label fallbacks so missing/uninstalled packages do not re-query PackageManager every tick.
 * - Decodes icons on demand into a bounded LRU cache at crisp density-aware pixel size.
 */
class AppLabelResolver(private val context: Context) {
    private val labelCache = ConcurrentHashMap<String, String>()
    private val iconCache = LruCache<String, ImageBitmap>(MAX_ICON_CACHE)
    private val missingIcons = ConcurrentHashMap.newKeySet<String>()

    private fun iconSizePx(): Int {
        val density = runCatching { context.resources.displayMetrics.density }.getOrDefault(2f)
        return (36f * density).roundToInt().coerceIn(72, 144)
    }

    fun cachedLabels(packages: Collection<String>): Map<String, String> =
        packages.mapNotNull { pkg -> labelCache[pkg]?.let { pkg to it } }.toMap()

    fun cachedIcon(packageName: String): ImageBitmap? = synchronized(iconCache) { iconCache.get(packageName) }

    fun cachedIdentities(packages: Collection<String>): Map<String, AppIdentity> =
        packages.filter { it.isNotBlank() }.distinct().associateWith { pkg ->
            AppIdentity(
                packageName = pkg,
                label = labelCache[pkg] ?: pkg,
                icon = cachedIcon(pkg),
            )
        }

    suspend fun resolve(packages: Collection<String>): Map<String, String> {
        val missing = packages.filter { it.isNotBlank() && !labelCache.containsKey(it) }.distinct()
        if (missing.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                val pm = context.packageManager
                for (pkg in missing) {
                    val label = runCatching {
                        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                    }.getOrNull()?.takeIf { it.isNotBlank() } ?: pkg
                    labelCache[pkg] = label
                }
            }
        }
        return cachedLabels(packages)
    }

    suspend fun resolveIdentities(packages: Collection<String>): Map<String, AppIdentity> {
        val unique = packages.filter { it.isNotBlank() }.distinct()
        val missing = unique.filter { pkg ->
            !labelCache.containsKey(pkg) || (cachedIcon(pkg) == null && pkg !in missingIcons)
        }
        if (missing.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                val pm = context.packageManager
                val px = iconSizePx()
                for (pkg in missing) {
                    val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
                    if (!labelCache.containsKey(pkg)) {
                        val label = info?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() }
                            ?.takeIf { it.isNotBlank() } ?: pkg
                        labelCache[pkg] = label
                    }
                    if (cachedIcon(pkg) == null && pkg !in missingIcons) {
                        val bmp = info?.let {
                            runCatching { it.loadIcon(pm).toBitmap(px, px).asImageBitmap() }.getOrNull()
                        }
                        if (bmp != null) {
                            synchronized(iconCache) { iconCache.put(pkg, bmp) }
                        } else {
                            missingIcons.add(pkg)
                        }
                    }
                }
            }
        }
        return cachedIdentities(unique)
    }

    companion object {
        private const val MAX_ICON_CACHE = 96
    }
}
