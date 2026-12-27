package com.wisp.desktop.runtime

import com.wisp.core.model.WispJson
import com.wisp.desktop.data.DesktopHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.util.concurrent.TimeUnit

data class DesktopUpdateInfo(
    val versionName: String,
    val releaseNotes: String,
    val downloadUrl: String,
    val sha256: String? = null,
    val isNewer: Boolean,
)

@Serializable
private data class ServerReleaseAsset(
    val name: String = "",
    val downloadUrl: String = "",
    val sha256: String = "",
)

@Serializable
private data class ServerReleaseResp(
    val versionName: String = "",
    val releaseNotes: String = "",
    val assets: List<ServerReleaseAsset> = emptyList(),
)

@Serializable
private data class GitHubAsset(
    val name: String = "",
    val browser_download_url: String = "",
)

@Serializable
private data class GitHubReleaseResp(
    val tag_name: String = "",
    val body: String? = null,
    val html_url: String = "",
    val assets: List<GitHubAsset> = emptyList(),
)

/**
 * Checks for Wisp Desktop updates against either the configured self-hosted server
 * (`/v1/releases/latest?platform=windows`) or the official GitHub Releases feed.
 */
object DesktopUpdateChecker {
    val CURRENT_VERSION: String = checkNotNull(javaClass.getResourceAsStream("/desktop-version.txt"))
        .bufferedReader().use { it.readText().trim() }
    private const val GITHUB_LATEST_URL = "https://api.github.com/repos/wispway/wisp/releases/latest"

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .followSslRedirects(false)
            .build()
    }

    private val versionPattern = Regex(
        """[vV]?([0-9]+(?:\.[0-9]+)*)(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?(?:\+[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?""",
    )

    internal fun compareSemver(a: String, b: String): Int {
        fun parse(value: String) = requireNotNull(versionPattern.matchEntire(value.trim())) { "版本号无效" }.groupValues
        fun numeric(x: String, y: String): Int {
            val left = x.trimStart('0')
            val right = y.trimStart('0')
            return if (left.length == right.length) left.compareTo(right) else left.length.compareTo(right.length)
        }
        val left = parse(a)
        val right = parse(b)
        val x = left[1].split('.')
        val y = right[1].split('.')
        for (i in 0 until maxOf(x.size, y.size)) {
            val diff = numeric(x.getOrElse(i) { "0" }, y.getOrElse(i) { "0" })
            if (diff != 0) return diff
        }
        // Build metadata has no precedence. A release outranks its prereleases.
        if (left[2].isEmpty() || right[2].isEmpty()) return left[2].isEmpty().compareTo(right[2].isEmpty())
        val preX = left[2].split('.')
        val preY = right[2].split('.')
        for (i in 0 until minOf(preX.size, preY.size)) {
            val xn = preX[i].all(Char::isDigit)
            val yn = preY[i].all(Char::isDigit)
            val diff = when {
                xn && yn -> numeric(preX[i], preY[i])
                xn != yn -> yn.compareTo(xn)
                else -> preX[i].compareTo(preY[i])
            }
            if (diff != 0) return diff
        }
        return preX.size.compareTo(preY.size)
    }

    internal fun isSafeHttpsUrl(raw: String): Boolean = runCatching {
        val u = URI(raw.trim())
        u.scheme.equals("https", ignoreCase = true) && !u.host.isNullOrBlank() && u.userInfo == null
    }.getOrDefault(false)

    suspend fun checkLatest(
        serverBaseUrl: String?,
        currentVersion: String = CURRENT_VERSION,
    ): Result<DesktopUpdateInfo> = withContext(Dispatchers.IO) {
        val normServer = DesktopHttp.normalizeServerUrl(serverBaseUrl)
        if (normServer != null) {
            val fromServer = fetchFromServer(normServer, currentVersion)
            if (fromServer.isSuccess) return@withContext fromServer
            ensureActive()
        }
        fetchFromGitHub(currentVersion)
    }

    private fun fetchFromServer(baseUrl: String, currentVersion: String): Result<DesktopUpdateInfo> = runCatching {
        val req = Request.Builder()
            .url("$baseUrl/v1/releases/latest?platform=windows")
            .header("Accept", "application/json")
            .header("User-Agent", "Wisp-Desktop/$currentVersion")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("服务器返回 HTTP ${resp.code}")
            val text = resp.body?.let { DesktopHttp.readLimitedText(it, 512 * 1024) } ?: error("响应为空")
            val parsed = WispJson.json.decodeFromString(ServerReleaseResp.serializer(), text)
            val ver = parsed.versionName.trim().removePrefix("v").removePrefix("V")
            require(ver.isNotEmpty()) { "版本号无效" }
            val asset = parsed.assets.firstOrNull { isSafeHttpsUrl(it.downloadUrl) }
                ?: error("未找到有效的 HTTPS 安装包地址")
            DesktopUpdateInfo(
                versionName = ver,
                releaseNotes = parsed.releaseNotes.trim(),
                downloadUrl = asset.downloadUrl.trim(),
                sha256 = asset.sha256.trim().takeIf { it.length == 64 },
                isNewer = compareSemver(ver, currentVersion) > 0,
            )
        }
    }

    private fun fetchFromGitHub(currentVersion: String): Result<DesktopUpdateInfo> = runCatching {
        val req = Request.Builder()
            .url(GITHUB_LATEST_URL)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Wisp-Desktop/$currentVersion")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("检查更新失败（HTTP ${resp.code}）")
            val text = resp.body?.let { DesktopHttp.readLimitedText(it, 512 * 1024) } ?: error("响应为空")
            parseGitHubRelease(text, currentVersion)
        }
    }

    internal fun parseGitHubRelease(text: String, currentVersion: String): DesktopUpdateInfo {
        val parsed = WispJson.json.decodeFromString(GitHubReleaseResp.serializer(), text)
        val ver = parsed.tag_name.trim().removePrefix("v").removePrefix("V")
        require(ver.isNotEmpty()) { "无法识别最新版本号" }
        val winAsset = parsed.assets.firstOrNull { a ->
            val n = a.name.lowercase()
            (n.endsWith(".exe") || n.endsWith(".msi") || (n.contains("windows") && n.endsWith(".zip"))) && isSafeHttpsUrl(a.browser_download_url)
        }
        val url = winAsset?.browser_download_url ?: parsed.html_url
        require(isSafeHttpsUrl(url)) { "无效的下载链接" }
        return DesktopUpdateInfo(
            versionName = ver,
            releaseNotes = parsed.body.orEmpty().trim(),
            downloadUrl = url.trim(),
            sha256 = null,
            isNewer = compareSemver(ver, currentVersion) > 0,
        )
    }
}
