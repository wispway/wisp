package com.wisp.desktop.ui

import com.wisp.desktop.data.TrayStyle
import java.awt.Point
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import javax.swing.SwingUtilities

/**
 * Lightweight Windows System Tray icon bridge.
 * Delegates all tray UI rendering to Compose (`WispTrayPanelContent` / `WispTrayMenuContent`)
 * so there is zero Swing/AWT Win32 menu mojibake, zero tofu glyphs, and full Light/Dark theme parity.
 */
class WindowsTrayController(
    private val iconImage: BufferedImage,
    private val trayStyleProvider: () -> TrayStyle,
    private val onShowMainWindow: () -> Unit,
    private val onToggleTrayUi: (Point) -> Unit,
) {
    private var trayIcon: TrayIcon? = null
    @Volatile var isInstalled: Boolean = false
        private set

    fun install(): Boolean {
        if (isInstalled || !SystemTray.isSupported()) return isInstalled
        val tray = SystemTray.getSystemTray()
        val icon = TrayIcon(iconImage, "Wisp").apply {
            isImageAutoSize = true
            addActionListener { onShowMainWindow() }
            addMouseListener(
                object : MouseAdapter() {
                    override fun mouseClicked(e: MouseEvent) {
                        if (SwingUtilities.isLeftMouseButton(e)) {
                            if (e.clickCount >= 2) {
                                onShowMainWindow()
                            } else if (trayStyleProvider() == TrayStyle.PANEL) {
                                onToggleTrayUi(Point(e.xOnScreen, e.yOnScreen))
                            } else {
                                onShowMainWindow()
                            }
                        }
                    }

                    override fun mouseReleased(e: MouseEvent) {
                        if (e.isPopupTrigger || SwingUtilities.isRightMouseButton(e)) {
                            onToggleTrayUi(Point(e.xOnScreen, e.yOnScreen))
                        }
                    }

                    override fun mousePressed(e: MouseEvent) {
                        if (e.isPopupTrigger) {
                            onToggleTrayUi(Point(e.xOnScreen, e.yOnScreen))
                        }
                    }
                },
            )
        }
        isInstalled = runCatching {
            tray.add(icon)
            trayIcon = icon
            true
        }.getOrDefault(false)
        return isInstalled
    }

    fun updateTooltip(running: Boolean) {
        val text = if (running) "Wisp · 运行中" else "Wisp"
        trayIcon?.toolTip = text
    }

    fun dispose() {
        val icon = trayIcon
        trayIcon = null
        isInstalled = false
        if (icon != null && SystemTray.isSupported()) {
            runCatching { SystemTray.getSystemTray().remove(icon) }
        }
    }
}
