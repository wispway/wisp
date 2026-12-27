package com.wisp.desktop.runtime

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Manages Windows sign-in autostart via `HKCU\Software\Microsoft\Windows\CurrentVersion\Run` (`Wisp`).
 * Launches the packaged `Wisp.exe` with `--minimized` so boot start silently docks in the system tray.
 */
object WindowsStartupManager {
    internal const val RUN_KEY = "HKCU:\\Software\\Microsoft\\Windows\\CurrentVersion\\Run"
    internal const val VALUE_NAME = "Wisp"

    internal fun buildStartupCommand(executablePath: String): String? {
        val clean = executablePath.trim()
        if (clean.isEmpty()) return null
        val file = File(clean)
        val nameLower = file.name.lowercase(Locale.US)
        // Never register raw java.exe/javaw.exe from IDE/Gradle dev runs as a startup app.
        if (nameLower == "java.exe" || nameLower == "javaw.exe") return null
        if (!nameLower.endsWith(".exe")) return null
        return "\"${file.absolutePath}\" --minimized"
    }

    internal fun currentExecutablePath(): String? =
        runCatching { ProcessHandle.current().info().command().orElse(null) }.getOrNull()

    suspend fun setEnabled(enabled: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        if (!System.getProperty("os.name").orEmpty().contains("Windows", ignoreCase = true)) {
            return@withContext Result.failure(UnsupportedOperationException("仅支持 Windows 开机自启"))
        }
        val script = if (enabled) {
            val exe = currentExecutablePath()
            val cmd = exe?.let(::buildStartupCommand)
                ?: return@withContext Result.failure(IllegalStateException("请使用打包后的 Wisp.exe 开启开机自启"))
            val escaped = cmd.replace("'", "''")
            "New-ItemProperty -Path '$RUN_KEY' -Name '$VALUE_NAME' -PropertyType String -Value '$escaped' -Force | Out-Null"
        } else {
            "Remove-ItemProperty -Path '$RUN_KEY' -Name '$VALUE_NAME' -ErrorAction SilentlyContinue"
        }
        runPowerShell(script)
    }

    private fun runPowerShell(script: String): Result<Unit> = runCatching {
        val proc = ProcessBuilder(
            "powershell.exe",
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy",
            "Bypass",
            "-Command",
            script,
        ).redirectErrorStream(true).start()
        val output = proc.inputStream.bufferedReader(Charsets.UTF_8).readText()
        val finished = proc.waitFor(10, TimeUnit.SECONDS)
        if (!finished) {
            proc.destroyForcibly()
            error("修改开机自启超时")
        }
        if (proc.exitValue() != 0) {
            error(output.trim().ifBlank { "修改 Windows 启动项失败" })
        }
    }
}
