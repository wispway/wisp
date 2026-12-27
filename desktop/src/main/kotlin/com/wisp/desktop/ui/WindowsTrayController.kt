package com.wisp.desktop.ui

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
 * Strictly separates left-click (show/focus main window) from right-click (open Compose tray panel/menu),
 * eliminating Win32 Swing mojibake and matching native Windows tray conventions.
 */
internal class WindowsTrayController(
    private val iconImage: BufferedImage,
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

    internal fun dispatchMouseClick(e: MouseEvent) {
        // Left-click NEVER opens the tray panel/menu — it always brings up the main window.
        if (SwingUtilities.isLeftMouseButton(e)) {
            onShowMainWindow()
        }
    }

    internal fun dispatchMouseRelease(e: MouseEvent) {
        // Windows reports the right button on release; right-click opens the configured tray UI.
        if (e.isPopupTrigger || SwingUtilities.isRightMouseButton(e)) {
            onToggleTrayUi(trayAnchor(e))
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
                        if (e.source === trayIcon) dispatchMouseClick(e)
                    }

                    override fun mouseReleased(e: MouseEvent) {
                        if (e.source === trayIcon) dispatchMouseRelease(e)
                    }
                },
            )
        }
        tray.add(icon)
        trayIcon = icon
    }

    fun updateTooltip(running: Boolean) {
        check(SwingUtilities.isEventDispatchThread())
        val text = if (running) "Wisp 运行中" else "Wisp"
        trayIcon?.toolTip = text
    }

    fun dispose() {
        check(SwingUtilities.isEventDispatchThread())
        val icon = trayIcon ?: return
        trayIcon = null
        runCatching { SystemTray.getSystemTray().remove(icon) }
    }
}
