package com.wisp.desktop.runtime

import com.wisp.desktop.data.DesktopPaths
import com.wisp.desktop.data.writeTextAtomic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.util.Base64
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@Serializable
data class SystemProxySnapshot(
    val proxyEnable: Int?,
    val proxyServer: String?,
    val proxyOverride: String?,
)

/**
 * Manages Windows per-user WinINet system proxy (no admin privileges required)
 * and restores the user's pre-existing proxy configuration on stop or crash recovery.
 */
class WindowsSystemProxy(
    private val paths: DesktopPaths,
    private val windows: Boolean = isWindows(),
    private val execute: (String, Map<String, String>) -> Pair<Int, String> = ::runPowerShell,
) {
    private val mutex = Mutex()
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    companion object {
        const val DEFAULT_BYPASS =
            "localhost;127.*;10.*;172.16.*;172.17.*;172.18.*;172.19.*;172.20.*;172.21.*;172.22.*;172.23.*;172.24.*;172.25.*;172.26.*;172.27.*;172.28.*;172.29.*;172.30.*;172.31.*;192.168.*;<local>"

        private val safeBypassEntry = Regex("""^[A-Za-z0-9.*:_/\[\]-]{1,128}$""")

        private val bypassSeparators = Regex("""[\r\n;,]+""")

        // Leave room for the defaults and JSON envelope in WISP_PROXY_SNAPSHOT
        // (Windows environment variables are limited to 32,767 characters).
        internal fun isValidCustomBypass(value: String): Boolean = value.length <= 32_000 &&
            bypassSeparators.splitToSequence(value).all { token ->
                val entry = token.trim()
                entry.isEmpty() || entry.equals("<local>", ignoreCase = true) || safeBypassEntry.matches(entry)
            }

        internal fun matches(snapshot: SystemProxySnapshot?, port: Int, customBypass: String): Boolean =
            snapshot?.proxyEnable == 1 && snapshot.proxyServer == "127.0.0.1:$port" &&
                snapshot.proxyOverride == buildBypassList(customBypass)

        fun isWindows(): Boolean = System.getProperty("os.name").orEmpty().contains("Windows", ignoreCase = true)

        /**
         * Safely merges user-configured extra bypass entries (newline, comma, or semicolon separated)
         * with [DEFAULT_BYPASS], preserving `<local>` at the end and rejecting control/quote chars.
         */
        fun buildBypassList(customExtra: String?): String {
            val base = DEFAULT_BYPASS.split(';').filter { it != "<local>" }
            val seen = LinkedHashSet<String>()
            val out = mutableListOf<String>()
            fun addUnique(entry: String) {
                val key = entry.lowercase()
                if (seen.add(key)) out += entry
            }
            base.forEach(::addUnique)
            val extraRaw = customExtra.orEmpty().trim()
            if (extraRaw.isNotEmpty()) {
                for (token in bypassSeparators.splitToSequence(extraRaw)) {
                    val clean = token.trim()
                    if (clean.isEmpty() || clean.equals("<local>", ignoreCase = true)) continue
                    if (safeBypassEntry.matches(clean)) addUnique(clean)
                }
            }
            out += "<local>"
            return out.joinToString(";")
        }
    }

    /** Restores any stale backup left behind by an unclean crash on previous launch. */
    suspend fun recoverIfNeeded(): Boolean = disable()

    suspend fun enable(port: Int, customBypass: String = ""): Boolean = withContext(Dispatchers.IO) {
        if (!windows || port !in 1024..65535 || !isValidCustomBypass(customBypass)) return@withContext false
        mutex.withLock {
            if (paths.proxyBackupFile.exists()) {
                if (loadBackupLocked() == null) return@withLock false
            } else {
                val snap = readCurrentLocked() ?: return@withLock false
                try {
                    writeTextAtomic(paths.proxyBackupFile, json.encodeToString(SystemProxySnapshot.serializer(), snap))
                } catch (_: Exception) {
                    return@withLock false
                }
            }
            val bypass = buildBypassList(customBypass)
            val ok = applyProxyLocked(SystemProxySnapshot(1, "127.0.0.1:$port", bypass))
            // The registry writes and WinINet notifications are not a single operation.
            if (!ok) restoreLocked()
            ok
        }
    }

    suspend fun disable(): Boolean = withContext(Dispatchers.IO) {
        if (!windows) return@withContext true
        mutex.withLock { restoreLocked() }
    }

    suspend fun setStartOnBoot(enabled: Boolean, command: String?): Boolean = withContext(Dispatchers.IO) {
        if (!windows) return@withContext false
        val script = if (enabled && !command.isNullOrBlank()) {
            """
            ${'$'}p = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run'
            Set-ItemProperty -Path ${'$'}p -Name 'Wisp' -Value ${'$'}env:WISP_BOOT_CMD
            """.trimIndent()
        } else {
            """
            ${'$'}p = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run'
            Remove-ItemProperty -Path ${'$'}p -Name 'Wisp' -ErrorAction SilentlyContinue
            """.trimIndent()
        }
        execute(script, mapOf("WISP_BOOT_CMD" to command.orEmpty())).first == 0
    }

    private fun restoreLocked(): Boolean {
        if (!paths.proxyBackupFile.exists()) return true
        val snap = loadBackupLocked() ?: return false
        return applyProxyLocked(snap) && paths.proxyBackupFile.delete()
    }

    private fun loadBackupLocked(): SystemProxySnapshot? = runCatching {
        if (paths.proxyBackupFile.isFile) {
            json.decodeFromString(SystemProxySnapshot.serializer(), paths.proxyBackupFile.readText(Charsets.UTF_8))
        } else null
    }.getOrNull()

    private fun readCurrentLocked(): SystemProxySnapshot? {
        val script = """
            ${'$'}k = Get-ItemProperty 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Internet Settings' -ErrorAction Stop
            ${'$'}obj = [PSCustomObject]@{
                proxyEnable = if (${'$'}null -ne ${'$'}k.ProxyEnable) { [int]${'$'}k.ProxyEnable } else { ${'$'}null }
                proxyServer = if (${'$'}null -ne ${'$'}k.ProxyServer) { [string]${'$'}k.ProxyServer } else { ${'$'}null }
                proxyOverride = if (${'$'}null -ne ${'$'}k.ProxyOverride) { [string]${'$'}k.ProxyOverride } else { ${'$'}null }
            }
            ${'$'}obj | ConvertTo-Json -Compress
        """.trimIndent()
        val (code, out) = execute(script, emptyMap())
        if (code != 0 || out.isBlank()) return null
        return runCatching { json.decodeFromString(SystemProxySnapshot.serializer(), out.trim()) }.getOrNull()
    }

    private fun applyProxyLocked(snapshot: SystemProxySnapshot): Boolean {
        val script = """
            ${'$'}reg = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Internet Settings'
            ${'$'}snap = ConvertFrom-Json -InputObject ${'$'}env:WISP_PROXY_SNAPSHOT
            foreach (${'$'}name in 'ProxyServer','ProxyOverride','ProxyEnable') {
                ${'$'}value = ${'$'}snap.${'$'}name
                if (${'$'}null -ne ${'$'}value) {
                    ${'$'}kind = if (${'$'}name -eq 'ProxyEnable') { 'DWord' } else { 'String' }
                    New-ItemProperty -Path ${'$'}reg -Name ${'$'}name -PropertyType ${'$'}kind -Value ${'$'}value -Force | Out-Null
                } elseif ((Get-Item ${'$'}reg).GetValueNames() -contains ${'$'}name) {
                    Remove-ItemProperty -Path ${'$'}reg -Name ${'$'}name
                }
            }
            Add-Type -TypeDefinition @"
            using System;
            using System.Runtime.InteropServices;
            public static class WispWinInet {
                [DllImport("wininet.dll", SetLastError = true)]
                public static extern bool InternetSetOption(IntPtr hInternet, int dwOption, IntPtr lpBuffer, int dwBufferLength);
            }
"@
            foreach (${'$'}option in 39,37) {
                if (![WispWinInet]::InternetSetOption([IntPtr]::Zero, ${'$'}option, [IntPtr]::Zero, 0)) {
                    throw 'WinINet refresh failed'
                }
            }
        """.trimIndent()
        val value = json.encodeToString(SystemProxySnapshot.serializer(), snapshot)
        return execute(script, mapOf("WISP_PROXY_SNAPSHOT" to value)).first == 0
    }
}

internal fun runPowerShell(script: String, extraEnv: Map<String, String>): Pair<Int, String> = runCatching {
    val command = "${'$'}ErrorActionPreference = 'Stop'; [Console]::OutputEncoding = [Text.UTF8Encoding]::new(0)\n$script"
    val encoded = Base64.getEncoder().encodeToString(command.toByteArray(Charsets.UTF_16LE))
    val pb = ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-EncodedCommand", encoded)
    pb.redirectError(ProcessBuilder.Redirect.DISCARD)
    pb.environment().putAll(extraEnv)
    val proc = pb.start()
    try {
        // Encoded commands never use stdin. Close the parent pipe now rather
        // than keeping a Windows handle open until Process is collected.
        proc.outputStream.close()
        // Drain while waiting: readText() on the caller would block the timeout itself.
        val output = FutureTask { proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() } }
        thread(isDaemon = true, name = "wisp-wininet-output") { output.run() }
        check(proc.waitFor(15, TimeUnit.SECONDS))
        proc.exitValue() to output.get(1, TimeUnit.SECONDS)
    } finally {
        try {
            // TerminateProcess is asynchronous; let a timed-out writer exit before rollback.
            if (proc.isAlive) proc.destroyForcibly().waitFor(2, TimeUnit.SECONDS)
        } finally {
            proc.inputStream.close()
        }
    }
}.getOrElse { -1 to "" }
