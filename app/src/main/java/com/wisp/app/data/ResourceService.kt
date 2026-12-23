package com.wisp.app.data

import com.wisp.core.convert.RuleSetConverter
import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.ResourceKind
import com.wisp.core.model.ResourceNeed
import com.wisp.core.util.Hashing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File

data class ResolvedResources(
    val entries: List<CachedResource>,
    val warnings: List<Diagnostic>,
)

/**
 * Downloads and validates resources required by a profile before commit (CONTRACT §3.4, §7).
 * Failure policy: same-source old cache, otherwise skip with a warning; dependency rules are
 * still kept in the IR and skipped again at compile time.
 */
class ResourceService(private val store: ProfileStore, private val http: WispHttp) {
    private val semaphore = Semaphore(4)

    suspend fun resolve(needs: List<ResourceNeed>, previous: List<CachedResource>): ResolvedResources = coroutineScope {
        val warnings = mutableListOf<Diagnostic>()
        val seen = LinkedHashSet<String>()
        val ordered = mutableListOf<ResourceNeed>()
        for (need in needs) {
            val dedupKey = listOf(need.kind.name, need.key, need.url.orEmpty(), need.format.orEmpty(), need.behavior.orEmpty()).joinToString("|")
            if (seen.add(dedupKey)) ordered += need
        }
        var geoCount = 0
        val eligible = mutableListOf<ResourceNeed>()
        for (need in ordered) {
            if (need.kind == ResourceKind.GEOSITE || need.kind == ResourceKind.GEOIP) {
                if (need.url.isNullOrBlank()) {
                    warnings += Diagnostic(Codes.W_IMPORT_RESOURCE_SKIPPED, "resources.${need.key}", "缺少资源地址：${need.key}，已跳过")
                    continue
                }
                geoCount++
                if (geoCount > 20) {
                    warnings += Diagnostic(Codes.W_IMPORT_RESOURCE_SKIPPED, "resources.${need.key}", "GEO 资源超过 20 个上限，已跳过：${need.key}")
                    continue
                }
            }
            eligible += need
        }

        val results = eligible.map { need ->
            async(Dispatchers.IO) {
                semaphore.withPermit { resolveOne(need, previous) }
            }
        }.awaitAll()

        val entries = mutableListOf<CachedResource>()
        for (r in results) {
            val entry = r.entry
            if (entry != null) entries += entry
            if (r.warning != null) warnings += r.warning
        }
        ResolvedResources(entries, warnings)
    }

    private data class OneResult(val entry: CachedResource?, val warning: Diagnostic?)

    private suspend fun resolveOne(need: ResourceNeed, previous: List<CachedResource>): OneResult {
        val kind = when (need.kind) {
            ResourceKind.GEOSITE -> SummaryFields.KIND_GEOSITE
            ResourceKind.GEOIP -> SummaryFields.KIND_GEOIP
            ResourceKind.RULE_SET -> SummaryFields.KIND_RULESET
        }
        val url = need.url.orEmpty()
        val old = previous.firstOrNull {
            it.kind == kind && it.key == need.key && it.url == url &&
                it.format == need.format && it.behavior == need.behavior && it.ruleSetId == need.ruleSetId
        }
        val sourceKey = Hashing.sha256Hex(
            listOf(kind, need.key, url, need.format.orEmpty(), need.behavior.orEmpty(), need.ruleSetId.orEmpty()).joinToString("|"),
        )

        val fetched = if (url.startsWith("http://") || url.startsWith("https://")) http.fetchResource(url) else null
        if (fetched != null) {
            val validationError = validate(need, fetched)
            if (validationError == null) {
                val cachePath = writeCache(sourceKey, fetched)
                if (cachePath != null) {
                    return OneResult(
                        CachedResource(
                            kind = kind, key = need.key, url = url,
                            format = need.format, behavior = need.behavior, ruleSetId = need.ruleSetId,
                            cachePath = cachePath, sha256 = Hashing.sha256Hex(fetched),
                        ),
                        null,
                    )
                }
            }
        }

        // Failure: reuse valid old cache of the same source if present.
        if (old != null) {
            val oldFile = File(store.filesDir, old.cachePath)
            if (oldFile.exists() && oldFile.length() > 0) {
                return OneResult(
                    old,
                    Diagnostic(
                        Codes.W_IMPORT_RESOURCE_CACHED,
                        "resources.$kind.${need.key}",
                        "资源更新失败，已复用旧缓存：$kind ${need.key}",
                    ),
                )
            }
        }
        return OneResult(
            null,
            Diagnostic(
                Codes.W_IMPORT_RESOURCE_SKIPPED,
                "resources.$kind.${need.key}",
                "资源不可用，已跳过：$kind ${need.key}（依赖它的规则在编译时跳过）",
            ),
        )
    }

    private fun validate(need: ResourceNeed, bytes: ByteArray): String? {
        return when (need.kind) {
            ResourceKind.GEOSITE, ResourceKind.GEOIP -> {
                if (bytes.size < 16) return "规则文件过小"
                if (bytes[0] != 'S'.code.toByte() || bytes[1] != 'R'.code.toByte() || bytes[2] != 'S'.code.toByte()) {
                    return "不是有效的 SRS 规则文件"
                }
                null
            }
            ResourceKind.RULE_SET -> {
                val format = need.format ?: return "规则集缺少格式"
                val behavior = need.behavior ?: return "规则集缺少行为"
                if (format != "yaml" && format != "text") return "不支持的规则集格式"
                if (behavior != "domain" && behavior != "ipcidr" && behavior != "classical") return "不支持的规则集行为"
                try {
                    val text = bytes.toString(Charsets.UTF_8)
                    RuleSetConverter.convert(behavior, format, text)
                    null
                } catch (e: Throwable) {
                    "规则集解析失败：${e.message ?: "格式错误"}"
                }
            }
        }
    }

    private fun writeCache(sourceKey: String, bytes: ByteArray): String? {
        return try {
            val contentHash = Hashing.sha256Hex(bytes)
            val dir = File(store.cacheDir(), sourceKey).apply { mkdirs() }
            val file = File(dir, "$contentHash.bin")
            if (!file.exists()) {
                val tmp = File(dir, "$contentHash.bin.tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(file)) {
                    tmp.copyTo(file, overwrite = true)
                    tmp.delete()
                }
            }
            file.relativeTo(store.filesDir).path.replace('\\', '/')
        } catch (_: Throwable) {
            null
        }
    }

    /** Reads cached bytes for a manifest entry, or null when the cache file is missing. */
    suspend fun readEntries(entries: List<CachedResource>): List<Pair<CachedResource, ByteArray>> = withContext(Dispatchers.IO) {
        entries.mapNotNull { entry ->
            val file = File(store.filesDir, entry.cachePath)
            if (!file.exists()) return@mapNotNull null
            runCatching { entry to file.readBytes() }.getOrNull()
        }
    }
}
