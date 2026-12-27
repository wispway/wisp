package com.wisp.desktop.ui

import androidx.compose.ui.awt.ComposeWindow
import com.wisp.desktop.data.TrayStyle
import com.wisp.desktop.workArea
import java.awt.Point
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.WindowConstants

internal fun trayPopoverBounds(point: Point, style: TrayStyle, area: Rectangle): Rectangle {
    val size = trayPopoverSize(style)
    val width = minOf(size.width.value.toInt(), (area.width - 20).coerceAtLeast(1))
    val height = minOf(size.height.value.toInt(), (area.height - 20).coerceAtLeast(1))
    val pos = computeTrayPopoverLocation(point, width, height, area)
    return Rectangle(pos.x, pos.y, width, height)
}

/** One owner per keyed popover. A late native event must not close its replacement. */
internal class TrayPopoverWindow(
    private val isDarkProvider: () -> Boolean = { false },
    private val dismiss: () -> Unit,
) : WindowAdapter() {
    private var owner: Window? = null
    // A window denied foreground activation will never receive WINDOW_LOST_FOCUS.
    private val activationTimeout = Timer(750) {
        if (owner?.isFocused == false) dismiss()
    }.apply { isRepeats = false }

    fun create(anchor: TrayAnchor, style: TrayStyle): ComposeWindow {
        check(SwingUtilities.isEventDispatchThread())
        val gc = anchor.configuration
        val area = workArea(gc.bounds, Toolkit.getDefaultToolkit().getScreenInsets(gc))
        // Opaque window + native Windows 11 DWM rounded corners (DWMWCP_ROUND) eliminates
        // Skiko transparent=true black corner artifacts and gives native Win11 drop shadows.
        return ComposeWindow(gc).apply {
            type = Window.Type.UTILITY
            title = "Wisp Tray"
            defaultCloseOperation = WindowConstants.DO_NOTHING_ON_CLOSE
            isUndecorated = true
            isTransparent = false
            isResizable = false
            isAlwaysOnTop = true
            bounds = trayPopoverBounds(anchor.point, style, area)
            this@TrayPopoverWindow.owner = this
            addWindowListener(this@TrayPopoverWindow)
            addWindowFocusListener(this@TrayPopoverWindow)
        }
    }

    override fun windowOpened(e: WindowEvent) {
        if (e.window !== owner || !e.window.isShowing) return
        WindowsDwmStyler.apply(e.window, dark = isDarkProvider(), rounded = true)
        e.window.toFront()
        e.window.requestFocus()
        if (!e.window.isFocused) activationTimeout.restart()
    }

    override fun windowGainedFocus(e: WindowEvent) {
        if (e.window === owner) activationTimeout.stop()
    }

    override fun windowLostFocus(e: WindowEvent) = windowClosing(e)

    override fun windowClosing(e: WindowEvent) {
        if (e.window === owner) dismiss()
    }

    fun dispose(window: ComposeWindow) {
        check(SwingUtilities.isEventDispatchThread())
        owner = null
        activationTimeout.stop()
        window.removeWindowFocusListener(this)
        window.removeWindowListener(this)
        window.dispose()
    }
}
