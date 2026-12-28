package com.wisp.desktop.ui

import com.wisp.core.compile.ProxyMode
import java.awt.AWTException
import java.awt.BasicStroke
import java.awt.Color
import java.awt.GradientPaint
import java.awt.GraphicsConfiguration
import java.awt.GraphicsEnvironment
import java.awt.MouseInfo
import java.awt.Point
import java.awt.RenderingHints
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import javax.swing.SwingUtilities

// Keep the event and the monitor together. On mixed-DPI Windows desktops the
// logical bounds of two devices can overlap, so containment alone is ambiguous.
internal class TrayAnchor(val point: Point, val configuration: GraphicsConfiguration)

internal enum class TrayVisualState {
    STOPPED,
    RULE_PROXY,
    GLOBAL_PROXY,
    DIRECT,
}

internal data class TrayIconKey(
    val state: TrayVisualState,
    val tunActive: Boolean,
)

internal object WispTrayIconRenderer {
    private val cache = HashMap<TrayIconKey, BufferedImage>()

    fun resolveState(running: Boolean, mode: ProxyMode): TrayVisualState = when {
        mode == ProxyMode.DIRECT -> TrayVisualState.DIRECT
        !running -> TrayVisualState.STOPPED
        mode == ProxyMode.GLOBAL -> TrayVisualState.GLOBAL_PROXY
        else -> TrayVisualState.RULE_PROXY
    }

    fun iconFor(running: Boolean, mode: ProxyMode, tunEnabled: Boolean, size: Int = 64): BufferedImage {
        val state = resolveState(running, mode)
        val tunActive = running && tunEnabled && state != TrayVisualState.DIRECT
        val key = TrayIconKey(state, tunActive)
        return if (size == 64) {
            cache.getOrPut(key) { render(state, tunActive, 64) }
        } else {
            render(state, tunActive, size)
        }
    }

    internal fun render(state: TrayVisualState, tunActive: Boolean, size: Int = 64): BufferedImage {
        val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)

            val (topColor, bottomColor, strokeAlpha) = when (state) {
                TrayVisualState.STOPPED -> Triple(Color(0x7D, 0x8F, 0xA3), Color(0x47, 0x55, 0x69), 0.88f)
                TrayVisualState.RULE_PROXY -> Triple(Color(0x4D, 0xA8, 0xFF), Color(0x0A, 0x48, 0xB8), 1.0f)
                TrayVisualState.GLOBAL_PROXY -> Triple(Color(0xA7, 0x8B, 0xFA), Color(0x5B, 0x21, 0xB6), 1.0f)
                TrayVisualState.DIRECT -> Triple(Color(0x34, 0xD3, 0x99), Color(0x04, 0x78, 0x57), 1.0f)
            }

            val pad = if (tunActive) size * 0.055f else size * 0.03f
            val box = size - pad * 2f
            val arc = box * 0.54f
            val squircle = RoundRectangle2D.Float(pad, pad, box, box, arc, arc)

            g.paint = GradientPaint(pad, pad, topColor, pad + box, pad + box, bottomColor)
            g.fill(squircle)

            // Subtle specular glass sheen matching WispBrandMark
            g.paint = GradientPaint(
                pad,
                pad,
                Color(255, 255, 255, 76),
                pad,
                pad + box * 0.65f,
                Color(255, 255, 255, 0),
            )
            g.fill(squircle)

            // Perimeter ring: crisp bright rim when TUN virtual NIC is active; subtle highlight otherwise.
            if (tunActive) {
                g.color = Color(0xE0, 0xF2, 0xFE, 245)
                g.stroke = BasicStroke((size * 0.072f).coerceAtLeast(2.2f))
                g.draw(squircle)
            } else {
                g.color = Color(255, 255, 255, 92)
                g.stroke = BasicStroke((size * 0.032f).coerceAtLeast(1.0f))
                g.draw(squircle)
            }

            // Signature Wisp W mark mapped cleanly into the squircle
            val scale = (box / 108f) * 2.55f
            val ox = pad + (23.4f / 108f) * box
            val oy = pad + (24.2f / 108f) * box
            fun px(vx: Float) = ox + vx * scale
            fun py(vy: Float) = oy + vy * scale

            val path = Path2D.Float().apply {
                moveTo(px(4.3f), py(6.8f))
                lineTo(px(7.6f), py(17.6f))
                lineTo(px(12.0f), py(10.2f))
                lineTo(px(16.4f), py(17.6f))
                lineTo(px(19.7f), py(6.8f))
            }
            g.color = Color(255, 255, 255, (strokeAlpha * 255).toInt().coerceIn(0, 255))
            g.stroke = BasicStroke(
                (3.15f * scale).coerceAtLeast(1.8f),
                BasicStroke.CAP_ROUND,
                BasicStroke.JOIN_ROUND,
            )
            g.draw(path)
        } finally {
            g.dispose()
        }
        return img
    }
}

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
 * and color-codes Wisp's squircle mark by runtime state (Stopped / Smart Rule / Global / Direct + TUN rim).
 */
internal class WindowsTrayController(
    private val iconImage: BufferedImage,
    private val onShowMainWindow: () -> Unit,
    private val onToggleTrayUi: (TrayAnchor) -> Unit,
) {
    private var trayIcon: TrayIcon? = null
    private var lastKey: TrayIconKey? = null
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

    fun updateVisualState(running: Boolean, mode: ProxyMode, tunEnabled: Boolean) {
        check(SwingUtilities.isEventDispatchThread())
        val icon = trayIcon ?: return
        val state = WispTrayIconRenderer.resolveState(running, mode)
        val tunActive = running && tunEnabled && state != TrayVisualState.DIRECT
        val key = TrayIconKey(state, tunActive)
        if (key == lastKey) return
        lastKey = key
        icon.image = WispTrayIconRenderer.iconFor(running, mode, tunEnabled)
        icon.toolTip = "Wisp"
    }

    fun updateTooltip(running: Boolean) {
        check(SwingUtilities.isEventDispatchThread())
        trayIcon?.toolTip = "Wisp"
    }

    fun dispose() {
        check(SwingUtilities.isEventDispatchThread())
        val icon = trayIcon ?: return
        trayIcon = null
        lastKey = null
        runCatching { SystemTray.getSystemTray().remove(icon) }
    }
}
