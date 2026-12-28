package com.wisp.desktop.runtime

import com.wisp.core.compile.ResourceSnapshot
import com.wisp.core.convert.RuleSetConverter
import com.wisp.core.policy.CustomRuleSet
import com.wisp.core.util.Hashing
import com.wisp.core.util.NetUtil
import com.wisp.desktop.data.DesktopPaths
import com.wisp.desktop.data.DesktopPolicyStore
import com.wisp.desktop.data.writeBytesAtomic
import kotlinx.coroutines.Dispatchers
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
    private val safeIdRegex = Regex("""^[A-Za-z0-9_-]{1,64}$""")

    internal fun cacheFileFor(ruleSet: CustomRuleSet): File? {
        if (!safeIdRegex.matches(ruleSet.id)) return null
        val ext = when (ruleSet.format.lowercase()) {
            "srs" -> "srs"
            "yaml" -> "yaml"
            else -> "txt"
        }
        return File(paths.ruleSetsDir, "${ruleSet.id}.$ext")
    }

    suspend fun refresh(ruleSetId: String): Result<CustomRuleSet> = withContext(Dispatchers.IO) {
        val current = policyStore.current().customRuleSets.firstOrNull { it.id == ruleSetId }
            ?: return@withContext Result.failure(IllegalArgumentException("规则集不存在"))
        val cleanUrl = current.url.trim()
        if (!NetUtil.isValidHttpsUrl(cleanUrl)) {
            return@withContext Result.failure(IllegalArgumentException("规则集地址需为有效的 HTTPS 链接"))
        }
        val file = cacheFileFor(current)
            ?: return@withContext Result.failure(IllegalArgumentException("规则集 ID 无效"))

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
            policyStore.update { st ->
                st.copy(
                    customRuleSets = st.customRuleSets.map {
                        if (it.id == ruleSetId) it.copy(lastError = err.message ?: "拉取失败") else it
                    },
                )
            }
            return@withContext Result.failure(err)
        }

        if (downloaded.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("规则集内容为空"))
        }

        val entryCount = if (current.format == "srs") {
            -1
        } else {
            val text = downloaded.toString(Charsets.UTF_8)
            val converted = runCatching {
                RuleSetConverter.convertRules(current.behavior.ifBlank { "classical" }, current.format, text)
            }.getOrElse { err ->
                return@withContext Result.failure(IllegalArgumentException("规则集解析失败：${err.message}"))
            }
            text.lineSequence().count { line ->
                val t = line.trim()
                t.isNotEmpty() && !t.startsWith("#") && !t.startsWith("payload:")
            }.coerceAtLeast(if (converted.json.isNotEmpty()) 1 else 0)
        }

        val sha = Hashing.sha256Hex(downloaded)
        val now = System.currentTimeMillis()
        runCatching { writeBytesAtomic(file, downloaded) }
            .getOrElse { return@withContext Result.failure(it) }

        val updated = current.copy(
            updatedAtMs = now,
            entryCount = entryCount,
            sizeBytes = downloaded.size.toLong(),
            cachePath = file.name,
            sha256 = sha,
            lastError = null,
        )
        policyStore.update { st ->
            st.copy(customRuleSets = st.customRuleSets.map { if (it.id == ruleSetId) updated else it })
        }
        Result.success(updated)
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
            if (!rs.sha256.isNullOrBlank() && !Hashing.sha256Hex(bytes).equals(rs.sha256, ignoreCase = true)) {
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
