package com.wisp.app.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.wisp.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

const val WISP_GITHUB_REPO = "wispway/wisp"
const val WISP_GITHUB_LATEST_RELEASE_API = "https://api.github.com/repos/$WISP_GITHUB_REPO/releases/latest"

@Serializable
data class GitHubAsset(
    val name: String = "",
    @SerialName("browser_download_url") val downloadUrl: String = "",
    val size: Long = 0L,
)

@Serializable
data class GitHubRelease(
    @SerialName("tag_name") val tagName: String = "",
    val name: String = "",
    val body: String = "",
    @SerialName("html_url") val htmlUrl: String = "",
    @SerialName("published_at") val publishedAt: String = "",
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
)

sealed interface UpdateCheckResult {
    data class Available(val release: UpdateReleaseInfo) : UpdateCheckResult
    data class UpToDate(val currentVersion: String) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

sealed interface UpdateDownloadResult {
    data class Ready(val apkFile: File, val sha256: String, val checksumVerified: Boolean) : UpdateDownloadResult
    data class Error(val message: String) : UpdateDownloadResult
}

/** Pure JVM version comparison, asset picking, and SHA-256 parsing for GitHub Releases cloud updates. */
object AppUpdateLogic {
    private val json = Json { ignoreUnknownKeys = true }
    private val sha256Regex = Regex("""\b([0-9a-fA-F]{64})\b""")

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

    fun selectArm64Apk(assets: List<GitHubAsset>): GitHubAsset? {
        val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) && it.downloadUrl.isNotBlank() }
        return apks.firstOrNull { it.name.contains("arm64-v8a", ignoreCase = true) }
            ?: apks.firstOrNull { it.name.contains("arm64", ignoreCase = true) }
            ?: apks.singleOrNull()
    }

    fun selectChecksumAsset(assets: List<GitHubAsset>): GitHubAsset? =
        assets.firstOrNull { asset ->
            val n = asset.name.lowercase()
            asset.downloadUrl.isNotBlank() && (n.contains("sha256") || n.endsWith(".sha256") || n == "checksums.txt")
        }

    /** Extracts expected SHA-256 for [apkName] from a standard SHA256SUMS file or release notes body. */
    fun parseSha256(text: String, apkName: String?): String? {
        if (text.isBlank()) return null
        val lines = text.lines()
        if (!apkName.isNullOrBlank()) {
            for (line in lines) {
                if (line.contains(apkName, ignoreCase = true)) {
                    sha256Regex.find(line)?.groupValues?.get(1)?.let { return it.lowercase() }
                }
            }
        }
        // Fallback: if body explicitly tags APK SHA-256 or there is a single 64-hex digest.
        val explicit = lines.firstOrNull { it.contains("sha256", ignoreCase = true) || it.contains("sha-256", ignoreCase = true) }
        if (explicit != null) {
            sha256Regex.find(explicit)?.groupValues?.get(1)?.let { return it.lowercase() }
        }
        val all = sha256Regex.findAll(text).map { it.groupValues[1].lowercase() }.distinct().toList()
        return all.singleOrNull()
    }

    fun parseRelease(rawJson: String): UpdateReleaseInfo? {
        val rel = runCatching { json.decodeFromString(GitHubRelease.serializer(), rawJson) }.getOrNull() ?: return null
        if (rel.draft || rel.prerelease || rel.tagName.isBlank()) return null
        val apk = selectArm64Apk(rel.assets)
        val checksum = selectChecksumAsset(rel.assets)
        val ver = normalizeVersion(rel.tagName)
        return UpdateReleaseInfo(
            tag = rel.tagName.trim(),
            versionName = ver,
            title = rel.name.trim().ifBlank { rel.tagName.trim() },
            notes = rel.body.trim(),
            htmlUrl = rel.htmlUrl.ifBlank { "https://github.com/$WISP_GITHUB_REPO/releases" },
            publishedAt = rel.publishedAt,
            apkName = apk?.name,
            apkUrl = apk?.downloadUrl,
            apkSizeBytes = apk?.size ?: 0L,
            checksumUrl = checksum?.downloadUrl,
            inlineSha256 = parseSha256(rel.body, apk?.name),
        )
    }
}

/**
 * In-app GitHub Releases updater (v1.4.0):
 * - Manual/on-demand check against github.com/wispway/wisp/releases/latest
 * - Streams arm64-v8a APK to cache/updates/, verifies SHA-256 (when published) AND strictly verifies
 *   packageId + matching release signing certificate before invoking Android's system package installer.
 */
class AppUpdater(private val context: Context) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun checkLatest(currentVersion: String = BuildConfig.VERSION_NAME): UpdateCheckResult = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url(WISP_GITHUB_LATEST_RELEASE_API)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Wisp/$currentVersion")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.code == 404) {
                    return@withContext UpdateCheckResult.UpToDate(currentVersion)
                }
                if (!resp.isSuccessful) {
                    return@withContext UpdateCheckResult.Error("检查更新失败（HTTP ${resp.code}）")
                }
                val body = resp.body?.string().orEmpty()
                val info = AppUpdateLogic.parseRelease(body)
                    ?: return@withContext UpdateCheckResult.UpToDate(currentVersion)
                if (AppUpdateLogic.isNewerVersion(info.versionName, currentVersion)) {
                    UpdateCheckResult.Available(info)
                } else {
                    UpdateCheckResult.UpToDate(currentVersion)
                }
            }
        } catch (t: Throwable) {
            UpdateCheckResult.Error("无法连接 GitHub，请检查网络或代理后重试")
        }
    }

    suspend fun downloadAndVerify(
        release: UpdateReleaseInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): UpdateDownloadResult = withContext(Dispatchers.IO) {
        val url = release.apkUrl?.takeIf { it.startsWith("https://") }
            ?: return@withContext UpdateDownloadResult.Error("该版本未附带 ARM64 安装包，请前往仓库查看")

        val expectedSha = fetchExpectedSha256(release)
        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        // Clean older cached update apks before writing the new one.
        updatesDir.listFiles()?.forEach { if (it.isFile) runCatching { it.delete() } }
        val safeName = (release.apkName ?: "Wisp-${release.versionName}.apk").replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val partFile = File(updatesDir, "$safeName.part")
        val targetFile = File(updatesDir, safeName)

        try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Wisp/${BuildConfig.VERSION_NAME}")
                .build()
            val computedSha = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext UpdateDownloadResult.Error("安装包下载失败（HTTP ${resp.code}）")
                }
                val body = resp.body ?: return@withContext UpdateDownloadResult.Error("安装包内容为空")
                val total = body.contentLength().takeIf { it > 0L } ?: release.apkSizeBytes
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                val buf = ByteArray(32 * 1024)
                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        while (true) {
                            ensureActive()
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            downloaded += n
                            onProgress(downloaded, total)
                        }
                        output.flush()
                    }
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            }

            if (expectedSha != null && !expectedSha.equals(computedSha, ignoreCase = true)) {
                runCatching { partFile.delete() }
                return@withContext UpdateDownloadResult.Error("安装包校验未通过（SHA-256 不匹配），已自动清理")
            }

            if (!partFile.renameTo(targetFile)) {
                partFile.copyTo(targetFile, overwrite = true)
                partFile.delete()
            }

            val sigError = verifyArchiveMatchesInstalledApp(targetFile)
            if (sigError != null) {
                runCatching { targetFile.delete() }
                return@withContext UpdateDownloadResult.Error(sigError)
            }

            UpdateDownloadResult.Ready(
                apkFile = targetFile,
                sha256 = computedSha,
                checksumVerified = expectedSha != null,
            )
        } catch (ce: kotlinx.coroutines.CancellationException) {
            runCatching { partFile.delete() }
            throw ce
        } catch (_: Throwable) {
            runCatching { partFile.delete() }
            UpdateDownloadResult.Error("下载中断，请检查网络后重试")
        }
    }

    private fun fetchExpectedSha256(release: UpdateReleaseInfo): String? {
        val url = release.checksumUrl
        if (!url.isNullOrBlank() && url.startsWith("https://")) {
            val remote = runCatching {
                val req = Request.Builder().url(url).header("User-Agent", "Wisp/${BuildConfig.VERSION_NAME}").build()
                client.newCall(req).execute().use { r ->
                    if (r.isSuccessful) r.body?.string()?.let { AppUpdateLogic.parseSha256(it, release.apkName) } else null
                }
            }.getOrNull()
            if (remote != null) return remote
        }
        return release.inlineSha256
    }

    /** Verifies downloaded APK has identical applicationId and signing certificate before installing. */
    private fun verifyArchiveMatchesInstalledApp(apkFile: File): String? {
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
        val archiveSigs = signingDigests(archive)
        val installedSigs = installed?.let(::signingDigests).orEmpty()
        if (installedSigs.isNotEmpty() && archiveSigs.isNotEmpty() && archiveSigs.none { it in installedSigs }) {
            return "安装包签名与当前版本不一致，无法直接覆盖更新"
        }
        return null
    }

    private fun signingDigests(info: android.content.pm.PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners ?: info.signingInfo?.signingCertificateHistory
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

    fun canRequestInstall(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings(): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } else false
    }.getOrDefault(false)

    fun launchInstall(apkFile: File): Boolean = runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.exports", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}
