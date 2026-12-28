package com.wisp.desktop.runtime

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.win32.StdCallLibrary
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class HotkeySpec(
    val modifiers: Int,
    val vkCode: Int,
    val normalized: String,
) {
    companion object {
        const val MOD_ALT = 0x0001
        const val MOD_CONTROL = 0x0002
        const val MOD_SHIFT = 0x0004
        const val MOD_WIN = 0x0008
        const val MOD_NOREPEAT = 0x4000

        /**
         * Parses expressions such as `Ctrl+Alt+P`, `Ctrl+Shift+M`, `Alt+F9`.
         * Requires at least one modifier key to avoid hijacking ordinary typing keys.
         */
        fun parse(raw: String): HotkeySpec? {
            val tokens = raw.split('+').map { it.trim() }.filter { it.isNotEmpty() }
            if (tokens.size < 2) return null
            var mods = 0
            var keyToken: String? = null
            for (t in tokens) {
                when (t.lowercase()) {
                    "ctrl", "control" -> mods = mods or MOD_CONTROL
                    "alt" -> mods = mods or MOD_ALT
                    "shift" -> mods = mods or MOD_SHIFT
                    "win", "meta", "super" -> mods = mods or MOD_WIN
                    else -> {
                        if (keyToken != null) return null
                        keyToken = t.uppercase()
                    }
                }
            }
            if (mods == 0 || keyToken == null) return null
            val vk = parseVirtualKey(keyToken) ?: return null
            val normParts = buildList {
                if ((mods and MOD_CONTROL) != 0) add("Ctrl")
                if ((mods and MOD_ALT) != 0) add("Alt")
                if ((mods and MOD_SHIFT) != 0) add("Shift")
                if ((mods and MOD_WIN) != 0) add("Win")
                add(keyToken)
            }
            return HotkeySpec(mods or MOD_NOREPEAT, vk, normParts.joinToString("+"))
        }

        private fun parseVirtualKey(key: String): Int? = when {
            key.length == 1 && key[0] in 'A'..'Z' -> key[0].code
            key.length == 1 && key[0] in '0'..'9' -> key[0].code
            key.startsWith("F") && key.length in 2..3 -> {
                val n = key.substring(1).toIntOrNull()
                if (n != null && n in 1..12) 0x70 + (n - 1) else null
            }
            else -> null
        }
    }
}

enum class DesktopHotkeyAction(val id: Int) {
    TOGGLE_PROXY(101),
    CYCLE_MODE(102),
    TOGGLE_WINDOW(103),
}

private interface User32HotKey : StdCallLibrary {
    fun RegisterHotKey(hWnd: Pointer?, id: Int, fsModifiers: Int, vk: Int): Boolean
    fun UnregisterHotKey(hWnd: Pointer?, id: Int): Boolean

    companion object {
        val INSTANCE: User32HotKey = Native.load("user32", User32HotKey::class.java)
    }
}

/**
 * Zero-polling Windows global hotkey listener backed by Win32 RegisterHotKey + GetMessageW.
 * Sleeps in kernel GetMessageW with 0% idle CPU and cleanly unregisters all bindings on reconfiguration or exit.
 */
class WindowsGlobalHotkeyManager(
    private val onAction: (DesktopHotkeyAction) -> Unit,
) {
    private val lock = Any()
    private val running = AtomicBoolean(false)
    private val nativeThreadId = AtomicInteger(0)
    private var worker: Thread? = null

    fun applyBindings(
        enabled: Boolean,
        bindings: Map<DesktopHotkeyAction, String>,
    ): Map<DesktopHotkeyAction, Boolean> {
        stopWorker()
        if (!enabled || !isWindowsOs()) return emptyMap()
        val parsed = bindings.mapNotNull { (action, expr) ->
            HotkeySpec.parse(expr)?.let { action to it }
        }
        if (parsed.isEmpty()) return emptyMap()

        val result = java.util.concurrent.ConcurrentHashMap<DesktopHotkeyAction, Boolean>()
        val readyLatch = java.util.concurrent.CountDownLatch(1)
        running.set(true)
        val t = Thread({
            val tid = Kernel32.INSTANCE.GetCurrentThreadId()
            nativeThreadId.set(tid)
            val registered = mutableListOf<Int>()
            try {
                for ((action, spec) in parsed) {
                    val ok = runCatching {
                        User32HotKey.INSTANCE.RegisterHotKey(null, action.id, spec.modifiers, spec.vkCode)
                    }.getOrDefault(false)
                    result[action] = ok
                    if (ok) registered += action.id
                }
            } finally {
                readyLatch.countDown()
            }
            if (registered.isEmpty()) return@Thread
            try {
                val msg = WinUser.MSG()
                while (running.get()) {
                    val ret = User32.INSTANCE.GetMessage(msg, null, 0, 0)
                    if (ret <= 0) break
                    if (msg.message == WinUser.WM_HOTKEY) {
                        val id = msg.wParam.toInt()
                        DesktopHotkeyAction.entries.firstOrNull { it.id == id }?.let { act ->
                            runCatching { onAction(act) }
                        }
                    }
                }
            } finally {
                for (id in registered) {
                    runCatching { User32HotKey.INSTANCE.UnregisterHotKey(null, id) }
                }
                nativeThreadId.set(0)
            }
        }, "wisp-global-hotkeys").apply { isDaemon = true }

        synchronized(lock) { worker = t }
        t.start()
        readyLatch.await(1500L, java.util.concurrent.TimeUnit.MILLISECONDS)
        return result.toMap()
    }

    fun close() {
        stopWorker()
    }

    private fun stopWorker() {
        running.set(false)
        val prev = synchronized(lock) {
            val w = worker
            worker = null
            w
        }
        val tid = nativeThreadId.getAndSet(0)
        if (tid != 0) {
            runCatching { User32.INSTANCE.PostThreadMessage(tid, WinUser.WM_QUIT, null, null) }
        }
        if (prev != null && prev !== Thread.currentThread()) {
            runCatching { prev.join(600L) }
        }
    }

    private fun isWindowsOs(): Boolean = System.getProperty("os.name").orEmpty().contains("Windows", ignoreCase = true)
}
