package com.wisp.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Background, cached package-label resolver shared by connection list and detail (PRD §3.8 B).
 * Resolves off the main thread, caches fallbacks so missing/uninstalled packages never re-query every
 * frame, and never blocks UI composition.
 */
class AppLabelResolver(private val context: Context) {
    private val cache = ConcurrentHashMap<String, String>()

    fun cachedLabels(packages: Collection<String>): Map<String, String> =
        packages.mapNotNull { pkg -> cache[pkg]?.let { pkg to it } }.toMap()

    suspend fun resolve(packages: Collection<String>): Map<String, String> {
        val missing = packages.filter { it.isNotBlank() && !cache.containsKey(it) }.distinct()
        if (missing.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                val pm = context.packageManager
                for (pkg in missing) {
                    val label = runCatching {
                        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                    }.getOrNull()?.takeIf { it.isNotBlank() } ?: pkg
                    cache[pkg] = label
                }
            }
        }
        return cachedLabels(packages)
    }
}
