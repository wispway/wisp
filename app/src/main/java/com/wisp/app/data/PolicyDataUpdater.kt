package com.wisp.app.data

import com.wisp.core.model.WispJson
import com.wisp.core.policy.BundledPolicyData
import com.wisp.core.util.Hashing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

const val WISP_POLICY_DATA_MANIFEST_URL =
    "https://raw.githubusercontent.com/$WISP_GITHUB_REPO/main/core/src/main/resources/com/wisp/core/policy/manifest.json"

@Serializable
data class PolicyDataManifestFile(
    val name: String = "",
    val url: String = "",
    val sha256: String = "",
    val minEntries: Int = 100,
)

@Serializable
data class PolicyDataManifest(
    val version: String = "",
    val files: List<PolicyDataManifestFile> = emptyList(),
)

@Serializable
private data class InstalledPolicyMeta(
    val version: String = "",
    val updatedAtMs: Long = 0L,
    val hashes: Map<String, String> = emptyMap(),
)

data class PolicyDataUiState(
    val version: String = BundledPolicyData.data.version,
    val isOverridden: Boolean = BundledPolicyData.isOverridden,
    val updatedAtMs: Long = 0L,
    val checking: Boolean = false,
    val domesticDomainsCount: Int = BundledPolicyData.data.domesticDomains.size,
    val domesticIpsCount: Int = BundledPolicyData.data.domesticIps.size,
    val adDomainsCount: Int = BundledPolicyData.data.adDomains.size,
    val statusMessage: String? = null,
    val isError: Boolean = false,
)

sealed interface PolicyDataUpdateResult {
    data class Updated(val version: String) : PolicyDataUpdateResult
    data class UpToDate(val version: String) : PolicyDataUpdateResult
    data class Error(val message: String) : PolicyDataUpdateResult
}

/**
 * Verified online hot-updater for built-in routing & ad-block datasets (v1.8.0):
 * - Fetches a SHA-256-pinned manifest (GitHub raw by default; pluggable for future cloud server).
 * - Routes downloads through the active proxy node over loopback SOCKS5 when VPN is connected,
 *   with automatic direct fallback.
 * - Verifies exact SHA-256 hash and minimum parsed entry count for every dataset before atomic commit.
 * - Any verification or disk error safely falls back to the APK-bundled snapshot.
 */
class PolicyDataUpdater(
    filesDir: File,
    private val manifestUrls: List<String> = listOf(WISP_POLICY_DATA_MANIFEST_URL),
    private val probeTransport: ProbeTransport? = null,
    private val activeProxyNodeId: () -> String? = { null },
    private val onDataApplied: suspend () -> Unit = {},
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val dir = File(filesDir, "policy_data")
    private val metaFile = File(dir, "meta.json")
    private val mutex = Mutex()
    private val directClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val _state = MutableStateFlow(snapshotState())
    val state: StateFlow<PolicyDataUiState> = _state.asStateFlow()

    suspend fun initialize() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val loaded = loadVerifiedFromDiskLocked()
            if (!loaded) {
                BundledPolicyData.clearOverride()
            }
            _state.value = snapshotState(updatedAtMs = if (loaded) readMetaLocked()?.updatedAtMs ?: 0L else 0L)
        }
    }

    suspend fun checkAndUpdate(): PolicyDataUpdateResult = withContext(Dispatchers.IO) {
        if (manifestUrls.isEmpty()) {
            val msg = "未配置规则数据更新源"
            _state.value = _state.value.copy(checking = false, statusMessage = msg, isError = true)
            return@withContext PolicyDataUpdateResult.Error(msg)
        }
        mutex.withLock {
            _state.value = _state.value.copy(checking = true, statusMessage = null, isError = false)
            var lastErr = "无法获取最新规则数据，请检查网络或代理"
            for (manifestUrl in manifestUrls) {
                val manifestText = fetchText(manifestUrl)
                if (manifestText == null) continue
                val manifest = parseManifest(manifestText)
                if (manifest == null) {
                    lastErr = "规则数据清单格式无效"
                    continue
                }
                val currentVer = BundledPolicyData.data.version
                if (!isNewerDatasetVersion(manifest.version, currentVer)) {
                    _state.value = snapshotState(
                        updatedAtMs = readMetaLocked()?.updatedAtMs ?: 0L,
                        statusMessage = "已是最新版本",
                        isError = false,
                    )
                    return@withContext PolicyDataUpdateResult.UpToDate(currentVer)
                }

                val requiredNames = listOf(FILE_DOMESTIC_DOMAINS, FILE_DOMESTIC_IPS, FILE_AD_DOMAINS)
                val entriesByName = manifest.files.associateBy { it.name }
                if (requiredNames.any { it !in entriesByName }) {
                    lastErr = "规则数据清单不完整"
                    continue
                }

                val downloaded = LinkedHashMap<String, ByteArray>()
                val hashes = LinkedHashMap<String, String>()
                var failedMsg: String? = null
                for (name in requiredNames) {
                    val spec = entriesByName[name]!!
                    val bytes = fetchBytes(spec.url)
                    if (bytes == null) {
                        failedMsg = "下载规则数据失败，已保留当前版本"
                        break
                    }
                    val actualSha = Hashing.sha256Hex(bytes)
                    if (!actualSha.equals(spec.sha256, ignoreCase = true)) {
                        failedMsg = "规则数据校验未通过，已自动放弃"
                        break
                    }
                    downloaded[name] = bytes
                    hashes[name] = actualSha
                }
                if (failedMsg != null) {
                    lastErr = failedMsg
                    continue
                }

                val domText = downloaded[FILE_DOMESTIC_DOMAINS]!!.toString(Charsets.UTF_8)
                val ipsText = downloaded[FILE_DOMESTIC_IPS]!!.toString(Charsets.UTF_8)
                val adText = downloaded[FILE_AD_DOMAINS]!!.toString(Charsets.UTF_8)
                val domMin = entriesByName[FILE_DOMESTIC_DOMAINS]!!.minEntries.coerceAtLeast(1)
                val ipsMin = entriesByName[FILE_DOMESTIC_IPS]!!.minEntries.coerceAtLeast(1)
                val adMin = entriesByName[FILE_AD_DOMAINS]!!.minEntries.coerceAtLeast(1)

                val applied = BundledPolicyData.installOverride(
                    version = manifest.version,
                    domesticDomainsText = domText,
                    domesticIpsText = ipsText,
                    adDomainsText = adText,
                    minDomesticDomains = domMin,
                    minDomesticIps = ipsMin,
                    minAdDomains = adMin,
                )
                if (applied == null) {
                    lastErr = "规则数据内容异常，已保留当前版本"
                    continue
                }

                val now = clock()
                val persisted = persistOverrideLocked(manifest.version, now, downloaded, hashes)
                if (!persisted) {
                    // Reload previous verified state or bundled baseline so memory matches disk.
                    if (!loadVerifiedFromDiskLocked()) BundledPolicyData.clearOverride()
                    lastErr = "规则数据写入本机失败"
                    continue
                }
                _state.value = snapshotState(
                    updatedAtMs = now,
                    statusMessage = "已更新至 ${manifest.version}",
                    isError = false,
                )
                runCatching { onDataApplied() }
                return@withContext PolicyDataUpdateResult.Updated(manifest.version)
            }
            _state.value = snapshotState(
                updatedAtMs = readMetaLocked()?.updatedAtMs ?: 0L,
                statusMessage = lastErr,
                isError = true,
            )
            PolicyDataUpdateResult.Error(lastErr)
        }
    }

    suspend fun resetToBundled(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                listOf(FILE_DOMESTIC_DOMAINS, FILE_DOMESTIC_IPS, FILE_AD_DOMAINS, "meta.json").forEach {
                    File(dir, it).delete()
                }
            }
            BundledPolicyData.clearOverride()
            _state.value = snapshotState(statusMessage = "已恢复随包版本", isError = false)
            runCatching { onDataApplied() }
            true
        }
    }

    private fun readMetaLocked(): InstalledPolicyMeta? = runCatching {
        if (!metaFile.isFile) return null
        WispJson.json.decodeFromString(InstalledPolicyMeta.serializer(), metaFile.readText(Charsets.UTF_8))
    }.getOrNull()

    private fun loadVerifiedFromDiskLocked(): Boolean {
        val meta = readMetaLocked() ?: return false
        if (meta.version.isBlank()) return false
        fun readVerified(name: String): String? {
            val expected = meta.hashes[name]?.takeIf { sha256Regex.matches(it) } ?: return null
            val f = File(dir, name)
            if (!f.isFile) return null
            val bytes = runCatching { f.readBytes() }.getOrNull() ?: return null
            if (!Hashing.sha256Hex(bytes).equals(expected, ignoreCase = true)) return null
            return bytes.toString(Charsets.UTF_8)
        }
        val dom = readVerified(FILE_DOMESTIC_DOMAINS) ?: return false
        val ips = readVerified(FILE_DOMESTIC_IPS) ?: return false
        val ads = readVerified(FILE_AD_DOMAINS) ?: return false
        return BundledPolicyData.installOverride(
            version = meta.version,
            domesticDomainsText = dom,
            domesticIpsText = ips,
            adDomainsText = ads,
            minDomesticDomains = 1,
            minDomesticIps = 1,
            minAdDomains = 1,
        ) != null
    }

    private fun persistOverrideLocked(
        version: String,
        updatedAtMs: Long,
        files: Map<String, ByteArray>,
        hashes: Map<String, String>,
    ): Boolean = runCatching {
        dir.mkdirs()
        files.forEach { (name, bytes) ->
            val target = File(dir, name)
            val tmp = File(dir, "$name.tmp")
            tmp.writeBytes(bytes)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
            }
        }
        val meta = InstalledPolicyMeta(version = version, updatedAtMs = updatedAtMs, hashes = hashes)
        writeTextAtomic(metaFile, WispJson.json.encodeToString(InstalledPolicyMeta.serializer(), meta))
    }.isSuccess

    private fun snapshotState(
        updatedAtMs: Long = 0L,
        statusMessage: String? = null,
        isError: Boolean = false,
    ): PolicyDataUiState {
        val d = BundledPolicyData.data
        return PolicyDataUiState(
            version = d.version,
            isOverridden = BundledPolicyData.isOverridden,
            updatedAtMs = updatedAtMs,
            checking = false,
            domesticDomainsCount = d.domesticDomains.size,
            domesticIpsCount = d.domesticIps.size,
            adDomainsCount = d.adDomains.size,
            statusMessage = statusMessage,
            isError = isError,
        )
    }

    private suspend fun fetchText(url: String): String? = fetchBytes(url)?.toString(Charsets.UTF_8)

    private suspend fun fetchBytes(url: String): ByteArray? {
        val isLoopback = url.startsWith("http://127.0.0.1") || url.startsWith("http://localhost")
        val hasProxy = !isLoopback && probeTransport != null && !activeProxyNodeId().isNullOrBlank()
        val first = fetchBytesOnce(url, allowProxy = hasProxy)
        if (first != null) return first
        if (hasProxy) return fetchBytesOnce(url, allowProxy = false)
        return null
    }

    private suspend fun fetchBytesOnce(url: String, allowProxy: Boolean): ByteArray? {
        return try {
            val nodeId = if (allowProxy) activeProxyNodeId()?.takeIf { it.isNotBlank() } else null
            val transport = probeTransport
            if (transport != null && nodeId != null) {
                transport.withNode(nodeId) { endpoint ->
                    val pool = ConnectionPool(2, 10, TimeUnit.SECONDS)
                    val proxied = directClient.newBuilder()
                        .connectionPool(pool)
                        .socketFactory(Socks5TunnelSocketFactory(endpoint))
                        .dns(ProxyRemoteDns)
                        .build()
                    try {
                        downloadBytes(proxied, url)
                    } finally {
                        pool.evictAll()
                    }
                }
            } else {
                downloadBytes(directClient, url)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    private fun downloadBytes(client: OkHttpClient, url: String): ByteArray? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Wisp-Android")
            .build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val bytes = resp.body?.bytes() ?: return null
            if (bytes.size > MAX_DATASET_BYTES) return null
            bytes
        }
    }

    companion object {
        const val FILE_DOMESTIC_DOMAINS = "domestic_domains.txt"
        const val FILE_DOMESTIC_IPS = "domestic_ips.txt"
        const val FILE_AD_DOMAINS = "ad_domains.txt"
        private const val MAX_DATASET_BYTES = 16 * 1024 * 1024
        private val sha256Regex = Regex("""^[0-9a-fA-F]{64}$""")

        fun parseManifest(rawJson: String): PolicyDataManifest? {
            val parsed = runCatching {
                WispJson.json.decodeFromString(PolicyDataManifest.serializer(), rawJson)
            }.getOrNull() ?: return null
            if (parsed.version.isBlank() || parsed.files.isEmpty()) return null
            val validFiles = parsed.files.all { f ->
                f.name.isNotBlank() &&
                    (f.url.startsWith("https://") || f.url.startsWith("http://127.0.0.1") || f.url.startsWith("http://localhost")) &&
                    sha256Regex.matches(f.sha256)
            }
            return if (validFiles) parsed else null
        }

        /** Compares date-based or dotted versions (e.g. "2027-01-15" > "2026-12-24", "2027.01" > "2026.12"). */
        fun isNewerDatasetVersion(candidate: String, current: String): Boolean {
            val a = candidate.trim().split('-', '.', '_').mapNotNull { it.toIntOrNull() }
            val b = current.trim().split('-', '.', '_').mapNotNull { it.toIntOrNull() }
            if (a.isEmpty() || b.isEmpty()) return candidate.trim() != current.trim()
            val len = maxOf(a.size, b.size)
            for (i in 0 until len) {
                val av = a.getOrElse(i) { 0 }
                val bv = b.getOrElse(i) { 0 }
                if (av != bv) return av > bv
            }
            return false
        }
    }
}
