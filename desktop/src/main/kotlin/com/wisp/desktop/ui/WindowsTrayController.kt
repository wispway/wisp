package com.wisp.desktop.ui

import com.wisp.core.compile.ProxyMode
import java.awt.Color
import java.awt.Font
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.WindowEvent
import java.awt.event.WindowFocusListener
import java.awt.image.BufferedImage
import javax.swing.BorderFactory
import javax.swing.JDialog
import javax.swing.JMenuItem
import javax.swing.JPopupMenu
import javax.swing.SwingUtilities
import javax.swing.event.PopupMenuEvent
import javax.swing.event.PopupMenuListener

/**
 * Pure-Unicode Windows System Tray controller.
 * Replaces AWT's legacy Win32 `java.awt.PopupMenu` (which garbles CJK text under UTF-8/ANSI codepage mismatch)
 * with a crisp Swing `JPopupMenu` rendered with Microsoft YaHei UI.
 */
class WindowsTrayController(
    iconImage: BufferedImage,
    private val isRunningProvider: () -> Boolean,
    private val currentModeProvider: () -> ProxyMode,
    private val onShowWindow: () -> Unit,
    private val onToggleStartStop: () -> Unit,
    private val onSelectMode: (ProxyMode) -> Unit,
    private val onQuit: () -> Unit,
) {
    private var trayIcon: TrayIcon? = null
    private var hiddenOwner: JDialog? = null
    private var activePopup: JPopupMenu? = null

    init {
        if (SystemTray.isSupported()) {
            SwingUtilities.invokeLater { install(iconImage) }
        }
    }

    private fun install(iconImage: BufferedImage) {
        val tray = SystemTray.getSystemTray()
        val icon = TrayIcon(iconImage, "Wisp").apply {
            isImageAutoSize = true
            addActionListener { onShowWindow() }
            addMouseListener(
                object : MouseAdapter() {
                    override fun mouseClicked(e: MouseEvent) {
                        if (SwingUtilities.isLeftMouseButton(e) && e.clickCount >= 1) {
                            onShowWindow()
                        }
                    }

                    override fun mouseReleased(e: MouseEvent) {
                        if (e.isPopupTrigger || SwingUtilities.isRightMouseButton(e)) {
                            showMenu(e.xOnScreen, e.yOnScreen)
                        }
                    }

                    override fun mousePressed(e: MouseEvent) {
                        if (e.isPopupTrigger) {
                            showMenu(e.xOnScreen, e.yOnScreen)
                        }
                    }
                },
            )
        }
        runCatching {
            tray.add(icon)
            trayIcon = icon
        }
    }

    fun updateTooltip(running: Boolean) {
        val text = if (running) "Wisp · 运行中" else "Wisp"
        SwingUtilities.invokeLater {
            trayIcon?.toolTip = text
        }
    }

    private fun showMenu(x: Int, y: Int) {
        dismissPopup()
        val owner = JDialog().apply {
            isUndecorated = true
            setSize(1, 1)
            setLocation(x, y)
            type = java.awt.Window.Type.UTILITY
            isAlwaysOnTop = true
            addWindowFocusListener(
                object : WindowFocusListener {
                    override fun windowGainedFocus(e: WindowEvent) = Unit
                    override fun windowLostFocus(e: WindowEvent) {
                        dismissPopup()
                    }
                },
            )
        }
        val font = Font("Microsoft YaHei UI", Font.PLAIN, 13)
        val running = isRunningProvider()
        val mode = currentModeProvider()

        val popup = JPopupMenu().apply {
            background = Color(0xFF, 0xFF, 0xFF)
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Color(0xDC, 0xE2, 0xEC), 1, true),
                BorderFactory.createEmptyBorder(5, 4, 5, 4),
            )
            addPopupMenuListener(
                object : PopupMenuListener {
                    override fun popupMenuWillBecomeVisible(e: PopupMenuEvent) = Unit
                    override fun popupMenuWillBecomeInvisible(e: PopupMenuEvent) {
                        SwingUtilities.invokeLater { dismissOwnerOnly(owner) }
                    }
                    override fun popupMenuCanceled(e: PopupMenuEvent) {
                        SwingUtilities.invokeLater { dismissOwnerOnly(owner) }
                    }
                },
            )
        }

        fun menuItem(label: String, action: () -> Unit): JMenuItem = JMenuItem(label).apply {
            this.font = font
            background = Color(0xFF, 0xFF, 0xFF)
            foreground = Color(0x11, 0x18, 0x27)
            border = BorderFactory.createEmptyBorder(6, 14, 6, 18)
            addActionListener {
                dismissPopup()
                action()
            }
        }

        popup.add(menuItem("显示主窗口", onShowWindow))
        popup.addSeparator()
        popup.add(menuItem(if (running) "停止代理" else "启动代理", onToggleStartStop))
        popup.add(menuItem("${if (mode == ProxyMode.RULE) "✓ " else "   "}智能分流") { onSelectMode(ProxyMode.RULE) })
        popup.add(menuItem("${if (mode == ProxyMode.GLOBAL) "✓ " else "   "}全局代理") { onSelectMode(ProxyMode.GLOBAL) })
        popup.add(menuItem("${if (mode == ProxyMode.DIRECT) "✓ " else "   "}直连模式") { onSelectMode(ProxyMode.DIRECT) })
        popup.addSeparator()
        popup.add(menuItem("退出 Wisp") {
            dispose()
            onQuit()
        })

        hiddenOwner = owner
        activePopup = popup
        owner.isVisible = true
        owner.toFront()
        owner.requestFocus()

        val pref = popup.preferredSize
        val screenBounds = runCatching {
            val env = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment()
            val dev = env.screenDevices.firstOrNull { it.defaultConfiguration.bounds.contains(x, y) }
                ?: env.defaultScreenDevice
            val gc = dev.defaultConfiguration
            val b = gc.bounds
            val ins = java.awt.Toolkit.getDefaultToolkit().getScreenInsets(gc)
            java.awt.Rectangle(b.x + ins.left, b.y + ins.top, b.width - ins.left - ins.right, b.height - ins.top - ins.bottom)
        }.getOrNull()

        val showX = if (screenBounds != null) {
            x.coerceIn(screenBounds.x + 4, (screenBounds.x + screenBounds.width - pref.width - 4).coerceAtLeast(screenBounds.x + 4))
        } else x
        val showY = if (screenBounds != null) {
            (y - pref.height).coerceIn(screenBounds.y + 4, (screenBounds.y + screenBounds.height - pref.height - 4).coerceAtLeast(screenBounds.y + 4))
        } else (y - pref.height).coerceAtLeast(8)

        owner.setLocation(showX, showY)
        popup.show(owner, 0, 0)
    }

    private fun dismissOwnerOnly(owner: JDialog) {
        if (hiddenOwner === owner) {
            hiddenOwner = null
            activePopup = null
        }
        runCatching { owner.dispose() }
    }

    private fun dismissPopup() {
        val p = activePopup
        val o = hiddenOwner
        activePopup = null
        hiddenOwner = null
        runCatching { p?.isVisible = false }
        runCatching { o?.dispose() }
    }

    fun dispose() {
        SwingUtilities.invokeLater {
            dismissPopup()
            val icon = trayIcon
            trayIcon = null
            if (icon != null && SystemTray.isSupported()) {
                runCatching { SystemTray.getSystemTray().remove(icon) }
            }
        }
    }
}
