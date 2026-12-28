package com.wisp.app.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.wisp.app.BuildConfig
import com.wisp.app.service.cloud.WispCloudConfig
import com.wisp.core.compile.LocalNetworkOptions
import com.wisp.core.policy.parseIpAddress
import com.wisp.app.service.update.AppInstallBus
import com.wisp.app.service.update.AppInstallReceiver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNames
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

const val WISP_GITHUB_REPO = "wispway/wisp"
const val WISP_GITHUB_LATEST_RELEASE_API = "https://api.github.com/repos/$WISP_GITHUB_REPO/releases/latest"

/** Keep GitHub primary; custom endpoints never implicitly fall back to the official cloud. */
data class UpdateEndpointConfig(
    val primaryUrl: String = WISP_GITHUB_LATEST_RELEASE_API,
    val fallbackUrl: String? = if (primaryUrl == WISP_GITHUB_LATEST_RELEASE_API) {
        "${WispCloudConfig.DEFAULT_OFFICIAL_BASE_URL}/v1/releases/latest?platform=android"
    } else null,
) {
    fun orderedUrls(): List<String> = listOfNotNull(primaryUrl, fallbackUrl).map { it.trim() }.filter {
        it.startsWith("https://") || (it.startsWith("http://") && WispHttp.isLoopbackUrl(it))
    }.distinct()
}

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@Serializable
data class ServerUpdatePackage(
    val abi: String = "",
    val name: String = "",
    @JsonNames("downloadUrl") val url: String = "",
    @JsonNames("sizeBytes") val size: Long = 0L,
    val sha256: String? = null,
    val checksumUrl: String? = null,
)

/**
 * Canonical self-hosted / admin-server update manifest schema (v1.7.0).
 * Recognized automatically alongside GitHub Releases JSON by [AppUpdateLogic.parseFeedResponse].
 */
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@Serializable
data class ServerUpdateManifest(
    @JsonNames("versionName") val version: String = "",
    val tag: String? = null,
    val title: String? = null,
    val notes: List<String> = emptyList(),
    @JsonNames("releaseNotes") val notesMarkdown: String? = null,
    val releaseUrl: String? = null,
    @JsonNames("createdAt") val publishedAt: String? = null,
    val minSupportedVersion: String? = null,
    val forceUpdate: Boolean = false,
    @JsonNames("assets") val packages: List<ServerUpdatePackage> = emptyList(),
    val platform: String? = null,
    val published: Boolean = true,
)

@Serializable
data class GitHubAsset(
    val name: String = "",
    @SerialName("browser_download_url") val downloadUrl: String = "",
    val size: Long = 0L,
    val digest: String? = null,
)

@Serializable
data class GitHubRelease(
    @SerialName("tag_name") val tagName: String = "",
    val name: String? = null,
    val body: String? = null,
    @SerialName("html_url") val htmlUrl: String = "",
    @SerialName("published_at") val publishedAt: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val assets: List<GitHubAsset> = emptyList(),
)

data class UpdateReleaseInfo(
    val tag: String,
    val versionName: String,
    val title: String,
    val notes: String,
    val htmlUrl: String,
    val publishedAt: String,
    val apkName: String?,
    val apkUrl: String?,
    val apkSizeBytes: Long,
    val checksumUrl: String?,
    val inlineSha256: String?,
    /** Minimum version allowed to stay without forced upgrade (server manifest or `<!-- wisp-min-version: x.y.z -->`). */
    val minSupportedVersion: String? = null,
    /** Server-side explicit force flag (also gated on matching package availability so users are never deadlocked). */
    val forceUpdateFlag: Boolean = false,
) {
    /**
     * Returns true only when this release requires mandatory upgrade for [currentVersion] AND
     * actually provides an installable APK for this device (never locks out a user with no valid package).
     */
    fun isForceRequiredFor(currentVersion: String): Boolean {
        if (apkUrl.isNullOrBlank()) return false
        if (forceUpdateFlag) return true
        val minVer = minSupportedVersion?.takeIf { it.isNotBlank() } ?: return false
        return AppUpdateLogic.isNewerVersion(minVer, currentVersion)
    }
}

/** Minimal interface for [AppUpdateCoordinator] so active/manual update flows are fully JVM-testable. */
interface AppUpdateClient {
    suspend fun checkLatest(currentVersion: String = BuildConfig.VERSION_NAME): UpdateCheckResult
}

sealed interface UpdateCheckResult {
    data class Available(val release: UpdateReleaseInfo) : UpdateCheckResult
    data class UpToDate(val currentVersion: String) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

sealed interface UpdateDownloadResult {
    data class Ready(val apkFile: File, val sha256: String) : UpdateDownloadResult
    data class Error(val message: String) : UpdateDownloadResult
}

/** Pure JVM version comparison, asset picking, and SHA-256 parsing for GitHub Releases cloud updates. */
object AppUpdateLogic {
    private val json = Json { ignoreUnknownKeys = true }
    private val sha256Regex = Regex("""\b([0-9a-fA-F]{64})\b""")

    private val labelledSha = Regex("""(?:APK\s+)?SHA-?256\s*[:：=]\s*[0-9a-f]{64}""", RegexOption.IGNORE_CASE)

    fun normalizeVersion(raw: String): String = raw.trim().removePrefix("v").removePrefix("V")

    /** Compares dotted numeric semver strings (e.g. "1.4.0" > "1.3.0", "1.10.0" > "1.9.5"). */
    fun isNewerVersion(candidate: String, current: String): Boolean {
        val a = parseVersionParts(candidate)
        val b = parseVersionParts(current)
        if (a.isEmpty() || b.isEmpty()) return false
        val len = maxOf(a.size, b.size)
        for (i in 0 until len) {
            val av = a.getOrElse(i) { 0 }
            val bv = b.getOrElse(i) { 0 }
            if (av != bv) return av > bv
        }
        return false
    }

    private fun parseVersionParts(raw: String): List<Int> {
        val core = normalizeVersion(raw).substringBefore('-').substringBefore('+')
        if (core.isBlank()) return emptyList()
        val parts = core.split('.')
        val out = mutableListOf<Int>()
        for (p in parts) {
            val v = p.toIntOrNull() ?: return emptyList()
            out += v
        }
        return out
    }

    private val abiTagRegexes = mapOf(
        "arm64-v8a" to Regex("""(^|[^a-z0-9])(arm64-v8a|arm64|aarch64)([^a-z0-9]|$)""", RegexOption.IGNORE_CASE),
        "armeabi-v7a" to Regex("""(^|[^a-z0-9])(armeabi-v7a|armv7|arm32)([^a-z0-9]|$)""", RegexOption.IGNORE_CASE),
        "armeabi" to Regex("""(^|[^a-z0-9])armeabi(?![-_]v7a)([^a-z0-9]|$)""", RegexOption.IGNORE_CASE),
        "x86_64" to Regex("""(^|[^a-z0-9])(x86[-_]64|amd64)([^a-z0-9]|$)""", RegexOption.IGNORE_CASE),
        "x86" to Regex("""(^|[^a-z0-9])(x86(?![-_]64)|i[3-6]86)([^a-z0-9]|$)""", RegexOption.IGNORE_CASE),
    )
    private val anyKnownAbi = Regex("""arm64|aarch64|armeabi|armv7|arm32|x86_64|amd64|x86|i[3-6]86|riscv|mips""", RegexOption.IGNORE_CASE)

    /** Picks the best matching release APK for the device's ordered [supportedAbis] (v1.6.0 multi-ABI support). */
    fun selectApkForAbis(assets: List<GitHubAsset>, supportedAbis: List<String> = listOf("arm64-v8a")): GitHubAsset? {
        val apks = assets.filter {
            it.name.endsWith(".apk", true) && it.downloadUrl.startsWith("https://") &&
                !it.name.contains("debug", true)
        }
        if (apks.isEmpty()) return null
        for (abi in supportedAbis) {
            val rx = abiTagRegexes[abi.trim().lowercase()] ?: continue
            apks.firstOrNull { rx.containsMatchIn(it.name) }?.let { return it }
        }
        val neutral = apks.filterNot { anyKnownAbi.containsMatchIn(it.name) }
        return neutral.firstOrNull { it.name.contains("universal", true) }
            ?: neutral.singleOrNull()
    }

    fun selectArm64Apk(assets: List<GitHubAsset>): GitHubAsset? =
        selectApkForAbis(assets, listOf("arm64-v8a"))

    private fun selectChecksumAsset(assets: List<GitHubAsset>, apk: GitHubAsset): GitHubAsset? {
        val name = apk.name.lowercase()
        val names = listOf(name, name.removeSuffix(".apk")).flatMap { listOf("$it.sha256", "$it.sha256.txt") } +
            listOf("sha256sums", "sha256sums.txt", "sha256.txt", "checksums.txt", "checksums.sha256")
        return names.firstNotNullOfOrNull { expected ->
            assets.firstOrNull { it.name.equals(expected, true) && it.downloadUrl.startsWith("https://") }
        }
    }

    /** Only use a filename-free hash if it's unambiguous and no other APK was named. */
    fun parseSha256(text: String, apkName: String?): String? {
        val exact = apkName?.takeIf { it.isNotBlank() }?.let {
            Regex("""(?<![\w.-])${Regex.escape(it)}(?![\w.-])""", RegexOption.IGNORE_CASE)
        }
        val named = mutableSetOf<String>()
        val unnamed = mutableSetOf<String>()
        var hasFile = false
        for (line in text.lineSequence()) {
            val digests = sha256Regex.findAll(line).map { it.value.lowercase() }.toList()
            if (digests.isEmpty()) continue
            if (line.contains(".apk", true)) {
                hasFile = true
                if (exact?.containsMatchIn(line) == true) named.addAll(digests)
            } else {
                // Release notes may also contain a signing certificate fingerprint or a source archive hash.
                val value = line.replace("`", "").replace("*", "").trim().removePrefix("- ").trim()
                if (sha256Regex.matches(value) || labelledSha.matches(value)) unnamed.addAll(digests)
            }
        }
        return (if (hasFile) named else unnamed).singleOrNull()
    }

    private val htmlCommentRegex = Regex("""<!--[\s\S]*?-->""")
    private val minVersionDirectiveRegex = Regex(
        """<!--\s*(?:wisp-min-version\s*:\s*|wisp-update\s*:\s*[^>]*min-version\s*=\s*)v?(\d+(?:\.\d+){1,3})\b[^>]*-->""",
        RegexOption.IGNORE_CASE,
    )
    private val forceFlagDirectiveRegex = Regex(
        """<!--\s*wisp-update\s*:\s*[^>]*force\s*=\s*true\b[^>]*-->""",
        RegexOption.IGNORE_CASE,
    )
    private val markdownLinkRegex = Regex("""\[([^\]]+)\]\([^)]+\)""")
    private val markdownEmphasisRegex = Regex("""(\*\*|__|`)""")
    private val technicalSectionHeading = Regex(
        """^#{1,6}\s*.*(安装|校验|下载|签名|证书|checksum|sha-?256|verify|verification).*$""",
        RegexOption.IGNORE_CASE,
    )
    private val anyHeadingRegex = Regex("""^#{1,6}\s+(.+)$""")
    private val bulletPrefixRegex = Regex("""^[-*•·]\s+""")

    /** Extracts invisible `<!-- wisp-min-version: x.y.z -->` directive from GitHub Release Markdown. */
    fun parseMinSupportedVersion(notes: String): String? =
        minVersionDirectiveRegex.find(notes)?.groupValues?.getOrNull(1)
            ?.let(::normalizeVersion)
            ?.takeIf { parseVersionParts(it).isNotEmpty() }

    /**
     * Converts raw GitHub Release Markdown into concise, human-readable bullet points
     * for the compact in-app update dialog — strips HTML comments, Markdown tokens,
     * technical install/hash sections, APK filenames, and 64-char SHA-256 digests.
     */
    fun formatDisplayNotes(raw: String, maxItems: Int = 8): List<String> {
        if (raw.isBlank() || maxItems <= 0) return emptyList()
        val stripped = htmlCommentRegex.replace(raw, "")
        val bullets = mutableListOf<String>()
        val prose = mutableListOf<String>()
        var inTechnicalSection = false

        for (rawLine in stripped.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("---") || line.startsWith("***")) continue
            if (technicalSectionHeading.matches(line)) {
                inTechnicalSection = true
                continue
            }
            if (anyHeadingRegex.matches(line)) {
                inTechnicalSection = false
                continue
            }
            if (inTechnicalSection) continue
            if (sha256Regex.containsMatchIn(line) || line.contains(".apk", ignoreCase = true)) continue

            val isBullet = bulletPrefixRegex.containsMatchIn(line)
            var clean = if (isBullet) bulletPrefixRegex.replaceFirst(line, "") else line
            clean = markdownLinkRegex.replace(clean, "$1")
            clean = markdownEmphasisRegex.replace(clean, "")
            clean = clean.replace(Regex("""\s+"""), " ").trim().trimEnd('。', '.')
            if (clean.isEmpty()) continue
            if (clean.length > 96) clean = clean.take(95).trimEnd('，', '、', '；', '：', ',', ';', ':') + "…"

            val target = if (isBullet) bullets else prose
            if (clean !in target) target += clean
        }
        val chosen = if (bullets.isNotEmpty()) bullets else prose
        return chosen.take(maxItems)
    }

    internal fun archiveError(
        expectedVersion: String, version: String?, versionCode: Long, installedCode: Long,
        signers: Set<String>, installedSigners: Set<String>,
    ): String? = when {
        signers.isEmpty() || installedSigners.isEmpty() -> "无法读取安装包签名，请重新下载"
        signers != installedSigners -> "安装包签名与当前版本不一致，无法直接覆盖更新"
        normalizeVersion(version.orEmpty()) != expectedVersion -> "安装包版本与发布版本不一致"
        versionCode <= installedCode -> "安装包构建号不高于当前版本"
        else -> null
    }

    /**
     * Unified parser supporting both future self-hosted [ServerUpdateManifest] JSON and
     * standard GitHub Releases JSON (`/releases/latest`) with identical verification contracts.
     */
    fun parseFeedResponse(
        rawJson: String,
        supportedAbis: List<String> = listOf("arm64-v8a"),
    ): UpdateReleaseInfo? = parseServerManifest(rawJson, supportedAbis) ?: parseRelease(rawJson, supportedAbis)

    fun parseServerManifest(
        rawJson: String,
        supportedAbis: List<String> = listOf("arm64-v8a"),
    ): UpdateReleaseInfo? {
        val m = runCatching { json.decodeFromString(ServerUpdateManifest.serializer(), rawJson) }.getOrNull() ?: return null
        if (!m.published || (m.platform != null && m.platform != "android")) return null
        val ver = normalizeVersion(m.version)
        if (ver.isBlank() || parseVersionParts(ver).isEmpty()) return null
        val validPackages = m.packages.filter {
            it.url.startsWith("https://") && (it.name.isBlank() || it.name.endsWith(".apk", true))
        }
        val selected = selectServerPackage(validPackages, supportedAbis)
        val sha = selected?.sha256?.trim()?.lowercase()?.takeIf { sha256Regex.matches(it) }
        if (selected?.sha256 != null && sha == null) return null
        if (m.platform == "android" && selected != null && (sha == null || selected.size < 0L)) return null
        val notes = when {
            m.notes.isNotEmpty() -> m.notes.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n") { "- $it" }
            else -> m.notesMarkdown.orEmpty().trim()
        }
        val tag = m.tag?.trim()?.takeIf { it.isNotEmpty() } ?: "v$ver"
        val minVer = m.minSupportedVersion?.let(::normalizeVersion)?.takeIf { parseVersionParts(it).isNotEmpty() }
        return UpdateReleaseInfo(
            tag = tag,
            versionName = ver,
            title = m.title?.trim()?.takeIf { it.isNotEmpty() } ?: "Wisp $tag",
            notes = notes,
            htmlUrl = m.releaseUrl?.takeIf { it.startsWith("https://") }
                ?: "https://github.com/$WISP_GITHUB_REPO/releases",
            publishedAt = m.publishedAt.orEmpty(),
            apkName = selected?.name?.takeIf { it.isNotBlank() } ?: selected?.url?.substringAfterLast('/'),
            apkUrl = selected?.url,
            apkSizeBytes = selected?.size ?: 0L,
            checksumUrl = selected?.checksumUrl?.takeIf { it.startsWith("https://") },
            inlineSha256 = sha,
            minSupportedVersion = minVer ?: parseMinSupportedVersion(notes),
            forceUpdateFlag = m.forceUpdate || forceFlagDirectiveRegex.containsMatchIn(notes),
        )
    }

    private fun selectServerPackage(
        packages: List<ServerUpdatePackage>,
        supportedAbis: List<String>,
    ): ServerUpdatePackage? {
        if (packages.isEmpty()) return null
        for (abi in supportedAbis) {
            val norm = abi.trim().lowercase()
            packages.firstOrNull { it.abi.trim().equals(norm, ignoreCase = true) }?.let { return it }
            val rx = abiTagRegexes[norm] ?: continue
            packages.firstOrNull { rx.containsMatchIn(it.name) || rx.containsMatchIn(it.url) }?.let { return it }
        }
        return packages.firstOrNull {
            it.abi.equals("universal", ignoreCase = true) ||
                (it.abi.isBlank() && !anyKnownAbi.containsMatchIn(it.name))
        }
    }

    fun parseRelease(
        rawJson: String,
        supportedAbis: List<String> = listOf("arm64-v8a"),
    ): UpdateReleaseInfo? {
        val rel = runCatching { json.decodeFromString(GitHubRelease.serializer(), rawJson) }.getOrNull() ?: return null
        if (rel.draft || rel.prerelease || rel.tagName.isBlank()) return null
        val apk = selectApkForAbis(rel.assets, supportedAbis)
        val checksum = apk?.let { selectChecksumAsset(rel.assets, it) }
        val ver = normalizeVersion(rel.tagName)
        if (parseVersionParts(ver).isEmpty()) return null
        val notes = rel.body.orEmpty().trim()
        val digest = apk?.digest?.takeIf { it.startsWith("sha256:", true) }?.substringAfter(':')
        if (digest != null && !sha256Regex.matches(digest)) return null
        val minSupported = parseMinSupportedVersion(notes)
        val forceFlag = forceFlagDirectiveRegex.containsMatchIn(notes)
        return UpdateReleaseInfo(
            tag = rel.tagName.trim(),
            versionName = ver,
            title = rel.name.orEmpty().trim().ifBlank { rel.tagName.trim() },
            notes = notes,
            htmlUrl = rel.htmlUrl.ifBlank { "https://github.com/$WISP_GITHUB_REPO/releases" },
            publishedAt = rel.publishedAt.orEmpty(),
            apkName = apk?.name,
            apkUrl = apk?.downloadUrl,
            apkSizeBytes = apk?.size ?: 0L,
            checksumUrl = checksum?.downloadUrl,
            inlineSha256 = digest?.lowercase() ?: parseSha256(notes, apk?.name),
            minSupportedVersion = minSupported,
            forceUpdateFlag = forceFlag,
        )
    }
}

/**
 * OkHttp [Dns] paired with [Socks5TunnelSocketFactory]: returns a synthetic [InetAddress]
 * carrying the exact original hostname without touching OS DNS, so the remote proxy node
 * resolves GitHub/CDN hostnames over SOCKS5 (`ATYP = 0x03`) without domestic DNS pollution.
 */
internal object ProxyRemoteDns : Dns {
    // RFC 2544 benchmark placeholder; never dialed directly because Socks5TunnelSocket connects to 127.0.0.1.
    private val placeholderIpv4 = byteArrayOf(198.toByte(), 18, 0, 1)

    override fun lookup(hostname: String): List<InetAddress> =
        listOf(InetAddress.getByAddress(hostname, placeholderIpv4))
}

/**
 * [SocketFactory] that tunnels OkHttp TCP/TLS connections through Wisp's authenticated
 * loopback SOCKS5 probe listener (`127.0.0.1:<port>`), bypassing Android's mandatory
 * `addDisallowedApplication(packageName)` VPN self-exclusion when Wisp is connected.
 */
internal class Socks5TunnelSocketFactory(
    private val endpoint: ProbeEndpoint,
) : SocketFactory() {
    override fun createSocket(): Socket = Socks5TunnelSocket(endpoint)

    override fun createSocket(host: String, port: Int): Socket =
        Socks5TunnelSocket(endpoint).apply { connect(InetSocketAddress.createUnresolved(host, port)) }

    override fun createSocket(host: String, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        createSocket(host, port)

    override fun createSocket(host: InetAddress, port: Int): Socket =
        Socks5TunnelSocket(endpoint).apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        createSocket(address, port)
}

private class Socks5TunnelSocket(
    private val probeEndpoint: ProbeEndpoint,
) : Socket() {
    override fun connect(endpoint: SocketAddress) = connect(endpoint, 15_000)

    override fun connect(endpoint: SocketAddress, timeout: Int) {
        val target = endpoint as? InetSocketAddress
            ?: throw IOException("不支持的代理目标地址")
        val targetHost = target.hostString.removeSurrounding("[", "]")
        val targetPort = target.port
        val connectTimeout = if (timeout > 0) timeout.coerceIn(1_000, 20_000) else 15_000

        super.connect(InetSocketAddress("127.0.0.1", probeEndpoint.port), connectTimeout)
        val prevTimeout = soTimeout
        try {
            soTimeout = connectTimeout
            handshakeSocks5(targetHost, targetPort)
            soTimeout = prevTimeout
        } catch (t: Throwable) {
            runCatching { close() }
            if (t is IOException) throw t
            throw IOException("代理通道握手失败：${t.message ?: t.javaClass.simpleName}", t)
        }
    }

    private fun handshakeSocks5(targetHost: String, targetPort: Int) {
        val out = getOutputStream()
        val input = getInputStream()
        val user = probeEndpoint.username.toByteArray(Charsets.UTF_8)
        val pass = probeEndpoint.password.toByteArray(Charsets.UTF_8)

        // Greeting: RFC 1928 username/password auth (method 0x02).
        out.write(byteArrayOf(5, 1, 2))
        out.flush()
        val greeting = readExact(input, 2)
        if (greeting[0] != 5.toByte() || greeting[1] != 2.toByte()) {
            throw IOException("本地代理端口未启用认证")
        }

        // RFC 1929 username/password subnegotiation.
        val auth = byteArrayOf(1, user.size.toByte()) + user + byteArrayOf(pass.size.toByte()) + pass
        out.write(auth)
        out.flush()
        val authReply = readExact(input, 2)
        if (authReply[0] != 1.toByte() || authReply[1] != 0.toByte()) {
            throw IOException("本地代理端口认证失败")
        }

        // CONNECT with ATYP=0x03 domain name (remote DNS) or literal IP.
        val ip = LocalNetworkOptions.address(targetHost)?.let(::parseIpAddress)
        val addressBytes = if (ip != null) {
            byteArrayOf(if (ip.size == 4) 1 else 4) + ip
        } else {
            val hostBytes = targetHost.toByteArray(Charsets.UTF_8)
            if (hostBytes.size > 255) throw IOException("目标主机名过长")
            byteArrayOf(3, hostBytes.size.toByte()) + hostBytes
        }
        val req = byteArrayOf(5, 1, 0) + addressBytes +
            byteArrayOf(((targetPort shr 8) and 0xFF).toByte(), (targetPort and 0xFF).toByte())
        out.write(req)
        out.flush()

        val head = readExact(input, 4)
        if (head[0] != 5.toByte()) throw IOException("本地代理响应无效")
        if (head[1] != 0.toByte()) throw IOException("代理节点连接失败（SOCKS ${head[1].toInt() and 0xFF}）")
        val skip = when (head[3].toInt() and 0xFF) {
            1 -> 4 + 2
            4 -> 16 + 2
            3 -> (readExact(input, 1)[0].toInt() and 0xFF) + 2
            else -> throw IOException("本地代理返回无效地址族")
        }
        readExact(input, skip)
    }

    private fun readExact(input: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val read = input.read(buf, off, n - off)
            if (read < 0) throw IOException("本地代理连接意外关闭")
            off += read
        }
        return buf
    }
}

/**
 * In-app GitHub Releases updater (v1.4.0, proxy-accelerated in v1.6.1):
 * - Because Android excludes Wisp itself from its VPN TUN (`addDisallowedApplication`),
 *   when the VPN is actively connected this updater routes GitHub API and CDN APK downloads
 *   through the active proxy node over Wisp's authenticated loopback SOCKS5 listener (with
 *   remote DNS), automatically falling back to direct if the active node cannot reach GitHub.
 * - Verifies exact size, SHA-256, packageId, versionName, versionCode, and release signing
 *   certificate before invoking Android's system package installer.
 */
class AppUpdater(
    private val context: Context,
    private val probeTransport: ProbeTransport? = null,
    private val activeProxyNodeId: () -> String? = { null },
    private val endpoints: UpdateEndpointConfig = UpdateEndpointConfig(),
) : AppUpdateClient {
    private companion object {
        const val MAX_FEED_BYTES = 2 * 1024 * 1024
        const val MAX_CHECKSUM_BYTES = 256 * 1024
        const val MAX_APK_BYTES = 256L * 1024 * 1024
    }

    private val directClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .followRedirects(true)
        .build()

    private suspend fun <T> withUpdateClient(
        connectTimeoutSec: Long,
        readTimeoutSec: Long,
        allowProxy: Boolean,
        block: suspend (client: OkHttpClient, viaProxy: Boolean) -> T,
    ): T {
        val nodeId = if (allowProxy) activeProxyNodeId()?.takeIf { it.isNotBlank() } else null
        val transport = probeTransport
        if (transport != null && nodeId != null) {
            return transport.withNode(nodeId) { endpoint ->
                val pool = ConnectionPool(2, 10, TimeUnit.SECONDS)
                val proxyClient = directClient.newBuilder()
                    .connectionPool(pool)
                    .socketFactory(Socks5TunnelSocketFactory(endpoint))
                    .dns(ProxyRemoteDns)
                    .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
                    .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .build()
                try {
                    block(proxyClient, true)
                } finally {
                    pool.evictAll()
                }
            }
        }
        val client = if (connectTimeoutSec == 12L && readTimeoutSec == 45L) directClient
        else directClient.newBuilder()
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .build()
        return block(client, false)
    }

    override suspend fun checkLatest(currentVersion: String): UpdateCheckResult = withContext(Dispatchers.IO) {
        val urls = endpoints.orderedUrls()
        if (urls.isEmpty()) return@withContext UpdateCheckResult.Error("未配置更新源地址")
        val hasProxy = probeTransport != null && !activeProxyNodeId().isNullOrBlank()
        var lastError: UpdateCheckResult.Error = UpdateCheckResult.Error("无法连接更新服务，请检查网络或代理后重试")
        for (url in urls) {
            val first = checkLatestOnce(url, currentVersion, allowProxy = hasProxy)
            val attempt = if (hasProxy && first is CheckAttempt.RetryableError) {
                checkLatestOnce(url, currentVersion, allowProxy = false)
            } else {
                first
            }
            when (val res = attempt.toResult()) {
                is UpdateCheckResult.Available, is UpdateCheckResult.UpToDate -> return@withContext res
                is UpdateCheckResult.Error -> lastError = res
            }
        }
        lastError
    }

    private sealed interface CheckAttempt {
        data class Done(val result: UpdateCheckResult) : CheckAttempt
        data class RetryableError(val message: String) : CheckAttempt
        fun toResult(): UpdateCheckResult = when (this) {
            is Done -> result
            is RetryableError -> UpdateCheckResult.Error(message)
        }
    }

    private suspend fun checkLatestOnce(url: String, currentVersion: String, allowProxy: Boolean): CheckAttempt {
        return try {
            withUpdateClient(connectTimeoutSec = 12, readTimeoutSec = 20, allowProxy = allowProxy) { client, _ ->
                val req = Request.Builder()
                    .url(url)
                    .header("Accept", "application/vnd.github+json, application/json")
                    .header("User-Agent", "Wisp/$currentVersion")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.code == 404) {
                        return@withUpdateClient CheckAttempt.Done(UpdateCheckResult.Error("暂未找到公开的正式版本"))
                    }
                    if (!resp.isSuccessful) {
                        val msg = "检查更新失败（HTTP ${resp.code}）"
                        return@withUpdateClient if (resp.code >= 500) CheckAttempt.RetryableError(msg)
                        else CheckAttempt.Done(UpdateCheckResult.Error(msg))
                    }
                    val body = resp.body?.readLimitedText(MAX_FEED_BYTES).orEmpty()
                    val deviceAbis = Build.SUPPORTED_ABIS?.toList().orEmpty()
                    val info = AppUpdateLogic.parseFeedResponse(body, deviceAbis)
                        ?: return@withUpdateClient CheckAttempt.Done(UpdateCheckResult.Error("无法读取正式版本信息，请稍后重试"))
                    val res = if (AppUpdateLogic.isNewerVersion(info.versionName, currentVersion)) {
                        UpdateCheckResult.Available(info)
                    } else {
                        UpdateCheckResult.UpToDate(currentVersion)
                    }
                    CheckAttempt.Done(res)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            CheckAttempt.RetryableError("无法连接更新服务，请检查网络或代理后重试")
        }
    }

    suspend fun downloadAndVerify(
        release: UpdateReleaseInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): UpdateDownloadResult = withContext(Dispatchers.IO) {
        val url = release.apkUrl?.takeIf { it.startsWith("https://") }
            ?: return@withContext UpdateDownloadResult.Error("该版本未附带适配当前设备架构的安装包，请前往仓库查看")

        val hasProxy = probeTransport != null && !activeProxyNodeId().isNullOrBlank()
        val first = downloadAndVerifyOnce(release, url, allowProxy = hasProxy, onProgress = onProgress)
        if (hasProxy && first is DownloadAttempt.RetryableBeforePayload) {
            onProgress(0L, release.apkSizeBytes)
            return@withContext downloadAndVerifyOnce(release, url, allowProxy = false, onProgress = onProgress).toResult()
        }
        first.toResult()
    }

    private sealed interface DownloadAttempt {
        data class Done(val result: UpdateDownloadResult) : DownloadAttempt
        data class RetryableBeforePayload(val message: String) : DownloadAttempt
        fun toResult(): UpdateDownloadResult = when (this) {
            is Done -> result
            is RetryableBeforePayload -> UpdateDownloadResult.Error(message)
        }
    }

    private suspend fun downloadAndVerifyOnce(
        release: UpdateReleaseInfo,
        url: String,
        allowProxy: Boolean,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): DownloadAttempt {
        if (release.apkSizeBytes !in 0L..MAX_APK_BYTES) {
            return DownloadAttempt.Done(UpdateDownloadResult.Error("安装包大小不符，请重新下载"))
        }
        val limit = release.apkSizeBytes.takeIf { it > 0 } ?: MAX_APK_BYTES
        val updatesDir = File(context.cacheDir, "updates")
        val partFile = try {
            updatesDir.mkdirs()
            File.createTempFile("Wisp-", ".apk", updatesDir)
        } catch (_: IOException) {
            return DownloadAttempt.Done(UpdateDownloadResult.Error("无法创建下载文件，请检查存储空间"))
        }
        var ready = false
        var receivedBytes = 0L
        return try {
            withUpdateClient(connectTimeoutSec = 15, readTimeoutSec = 60, allowProxy = allowProxy) { client, _ ->
                val expectedSha = release.inlineSha256 ?: fetchExpectedSha256(client, release)
                    ?: return@withUpdateClient DownloadAttempt.RetryableBeforePayload("无法获取对应安装包的 SHA-256，请重试或查看发布页")
                currentCoroutineContext().ensureActive()

                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Wisp/${BuildConfig.VERSION_NAME}")
                    .build()
                val call = client.newCall(req)
                call.timeout().timeout(10, TimeUnit.MINUTES)
                val computedSha = call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val msg = "安装包下载失败（HTTP ${resp.code}）"
                        return@withUpdateClient if (resp.code >= 500) DownloadAttempt.RetryableBeforePayload(msg)
                        else DownloadAttempt.Done(UpdateDownloadResult.Error(msg))
                    }
                    val body = resp.body
                        ?: return@withUpdateClient DownloadAttempt.RetryableBeforePayload("安装包内容为空")
                    val length = body.contentLength()
                    if (length > limit || (release.apkSizeBytes > 0 && length >= 0 && length != release.apkSizeBytes)) {
                        return@withUpdateClient DownloadAttempt.Done(UpdateDownloadResult.Error("安装包大小不符，请重新下载"))
                    }
                    val total = length.takeIf { it > 0L } ?: release.apkSizeBytes
                    val digest = MessageDigest.getInstance("SHA-256")
                    val buf = ByteArray(64 * 1024)
                    body.byteStream().use { input ->
                        FileOutputStream(partFile).use { output ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = input.read(buf)
                                if (n <= 0) break
                                if (receivedBytes + n > limit) {
                                    return@withUpdateClient DownloadAttempt.Done(UpdateDownloadResult.Error("安装包大小不符，请重新下载"))
                                }
                                output.write(buf, 0, n)
                                digest.update(buf, 0, n)
                                receivedBytes += n
                                onProgress(receivedBytes, total)
                            }
                            if (release.apkSizeBytes > 0 && receivedBytes != release.apkSizeBytes) {
                                return@withUpdateClient DownloadAttempt.Done(UpdateDownloadResult.Error("安装包大小不符，请重新下载"))
                            }
                            output.flush()
                        }
                    }
                    digest.digest().joinToString("") { "%02x".format(it) }
                }

                currentCoroutineContext().ensureActive()
                if (!expectedSha.equals(computedSha, ignoreCase = true)) {
                    return@withUpdateClient DownloadAttempt.Done(UpdateDownloadResult.Error("安装包校验未通过（SHA-256 不匹配），已自动清理"))
                }
                val sigError = verifyArchiveMatchesInstalledApp(partFile, release.versionName)
                if (sigError != null) return@withUpdateClient DownloadAttempt.Done(UpdateDownloadResult.Error(sigError))
                currentCoroutineContext().ensureActive()
                val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
                updatesDir.listFiles()?.filter { it != partFile && it.isFile && it.lastModified() < cutoff }?.forEach { it.delete() }
                ready = true
                DownloadAttempt.Done(UpdateDownloadResult.Ready(partFile, computedSha))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            val msg = "下载中断，请检查网络或代理后重试"
            if (receivedBytes == 0L) DownloadAttempt.RetryableBeforePayload(msg)
            else DownloadAttempt.Done(UpdateDownloadResult.Error(msg))
        } finally {
            if (!ready) partFile.delete()
        }
    }

    private fun fetchExpectedSha256(client: OkHttpClient, release: UpdateReleaseInfo): String? {
        val url = release.checksumUrl?.takeIf { it.startsWith("https://") } ?: return null
        return runCatching {
            val req = Request.Builder().url(url).header("User-Agent", "Wisp/${BuildConfig.VERSION_NAME}").build()
            client.newCall(req).execute().use { r ->
                if (r.isSuccessful) r.body?.readLimitedText(MAX_CHECKSUM_BYTES)?.let { AppUpdateLogic.parseSha256(it, release.apkName) } else null
            }
        }.getOrNull()
    }

    /** Verifies downloaded APK has identical applicationId and signing certificate before installing. */
    private fun verifyArchiveMatchesInstalledApp(apkFile: File, expectedVersion: String): String? {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        val archive = runCatching { pm.getPackageArchiveInfo(apkFile.absolutePath, flags) }.getOrNull()
            ?: return "下载的文件不是有效的 Android 安装包"
        if (archive.packageName != context.packageName) {
            return "安装包包名不匹配，已拒绝安装"
        }
        val installed = runCatching { pm.getPackageInfo(context.packageName, flags) }.getOrNull()
            ?: return "无法读取当前版本信息"
        return AppUpdateLogic.archiveError(
            expectedVersion, archive.versionName, PackageInfoCompat.getLongVersionCode(archive),
            PackageInfoCompat.getLongVersionCode(installed), signingDigests(archive), signingDigests(installed),
        )
    }

    private fun signingDigests(info: android.content.pm.PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        } ?: return emptySet()
        val md = MessageDigest.getInstance("SHA-256")
        return sigs.map { sig ->
            md.reset()
            md.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    fun canRequestInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings(): Boolean = runCatching {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    suspend fun launchInstall(apkFile: File): Boolean {
        if (!AppInstallBus.begin()) return false
        return withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
            if (!apkFile.isFile || apkFile.length() <= 0L) {
                AppInstallBus.fallback()
                return@withContext false
            }
            if (launchPackageInstallerSession(apkFile)) return@withContext true
            AppInstallBus.fallback()
            launchLegacyInstallIntent(apkFile)
        }
    }

    private fun launchPackageInstallerSession(apkFile: File): Boolean = runCatching {
        val installer = context.packageManager.packageInstaller
        val params = android.content.pm.PackageInstaller.SessionParams(
            android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL,
        ).apply {
            setAppPackageName(context.packageName)
            setSize(apkFile.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(android.content.pm.PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        AppInstallBus.bind(sessionId)
        var committed = false
        try {
            installer.openSession(sessionId).use { session ->
                apkFile.inputStream().use { input ->
                    session.openWrite("wisp-update.apk", 0L, apkFile.length()).use { out ->
                        input.copyTo(out, 64 * 1024)
                        session.fsync(out)
                    }
                }
                val callbackIntent = Intent(context, AppInstallReceiver::class.java)
                    .setPackage(context.packageName)
                    .setAction(AppInstallReceiver.ACTION)
                    .putExtra(AppInstallReceiver.SESSION, sessionId)
                // The system fills status extras and may deliver both pending and terminal results.
                val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_MUTABLE
                } else {
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT
                }
                val pi = android.app.PendingIntent.getBroadcast(context, sessionId, callbackIntent, piFlags)
                session.commit(pi.intentSender)
                committed = true
            }
        } catch (e: Exception) {
            if (!committed) throw e // A close failure after commit must not launch another installer.
        } finally {
            if (!committed) runCatching { installer.abandonSession(sessionId) }
        }
        true
    }.getOrDefault(false)

    private fun launchLegacyInstallIntent(apkFile: File): Boolean = runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.exports", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}
