package com.wisp.desktop.ui

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import java.awt.EventQueue
import java.awt.Window
import java.awt.geom.RoundRectangle2D

/**
 * Native Windows 10 / 11 DWM & window-region styling helper.
 * - Windows 11 (22000+): applies hardware-antialiased DWM rounded corners (`DWMWA_WINDOW_CORNER_PREFERENCE`),
 *   native soft drop shadow, and harmonized border tint.
 * - Windows 10 (<22000): falls back to Win32 `SetWindowRgn` via AWT `window.shape = RoundRectangle2D`
 *   on an opaque (`transparent = false`) window — giving true rounded outer corners with ZERO black corner triangles.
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
     * Styles a displayable AWT Window. Returns `true` if Windows 11 native DWM rounding succeeded,
     * or `false` if AWT `RoundRectangle2D` region clipping was used (Windows 10 / fallback).
     */
    fun apply(
        window: Window,
        dark: Boolean,
        rounded: Boolean = true,
        smallRadius: Boolean = false,
    ): Boolean {
        if (!EventQueue.isDispatchThread() || !window.isDisplayable) return false
        var nativeRounded = false
        val api = dwm
        if (api != null) {
            runCatching {
                val ptr = Native.getComponentPointer(window) ?: return@runCatching
                val hwnd = HWND(ptr)

                val darkRef = IntByReference(if (dark) 1 else 0)
                api.DwmSetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, darkRef.pointer, 4)

                val cornerPref = when {
                    !rounded -> DWMWCP_DONOTROUND
                    smallRadius -> DWMWCP_ROUNDSMALL
                    else -> DWMWCP_ROUND
                }
                val cornerRef = IntByReference(cornerPref)
                val hrCorner = api.DwmSetWindowAttribute(hwnd, DWMWA_WINDOW_CORNER_PREFERENCE, cornerRef.pointer, 4)
                nativeRounded = hrCorner == 0

                val borderColorRef = if (dark) 0x00332A22 else 0x00E4DDD6
                val borderRef = IntByReference(borderColorRef)
                api.DwmSetWindowAttribute(hwnd, DWMWA_BORDER_COLOR, borderRef.pointer, 4)
            }
        }

        // On Windows 10 (where DWMWA_WINDOW_CORNER_PREFERENCE returns non-zero), apply exact
        // Win32 window-region clipping so rounded corners work cleanly with zero dark corner boxes.
        runCatching {
            if (!rounded || nativeRounded) {
                if (window.shape != null) window.shape = null
            } else if (window.width > 0 && window.height > 0) {
                val arc = if (smallRadius) 22.0 else 28.0
                window.shape = RoundRectangle2D.Double(
                    0.0,
                    0.0,
                    window.width.toDouble(),
                    window.height.toDouble(),
                    arc,
                    arc,
                )
            }
        }
        return nativeRounded
    }
}
