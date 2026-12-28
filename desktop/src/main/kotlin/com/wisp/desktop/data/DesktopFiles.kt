package com.wisp.desktop.data

import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Atomic write helper (temp file + atomic move fallback) matching Android's persistence discipline. */
fun writeTextAtomic(target: File, text: String) {
    writeBytesAtomic(target, text.toByteArray(Charsets.UTF_8))
}

fun writeBytesAtomic(target: File, bytes: ByteArray) {
    target.parentFile?.mkdirs()
    val tmp = Files.createTempFile(target.absoluteFile.parentFile.toPath(), target.name, ".tmp")
    try {
        Files.write(tmp, bytes)
        try {
            Files.move(tmp, target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        Files.deleteIfExists(tmp)
    }
}

data class DesktopPaths(val rootDir: File) {
    val settingsFile: File get() = File(rootDir, "settings.json")
    val policyFile: File get() = File(rootDir, "policy.json")
    val profilesDir: File get() = File(rootDir, "profiles")
    val accountDir: File get() = File(rootDir, "account")
    val avatarsDir: File get() = File(accountDir, "avatars")
    val ruleSetsDir: File get() = File(rootDir, "rulesets")
    val workDir: File get() = File(rootDir, "work")
    val binDir: File get() = File(rootDir, "bin")
    val proxyBackupFile: File get() = File(rootDir, "system-proxy-backup.json")

    companion object {
        fun defaultRoot(): File {
            val localAppData = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
            return if (localAppData != null) {
                File(localAppData, "Wisp")
            } else {
                File(System.getProperty("user.home"), ".wisp")
            }
        }
    }
}

object DesktopHttp {
    fun isLoopbackUrl(raw: String): Boolean {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return false
        val host = uri.host?.lowercase()?.removeSurrounding("[", "]") ?: return false
        if (host == "localhost" || host == "127.0.0.1" || host == "::1") return true
        // Clipboard classification runs on the UI thread. Never resolve arbitrary pasted names.
        if (':' !in host && !host.all { it.isDigit() || it == '.' }) return false
        val addr = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return false
        return addr.isLoopbackAddress
    }

    fun normalizeServerUrl(raw: String?): String? {
        val trimmed = raw?.trim()?.trimEnd('/') ?: return null
        if (trimmed.isEmpty()) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        if (uri.host.isNullOrBlank() || uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
            uri.port !in -1..65535 || uri.port == 0
        ) return null
        val https = uri.scheme.equals("https", true)
        val loopbackHttp = uri.scheme.equals("http", true) && isLoopbackUrl(trimmed)
        if (!https && !loopbackHttp) return null
        return trimmed
    }

    fun readLimitedText(body: ResponseBody, maxBytes: Long): String? {
        val declared = body.contentLength()
        if (declared > maxBytes) return null
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        body.byteStream().use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) return null
                out.write(buf, 0, n)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }
}
