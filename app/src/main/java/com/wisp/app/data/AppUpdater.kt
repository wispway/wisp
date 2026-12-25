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
import kotlinx.coroutines.CancellationException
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
)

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
        "armeabi-v7a" to Regex("""(^|[^a-z0-9])(armeabi-v7a|armeabi|armv7|arm32)([^a-z0-9]|$)""", RegexOption.IGNORE_CASE),
        "x86_64" to Regex("""(^|[^a-z0-9])(x86_64|amd64)([^a-z0-9]|$)""", RegexOption.IGNORE_CASE),
        "x86" to Regex("""(^|[^a-z0-9])(x86|i[3-6]86)([^a-z0-9]|$)""", RegexOption.IGNORE_CASE),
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
            val key = abi.trim().lowercase()
            val rx = abiTagRegexes[key]
            val exact = if (rx != null) {
                apks.firstOrNull { rx.containsMatchIn(it.name) && (key != "x86" || !it.name.contains("x86_64", true)) }
            } else {
                apks.firstOrNull { it.name.contains(key, true) }
            }
            if (exact != null) return exact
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
        )
    }
}

/**
 * In-app GitHub Releases updater (v1.4.0):
 * - Manual/on-demand check against github.com/wispway/wisp/releases/latest
 * - Streams arm64-v8a APK to cache/updates/, requires SHA-256 verification and checks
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
                    return@withContext UpdateCheckResult.Error("暂未找到公开的正式版本")
                }
                if (!resp.isSuccessful) {
                    return@withContext UpdateCheckResult.Error("检查更新失败（HTTP ${resp.code}）")
                }
                val body = resp.body?.string().orEmpty()
                val deviceAbis = Build.SUPPORTED_ABIS?.toList().orEmpty().ifEmpty { listOf("arm64-v8a") }
                val info = AppUpdateLogic.parseRelease(body, deviceAbis)
                    ?: return@withContext UpdateCheckResult.Error("无法读取正式版本信息，请稍后重试")
                if (AppUpdateLogic.isNewerVersion(info.versionName, currentVersion)) {
                    UpdateCheckResult.Available(info)
                } else {
                    UpdateCheckResult.UpToDate(currentVersion)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            UpdateCheckResult.Error("无法连接 GitHub，请检查网络或代理后重试")
        }
    }

    suspend fun downloadAndVerify(
        release: UpdateReleaseInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): UpdateDownloadResult = withContext(Dispatchers.IO) {
        val url = release.apkUrl?.takeIf { it.startsWith("https://") }
            ?: return@withContext UpdateDownloadResult.Error("该版本未附带适配当前设备架构的安装包，请前往仓库查看")

        val expectedSha = release.inlineSha256 ?: fetchExpectedSha256(release)
            ?: return@withContext UpdateDownloadResult.Error("无法获取对应安装包的 SHA-256，请重试或查看发布页")
        ensureActive()
        val updatesDir = File(context.cacheDir, "updates")
        val partFile = try {
            updatesDir.mkdirs()
            File.createTempFile("Wisp-", ".apk", updatesDir)
        } catch (_: java.io.IOException) {
            return@withContext UpdateDownloadResult.Error("无法创建下载文件，请检查存储空间")
        }
        var ready = false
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
                        if (release.apkSizeBytes > 0 && downloaded != release.apkSizeBytes) {
                            return@withContext UpdateDownloadResult.Error("安装包大小不符，请重新下载")
                        }
                        output.flush()
                    }
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            }

            ensureActive()
            if (!expectedSha.equals(computedSha, ignoreCase = true)) {
                return@withContext UpdateDownloadResult.Error("安装包校验未通过（SHA-256 不匹配），已自动清理")
            }
            val sigError = verifyArchiveMatchesInstalledApp(partFile, release.versionName)
            if (sigError != null) return@withContext UpdateDownloadResult.Error(sigError)
            ensureActive()
            // Each attempt owns its file; a cancelled sheet cannot remove the next download.
            val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
            updatesDir.listFiles()?.filter { it != partFile && it.isFile && it.lastModified() < cutoff }?.forEach { it.delete() }
            ready = true
            UpdateDownloadResult.Ready(partFile, computedSha)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            UpdateDownloadResult.Error("下载中断，请检查网络后重试")
        } finally {
            if (!ready) partFile.delete()
        }
    }

    private fun fetchExpectedSha256(release: UpdateReleaseInfo): String? {
        val url = release.checksumUrl?.takeIf { it.startsWith("https://") } ?: return null
        return runCatching {
            val req = Request.Builder().url(url).header("User-Agent", "Wisp/${BuildConfig.VERSION_NAME}").build()
            client.newCall(req).execute().use { r ->
                if (r.isSuccessful) r.body?.string()?.let { AppUpdateLogic.parseSha256(it, release.apkName) } else null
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
