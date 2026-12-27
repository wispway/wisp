package com.wisp.app.data

import com.wisp.core.convert.RuleSetConverter
import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.ResourceKind
import com.wisp.core.model.ResourceNeed
import com.wisp.core.util.Hashing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.TimeUnit

internal const val MAX_COMPILED_RESOURCE_BYTES = 64 * 1024 * 1024

private val ResourceNeed.cacheKind: String get() = when (kind) {
    ResourceKind.GEOSITE -> SummaryFields.KIND_GEOSITE
    ResourceKind.GEOIP -> SummaryFields.KIND_GEOIP
    ResourceKind.RULE_SET -> SummaryFields.KIND_RULESET
}

// Keep ids for cache lookups, but show the source name in diagnostics.
internal val ResourceNeed.warningPath: String get() = "resources.$cacheKind.${displayName ?: key}"

data class ResolvedResources(
    val entries: List<CachedResource>,
    val warnings: List<Diagnostic>,
)

/**
 * Downloads and validates resources required by a profile before commit (CONTRACT §3.4, §7).
 * Failure policy: same-source old cache, otherwise skip with a warning; dependency rules are
 * still kept in the IR and skipped again at compile time.
 */
class ResourceService(
    private val store: ProfileStore,
    private val fetchResource: suspend (String) -> ByteArray?,
) {
    constructor(store: ProfileStore, http: WispHttp) : this(store, http::fetchResource)

    private val semaphore = Semaphore(4)

    suspend fun resolve(
        needs: List<ResourceNeed>,
        previous: List<CachedResource>,
        // null = full refresh; otherwise keep healthy entries outside the requested retry set.
        retryOnly: Set<String>? = null,
    ): ResolvedResources = coroutineScope {
        val warnings = mutableListOf<Diagnostic>()
        val seen = HashSet<ResourceNeed>()
        var geoCount = 0
        val eligible = mutableListOf<ResourceNeed>()
        for (need in needs) {
            if (!seen.add(need.copy(displayName = null))) continue
            if (eligible.size >= 128) {
                warnings += Diagnostic(Codes.W_IMPORT_RESOURCE_SKIPPED, need.warningPath, "资源超过 128 个上限，已跳过后续资源")
                break
            }
            if (need.kind == ResourceKind.GEOSITE || need.kind == ResourceKind.GEOIP) {
                if (need.url.isNullOrBlank()) {
                    warnings += Diagnostic(Codes.W_IMPORT_RESOURCE_SKIPPED, need.warningPath, "缺少资源地址：${need.key}，已跳过")
                    continue
                }
                geoCount++
                if (geoCount > 20) {
                    warnings += Diagnostic(Codes.W_IMPORT_RESOURCE_SKIPPED, need.warningPath, "GEO 资源超过 20 个上限，已跳过：${need.key}")
                    continue
                }
            }
            eligible += need
        }

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        val results = eligible.map { need ->
            async(Dispatchers.IO) {
                semaphore.withPermit { resolveOne(need, previous, retryOnly, deadline) }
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

    private suspend fun resolveOne(need: ResourceNeed, previous: List<CachedResource>, retryOnly: Set<String>?, deadline: Long): OneResult {
        val kind = need.cacheKind
        val where = need.warningPath
        val url = need.url.orEmpty()
        val old = previous.firstOrNull {
            it.kind == kind && it.key == need.key && it.url == url &&
                it.format == need.format && it.behavior == need.behavior && it.ruleSetId == need.ruleSetId
        }
        if (retryOnly != null && old != null && where !in retryOnly && verifiedBytes(old) != null) {
            return OneResult(old, null)
        }
        val sourceKey = Hashing.sha256Hex(
            listOf(kind, need.key, url, need.format.orEmpty(), need.behavior.orEmpty(), need.ruleSetId.orEmpty()).joinToString("|"),
        )

        val fetched = if (url.startsWith("http://") || url.startsWith("https://")) {
            try {
                withTimeoutOrNull(TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())) { fetchResource(url) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        } else null
        if (fetched != null && fetched.size <= WispHttp.MAX_RESOURCE_BYTES) {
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
            if (verifiedBytes(old) != null) {
                return OneResult(
                    old,
                    Diagnostic(
                        Codes.W_IMPORT_RESOURCE_CACHED,
                        where,
                        "资源更新失败，已复用旧缓存：$kind ${need.key}",
                    ),
                )
            }
        }
        return OneResult(
            null,
            Diagnostic(
                Codes.W_IMPORT_RESOURCE_SKIPPED,
                where,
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
                if (format == "srs") {
                    if (bytes.size < 16 || bytes[0] != 'S'.code.toByte() || bytes[1] != 'R'.code.toByte() || bytes[2] != 'S'.code.toByte()) {
                        return "不是有效的 SRS 规则文件"
                    }
                    return null
                }
                if (format == "json") {
                    val obj = runCatching {
                        kotlinx.serialization.json.Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? kotlinx.serialization.json.JsonObject
                    }.getOrNull() ?: return "规则集 JSON 解析失败"
                    val rules = obj["rules"] as? kotlinx.serialization.json.JsonArray ?: return "规则集 JSON 缺少 rules 字段"
                    if (rules.isEmpty() || rules.any { it !is kotlinx.serialization.json.JsonObject || it.isEmpty() }) return "规则集 JSON 解析失败"
                    return null
                }
                val behavior = need.behavior ?: return "规则集缺少行为"
                if (format != "yaml" && format != "text") return "不支持的规则集格式"
                if (behavior != "domain" && behavior != "ipcidr" && behavior != "classical") return "不支持的规则集行为"
                try {
                    val text = bytes.toString(Charsets.UTF_8)
                    if (com.wisp.core.parse.SubscriptionIntelligence.looksLikeHtml(text)) return "远程地址返回了网页内容"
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
            if (!file.isFile || file.length() != bytes.size.toLong() || !file.readBytes().contentEquals(bytes)) {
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

    private fun verifiedBytes(entry: CachedResource): ByteArray? = runCatching {
        val file = File(store.filesDir, entry.cachePath).canonicalFile
        if (!file.toPath().startsWith(store.cacheDir().canonicalFile.toPath()) || !file.isFile ||
            file.length() !in 1L..WispHttp.MAX_RESOURCE_BYTES.toLong()) return null
        file.readBytes().takeIf {
            it.isNotEmpty() && Hashing.sha256Hex(it) == entry.sha256
        }
    }.getOrNull()

    suspend fun readEntries(entries: List<CachedResource>): List<Pair<CachedResource, ByteArray>> = withContext(Dispatchers.IO) {
        var remaining = MAX_COMPILED_RESOURCE_BYTES
        entries.mapNotNull { entry ->
            val bytes = verifiedBytes(entry) ?: return@mapNotNull null
            require(bytes.size <= remaining) { "规则资源总量超过 64 MB 上限" }
            remaining -= bytes.size
            entry to bytes
        }
    }
}
