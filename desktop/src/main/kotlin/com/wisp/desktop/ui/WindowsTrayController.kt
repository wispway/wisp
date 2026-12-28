package com.wisp.desktop.ui

import com.wisp.core.compile.ProxyMode
import java.awt.AWTException
import java.awt.BasicStroke
import java.awt.Color
import java.awt.GradientPaint
import java.awt.GraphicsConfiguration
import java.awt.GraphicsEnvironment
import java.awt.Image
import java.awt.MouseInfo
import java.awt.Point
import java.awt.RenderingHints
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BaseMultiResolutionImage
import java.awt.image.BufferedImage
import javax.swing.SwingUtilities
import kotlin.math.roundToInt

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
    // Render exact native pixel sizes for Windows 100%..400% taskbar DPI scaling
    // so WTrayIconPeer selects a 1:1 bitmap instead of double-scaling a single 64px image.
    private val multiResSizes = intArrayOf(16, 20, 24, 32, 40, 48, 64)
    private val cache = HashMap<TrayIconKey, Image>()

    fun resolveState(running: Boolean, mode: ProxyMode): TrayVisualState = when {
        mode == ProxyMode.DIRECT -> TrayVisualState.DIRECT
        !running -> TrayVisualState.STOPPED
        mode == ProxyMode.GLOBAL -> TrayVisualState.GLOBAL_PROXY
        else -> TrayVisualState.RULE_PROXY
    }

    fun iconFor(running: Boolean, mode: ProxyMode, tunEnabled: Boolean): Image {
        val state = resolveState(running, mode)
        val tunActive = running && tunEnabled && state != TrayVisualState.DIRECT
        val key = TrayIconKey(state, tunActive)
        return cache.getOrPut(key) {
            val variants = multiResSizes.map { sz -> render(state, tunActive, sz) }.toTypedArray()
            BaseMultiResolutionImage(*variants)
        }
    }

    internal fun render(state: TrayVisualState, tunActive: Boolean, size: Int = 32): BufferedImage {
        val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)

            // Slate Gray (Stopped) | Wisp Cobalt (Smart Rule) | Warm Amber (Global) | Crisp Emerald (Direct)
            val (topColor, bottomColor, strokeAlpha) = when (state) {
                TrayVisualState.STOPPED -> Triple(Color(0x88, 0x99, 0xAC), Color(0x47, 0x55, 0x69), 0.92f)
                TrayVisualState.RULE_PROXY -> Triple(Color(0x3B, 0x9B, 0xFF), Color(0x0B, 0x56, 0xD0), 1.0f)
                TrayVisualState.GLOBAL_PROXY -> Triple(Color(0xFB, 0xBF, 0x24), Color(0xD9, 0x77, 0x06), 1.0f)
                TrayVisualState.DIRECT -> Triple(Color(0x34, 0xD3, 0x99), Color(0x05, 0x96, 0x69), 1.0f)
            }

            // Full-bleed pixel-aligned squircle (zero muddy semi-transparent halo) for razor-sharp edges at 16..24px.
            val pad = if (size <= 24) 0.5f else (size * 0.025f)
            val box = size - pad * 2f
            val arc = box * 0.52f
            val squircle = RoundRectangle2D.Float(pad, pad, box, box, arc, arc)

            g.paint = GradientPaint(pad, pad, topColor, pad + box, pad + box, bottomColor)
            g.fill(squircle)

            // Signature Wisp W mark tuned with slightly bolder relative weight at 16..24px for crisp legibility.
            val scale = (box / 108f) * 2.68f
            val ox = pad + (21.8f / 108f) * box
            val oy = pad + (23.2f / 108f) * box
            fun px(vx: Float) = ox + vx * scale
            fun py(vy: Float) = oy + vy * scale

            val path = Path2D.Float().apply {
                moveTo(px(4.3f), py(6.8f))
                lineTo(px(7.6f), py(17.6f))
                lineTo(px(12.0f), py(10.2f))
                lineTo(px(16.4f), py(17.6f))
                lineTo(px(19.7f), py(6.8f))
            }
            val weightBoost = if (size <= 20) 3.55f else if (size <= 28) 3.35f else 3.15f
            g.color = Color(255, 255, 255, (strokeAlpha * 255).roundToInt().coerceIn(0, 255))
            g.stroke = BasicStroke(
                (weightBoost * scale).coerceAtLeast(1.65f),
                BasicStroke.CAP_ROUND,
                BasicStroke.JOIN_ROUND,
            )
            g.draw(path)

            // Crisp bottom-right high-contrast dot when TUN virtual adapter is active (sharp even at 16px).
            if (tunActive) {
                val dot = (size * 0.30f).coerceAtLeast(5.0f)
                val ring = (size * 0.08f).coerceAtLeast(1.25f)
                val cx = size - dot * 0.52f - 0.5f
                val cy = size - dot * 0.52f - 0.5f
                val outer = dot + ring * 2f
                g.color = Color(0x0F, 0x17, 0x2A, 235)
                g.fill(Ellipse2D.Float(cx - outer / 2f, cy - outer / 2f, outer, outer))
                g.color = Color(0x38, 0xBD, 0xF8)
                g.fill(Ellipse2D.Float(cx - dot / 2f, cy - dot / 2f, dot, dot))
            }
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
 * and color-codes Wisp's HiDPI multi-resolution squircle mark by runtime state.
 */
internal class WindowsTrayController(
    private val iconImage: Image,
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
