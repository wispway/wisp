package com.wisp.desktop.ui

import androidx.compose.ui.awt.ComposeWindow
import com.wisp.desktop.data.TrayStyle
import com.wisp.desktop.workArea
import java.awt.GraphicsEnvironment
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

/**
 * Persistent pre-warmed ComposeWindow owner for the Windows tray popover.
 * Reuses a single HWND + Skiko surface across right-clicks (only toggling visibility & bounds)
 * to eliminate the 150–400ms cold-window creation stutter on every tray click.
 */
internal class TrayPopoverWindow(private val dismiss: (TrayAnchor) -> Unit) : WindowAdapter() {
    private var owner: Window? = null
    private var activeAnchor: TrayAnchor? = null
    private var lastAppliedAnchor: TrayAnchor? = null
    private var lastAppliedStyle: TrayStyle? = null

    // A window denied foreground activation will never receive WINDOW_LOST_FOCUS.
    private val activationTimeout = Timer(750) {
        val anchor = activeAnchor ?: return@Timer
        if (owner?.isFocused == false) dismiss(anchor)
    }.apply { isRepeats = false }

    fun create(initialStyle: TrayStyle): ComposeWindow {
        check(SwingUtilities.isEventDispatchThread())
        val gc = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
        val size = trayPopoverSize(initialStyle)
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
            setSize(size.width.value.toInt(), size.height.value.toInt())
            this@TrayPopoverWindow.owner = this
            addWindowListener(this@TrayPopoverWindow)
            addWindowFocusListener(this@TrayPopoverWindow)
        }
    }

    fun sync(window: ComposeWindow, anchor: TrayAnchor?, style: TrayStyle) {
        check(SwingUtilities.isEventDispatchThread())
        if (window !== owner) return
        if (anchor == null) {
            activeAnchor = null
            lastAppliedAnchor = null
            activationTimeout.stop()
            return
        }
        activeAnchor = anchor
        val gc = anchor.configuration
        val area = workArea(gc.bounds, Toolkit.getDefaultToolkit().getScreenInsets(gc))
        val target = trayPopoverBounds(anchor.point, style, area)
        if (window.bounds != target) {
            window.bounds = target
        }
        if (anchor !== lastAppliedAnchor || style != lastAppliedStyle) {
            lastAppliedAnchor = anchor
            lastAppliedStyle = style
            SwingUtilities.invokeLater {
                if (window === owner && activeAnchor === anchor && window.isShowing) {
                    window.toFront()
                    window.requestFocus()
                    if (!window.isFocused) activationTimeout.restart()
                }
            }
        }
    }

    override fun windowOpened(e: WindowEvent) {
        if (e.window !== owner || activeAnchor == null || !e.window.isShowing) return
        e.window.toFront()
        e.window.requestFocus()
        if (!e.window.isFocused) activationTimeout.restart()
    }

    override fun windowGainedFocus(e: WindowEvent) {
        if (e.window === owner) activationTimeout.stop()
    }

    override fun windowLostFocus(e: WindowEvent) = windowClosing(e)

    override fun windowClosing(e: WindowEvent) {
        val anchor = activeAnchor ?: return
        if (e.window === owner) dismiss(anchor)
    }

    fun dispose(window: ComposeWindow) {
        check(SwingUtilities.isEventDispatchThread())
        owner = null
        activeAnchor = null
        lastAppliedAnchor = null
        lastAppliedStyle = null
        activationTimeout.stop()
        window.removeWindowFocusListener(this)
        window.removeWindowListener(this)
        window.dispose()
    }
}
