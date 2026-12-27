package com.wisp.desktop.ui

import androidx.compose.ui.awt.ComposeWindow
import com.wisp.desktop.data.TrayStyle
import com.wisp.desktop.workArea
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.beans.PropertyChangeListener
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

/** One persistent HWND and Skiko surface; each opening has its own activation lifetime. */
internal class TrayPopoverWindow(private val dismiss: (TrayAnchor) -> Unit) : WindowAdapter() {
    private var owner: Window? = null
    private var activeAnchor: TrayAnchor? = null
    private var activeStyle = TrayStyle.MENU
    private var gainedFocus = false
    private var activationTimeout: Timer? = null

    // Compose schedules visibility separately from update. WINDOW_OPENED only fires once.
    private val showingListener = HierarchyListener { event ->
        if (event.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() == 0L) return@HierarchyListener
        val window = owner ?: return@HierarchyListener
        if (!window.isShowing) resetFocus() else activeAnchor?.let { activate(window, it) }
    }

    // Windows can adjust the peer's size when it changes DPI, after the original setBounds.
    private val screenListener = PropertyChangeListener { event ->
        SwingUtilities.invokeLater {
            val window = owner ?: return@invokeLater
            val anchor = activeAnchor ?: return@invokeLater
            if (event.source === window && window.graphicsConfiguration.device === anchor.configuration.device) {
                applyBounds(window, anchor)
            }
        }
    }

    fun create(initialStyle: TrayStyle): ComposeWindow {
        check(SwingUtilities.isEventDispatchThread())
        val gc = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
        val size = trayPopoverSize(initialStyle)
        // Opaque window + native Windows 11 DWM rounded corners avoids Skiko black corner artifacts.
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
            addHierarchyListener(showingListener)
            addPropertyChangeListener("graphicsConfiguration", screenListener)
        }
    }

    fun sync(window: ComposeWindow, anchor: TrayAnchor?, style: TrayStyle) {
        check(SwingUtilities.isEventDispatchThread())
        if (window !== owner) return
        val opening = anchor !== activeAnchor
        if (opening) resetFocus()
        activeAnchor = anchor
        activeStyle = style
        if (anchor == null) return
        applyBounds(window, anchor)
        if (opening && window.isShowing) activate(window, anchor)
    }

    private fun applyBounds(window: Window, anchor: TrayAnchor) {
        // Pointer, insets and AWT bounds are all in the target device's logical coordinates.
        val gc = anchor.configuration
        val area = workArea(gc.bounds, Toolkit.getDefaultToolkit().getScreenInsets(gc))
        val target = trayPopoverBounds(anchor.point, activeStyle, area)
        if (window.bounds != target) window.bounds = target
    }

    private fun activate(window: Window, anchor: TrayAnchor) {
        SwingUtilities.invokeLater {
            if (window !== owner || activeAnchor !== anchor || !window.isShowing || gainedFocus) return@invokeLater
            if (window.isFocused) {
                gainedFocus = true
                return@invokeLater
            }
            // Denied foreground activation never produces WINDOW_LOST_FOCUS.
            activationTimeout = Timer(750) {
                if (window === owner && activeAnchor === anchor && !window.isFocused) dismissActive()
            }.apply { isRepeats = false; start() }
            window.toFront()
            window.requestFocus()
        }
    }

    private fun resetFocus() {
        activationTimeout?.stop()
        activationTimeout = null
        gainedFocus = false
    }

    override fun windowGainedFocus(e: WindowEvent) {
        if (e.window !== owner || activeAnchor == null || !e.window.isShowing) return
        activationTimeout?.stop()
        gainedFocus = true
    }

    override fun windowLostFocus(e: WindowEvent) {
        // A queued loss from hiding the previous opening can arrive after sync(newAnchor).
        if (e.window === owner && gainedFocus) dismissActive()
    }

    override fun windowClosing(e: WindowEvent) {
        if (e.window === owner) dismissActive()
    }

    fun dismissActive() {
        val anchor = activeAnchor ?: return
        if (owner?.isShowing != true) return
        activeAnchor = null
        resetFocus()
        dismiss(anchor)
    }

    fun dispose(window: ComposeWindow) {
        check(SwingUtilities.isEventDispatchThread())
        owner = null
        activeAnchor = null
        resetFocus()
        window.removePropertyChangeListener("graphicsConfiguration", screenListener)
        window.removeHierarchyListener(showingListener)
        window.removeWindowFocusListener(this)
        window.removeWindowListener(this)
        window.dispose()
    }
}
