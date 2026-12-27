package com.wisp.desktop.runtime

import com.sun.jna.Platform
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import com.wisp.desktop.data.DesktopSettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Manage the per-user Run value without command-line quoting or a child process. */
object WindowsStartupManager {
    private const val RUN_KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Run"
    private const val VALUE_NAME = "Wisp"
    private val mutex = Mutex()

    internal fun buildStartupCommand(executablePath: String): String? {
        val clean = executablePath.trim()
        if ('"' in clean || '\r' in clean || '\n' in clean) return null
        val path = clean.replace('/', '\\')
        if (!path.matches(Regex("""[A-Za-z]:\\.*""")) || !path.substringAfterLast('\\').equals("Wisp.exe", true)) return null
        return "\"$path\" --minimized"
    }

    private fun currentValue(): String? {
        val root = WinReg.HKEY_CURRENT_USER
        return if (Advapi32Util.registryValueExists(root, RUN_KEY, VALUE_NAME)) {
            Advapi32Util.registryGetStringValue(root, RUN_KEY, VALUE_NAME)
        } else null
    }

    private fun writeValue(value: String?) {
        val root = WinReg.HKEY_CURRENT_USER
        if (value == null) {
            Advapi32Util.registryDeleteValue(root, RUN_KEY, VALUE_NAME)
        } else {
            if (!Advapi32Util.registryKeyExists(root, RUN_KEY)) Advapi32Util.registryCreateKey(root, RUN_KEY)
            Advapi32Util.registrySetStringValue(root, RUN_KEY, VALUE_NAME, value)
        }
    }

    suspend fun setEnabled(enabled: Boolean, settings: DesktopSettingsStore): Result<Unit> {
        if (!Platform.isWindows()) return Result.failure(UnsupportedOperationException("仅支持 Windows 开机自启"))
        val command = if (enabled) {
            val exe = runCatching { ProcessHandle.current().info().command().orElse(null) }.getOrNull()
            exe?.let(::buildStartupCommand)
                ?: return Result.failure(IllegalStateException("请使用打包后的 Wisp.exe 开启开机自启"))
        } else null
        return applyChange(command, ::currentValue, ::writeValue) {
            settings.update { it.copy(startOnBoot = enabled) }
        }
    }

    // Closing or reopening Settings must not split or interleave registry and file commits.
    internal suspend fun applyChange(
        command: String?,
        read: () -> String?,
        write: (String?) -> Unit,
        save: suspend () -> Boolean,
    ): Result<Unit> = mutex.withLock {
        withContext(Dispatchers.IO + NonCancellable) {
            runCatching {
                val previous = read()
                if (previous != command) write(command)
                var committed = false
                try {
                    committed = save()
                    check(committed) { "保存开机自启状态失败" }
                } finally {
                    if (!committed && previous != command) write(previous)
                }
            }
        }
    }
}
