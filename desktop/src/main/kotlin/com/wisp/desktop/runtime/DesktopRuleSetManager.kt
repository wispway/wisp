package com.wisp.desktop.runtime

import com.wisp.core.compile.ResourceSnapshot
import com.wisp.core.convert.RuleSetConverter
import com.wisp.core.policy.CustomRuleSet
import com.wisp.core.util.Hashing
import com.wisp.core.util.NetUtil
import com.wisp.desktop.data.DesktopPaths
import com.wisp.desktop.data.DesktopPolicyStore
import com.wisp.desktop.data.writeBytesAtomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Downloads, validates, and caches global [CustomRuleSet] files (`.srs` / Clash YAML / text)
 * on Desktop using Wisp's unified proxy transport (`DesktopUpdateHttp`).
 */
class DesktopRuleSetManager(
    private val paths: DesktopPaths,
    private val policyStore: DesktopPolicyStore,
    private val localMixedPortProvider: () -> Int? = { null },
    private val systemProxyProvider: () -> SystemProxySnapshot? = DesktopUpdateChecker::readWindowsSystemProxy,
    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build(),
) {
    private val cacheCommit = Mutex()

    private fun cacheName(id: String, sha: String) = "rs-$id-$sha.bin"

    internal fun cacheFileFor(ruleSet: CustomRuleSet): File? {
        if (!CustomRuleSet.SAFE_ID.matches(ruleSet.id) || !ruleSet.hasCache) return null
        val sha = ruleSet.sha256 ?: return null
        if (!sha.matches(Regex("[a-f0-9]{64}"))) return null
        val ext = when (ruleSet.format) {
            "srs" -> "srs"
            "yaml" -> "yaml"
            else -> "txt"
        }
        val name = ruleSet.cachePath ?: return null
        // Older versions used just the ID; still verify the committed digest.
        if (name != cacheName(ruleSet.id, sha) && name != "${ruleSet.id}.$ext") return null
        return File(paths.ruleSetsDir, name)
    }

    suspend fun refresh(ruleSetId: String): Result<CustomRuleSet> = withContext(Dispatchers.IO) {
        val current = policyStore.current().customRuleSets.firstOrNull { it.id == ruleSetId }
            ?: return@withContext Result.failure(IllegalArgumentException("规则集不存在"))
        val cleanUrl = current.url.trim()
        if (!NetUtil.isValidHttpsUrl(cleanUrl)) {
            return@withContext Result.failure(IllegalArgumentException("规则集地址需为有效的 HTTPS 链接"))
        }
        if (!CustomRuleSet.SAFE_ID.matches(current.id)) return@withContext Result.failure(IllegalArgumentException("规则集 ID 无效"))

        val downloaded = runCatching {
            val req = Request.Builder()
                .url(cleanUrl)
                .header("User-Agent", "Wisp-Desktop/${DesktopUpdateChecker.CURRENT_VERSION}")
                .get()
                .build()
            val http = DesktopUpdateHttp(baseClient, localMixedPortProvider(), systemProxyProvider)
            http.execute(
                request = req,
                allowRedirects = true,
                redirectValidator = { NetUtil.isValidHttpsUrl(it.toString()) },
            ) { resp ->
                if (!resp.isSuccessful) error("拉取规则集失败（HTTP ${resp.code}）")
                val body = resp.body ?: error("规则集返回为空")
                if (body.contentLength() > MAX_RULESET_BYTES) error("规则集体积超过 16 MB 限制")
                readUpdateNetwork {
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0L
                    body.byteStream().use { input ->
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > MAX_RULESET_BYTES) error("规则集体积超过 16 MB 限制")
                            out.write(buf, 0, n)
                        }
                    }
                    out.toByteArray()
                }
            }
        }.getOrElse { err ->
            if (err is CancellationException) throw err
            policyStore.update { st ->
                st.copy(
                    customRuleSets = st.customRuleSets.map {
                        if (it == current) it.copy(lastError = err.message ?: "拉取失败") else it
                    },
                )
            }
            return@withContext Result.failure(err)
        }

        if (downloaded.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("规则集内容为空"))
        }

        val entryCount = if (current.format == "srs") {
            if (downloaded.size < 16 || !downloaded.copyOfRange(0, 3).contentEquals("SRS".toByteArray())) {
                return@withContext Result.failure(IllegalArgumentException("不是有效的 SRS 二进制规则集"))
            }
            -1
        } else {
            val text = downloaded.toString(Charsets.UTF_8)
            val converted = runCatching {
                require(!com.wisp.core.parse.SubscriptionIntelligence.looksLikeHtml(text)) { "远程地址返回了网页内容" }
                RuleSetConverter.convertRules(current.behavior, current.format, text)
            }.getOrElse { err ->
                return@withContext Result.failure(IllegalArgumentException("规则集解析失败：${err.message}"))
            }
            converted.entryCount
        }

        val sha = Hashing.sha256Hex(downloaded)
        val file = File(paths.ruleSetsDir, cacheName(current.id, sha))
        val now = System.currentTimeMillis()

        val updated = current.copy(
            updatedAtMs = now,
            entryCount = entryCount,
            sizeBytes = downloaded.size.toLong(),
            cachePath = file.name,
            sha256 = sha,
            lastError = null,
        )
        // Downloads may overlap. Only serialize publication and cleanup; a failed
        // metadata commit must leave the old content and its digest intact.
        cacheCommit.withLock {
            val expected = policyStore.current()
            if (current !in expected.customRuleSets) {
                return@withLock Result.failure(IllegalStateException("规则集已更改"))
            }
            val next = expected.copy(customRuleSets = expected.customRuleSets.map { if (it == current) updated else it })
            withContext(NonCancellable) {
                runCatching {
                    writeBytesAtomic(file, downloaded)
                    if (!policyStore.replaceState(expected, next)) {
                        if (policyStore.current().customRuleSets.none { it.cachePath == file.name }) file.delete()
                        error("规则集已更改或缓存信息保存失败")
                    }
                    if (current.cachePath != updated.cachePath) deleteCache(current)
                    updated
                }
            }
        }
    }

    fun deleteCache(ruleSet: CustomRuleSet) {
        runCatching { cacheFileFor(ruleSet)?.delete() }
    }

    fun buildResourceSnapshot(workDirRel: String, ruleSets: List<CustomRuleSet>): ResourceSnapshot {
        val binaries = LinkedHashMap<String, ByteArray>()
        val contents = LinkedHashMap<String, String>()
        for (rs in ruleSets) {
            if (!rs.enabled) continue
            val file = cacheFileFor(rs) ?: continue
            if (!file.isFile || file.length() !in 1..MAX_RULESET_BYTES) continue
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: continue
            if (!Hashing.sha256Hex(bytes).equals(rs.sha256, ignoreCase = true)) {
                continue
            }
            if (rs.format == "srs") {
                binaries[rs.id] = bytes
            } else {
                contents[rs.id] = bytes.toString(Charsets.UTF_8)
            }
        }
        return ResourceSnapshot(
            workDirRel = workDirRel,
            customRuleSetBinary = binaries,
            customRuleSetContents = contents,
        )
    }

    companion object {
        private const val MAX_RULESET_BYTES = 16L * 1024L * 1024L
    }
}
