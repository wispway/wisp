package com.wisp.desktop.runtime

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import com.sun.jna.win32.W32APIOptions
import java.io.File

/**
 * Native Windows privilege inspection and UAC elevation helper for TUN mode.
 */
object WindowsPrivilege {
    private interface Advapi32Token : StdCallLibrary {
        fun OpenProcessToken(processHandle: WinNT.HANDLE, desiredAccess: Int, tokenHandle: WinNT.HANDLEByReference): Boolean
        fun GetTokenInformation(
            tokenHandle: WinNT.HANDLE,
            tokenInformationClass: Int,
            tokenInformation: Pointer,
            tokenInformationLength: Int,
            returnLength: IntByReference,
        ): Boolean
    }

    private interface Shell32RunAs : StdCallLibrary {
        fun ShellExecuteW(
            hwnd: Pointer?,
            lpOperation: String,
            lpFile: String,
            lpParameters: String?,
            lpDirectory: String?,
            nShowCmd: Int,
        ): Pointer?
    }

    private val advapi32: Advapi32Token by lazy { Native.load("advapi32", Advapi32Token::class.java, W32APIOptions.DEFAULT_OPTIONS) }
    private val shell32: Shell32RunAs by lazy { Native.load("shell32", Shell32RunAs::class.java, W32APIOptions.UNICODE_OPTIONS) }
    private const val TOKEN_ELEVATION_CLASS = 20

    private val cachedElevation: Boolean by lazy { queryElevation() }

    fun isElevated(): Boolean = cachedElevation

    internal fun canSetTun(
        enable: Boolean,
        elevated: Boolean = isElevated(),
        tunServiceReady: Boolean = false,
    ): Boolean = !enable || elevated || tunServiceReady

    internal fun queryElevation(): Boolean {
        if (!Platform.isWindows()) return false
        return runCatching {
            val tokenRef = WinNT.HANDLEByReference()
            if (!advapi32.OpenProcessToken(
                    Kernel32.INSTANCE.GetCurrentProcess(),
                    WinNT.TOKEN_QUERY,
                    tokenRef,
                )
            ) return@runCatching false
            val token = tokenRef.value ?: return@runCatching false
            try {
                val info = Memory(4L)
                val returned = IntByReference()
                val ok = advapi32.GetTokenInformation(
                    token,
                    TOKEN_ELEVATION_CLASS,
                    info,
                    4,
                    returned,
                )
                ok && info.getInt(0L) != 0
            } finally {
                Kernel32.INSTANCE.CloseHandle(token)
            }
        }.getOrDefault(false)
    }

    internal fun resolvePackagedExecutable(): File? {
        val raw = ProcessHandle.current().info().command().orElse(null) ?: return null
        val file = File(raw)
        val name = file.name.lowercase()
        if (!file.isFile || !name.endsWith(".exe")) return null
        if (name == "java.exe" || name == "javaw.exe") return null
        return file
    }

    fun relaunchElevated(): Result<Unit> = runCatching {
        if (!Platform.isWindows()) error("仅支持 Windows 提权")
        val exe = resolvePackagedExecutable()
            ?: error("当前为开发运行模式，请使用打包后的 Wisp.exe 或以管理员终端运行")
        val result = shell32.ShellExecuteW(
            null,
            "runas",
            exe.absolutePath,
            "--enable-tun",
            exe.parentFile?.absolutePath,
            WinUser.SW_SHOWNORMAL,
        )
        // ShellExecuteW returns an HINSTANCE > 32 on success.
        val code = Pointer.nativeValue(result)
        if (code <= 32L) error("已取消或未能获取管理员权限")
    }
}
