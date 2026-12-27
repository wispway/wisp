package com.wisp.app.data

import com.wisp.core.convert.RuleSetConverter
import com.wisp.core.policy.CustomRuleSet
import com.wisp.core.util.Hashing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Downloads, validates and SHA-256 caches independent remote rule-sets (v1.0.0).
 * Supports sing-box binary (.srs) and Clash yaml/text (domain/ipcidr/classical).
 * On update failure, preserves any previously verified cache so routing keeps working.
 */
class CustomRuleSetService(
    private val filesDir: File,
    private val fetchBytes: suspend (String) -> ByteArray?,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    constructor(filesDir: File, http: WispHttp) : this(filesDir, http::fetchResource)

    sealed interface ValidationResult {
        data class Ok(val entryCount: Int, val sizeBytes: Long) : ValidationResult
        data class Invalid(val reason: String) : ValidationResult
    }

    sealed interface FetchOutcome {
        data class Updated(val updated: CustomRuleSet) : FetchOutcome
        data class KeptCache(val updated: CustomRuleSet, val reason: String) : FetchOutcome
        data class Failed(val reason: String) : FetchOutcome
    }

    data class VerifiedBlobs(
        val binary: Map<String, ByteArray>,
        val source: Map<String, String>,
    )

    private val rootDir: File get() = File(filesDir, "custom_rulesets")

    suspend fun fetchAndCache(
        candidate: CustomRuleSet,
        previous: CustomRuleSet? = candidate,
    ): FetchOutcome = withContext(Dispatchers.IO) {
        // An edit may change the source or how the file is interpreted. Never relabel the old bytes.
        val ruleSet = if (previous != null && previous.id == candidate.id && previous.url == candidate.url &&
            previous.format == candidate.format && previous.behavior == candidate.behavior
        ) candidate else candidate.copy(cachePath = null, sha256 = null)
        val url = ruleSet.url.trim()
        if (!url.startsWith("https://", ignoreCase = true) && !url.startsWith("http://", ignoreCase = true)) {
            return@withContext fallbackOrFail(ruleSet, "请输入 HTTP 或 HTTPS 地址")
        }
        val bytes = try {
            fetchBytes(url)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (bytes == null || bytes.isEmpty()) {
            return@withContext fallbackOrFail(ruleSet, "下载失败或内容为空")
        }
        val validated = validate(ruleSet.format, ruleSet.behavior, bytes)
        if (validated is ValidationResult.Invalid) {
            return@withContext fallbackOrFail(ruleSet, validated.reason)
        }
        val ok = validated as ValidationResult.Ok
        val sha = Hashing.sha256Hex(bytes)
        val relPath = writeAtomicCache(ruleSet.id, sha, bytes)
            ?: return@withContext fallbackOrFail(ruleSet, "本地缓存写入失败")
        FetchOutcome.Updated(
            ruleSet.copy(
                updatedAtMs = clock(),
                entryCount = ok.entryCount,
                sizeBytes = ok.sizeBytes,
                cachePath = relPath,
                sha256 = sha,
                lastError = null,
            ),
        )
    }

    private fun fallbackOrFail(ruleSet: CustomRuleSet, reason: String): FetchOutcome {
        val existing = readVerified(ruleSet)
        return if (existing != null) {
            FetchOutcome.KeptCache(ruleSet.copy(lastError = reason), reason)
        } else {
            FetchOutcome.Failed(reason)
        }
    }

    fun readVerified(ruleSet: CustomRuleSet): ByteArray? {
        val rel = ruleSet.cachePath?.takeIf { it.isNotBlank() } ?: return null
        val expectedSha = ruleSet.sha256?.takeIf { it.isNotBlank() } ?: return null
        return runCatching {
            val file = File(filesDir, rel).canonicalFile
            if (file.parentFile != File(rootDir, safeSegment(ruleSet.id)).canonicalFile) return null
            if (!file.isFile || file.length() !in 1L..WispHttp.MAX_RESOURCE_BYTES.toLong()) return null
            val bytes = file.readBytes()
            if (bytes.isEmpty() || Hashing.sha256Hex(bytes) != expectedSha) null else bytes
        }.getOrNull()
    }

    suspend fun readVerifiedBlobs(
        ruleSets: List<CustomRuleSet>,
        maxBytes: Int = MAX_COMPILED_RESOURCE_BYTES,
    ): VerifiedBlobs = withContext(Dispatchers.IO) {
        var remaining = maxBytes
        val binary = LinkedHashMap<String, ByteArray>()
        val source = LinkedHashMap<String, String>()
        for (rs in ruleSets) {
            if (!rs.enabled) continue
            val bytes = readVerified(rs) ?: continue
            require(bytes.size <= remaining) { "规则资源总量超过 64 MB 上限" }
            remaining -= bytes.size
            if (rs.format == FORMAT_SRS) {
                binary[rs.id] = bytes
            } else {
                source[rs.id] = bytes.toString(Charsets.UTF_8)
            }
        }
        VerifiedBlobs(binary, source)
    }

    fun deleteCache(ruleSetId: String) {
        runCatching { File(rootDir, safeSegment(ruleSetId)).deleteRecursively() }
    }

    suspend fun discardReplacedCache(previous: CustomRuleSet) = withContext(Dispatchers.IO) {
        val sha = previous.sha256 ?: return@withContext
        if (sha.matches(Regex("[a-f0-9]{64}"))) {
            runCatching { File(File(rootDir, safeSegment(previous.id)), "$sha.bin").delete() }
        }
    }

    private fun writeAtomicCache(ruleSetId: String, sha: String, bytes: ByteArray): String? = runCatching {
        val dir = File(rootDir, safeSegment(ruleSetId)).apply { mkdirs() }
        val target = File(dir, "$sha.bin")
        if (!target.isFile || target.length() != bytes.size.toLong() || !target.readBytes().contentEquals(bytes)) {
            val tmp = File.createTempFile("$sha-", ".tmp", dir)
            try {
                tmp.writeBytes(bytes)
                check(tmp.renameTo(target) || (target.isFile && target.length() == bytes.size.toLong() && target.readBytes().contentEquals(bytes)))
            } finally {
                tmp.delete()
            }
        }
        // The previous hash remains live until both persistence and any active VPN reload succeed.
        target.relativeTo(filesDir).path.replace('\\', '/')
    }.getOrNull()

    private fun safeSegment(id: String): String =
        id.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "default" }

    companion object {
        const val FORMAT_SRS = "srs"
        const val FORMAT_YAML = "yaml"
        const val FORMAT_TEXT = "text"

        fun inferFormatAndBehavior(url: String): Pair<String, String> {
            val path = url.trim().substringBefore('?').substringBefore('#').lowercase()
            return when {
                path.endsWith(".srs") -> FORMAT_SRS to ""
                path.endsWith(".yaml") || path.endsWith(".yml") -> FORMAT_YAML to "classical"
                path.endsWith(".txt") || path.endsWith(".list") -> FORMAT_TEXT to "domain"
                else -> FORMAT_SRS to ""
            }
        }

        fun validate(format: String, behavior: String, bytes: ByteArray): ValidationResult {
            if (bytes.size > WispHttp.MAX_RESOURCE_BYTES) return ValidationResult.Invalid("规则集内容超过 5 MB 上限")
            if (bytes.isEmpty()) return ValidationResult.Invalid("规则集内容为空")
            return when (format) {
                FORMAT_SRS -> {
                    if (bytes.size < 16 ||
                        bytes[0] != 'S'.code.toByte() ||
                        bytes[1] != 'R'.code.toByte() ||
                        bytes[2] != 'S'.code.toByte()
                    ) {
                        ValidationResult.Invalid("不是有效的 SRS 二进制规则集")
                    } else {
                        ValidationResult.Ok(entryCount = -1, sizeBytes = bytes.size.toLong())
                    }
                }
                FORMAT_YAML, FORMAT_TEXT -> {
                    if (behavior !in setOf("domain", "ipcidr", "classical")) {
                        return ValidationResult.Invalid("请选择有效的匹配类型")
                    }
                    try {
                        val text = bytes.toString(Charsets.UTF_8)
                        if (com.wisp.core.parse.SubscriptionIntelligence.looksLikeHtml(text)) {
                            return ValidationResult.Invalid("远程地址返回了网页内容")
                        }
                        val converted = RuleSetConverter.convertRules(behavior, format, text)
                        ValidationResult.Ok(entryCount = converted.entryCount, sizeBytes = bytes.size.toLong())
                    } catch (e: Throwable) {
                        ValidationResult.Invalid(e.message ?: "规则集格式解析失败")
                    }
                }
                else -> ValidationResult.Invalid("不支持的规则集格式")
            }
        }
    }
}
