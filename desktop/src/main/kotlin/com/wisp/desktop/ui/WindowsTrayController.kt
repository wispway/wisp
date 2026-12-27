package com.wisp.desktop.ui

import com.wisp.desktop.data.TrayStyle
import java.awt.AWTException
import java.awt.GraphicsConfiguration
import java.awt.GraphicsEnvironment
import java.awt.MouseInfo
import java.awt.Point
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import javax.swing.SwingUtilities

// Keep the event and the monitor together. On mixed-DPI Windows desktops the
// logical bounds of two devices can overlap, so containment alone is ambiguous.
internal class TrayAnchor(val point: Point, val configuration: GraphicsConfiguration)

private fun trayAnchor(event: MouseEvent): TrayAnchor {
    val pointer = try { MouseInfo.getPointerInfo() } catch (_: SecurityException) { null }
    if (pointer != null) return TrayAnchor(pointer.location, pointer.device.defaultConfiguration)
    // TrayIcon x/y are screen coordinates, unlike an ordinary component event.
    val env = GraphicsEnvironment.getLocalGraphicsEnvironment()
    val device = env.screenDevices.firstOrNull { it.defaultConfiguration.bounds.contains(event.point) }
        ?: env.defaultScreenDevice
    return TrayAnchor(event.point, device.defaultConfiguration)
}

/**
 * Lightweight Windows System Tray icon bridge.
 * Delegates all tray UI rendering to Compose (`WispTrayPanelContent` / `WispTrayMenuContent`)
 * so there is zero Swing/AWT Win32 menu mojibake, zero tofu glyphs, and full Light/Dark theme parity.
 */
internal class WindowsTrayController(
    private val iconImage: BufferedImage,
    private val trayStyleProvider: () -> TrayStyle,
    private val onShowMainWindow: () -> Unit,
    private val onToggleTrayUi: (TrayAnchor) -> Unit,
) {
    private var trayIcon: TrayIcon? = null
    val isInstalled get() = trayIcon != null

    fun install() {
        check(SwingUtilities.isEventDispatchThread())
        if (isInstalled) return
        try {
            if (SystemTray.isSupported()) installIcon()
        } catch (ex: Exception) {
            // Even getting the tray or constructing an icon can be denied.
            if (ex !is AWTException && ex !is UnsupportedOperationException && ex !is SecurityException) throw ex
        }
    }

    private fun installIcon() {
        val tray = SystemTray.getSystemTray()
        val icon = TrayIcon(iconImage, "Wisp").apply {
            isImageAutoSize = true
            addActionListener { if (trayIcon === this) onShowMainWindow() }
            addMouseListener(
                object : MouseAdapter() {
                    override fun mouseClicked(e: MouseEvent) {
                        if (e.source === trayIcon && SwingUtilities.isLeftMouseButton(e)) {
                            if (e.clickCount >= 2) {
                                onShowMainWindow()
                            } else if (trayStyleProvider() == TrayStyle.PANEL) {
                                onToggleTrayUi(trayAnchor(e))
                            } else {
                                onShowMainWindow()
                            }
                        }
                    }

                    override fun mouseReleased(e: MouseEvent) {
                        // Windows reports the right button on release. Don't also toggle on press.
                        if (e.source === trayIcon && (e.isPopupTrigger || SwingUtilities.isRightMouseButton(e))) {
                            onToggleTrayUi(trayAnchor(e))
                        }
                    }
                },
            )
        }
        tray.add(icon)
        trayIcon = icon
    }

    fun updateTooltip(running: Boolean) {
        check(SwingUtilities.isEventDispatchThread())
        val text = if (running) "Wisp · 运行中" else "Wisp"
        trayIcon?.toolTip = text
    }

    fun dispose() {
        check(SwingUtilities.isEventDispatchThread())
        val icon = trayIcon ?: return
        trayIcon = null
        runCatching { SystemTray.getSystemTray().remove(icon) }
    }
}
