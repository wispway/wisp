package com.wisp.app.data

import com.wisp.core.model.WispJson
import com.wisp.core.policy.BundledPolicyData
import com.wisp.core.policy.BundledServiceCatalog
import com.wisp.core.util.Hashing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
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
    val minServices: Int = 5,
)

data class PolicyDataUiState(
    val version: String = BundledPolicyData.data.version,
    val isOverridden: Boolean = BundledPolicyData.isOverridden,
    val updatedAtMs: Long = 0L,
    val checking: Boolean = false,
    val domesticDomainsCount: Int = BundledPolicyData.data.domesticDomains.size,
    val domesticIpsCount: Int = BundledPolicyData.data.domesticIps.size,
    val adDomainsCount: Int = BundledPolicyData.data.adDomains.size,
    val servicesCount: Int = BundledServiceCatalog.data.services.size,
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
 * - Fetches a manifest with per-dataset SHA-256 checksums (GitHub raw by default; pluggable for future cloud server).
 * - Routes downloads through the active proxy node over loopback SOCKS5 when VPN is connected,
 *   with automatic direct fallback.
 * - Verifies exact SHA-256 hash and minimum parsed entry count for every dataset before atomic commit.
 * - Any verification or disk error safely falls back to the APK-bundled snapshot.
 */
class PolicyDataUpdater(
    filesDir: File,
    private val manifestUrls: List<String> = listOf(WISP_POLICY_DATA_MANIFEST_URL),
    private val cloudManifestResolver: (suspend () -> Pair<String, String>?)? = null,
    probeTransport: ProbeTransport? = null,
    activeProxyNodeId: () -> String? = { null },
    private val onDataApplied: suspend () -> Boolean = { true },
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val dir = File(filesDir, "policy_data")
    private val metaFile = File(dir, "meta.json")
    private val mutex = Mutex()
    private val http = WispHttp(probeTransport, activeProxyNodeId)
    private var activationPending = false
    private val directClient = OkHttpClient.Builder()
        .followSslRedirects(false)
        .callTimeout(45, TimeUnit.SECONDS)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val _state = MutableStateFlow(snapshotState())
    val state: StateFlow<PolicyDataUiState> = _state.asStateFlow()

    suspend fun initialize() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val loaded = loadVerifiedFromDiskLocked()
            if (!loaded) clearOverrides()
            _state.value = snapshotState(updatedAtMs = if (loaded) readMetaLocked()?.updatedAtMs ?: 0L else 0L)
        }
    }

    suspend fun checkAndUpdate(allowed: () -> Boolean = { true }): PolicyDataUpdateResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                updateLocked(allowed)
            } finally {
                if (_state.value.checking) _state.value = _state.value.copy(checking = false)
            }
        }
    }

    private suspend fun updateLocked(allowed: () -> Boolean): PolicyDataUpdateResult {
        val cloudCandidate = runCatching { cloudManifestResolver?.invoke() }.getOrNull()
        val sources = buildList<Pair<String, String?>> {
            if (cloudCandidate != null && cloudCandidate.first.startsWith("https://")) {
                add(cloudCandidate.first to cloudCandidate.second.takeIf { sha256Regex.matches(it) })
            }
            manifestUrls.forEach { add(it to null) }
        }
        if (sources.isEmpty()) {
            val msg = "未配置规则数据更新源"
            _state.value = _state.value.copy(checking = false, statusMessage = msg, isError = true)
            return PolicyDataUpdateResult.Error(msg)
        }
        _state.value = _state.value.copy(checking = true, statusMessage = null, isError = false)
        var lastErr = "无法获取最新规则数据，请检查网络或代理"
        for ((manifestUrl, expectedManifestSha) in sources) {
            val rawBytes = fetchBytes(manifestUrl, allowed) ?: continue
            if (expectedManifestSha != null && !Hashing.sha256Hex(rawBytes).equals(expectedManifestSha, ignoreCase = true)) {
                lastErr = "规则数据清单校验未通过"
                continue
            }
            val manifestText = rawBytes.toString(Charsets.UTF_8)
            val manifest = parseManifest(manifestText)
            if (manifest == null) {
                lastErr = "规则数据清单格式无效"
                continue
            }
            val currentVer = BundledPolicyData.data.version
            if (!isNewerDatasetVersion(manifest.version, currentVer)) {
                if (activationPending && !activate(readMetaLocked()?.updatedAtMs ?: 0L, "已应用当前版本")) {
                    return PolicyDataUpdateResult.Error(ACTIVATION_FAILED)
                }
                _state.value = snapshotState(
                    updatedAtMs = readMetaLocked()?.updatedAtMs ?: 0L,
                    statusMessage = "已是最新版本",
                    isError = false,
                )
                return PolicyDataUpdateResult.UpToDate(currentVer)
            }

            val requiredNames = listOf(FILE_DOMESTIC_DOMAINS, FILE_DOMESTIC_IPS, FILE_AD_DOMAINS)
            val entriesByName = manifest.files.associateBy { it.name }
            if (requiredNames.any { it !in entriesByName }) {
                lastErr = "规则数据清单不完整"
                continue
            }
            val namesToDownload = buildList {
                addAll(requiredNames)
                if (FILE_SERVICES in entriesByName) add(FILE_SERVICES)
            }

            val downloaded = LinkedHashMap<String, ByteArray>()
            val hashes = LinkedHashMap<String, String>()
            var failedMsg: String? = null
            for (name in namesToDownload) {
                val spec = entriesByName[name]!!
                val bytes = fetchBytes(spec.url, allowed)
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
            val minServices = entriesByName[FILE_SERVICES]?.minEntries?.coerceAtLeast(1) ?: 5
            val services = downloaded[FILE_SERVICES]?.toString(Charsets.UTF_8)
            if (services != null && !validCatalog(services, minServices)) {
                lastErr = "服务目录内容异常，已保留当前版本"
                continue
            }

            currentCoroutineContext().ensureActive()
            if (!allowed()) {
                lastErr = "网络已变化，已暂停更新"
                break
            }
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
            applyCatalog(services, minServices)

            val now = clock()
            val persisted = persistOverrideLocked(manifest.version, now, downloaded, hashes, minServices)
            if (!persisted) {
                // Reload previous verified state or bundled baseline so memory matches disk.
                if (!loadVerifiedFromDiskLocked()) clearOverrides()
                lastErr = "规则数据写入本机失败"
                continue
            }
            return if (activate(now, "已更新至 ${manifest.version}")) {
                PolicyDataUpdateResult.Updated(manifest.version)
            } else PolicyDataUpdateResult.Error(ACTIVATION_FAILED)
        }
        _state.value = snapshotState(
            updatedAtMs = readMetaLocked()?.updatedAtMs ?: 0L,
            statusMessage = lastErr,
            isError = true,
        )
        return PolicyDataUpdateResult.Error(lastErr)
    }

    // Once committed, finish the runtime handoff even if the sheet closes or the job stops.
    private suspend fun activate(updatedAtMs: Long, success: String): Boolean = withContext(NonCancellable) {
        activationPending = try {
            !onDataApplied()
        } catch (_: Exception) {
            true
        }
        _state.value = snapshotState(
            updatedAtMs = updatedAtMs,
            statusMessage = if (activationPending) ACTIVATION_FAILED else success,
            isError = activationPending,
        )
        !activationPending
    }

    suspend fun resetToBundled(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (metaFile.exists() && !metaFile.delete()) {
                _state.value = _state.value.copy(statusMessage = "无法移除本机规则数据", isError = true)
                return@withLock false
            }
            _state.value = _state.value.copy(checking = true)
            listOf(FILE_DOMESTIC_DOMAINS, FILE_DOMESTIC_IPS, FILE_AD_DOMAINS, FILE_SERVICES).forEach { File(dir, it).delete() }
            clearOverrides()
            activate(0L, "已恢复随包版本")
        }
    }

    private fun clearOverrides() {
        BundledPolicyData.clearOverride()
        BundledServiceCatalog.clearOverride()
    }

    private fun validCatalog(json: String, min: Int) =
        (BundledServiceCatalog.parseJson(json)?.services?.size ?: 0) >= min

    private fun applyCatalog(json: String?, min: Int) {
        // Three-file manifests deliberately use the bundled catalog, not a previous OTA's catalog.
        if (json == null) BundledServiceCatalog.clearOverride()
        else checkNotNull(BundledServiceCatalog.installOverride(json, min))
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
        val minServices = meta.minServices.coerceAtLeast(1)
        val svc = if (FILE_SERVICES in meta.hashes) {
            readVerified(FILE_SERVICES)?.takeIf { validCatalog(it, minServices) } ?: return false
        } else null
        val ok = BundledPolicyData.installOverride(
            version = meta.version,
            domesticDomainsText = dom,
            domesticIpsText = ips,
            adDomainsText = ads,
            minDomesticDomains = 1,
            minDomesticIps = 1,
            minAdDomains = 1,
        ) != null
        if (ok) applyCatalog(svc, minServices)
        return ok
    }

    private fun persistOverrideLocked(
        version: String,
        updatedAtMs: Long,
        files: Map<String, ByteArray>,
        hashes: Map<String, String>,
        minServices: Int,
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
        val meta = InstalledPolicyMeta(version = version, updatedAtMs = updatedAtMs, hashes = hashes, minServices = minServices)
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
            servicesCount = BundledServiceCatalog.data.services.size,
            statusMessage = statusMessage,
            isError = isError,
        )
    }

    private suspend fun fetchBytes(url: String, allowed: () -> Boolean): ByteArray? =
        http.fetchBounded(url, directClient, MAX_DATASET_BYTES, "Wisp-Android", allowed)

    companion object {
        const val FILE_DOMESTIC_DOMAINS = "domestic_domains.txt"
        const val FILE_DOMESTIC_IPS = "domestic_ips.txt"
        const val FILE_AD_DOMAINS = "ad_domains.txt"
        const val FILE_SERVICES = "services.json"
        private const val ACTIVATION_FAILED = "规则数据已保存，当前连接未应用，请重新检查或重连"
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
