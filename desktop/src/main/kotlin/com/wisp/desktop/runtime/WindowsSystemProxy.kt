package com.wisp.desktop.runtime

import com.wisp.core.model.WispJson
import com.wisp.desktop.data.DesktopPaths
import com.wisp.desktop.data.writeTextAtomic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.util.concurrent.TimeUnit

@Serializable
data class SystemProxySnapshot(
    val proxyEnable: Int = 0,
    val proxyServer: String = "",
    val proxyOverride: String = "",
)

/**
 * Manages Windows per-user WinINet system proxy (no admin privileges required)
 * and restores the user's pre-existing proxy configuration on stop or crash recovery.
 */
class WindowsSystemProxy(private val paths: DesktopPaths) {
    private val mutex = Mutex()
    @Volatile
    private var activeByWisp = false

    companion object {
        const val DEFAULT_BYPASS =
            "localhost;127.*;10.*;172.16.*;172.17.*;172.18.*;172.19.*;172.20.*;172.21.*;172.22.*;172.23.*;172.24.*;172.25.*;172.26.*;172.27.*;172.28.*;172.29.*;172.30.*;172.31.*;192.168.*;<local>"

        fun isWindows(): Boolean = System.getProperty("os.name").orEmpty().contains("Windows", ignoreCase = true)
    }

    /** Restores any stale backup left behind by an unclean crash on previous launch. */
    suspend fun recoverIfNeeded() {
        if (!isWindows()) return
        mutex.withLock {
            if (paths.proxyBackupFile.isFile) {
                restoreLocked()
            }
        }
    }

    suspend fun enable(port: Int): Boolean = withContext(Dispatchers.IO) {
        if (!isWindows() || port !in 1024..65535) return@withContext false
        mutex.withLock {
            if (!paths.proxyBackupFile.isFile) {
                val snap = readCurrentLocked() ?: SystemProxySnapshot()
                runCatching {
                    writeTextAtomic(paths.proxyBackupFile, WispJson.compact.encodeToString(SystemProxySnapshot.serializer(), snap))
                }
            }
            val server = "127.0.0.1:$port"
            val ok = applyProxyLocked(enable = 1, server = server, bypass = DEFAULT_BYPASS)
            if (ok) activeByWisp = true
            ok
        }
    }

    suspend fun disable(): Boolean = withContext(Dispatchers.IO) {
        if (!isWindows()) return@withContext true
        mutex.withLock {
            restoreLocked()
        }
    }

    /** Synchronous best-effort cleanup for JVM shutdown hook. */
    fun disableBlockingOnShutdown() {
        if (!isWindows()) return
        if (!activeByWisp && !paths.proxyBackupFile.isFile) return
        runCatching {
            val snap = loadBackupLocked()
            if (snap != null) {
                applyProxyLocked(snap.proxyEnable, snap.proxyServer, snap.proxyOverride)
            } else {
                applyProxyLocked(0, "", "")
            }
            paths.proxyBackupFile.delete()
            activeByWisp = false
        }
    }

    suspend fun setStartOnBoot(enabled: Boolean, command: String?): Boolean = withContext(Dispatchers.IO) {
        if (!isWindows()) return@withContext false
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
        runPowerShell(script, mapOf("WISP_BOOT_CMD" to command.orEmpty())).first == 0
    }

    private fun restoreLocked(): Boolean {
        val snap = loadBackupLocked()
        val ok = if (snap != null) {
            applyProxyLocked(snap.proxyEnable, snap.proxyServer, snap.proxyOverride)
        } else if (activeByWisp) {
            applyProxyLocked(0, "", "")
        } else {
            true
        }
        if (ok) {
            paths.proxyBackupFile.delete()
            activeByWisp = false
        }
        return ok
    }

    private fun loadBackupLocked(): SystemProxySnapshot? = runCatching {
        if (paths.proxyBackupFile.isFile) {
            WispJson.json.decodeFromString(SystemProxySnapshot.serializer(), paths.proxyBackupFile.readText(Charsets.UTF_8))
        } else null
    }.getOrNull()

    private fun readCurrentLocked(): SystemProxySnapshot? {
        val script = """
            ${'$'}k = Get-ItemProperty 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Internet Settings' -ErrorAction SilentlyContinue
            ${'$'}obj = [PSCustomObject]@{
                proxyEnable = if (${'$'}null -ne ${'$'}k.ProxyEnable) { [int]${'$'}k.ProxyEnable } else { 0 }
                proxyServer = if (${'$'}null -ne ${'$'}k.ProxyServer) { [string]${'$'}k.ProxyServer } else { '' }
                proxyOverride = if (${'$'}null -ne ${'$'}k.ProxyOverride) { [string]${'$'}k.ProxyOverride } else { '' }
            }
            ${'$'}obj | ConvertTo-Json -Compress
        """.trimIndent()
        val (code, out) = runPowerShell(script)
        if (code != 0 || out.isBlank()) return null
        return runCatching { WispJson.json.decodeFromString(SystemProxySnapshot.serializer(), out.trim()) }.getOrNull()
    }

    private fun applyProxyLocked(enable: Int, server: String, bypass: String): Boolean {
        val script = """
            ${'$'}reg = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Internet Settings'
            Set-ItemProperty -Path ${'$'}reg -Name ProxyEnable -Type DWord -Value ([int]${'$'}env:WISP_PROXY_ENABLE)
            if (${'$'}env:WISP_PROXY_SERVER -ne '') {
                Set-ItemProperty -Path ${'$'}reg -Name ProxyServer -Type String -Value ${'$'}env:WISP_PROXY_SERVER
            } elseif ([int]${'$'}env:WISP_PROXY_ENABLE -eq 0) {
                Remove-ItemProperty -Path ${'$'}reg -Name ProxyServer -ErrorAction SilentlyContinue
            }
            if (${'$'}env:WISP_PROXY_BYPASS -ne '') {
                Set-ItemProperty -Path ${'$'}reg -Name ProxyOverride -Type String -Value ${'$'}env:WISP_PROXY_BYPASS
            }
            Add-Type -TypeDefinition @"
            using System;
            using System.Runtime.InteropServices;
            public static class WispWinInet {
                [DllImport("wininet.dll", SetLastError = true)]
                public static extern bool InternetSetOption(IntPtr hInternet, int dwOption, IntPtr lpBuffer, int dwBufferLength);
            }
"@ -ErrorAction SilentlyContinue
            [WispWinInet]::InternetSetOption([IntPtr]::Zero, 39, [IntPtr]::Zero, 0) | Out-Null
            [WispWinInet]::InternetSetOption([IntPtr]::Zero, 37, [IntPtr]::Zero, 0) | Out-Null
        """.trimIndent()
        val (code, _) = runPowerShell(
            script,
            mapOf(
                "WISP_PROXY_ENABLE" to enable.toString(),
                "WISP_PROXY_SERVER" to server,
                "WISP_PROXY_BYPASS" to bypass,
            ),
        )
        return code == 0
    }

    private fun runPowerShell(script: String, extraEnv: Map<String, String> = emptyMap()): Pair<Int, String> {
        return runCatching {
            val pb = ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", script)
            pb.redirectErrorStream(true)
            pb.environment().putAll(extraEnv)
            val proc = pb.start()
            val out = proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (!proc.waitFor(8, TimeUnit.SECONDS)) {
                proc.destroyForcibly()
                return -1 to ""
            }
            proc.exitValue() to out
        }.getOrElse { -1 to "" }
    }
}
