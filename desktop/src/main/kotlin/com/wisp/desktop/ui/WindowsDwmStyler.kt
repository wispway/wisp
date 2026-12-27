package com.wisp.desktop.ui

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import java.awt.EventQueue
import java.awt.Window

/**
 * Native Windows 11 DWM window decoration helper.
 * Applies hardware-antialiased rounded corners (`DWMWA_WINDOW_CORNER_PREFERENCE`),
 * native soft drop shadow, dark/light immersive border harmonization, and crisp border tint
 * on opaque undecorated windows — completely eliminating Skiko `transparent=true` black corner triangles.
 */
object WindowsDwmStyler {
    private const val DWMWA_USE_IMMERSIVE_DARK_MODE = 20
    private const val DWMWA_WINDOW_CORNER_PREFERENCE = 33
    private const val DWMWA_BORDER_COLOR = 34

    private const val DWMWCP_DONOTROUND = 1
    private const val DWMWCP_ROUND = 2
    private const val DWMWCP_ROUNDSMALL = 3

    private interface DwmApi : StdCallLibrary {
        fun DwmSetWindowAttribute(
            hwnd: HWND,
            dwAttribute: Int,
            pvAttribute: Pointer,
            cbAttribute: Int,
        ): Int
    }

    private val dwm: DwmApi? by lazy {
        if (!System.getProperty("os.name").orEmpty().contains("Windows", ignoreCase = true)) {
            null
        } else {
            runCatching { Native.load("dwmapi", DwmApi::class.java) }.getOrNull()
        }
    }

    /**
     * Styles a displayable AWT Window with native Windows 11 rounded corners and subtle border tint.
     * Older Windows builds can apply dark mode but ignore unsupported corner/border attributes.
     */
    fun apply(
        window: Window,
        dark: Boolean,
        rounded: Boolean = true,
        smallRadius: Boolean = false,
    ) {
        // Keep peer lookup and use on the EDT, serialized with disposal.
        if (!EventQueue.isDispatchThread() || !window.isDisplayable) return
        val api = dwm ?: return
        runCatching {
            val ptr = Native.getComponentPointer(window) ?: return
            val hwnd = HWND(ptr)

            val darkRef = IntByReference(if (dark) 1 else 0)
            api.DwmSetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, darkRef.pointer, 4)

            val cornerPref = when {
                !rounded -> DWMWCP_DONOTROUND
                smallRadius -> DWMWCP_ROUNDSMALL
                else -> DWMWCP_ROUND
            }
            val cornerRef = IntByReference(cornerPref)
            api.DwmSetWindowAttribute(hwnd, DWMWA_WINDOW_CORNER_PREFERENCE, cornerRef.pointer, 4)

            // COLORREF is 0x00BBGGRR: crisp subtle glass rim harmonized with Light/Dark shell
            val borderColorRef = if (dark) 0x00332A22 else 0x00E4DDD6
            val borderRef = IntByReference(borderColorRef)
            api.DwmSetWindowAttribute(hwnd, DWMWA_BORDER_COLOR, borderRef.pointer, 4)
        }
    }
}
