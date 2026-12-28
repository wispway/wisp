package com.wisp.desktop.runtime

import com.wisp.core.model.WispJson
import com.wisp.core.policy.BundledPolicyData
import com.wisp.core.policy.BundledServiceCatalog
import com.wisp.core.util.Hashing
import com.wisp.core.policy.PolicyUpdates
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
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
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

const val DESKTOP_POLICY_DATA_MANIFEST_URL =
    "https://raw.githubusercontent.com/wispway/wisp/main/core/src/main/resources/com/wisp/core/policy/manifest.json"

@Serializable
data class DesktopPolicyManifestFile(
    val name: String = "",
    val url: String = "",
    val sha256: String = "",
    val minEntries: Int = 100,
)

@Serializable
data class DesktopPolicyManifest(
    val version: String = "",
    val files: List<DesktopPolicyManifestFile> = emptyList(),
)

@Serializable
private data class DesktopInstalledPolicyMeta(
    val version: String = "",
    val updatedAtMs: Long = 0L,
    val hashes: Map<String, String> = emptyMap(),
    val generation: String = "",
    val minServices: Int = 5,
)

data class DesktopPolicyDataState(
    val version: String = BundledPolicyData.data.version,
    val isOverridden: Boolean = BundledPolicyData.isOverridden,
    val checking: Boolean = false,
    val domesticDomainsCount: Int = BundledPolicyData.data.domesticDomains.size,
    val adDomainsCount: Int = BundledPolicyData.data.adDomains.size,
    val statusMessage: String? = null,
    val isError: Boolean = false,
)

sealed interface DesktopPolicyUpdateResult {
    data class Updated(val version: String) : DesktopPolicyUpdateResult
    data class UpToDate(val version: String) : DesktopPolicyUpdateResult
    data class Error(val message: String) : DesktopPolicyUpdateResult
}

/**
 * Verified online hot-updater for Desktop built-in routing & ad-block policy datasets.
 * Checks self-hosted `/v1/policy-data/latest` first, falling back to the official GitHub manifest.
 */
class DesktopPolicyDataUpdater(
    rootDir: File,
    private val manifestUrls: List<String> = listOf(DESKTOP_POLICY_DATA_MANIFEST_URL),
    private val cloudManifestResolver: (suspend () -> Pair<String, String>?)? = null,
    private val onDataApplied: suspend () -> Unit = {},
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val localMixedPortProvider: () -> Int? = { null },
    private val systemProxyProvider: () -> SystemProxySnapshot? = DesktopUpdateChecker::readWindowsSystemProxy,
) {
    private val dir = File(rootDir, "policy_data")
    private val metaFile = File(dir, "meta.json")
    private val mutex = Mutex()
    private var activationPending = false

    private suspend fun activate(message: String): Boolean = withContext(NonCancellable) {
        activationPending = runCatching { onDataApplied() }.isFailure
        _state.value = snapshot(if (activationPending) ACTIVATION_FAILED else message, activationPending)
        !activationPending
    }

    private val _state = MutableStateFlow(snapshot())
    val state: StateFlow<DesktopPolicyDataState> = _state.asStateFlow()

    suspend fun initialize() = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!loadVerifiedFromDiskLocked()) {
                BundledPolicyData.clearOverride()
                BundledServiceCatalog.clearOverride()
            }
            _state.value = snapshot()
        }
    }

    suspend fun checkAndUpdate(): DesktopPolicyUpdateResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            _state.value = _state.value.copy(checking = true, statusMessage = null, isError = false)
            try {
                updateLocked()
            } finally {
                if (_state.value.checking) _state.value = _state.value.copy(checking = false)
            }
        }
    }

    suspend fun resetToBundled(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (metaFile.exists() && !metaFile.delete()) return@withLock false
            PolicyUpdates.prune(dir)
            listOf(FILE_DOMESTIC_DOMAINS, FILE_DOMESTIC_IPS, FILE_AD_DOMAINS, FILE_SERVICES).forEach { File(dir, it).delete() }
            BundledPolicyData.clearOverride()
            BundledServiceCatalog.clearOverride()
            activate("已恢复随包版本")
        }
    }

    private suspend fun updateLocked(): DesktopPolicyUpdateResult {
        val cloud = runCatching { cloudManifestResolver?.invoke() }.getOrNull()
        currentCoroutineContext().ensureActive()
        val sources = PolicyUpdates.sources(cloud, manifestUrls)
        var lastErr = "无法获取最新策略规则库"
        for ((url, expectedSha) in sources) {
            val raw = fetchBytes(url) ?: continue
            if (expectedSha != null && !Hashing.sha256Hex(raw).equals(expectedSha, ignoreCase = true)) {
                lastErr = "规则库清单校验未通过"
                continue
            }
            val manifest = parseManifest(raw.toString(Charsets.UTF_8))
            if (manifest == null) {
                lastErr = "规则库清单格式无效"
                continue
            }
            val currentVer = BundledPolicyData.data.version
            if (!isNewerVersion(manifest.version, currentVer)) {
                if (activationPending && !activate("已应用当前版本")) return DesktopPolicyUpdateResult.Error(ACTIVATION_FAILED)
                _state.value = snapshot(statusMessage = "已是最新版本")
                return DesktopPolicyUpdateResult.UpToDate(currentVer)
            }
            val required = listOf(FILE_DOMESTIC_DOMAINS, FILE_DOMESTIC_IPS, FILE_AD_DOMAINS)
            val byName = manifest.files.associateBy { it.name }
            if (required.any { it !in byName }) {
                lastErr = "规则库清单不完整"
                continue
            }
            val names = buildList {
                addAll(required)
                if (FILE_SERVICES in byName) add(FILE_SERVICES)
            }
            val downloaded = LinkedHashMap<String, ByteArray>()
            val hashes = LinkedHashMap<String, String>()
            var err: String? = null
            for (name in names) {
                val spec = byName[name]!!
                val data = fetchBytes(spec.url)
                if (data == null) {
                    err = "下载规则库失败"
                    break
                }
                val sha = Hashing.sha256Hex(data)
                if (!sha.equals(spec.sha256, ignoreCase = true)) {
                    err = "规则库文件校验失败"
                    break
                }
                downloaded[name] = data
                hashes[name] = sha
            }
            if (err != null) {
                lastErr = err
                continue
            }
            val domText = downloaded[FILE_DOMESTIC_DOMAINS]!!.toString(Charsets.UTF_8)
            val ipsText = downloaded[FILE_DOMESTIC_IPS]!!.toString(Charsets.UTF_8)
            val adText = downloaded[FILE_AD_DOMAINS]!!.toString(Charsets.UTF_8)
            val svcText = downloaded[FILE_SERVICES]?.toString(Charsets.UTF_8)
            val minServices = byName[FILE_SERVICES]?.minEntries?.coerceAtLeast(1) ?: 5
            if (svcText != null && (BundledServiceCatalog.parseJson(svcText)?.services?.size ?: 0) < minServices) {
                lastErr = "服务目录内容异常"
                continue
            }
            currentCoroutineContext().ensureActive()
            val now = clock()
            var saveFailed = false
            val applied = BundledPolicyData.installOverride(
                version = manifest.version,
                domesticDomainsText = domText,
                domesticIpsText = ipsText,
                adDomainsText = adText,
                minDomesticDomains = byName[FILE_DOMESTIC_DOMAINS]!!.minEntries.coerceAtLeast(1),
                minDomesticIps = byName[FILE_DOMESTIC_IPS]!!.minEntries.coerceAtLeast(1),
                minAdDomains = byName[FILE_AD_DOMAINS]!!.minEntries.coerceAtLeast(1),
                beforePublish = {
                    saveFailed = !PolicyUpdates.save(dir, downloaded) { generation ->
                        val meta = DesktopInstalledPolicyMeta(manifest.version, now, hashes, generation, minServices)
                        WispJson.json.encodeToString(DesktopInstalledPolicyMeta.serializer(), meta)
                    }
                    !saveFailed
                },
            )
            if (applied == null) {
                lastErr = if (saveFailed) "规则数据写入本机失败" else "规则数据内容异常，已保留当前版本"
                continue
            }
            if (svcText == null) BundledServiceCatalog.clearOverride()
            else BundledServiceCatalog.installOverride(svcText, minServices)
            if (!activate("已更新至 ${manifest.version}")) return DesktopPolicyUpdateResult.Error(ACTIVATION_FAILED)
            return DesktopPolicyUpdateResult.Updated(manifest.version)
        }
        _state.value = snapshot(statusMessage = lastErr, isError = true)
        return DesktopPolicyUpdateResult.Error(lastErr)
    }

    private fun loadVerifiedFromDiskLocked(): Boolean {
        val meta = runCatching {
            if (!metaFile.isFile) return false
            WispJson.json.decodeFromString(DesktopInstalledPolicyMeta.serializer(), metaFile.readText(Charsets.UTF_8))
        }.getOrNull() ?: return false
        if (!PolicyUpdates.newer(meta.version, BundledPolicyData.VERSION)) return false
        val bundle = PolicyUpdates.directory(dir, meta.generation) ?: return false
        fun readFile(name: String): String? {
            val expected = meta.hashes[name]?.takeIf { sha256Regex.matches(it) } ?: return null
            val f = File(bundle, name)
            if (!f.isFile || f.length() > MAX_DATASET_BYTES) return null
            val bytes = runCatching { f.readBytes() }.getOrNull() ?: return null
            if (!Hashing.sha256Hex(bytes).equals(expected, ignoreCase = true)) return null
            return bytes.toString(Charsets.UTF_8)
        }
        val dom = readFile(FILE_DOMESTIC_DOMAINS) ?: return false
        val ips = readFile(FILE_DOMESTIC_IPS) ?: return false
        val ads = readFile(FILE_AD_DOMAINS) ?: return false
        val svc = if (FILE_SERVICES in meta.hashes) readFile(FILE_SERVICES) ?: return false else null
        if (svc != null && (BundledServiceCatalog.parseJson(svc)?.services?.size ?: 0) < meta.minServices.coerceAtLeast(1)) return false
        val ok = BundledPolicyData.installOverride(meta.version, dom, ips, ads, 1, 1, 1) != null
        if (ok) {
            if (svc == null) BundledServiceCatalog.clearOverride()
            else BundledServiceCatalog.installOverride(svc, meta.minServices.coerceAtLeast(1))
        }
        return ok
    }

    private suspend fun fetchBytes(url: String): ByteArray? {
        currentCoroutineContext().ensureActive()
        if (!isAllowedUrl(url)) return null
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Wisp-Desktop/${DesktopUpdateChecker.CURRENT_VERSION}")
                .get()
                .build()
            val http = DesktopUpdateHttp(httpClient, localMixedPortProvider(), systemProxyProvider)
            http.execute(req, allowRedirects = false) { resp ->
                if (!resp.isSuccessful) return@execute ByteArray(0)
                val body = resp.body ?: return@execute ByteArray(0)
                if (body.contentLength() > MAX_DATASET_BYTES) return@execute ByteArray(0)
                readUpdateNetwork {
                    body.byteStream().readNBytes(MAX_DATASET_BYTES + 1)
                }.takeIf { it.size in 1..MAX_DATASET_BYTES } ?: ByteArray(0)
            }
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    private fun snapshot(statusMessage: String? = null, isError: Boolean = false): DesktopPolicyDataState {
        val d = BundledPolicyData.data
        return DesktopPolicyDataState(
            version = d.version,
            isOverridden = BundledPolicyData.isOverridden,
            checking = false,
            domesticDomainsCount = d.domesticDomains.size,
            adDomainsCount = d.adDomains.size,
            statusMessage = statusMessage,
            isError = isError,
        )
    }

    companion object {
        const val FILE_DOMESTIC_DOMAINS = "domestic_domains.txt"
        const val FILE_DOMESTIC_IPS = "domestic_ips.txt"
        const val FILE_AD_DOMAINS = "ad_domains.txt"
        const val FILE_SERVICES = "services.json"
        private const val ACTIVATION_FAILED = "规则数据已保存，当前连接未应用，请重新检查或重连"
        private const val MAX_DATASET_BYTES = 16 * 1024 * 1024
        private val sha256Regex = Regex("""^[0-9a-fA-F]{64}$""")

        fun isAllowedUrl(url: String): Boolean =
            PolicyUpdates.allowedUrl(url)

        fun parseManifest(raw: String): DesktopPolicyManifest? {
            val m = runCatching { WispJson.json.decodeFromString(DesktopPolicyManifest.serializer(), raw) }.getOrNull()
                ?: return null
            if (!PolicyUpdates.validVersion(m.version) || m.files.isEmpty() ||
                m.files.distinctBy { it.name }.size != m.files.size) return null
            return if (m.files.all { it.name.isNotBlank() && isAllowedUrl(it.url) && sha256Regex.matches(it.sha256) }) m else null
        }

        fun isNewerVersion(candidate: String, current: String): Boolean =
            PolicyUpdates.newer(candidate, current)
    }
}
