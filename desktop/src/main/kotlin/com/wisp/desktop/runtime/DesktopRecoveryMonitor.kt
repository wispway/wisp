package com.wisp.desktop.runtime

import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import java.io.Closeable
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Lightweight self-healing monitor that detects:
 * 1. Windows sleep/hibernate wake (`WM_POWERBROADCAST` via hidden message-only HWND, plus wall-clock drift fallback).
 * 2. Active physical network interface / IP fingerprint transitions (Wi-Fi <-> Ethernet <-> Hotspot).
 *
 * Debounces bursts and triggers [onRecover] so stale half-open TCP sockets are swept cleanly without manual toggle.
 */
class DesktopRecoveryMonitor(
    private val enabledProvider: () -> Boolean,
    private val onRecover: (reason: String) -> Unit,
    private val fingerprintProvider: () -> String = ::captureNetworkFingerprint,
    private val pollIntervalMs: Long = 4000L,
    private val cooldownMs: Long = 5000L,
) : Closeable {
    private val closed = AtomicBoolean(false)
    private val lastTriggerNs = AtomicLong(0L)
    @Volatile private var powerHwnd: WinDef.HWND? = null
    @Volatile private var powerThreadId: Int = 0
    @Volatile private var winProcRef: WinUser.WindowProc? = null
    private var pollThread: Thread? = null
    private var powerThread: Thread? = null

    fun start() {
        if (closed.get()) return
        if (WindowsSystemProxy.isWindows()) {
            startWinPowerListener()
        }
        startPollWatcher()
    }

    internal fun triggerIfEligible(reason: String, nowNs: Long = System.nanoTime()): Boolean {
        if (closed.get() || !enabledProvider()) return false
        val minGapNs = cooldownMs * 1_000_000L
        while (true) {
            val prev = lastTriggerNs.get()
            if (prev != 0L && nowNs - prev < minGapNs) return false
            if (lastTriggerNs.compareAndSet(prev, nowNs)) {
                runCatching { onRecover(reason) }
                return true
            }
        }
    }

    private fun startPollWatcher() {
        pollThread = thread(isDaemon = true, name = "wisp-net-recovery") {
            var lastFingerprint = runCatching { fingerprintProvider() }.getOrDefault("")
            var lastWall = System.currentTimeMillis()
            var lastMono = System.nanoTime()
            while (!closed.get()) {
                try {
                    Thread.sleep(pollIntervalMs)
                } catch (_: InterruptedException) {
                    break
                }
                if (closed.get()) break
                val nowWall = System.currentTimeMillis()
                val nowMono = System.nanoTime()
                val wallDelta = nowWall - lastWall
                val monoDelta = (nowMono - lastMono) / 1_000_000L
                lastWall = nowWall
                lastMono = nowMono

                // Clock jump > 15s relative to monotonic timer strongly indicates system sleep/resume.
                if (wallDelta - monoDelta > 15_000L) {
                    lastFingerprint = runCatching { fingerprintProvider() }.getOrDefault(lastFingerprint)
                    triggerIfEligible("sleep_resume")
                    continue
                }

                val currentFp = runCatching { fingerprintProvider() }.getOrDefault(lastFingerprint)
                if (currentFp.isNotEmpty() && lastFingerprint.isNotEmpty() && currentFp != lastFingerprint) {
                    lastFingerprint = currentFp
                    triggerIfEligible("network_change")
                } else if (currentFp.isNotEmpty()) {
                    lastFingerprint = currentFp
                }
            }
        }
    }

    private fun startWinPowerListener() {
        powerThread = thread(isDaemon = true, name = "wisp-win-power") {
            runCatching {
                val u32 = User32.INSTANCE
                val k32 = Kernel32.INSTANCE
                powerThreadId = k32.GetCurrentThreadId()
                val className = "WispPowerMsg_${System.nanoTime()}"
                val hInst = k32.GetModuleHandle(null)
                val proc = WinUser.WindowProc { hwnd, uMsg, wParam, lParam ->
                    if (uMsg == WM_POWERBROADCAST) {
                        val event = wParam.toInt()
                        if (event == PBT_APMRESUMEAUTOMATIC || event == PBT_APMRESUMESUSPEND) {
                            triggerIfEligible("power_resume")
                        }
                    }
                    u32.DefWindowProc(hwnd, uMsg, wParam, lParam)
                }
                winProcRef = proc
                val wndClass = WinUser.WNDCLASSEX().apply {
                    lpfnWndProc = proc
                    hInstance = hInst
                    lpszClassName = className
                }
                val atom = u32.RegisterClassEx(wndClass)
                if (atom.toInt() == 0) return@runCatching
                try {
                    val hwnd = u32.CreateWindowEx(
                        0,
                        className,
                        "WispPower",
                        0,
                        0, 0, 0, 0,
                        WinUser.HWND_MESSAGE,
                        null,
                        hInst,
                        null,
                    ) ?: return@runCatching
                    powerHwnd = hwnd
                    try {
                        val msg = WinUser.MSG()
                        while (!closed.get() && u32.GetMessage(msg, hwnd, 0, 0) > 0) {
                            u32.TranslateMessage(msg)
                            u32.DispatchMessage(msg)
                        }
                    } finally {
                        powerHwnd = null
                        u32.DestroyWindow(hwnd)
                    }
                } finally {
                    u32.UnregisterClass(className, hInst)
                    winProcRef = null
                }
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        pollThread?.interrupt()
        val hwnd = powerHwnd
        if (hwnd != null) {
            runCatching { User32.INSTANCE.PostMessage(hwnd, WinUser.WM_QUIT, WinDef.WPARAM(0), WinDef.LPARAM(0)) }
        }
        val tid = powerThreadId
        if (tid != 0) {
            runCatching { User32.INSTANCE.PostThreadMessage(tid, WinUser.WM_QUIT, WinDef.WPARAM(0), WinDef.LPARAM(0)) }
        }
    }

    companion object {
        private const val WM_POWERBROADCAST = 0x0218
        private const val PBT_APMRESUMESUSPEND = 0x0007
        private const val PBT_APMRESUMEAUTOMATIC = 0x0012

        fun captureNetworkFingerprint(): String = runCatching {
            val entries = NetworkInterface.getNetworkInterfaces()?.asSequence().orEmpty()
                .filter { ni ->
                    runCatching { ni.isUp && !ni.isLoopback && !ni.isVirtual }.getOrDefault(false) &&
                        !isIgnoredAdapter("${ni.name} ${ni.displayName}")
                }
                .mapNotNull { ni ->
                    val addrs = ni.inetAddresses.asSequence()
                        .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                        .map(InetAddress::getHostAddress)
                        .sorted()
                        .toList()
                    if (addrs.isEmpty()) null else "${ni.name}=${addrs.joinToString(",")}"
                }
                .sorted()
                .toList()
            entries.joinToString("|")
        }.getOrDefault("")

        internal fun isIgnoredAdapter(label: String): Boolean {
            val l = label.lowercase()
            return l.contains("wintun") || l.contains("sing-box") || l.contains("vethernet") ||
                l.contains("vmware") || l.contains("virtualbox") || l.contains("tailscale") ||
                l.contains("utun") || l.contains("loopback")
        }
    }
}
