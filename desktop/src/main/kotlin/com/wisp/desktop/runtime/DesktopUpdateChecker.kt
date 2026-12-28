package com.wisp.desktop.runtime

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import com.wisp.core.model.WispJson
import com.wisp.desktop.data.DesktopHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class DesktopUpdateInfo(
    val versionName: String,
    val releaseNotes: String,
    val downloadUrl: String,
    val sha256: String? = null,
    val sha256AssetUrl: String? = null,
    val assetName: String? = null,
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
    val digest: String? = null,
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

    internal fun parseWindowsProxyServer(raw: String?): Proxy? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        fun parseEndpoint(value: String, defaultType: Proxy.Type): Proxy? {
            var s = value.trim()
            if (s.isEmpty()) return null
            var type = defaultType
            val lower = s.lowercase()
            when {
                lower.startsWith("https://") -> { s = s.substring(8); type = Proxy.Type.HTTP }
                lower.startsWith("http://") -> { s = s.substring(7); type = Proxy.Type.HTTP }
                lower.startsWith("socks5://") -> { s = s.substring(9); type = Proxy.Type.SOCKS }
                lower.startsWith("socks4://") -> { s = s.substring(9); type = Proxy.Type.SOCKS }
                lower.startsWith("socks://") -> { s = s.substring(8); type = Proxy.Type.SOCKS }
            }
            s = s.substringBefore('/').trim()
            val (host, portStr) = if (s.startsWith("[")) {
                val close = s.indexOf(']')
                if (close <= 1 || close + 2 >= s.length || s[close + 1] != ':') return null
                s.substring(1, close) to s.substring(close + 2)
            } else {
                val idx = s.lastIndexOf(':')
                if (idx <= 0 || idx + 1 >= s.length) return null
                s.substring(0, idx) to s.substring(idx + 1)
            }
            val port = portStr.toIntOrNull() ?: return null
            if (host.isBlank() || port !in 1..65535) return null
            return Proxy(type, InetSocketAddress.createUnresolved(host, port))
        }

        if (text.contains('=')) {
            val entries = text.split(';').mapNotNull { part ->
                val idx = part.indexOf('=')
                if (idx <= 0) null else part.substring(0, idx).trim().lowercase() to part.substring(idx + 1).trim()
            }.toMap()
            return entries["https"]?.let { parseEndpoint(it, Proxy.Type.HTTP) }
                ?: entries["http"]?.let { parseEndpoint(it, Proxy.Type.HTTP) }
                ?: entries["socks"]?.let { parseEndpoint(it, Proxy.Type.SOCKS) }
        }
        return parseEndpoint(text, Proxy.Type.HTTP)
    }

    internal fun detectWindowsSystemProxy(): Proxy? {
        if (!WindowsSystemProxy.isWindows()) return null
        return runCatching {
            val key = "Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings"
            val enabled = Advapi32Util.registryGetIntValue(WinReg.HKEY_CURRENT_USER, key, "ProxyEnable")
            if (enabled == 0) return@runCatching null
            val server = Advapi32Util.registryGetStringValue(WinReg.HKEY_CURRENT_USER, key, "ProxyServer")
            parseWindowsProxyServer(server)
        }.getOrNull()
    }

    internal fun resolveEffectiveProxy(localMixedPort: Int?): Proxy? {
        if (localMixedPort != null && localMixedPort in 1..65535) {
            return Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", localMixedPort))
        }
        return detectWindowsSystemProxy()
    }

    private fun candidateClients(base: OkHttpClient, localMixedPort: Int?, useSystemProxy: Boolean): List<OkHttpClient> {
        if (!useSystemProxy && localMixedPort == null) return listOf(base)
        val proxy = resolveEffectiveProxy(localMixedPort) ?: return listOf(base)
        val proxied = base.newBuilder().proxy(proxy).build()
        val direct = base.newBuilder().proxy(Proxy.NO_PROXY).build()
        return listOf(proxied, direct)
    }

    private fun <T> withProxyFallback(
        base: OkHttpClient,
        localMixedPort: Int?,
        useSystemProxy: Boolean,
        block: (OkHttpClient) -> T,
    ): T {
        val clients = candidateClients(base, localMixedPort, useSystemProxy)
        var lastErr: Throwable? = null
        for ((idx, c) in clients.withIndex()) {
            try {
                return block(c)
            } catch (e: IOException) {
                lastErr = e
                if (idx == clients.lastIndex) throw e
            }
        }
        throw lastErr ?: IOException("网络连接失败")
    }

    private val sha256Pattern = Regex("[0-9a-fA-F]{64}")

    internal fun canInstall(info: DesktopUpdateInfo): Boolean =
        isDirectInstallerUrl(info.downloadUrl, info.assetName) &&
            (info.sha256?.matches(sha256Pattern) == true || info.sha256AssetUrl?.let(::isSafeHttpsUrl) == true)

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
        localMixedPort: Int? = null,
    ): Result<DesktopUpdateInfo> = withContext(Dispatchers.IO) {
        val normServer = DesktopHttp.normalizeServerUrl(serverBaseUrl)
        if (normServer != null) {
            val fromServer = fetchFromServer(normServer, currentVersion, localMixedPort)
            if (fromServer.isSuccess) return@withContext fromServer
            ensureActive()
        }
        fetchFromGitHub(currentVersion, localMixedPort)
    }

    private fun fetchFromServer(baseUrl: String, currentVersion: String, localMixedPort: Int?): Result<DesktopUpdateInfo> = runCatching {
        withProxyFallback(client, localMixedPort, useSystemProxy = true) { http ->
            val req = Request.Builder()
                .url("$baseUrl/v1/releases/latest?platform=windows")
                .header("Accept", "application/json")
                .header("User-Agent", "Wisp-Desktop/$currentVersion")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("服务器返回 HTTP ${resp.code}")
                val text = resp.body?.let { DesktopHttp.readLimitedText(it, 512 * 1024) } ?: error("响应为空")
                parseServerRelease(text, currentVersion)
            }
        }
    }

    internal fun parseServerRelease(text: String, currentVersion: String): DesktopUpdateInfo {
        val parsed = WispJson.json.decodeFromString(ServerReleaseResp.serializer(), text)
        val ver = parsed.versionName.trim().removePrefix("v").removePrefix("V")
        require(ver.isNotEmpty()) { "版本号无效" }
        val assets = parsed.assets.filter { isSafeHttpsUrl(it.downloadUrl) }
        val asset = assets.firstOrNull { isDirectInstallerUrl(it.downloadUrl, it.name.trim().ifBlank { null }) }
            ?: assets.firstOrNull() ?: error("未找到有效的 HTTPS 安装包地址")
        return DesktopUpdateInfo(
            versionName = ver,
            releaseNotes = parsed.releaseNotes.trim(),
            downloadUrl = asset.downloadUrl.trim(),
            assetName = asset.name.trim().ifBlank { null },
            sha256 = asset.sha256.trim().takeIf { it.matches(sha256Pattern) },
            isNewer = compareSemver(ver, currentVersion) > 0,
        )
    }

    private fun fetchFromGitHub(currentVersion: String, localMixedPort: Int?): Result<DesktopUpdateInfo> = runCatching {
        withProxyFallback(client, localMixedPort, useSystemProxy = true) { http ->
            val req = Request.Builder()
                .url(GITHUB_LATEST_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Wisp-Desktop/$currentVersion")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("检查更新失败（HTTP ${resp.code}）")
                val text = resp.body?.let { DesktopHttp.readLimitedText(it, 512 * 1024) } ?: error("响应为空")
                parseGitHubRelease(text, currentVersion)
            }
        }
    }

    internal fun parseGitHubRelease(text: String, currentVersion: String): DesktopUpdateInfo {
        val parsed = WispJson.json.decodeFromString(GitHubReleaseResp.serializer(), text)
        val ver = parsed.tag_name.trim().removePrefix("v").removePrefix("V")
        require(ver.isNotEmpty()) { "无法识别最新版本号" }
        val winAsset = parsed.assets.firstOrNull { a ->
            val n = a.name.lowercase()
            n.startsWith("wisp-") && n.endsWith("-windows-x64-setup.exe") && isSafeHttpsUrl(a.browser_download_url)
        } ?: parsed.assets.firstOrNull { a ->
            val n = a.name.lowercase()
            n.endsWith(".msi") && isSafeHttpsUrl(a.browser_download_url)
        } ?: parsed.assets.firstOrNull { a ->
            val n = a.name.lowercase()
            n.contains("windows") && n.endsWith(".zip") && isSafeHttpsUrl(a.browser_download_url)
        }
        val checksumNames = listOf("sha256sums.txt", "sha256sums", "${winAsset?.name}.sha256", "${winAsset?.name}.sha256.txt")
        val checksumAsset = checksumNames.firstNotNullOfOrNull { name ->
            parsed.assets.firstOrNull { it.name.equals(name, true) && isSafeHttpsUrl(it.browser_download_url) }
        }
        val url = winAsset?.browser_download_url ?: parsed.html_url
        require(isSafeHttpsUrl(url)) { "无效的下载链接" }
        return DesktopUpdateInfo(
            versionName = ver,
            releaseNotes = parsed.body.orEmpty().trim(),
            downloadUrl = url.trim(),
            sha256 = winAsset?.digest?.removePrefix("sha256:")?.takeIf { it.matches(sha256Pattern) },
            sha256AssetUrl = checksumAsset?.browser_download_url?.trim(),
            assetName = winAsset?.name?.trim(),
            isNewer = compareSemver(ver, currentVersion) > 0,
        )
    }

    internal fun isDirectInstallerUrl(url: String, assetName: String? = null): Boolean {
        if (!isSafeHttpsUrl(url)) return false
        val name = (assetName ?: URI(url.trim()).path.substringAfterLast('/')).lowercase()
        return name.endsWith(".msi") || name.endsWith(".exe")
    }

    internal fun parseSha256ForFile(checksumText: String, fileName: String): String? {
        val target = fileName.lowercase()
        val lines = checksumText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        for (line in lines) {
            val parts = line.split(Regex("\\s+"), limit = 2)
            val hash = parts[0].lowercase()
            if (!hash.matches(Regex("[0-9a-f]{64}"))) continue
            if (parts.size == 1 && lines.size == 1) return hash
            val name = parts.getOrNull(1)?.removePrefix("*")?.substringAfterLast('/')?.substringAfterLast('\\')?.lowercase()
            if (name == target) return hash
        }
        return null
    }

    private const val MAX_INSTALLER_BYTES = 300L * 1024L * 1024L

    suspend fun downloadAndVerifyInstaller(
        info: DesktopUpdateInfo,
        targetDir: File,
        httpClient: OkHttpClient = client,
        localMixedPort: Int? = null,
        onProgress: (Float) -> Unit = {},
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(isDirectInstallerUrl(info.downloadUrl, info.assetName)) { "当前版本不支持应用内直接安装，请在浏览器下载" }
            val useSystemProxy = httpClient === client
            onProgress(-1f)
            val rawName = info.assetName?.takeIf { it.isNotBlank() }
                ?: URI(info.downloadUrl).path.substringAfterLast('/')
            val safeName = rawName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "Wisp-${info.versionName}.msi" }
            val expectedSha = info.sha256?.takeIf { it.matches(sha256Pattern) }
                ?: info.sha256AssetUrl?.takeIf(::isSafeHttpsUrl)?.let { url ->
                    withProxyFallback(httpClient, localMixedPort, useSystemProxy) { http ->
                        val req = Request.Builder().url(url).header("User-Agent", "Wisp-Desktop/$CURRENT_VERSION").get().build()
                        http.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) error("校验文件下载失败（HTTP ${resp.code}）")
                            resp.body?.let { DesktopHttp.readLimitedText(it, 256 * 1024) }
                                ?.let { parseSha256ForFile(it, rawName) }
                        }
                    }
                } ?: error("未找到安装包的 SHA-256 校验值")

            val dlBase = httpClient.newBuilder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .callTimeout(5, TimeUnit.MINUTES)
                .followSslRedirects(false)
                .build()

            targetDir.mkdirs()
            val finalFile = File(targetDir, "${expectedSha.lowercase()}-$safeName")
            val tmpFile = File.createTempFile("wisp-", ".part", targetDir)
            try {
                val actualSha = withProxyFallback(dlBase, localMixedPort, useSystemProxy) { dlClient ->
                    val digest = MessageDigest.getInstance("SHA-256")
                    val req = Request.Builder()
                        .url(info.downloadUrl)
                        .header("User-Agent", "Wisp-Desktop/$CURRENT_VERSION")
                        .get()
                        .build()
                    dlClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("下载失败（HTTP ${resp.code}）")
                        val body = resp.body ?: error("安装包响应为空")
                        val total = body.contentLength()
                        if (total > MAX_INSTALLER_BYTES) error("安装包体积超出安全限制")
                        var downloaded = 0L
                        var lastReportedPct = -1
                        var lastReportAt = 0L
                        val buf = ByteArray(32 * 1024)
                        body.byteStream().use { input ->
                            tmpFile.outputStream().use { out ->
                                while (true) {
                                    ensureActive()
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    downloaded += n
                                    if (downloaded > MAX_INSTALLER_BYTES) error("安装包体积超出安全限制")
                                    digest.update(buf, 0, n)
                                    out.write(buf, 0, n)
                                    if (total > 0L) {
                                        val frac = (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                        val pct = (frac * 100f).toInt()
                                        val now = System.currentTimeMillis()
                                        if (pct != lastReportedPct || now - lastReportAt >= 80L) {
                                            lastReportedPct = pct
                                            lastReportAt = now
                                            onProgress(frac)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    digest.digest().joinToString("") { "%02x".format(it) }
                }
                if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                    error("安装包校验未通过（SHA-256 不匹配）")
                }
                ensureActive()
                check(tmpFile.length() > 0) { "安装包响应为空" }
                Files.move(tmpFile.toPath(), finalFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                onProgress(1f)
                finalFile
            } catch (t: Throwable) {
                tmpFile.delete()
                throw t
            }
        }
    }

    internal fun installerCommand(file: File, silent: Boolean = true): List<String> {
        val name = file.name.lowercase()
        return when {
            name.endsWith(".msi") -> listOf("msiexec", "/i", file.absolutePath)
            name.endsWith(".exe") && silent -> listOf(
                file.absolutePath,
                "/SILENT",
                "/SUPPRESSMSGBOXES",
                "/NORESTART",
                "/CLOSEAPPLICATIONS",
                "/WISPUPDATEPID=${ProcessHandle.current().pid()}",
            )
            name.endsWith(".exe") -> listOf(file.absolutePath)
            else -> error("不支持的安装包类型")
        }
    }

    fun launchInstaller(file: File, silent: Boolean = true): Result<Unit> = runCatching {
        require(file.isFile) { "安装包不存在" }
        val command = installerCommand(file, silent).toMutableList()
        if (command.first() == "msiexec") {
            val windows = requireNotNull(System.getenv("SystemRoot"))
            command[0] = File(windows, "System32/msiexec.exe").absolutePath
        }
        ProcessBuilder(command).start()
        Unit
    }
}
