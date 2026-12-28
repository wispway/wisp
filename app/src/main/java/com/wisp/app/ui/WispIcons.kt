package com.wisp.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Original Wisp icon family on one 24dp optical grid (v1.1.0 SF-grade precision):
 * Crisp 1.6dp rounded stroke across outline/list symbols with strictly matched silhouettes
 * between unselected and selected bottom-navigation items.
 */
object WispIcons {
    private const val STROKE = 1.6f
    private const val STROKE_BOLD = 2.25f

    private fun roundedRect(x: Float, y: Float, w: Float, h: Float, r: Float): String {
        val right = x + w
        val bottom = y + h
        return "M${x + r},$y H${right - r} A$r,$r 0 0 1 $right,${y + r} V${bottom - r} " +
            "A$r,$r 0 0 1 ${right - r},$bottom H${x + r} A$r,$r 0 0 1 $x,${bottom - r} V${y + r} " +
            "A$r,$r 0 0 1 ${x + r},$y Z"
    }

    private fun circle(cx: Float, cy: Float, r: Float): String {
        val l = cx - r
        val rr = cx + r
        return "M$l,$cy A$r,$r 0 1 0 $rr,$cy A$r,$r 0 1 0 $l,$cy Z"
    }

    private fun outline(name: String, vararg paths: String, autoMirror: Boolean = false, stroke: Float = STROKE): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
            autoMirror = autoMirror,
        ).apply {
            paths.forEach { data ->
                addPath(
                    pathData = addPathNodes(data),
                    fill = null,
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = stroke,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()

    private fun solid(name: String, vararg paths: String, autoMirror: Boolean = false): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
            autoMirror = autoMirror,
        ).apply {
            paths.forEach { data ->
                addPath(pathData = addPathNodes(data), fill = SolidColor(Color.Black))
            }
        }.build()

    // ---- Bottom navigation: outline unselected + solid selected ----
    val HomeOutline: ImageVector by lazy {
        outline(
            "HomeOutline",
            paths = arrayOf(
                "M4.1 10.6 L10.95 4.55 C11.55 4.02 12.45 4.02 13.05 4.55 L19.9 10.6",
                "M6.2 9.1 V18.2 C6.2 19.02 6.88 19.7 7.7 19.7 H9.7 V14.1 H14.3 V19.7 H16.3 C17.12 19.7 17.8 19.02 17.8 18.2 V9.1",
            ),
        )
    }
    val Home: ImageVector by lazy {
        solid(
            "Home",
            "M11.12 3.85 C11.62 3.4 12.38 3.4 12.88 3.85 L20.15 10.4 C20.72 10.95 20.36 11.95 19.55 11.95 H19 V18.8 C19 19.46 18.46 20 17.8 20 H14.5 V14.1 H9.5 V20 H6.2 C5.54 20 5 19.46 5 18.8 V11.95 H4.45 C3.64 11.95 3.28 10.95 3.85 10.4 Z",
        )
    }

    val FolderOutline: ImageVector by lazy {
        outline("FolderOutline", "M3.5 7.4 C3.5 6.3 4.4 5.4 5.5 5.4 H9.25 L11.35 7.5 H18.5 C19.6 7.5 20.5 8.4 20.5 9.5 V17.5 C20.5 18.6 19.6 19.5 18.5 19.5 H5.5 C4.4 19.5 3.5 18.6 3.5 17.5 Z")
    }
    val Folder: ImageVector by lazy {
        solid("Folder", "M5.4 5 H9.4 C9.92 5 10.42 5.21 10.79 5.58 L12.45 7.24 H18.6 C20.02 7.24 21.15 8.38 21.15 9.8 V17.4 C21.15 18.82 20.02 19.96 18.6 19.96 H5.4 C3.98 19.96 2.85 18.82 2.85 17.4 V7.56 C2.85 6.14 3.98 5 5.4 5 Z")
    }

    val NodesOutline: ImageVector by lazy {
        outline(
            "NodesOutline",
            "M3.6 11.15 L20.1 4.15 L14.15 20.1 L11.35 13.05 Z",
            "M11.35 13.05 L19.8 4.45",
        )
    }
    val Nodes: ImageVector by lazy {
        solid(
            "Nodes",
            "M20.45 3.85 C20.85 3.68 21.24 4.08 21.05 4.48 L14.55 20.25 C14.33 20.78 13.57 20.75 13.39 20.21 L10.85 13.55 L4.15 11.2 C3.6 11.01 3.58 10.24 4.12 10.01 Z",
        )
    }

    val PulseOutline: ImageVector by lazy {
        outline("PulseOutline", "M2.8 12 H6.8 L9.5 5.6 L14.2 18.4 L16.9 12 H21.2")
    }
    val Pulse: ImageVector by lazy {
        outline("Pulse", "M2.8 12 H6.8 L9.5 5.6 L14.2 18.4 L16.9 12 H21.2", stroke = STROKE_BOLD)
    }

    val SettingsOutline: ImageVector by lazy {
        outline(
            "SettingsOutline",
            "M4 7.2 H7.1", "M12.1 7.2 H20",
            circle(9.6f, 7.2f, 2.5f),
            "M4 16.8 H11.9", "M16.9 16.8 H20",
            circle(14.4f, 16.8f, 2.5f),
        )
    }
    val Settings: ImageVector by lazy {
        solid(
            "Settings",
            roundedRect(3.5f, 6.1f, 6.1f, 2.2f, 1.1f),
            roundedRect(10.6f, 6.1f, 9.9f, 2.2f, 1.1f),
            circle(10.1f, 7.2f, 3.1f),
            roundedRect(3.5f, 15.7f, 8.9f, 2.2f, 1.1f),
            roundedRect(15.4f, 15.7f, 5.1f, 2.2f, 1.1f),
            circle(13.4f, 16.8f, 3.1f),
        )
    }

    // ---- Actions & objects: same stroke weight and optical box ----
    val Back: ImageVector by lazy { outline("Back", "M14.6 5.2 L7.8 12 L14.6 18.8", autoMirror = true) }
    val Right: ImageVector by lazy { outline("Right", "M9.4 5.6 L15.8 12 L9.4 18.4", autoMirror = true) }
    val ChevronDown: ImageVector by lazy { outline("ChevronDown", "M5.6 9.4 L12 15.8 L18.4 9.4") }
    val ChevronUp: ImageVector by lazy { outline("ChevronUp", "M5.6 14.6 L12 8.2 L18.4 14.6") }
    val Down: ImageVector by lazy { outline("Down", "M12 4.2 V19.8", "M5.8 13.8 L12 20 L18.2 13.8") }
    val Up: ImageVector by lazy { outline("Up", "M12 19.8 V4.2", "M5.8 10.2 L12 4 L18.2 10.2") }
    val Close: ImageVector by lazy { outline("Close", "M6.4 6.4 L17.6 17.6", "M17.6 6.4 L6.4 17.6") }
    val Check: ImageVector by lazy { outline("Check", "M4.8 12.3 L9.6 17.1 L19.2 7.3") }
    val Plus: ImageVector by lazy { outline("Plus", "M12 4.6 V19.4", "M4.6 12 H19.4") }
    val PlusSmall: ImageVector by lazy { outline("PlusSmall", "M12 5.6 V18.4", "M5.6 12 H18.4") }

    val Search: ImageVector by lazy {
        outline("Search", circle(10.6f, 10.6f, 6.2f), "M15.3 15.3 L19.8 19.8")
    }
    val More: ImageVector by lazy {
        solid("More", circle(5.2f, 12f, 1.55f), circle(12f, 12f, 1.55f), circle(18.8f, 12f, 1.55f))
    }
    val Gauge: ImageVector by lazy {
        outline("Gauge", "M4.6 17.4 A8.4 8.4 0 1 1 19.4 17.4", "M12 13.2 L15.8 9.3", circle(12f, 13.4f, 1.05f))
    }
    val Scan: ImageVector by lazy {
        outline(
            "Scan",
            "M4 8.2 V5.4 C4 4.72 4.52 4.2 5.2 4.2 H8.2",
            "M15.8 4.2 H18.8 C19.48 4.2 20 4.72 20 5.4 V8.2",
            "M20 15.8 V18.6 C20 19.28 19.48 19.8 18.8 19.8 H15.8",
            "M8.2 19.8 H5.2 C4.52 19.8 4 19.28 4 18.6 V15.8",
            "M8.2 8.2 H10.6 V10.6 H8.2 Z",
            "M13.4 13.4 H15.8 V15.8 H13.4 Z",
            "M8.2 15.8 H10.6", "M13.4 8.2 H15.8",
        )
    }
    val Refresh: ImageVector by lazy {
        outline("Refresh", "M19.5 12 A7.5 7.5 0 1 1 17.35 6.65", "M19.6 4.2 V8.6 H15.2")
    }
    val Moon: ImageVector by lazy {
        outline("Moon", "M20.2 14.2 A8.2 8.2 0 1 1 9.8 3.8 A6.4 6.4 0 0 0 20.2 14.2 Z")
    }
    val Sun: ImageVector by lazy {
        outline(
            "Sun",
            circle(12f, 12f, 4.1f),
            "M12 2.6 V4.4", "M12 19.6 V21.4", "M2.6 12 H4.4", "M19.6 12 H21.4",
            "M5.35 5.35 L6.62 6.62", "M17.38 17.38 L18.65 18.65",
            "M18.65 5.35 L17.38 6.62", "M6.62 17.38 L5.35 18.65",
        )
    }
    val Star: ImageVector by lazy {
        solid("Star", "M12 3.1 L14.65 8.45 L20.6 9.32 L16.3 13.53 L17.31 19.47 L12 16.67 L6.69 19.47 L7.7 13.53 L3.4 9.32 L9.35 8.45 Z")
    }
    val StarOutline: ImageVector by lazy {
        outline("StarOutline", "M12 3.6 L14.55 8.72 L20.2 9.56 L16.1 13.57 L17.05 19.2 L12 16.58 L6.95 19.2 L7.9 13.57 L3.8 9.56 L9.45 8.72 Z")
    }
    val Pin: ImageVector by lazy {
        outline("Pin", "M9.2 4.2 H14.8 L14 9.2 L17.2 12.2 H6.8 L10 9.2 Z", "M12 12.2 V20")
    }
    val Edit: ImageVector by lazy {
        outline("Edit", "M4.2 19.8 L7.9 18.9 L19.1 7.7 C19.72 7.08 19.72 6.1 19.1 5.48 L18.52 4.9 C17.9 4.28 16.92 4.28 16.3 4.9 L5.1 16.1 Z", "M14.7 6.5 L17.5 9.3")
    }
    val Trash: ImageVector by lazy {
        outline("Trash", "M4.2 6.8 H19.8", "M9.2 6.8 V4.6 H14.8 V6.8", "M6.4 6.8 L7.3 19.2 C7.37 19.65 7.75 20 8.2 20 H15.8 C16.25 20 16.63 19.65 16.7 19.2 L17.6 6.8", "M10.2 10.6 V16.2", "M13.8 10.6 V16.2")
    }
    val Copy: ImageVector by lazy {
        outline("Copy", roundedRect(8.2f, 8.2f, 11.6f, 11.8f, 2.0f), "M15.8 5.8 V5.2 C15.8 4.54 15.26 4 14.6 4 H5.2 C4.54 4 4 4.54 4 5.2 V14.6 C4 15.26 4.54 15.8 5.2 15.8 H5.8")
    }

    // ---- v0.4.0 feature glyphs ----
    val Wifi: ImageVector by lazy {
        outline("Wifi", "M3.2 9.4 C7.6 5.2 16.4 5.2 20.8 9.4", "M6.6 12.9 C9.6 10.1 14.4 10.1 17.4 12.9", circle(12f, 17.3f, 1.35f))
    }
    val Cellular: ImageVector by lazy {
        solid("Cellular", roundedRect(3.2f, 14f, 3.1f, 6f, 1.1f), roundedRect(8.1f, 10.5f, 3.1f, 9.5f, 1.1f), roundedRect(13f, 7f, 3.1f, 13f, 1.1f), roundedRect(17.9f, 3.6f, 3.1f, 16.4f, 1.1f))
    }
    val Shield: ImageVector by lazy {
        outline("Shield", "M12 3.4 L19.4 6.1 V11.4 C19.4 16.2 16.2 19.4 12 20.7 C7.8 19.4 4.6 16.2 4.6 11.4 V6.1 Z", "M8.8 11.9 L11.1 14.2 L15.3 9.9")
    }
    val Bolt: ImageVector by lazy {
        solid("Bolt", "M13.6 2.8 L5.3 13.1 C4.98 13.5 5.27 14.1 5.78 14.1 H10.8 L10.1 20.6 C10.02 21.3 10.92 21.5 11.25 20.95 L18.7 10.8 C19.04 10.32 18.74 9.7 18.14 9.7 H13.2 L13.9 3.4 C14 2.7 14.05 2.18 13.6 2.8 Z")
    }
    val Layers: ImageVector by lazy {
        outline("Layers", "M12 3.8 L20.5 8.2 L12 12.6 L3.5 8.2 Z", "M4.2 12.4 L12 16.4 L19.8 12.4", "M4.2 16.4 L12 20.4 L19.8 16.4")
    }
    val Clock: ImageVector by lazy {
        outline("Clock", circle(12f, 12f, 8.4f), "M12 7.2 V12.2 L15.4 14.2")
    }
    val Globe: ImageVector by lazy {
        outline("Globe", circle(12f, 12f, 8.4f), "M3.8 12 H20.2", "M12 3.6 C14.9 6.4 15.6 17.6 12 20.4 C8.4 17.6 9.1 6.4 12 3.6 Z")
    }
    val AppIcon: ImageVector by lazy {
        outline("AppIcon", roundedRect(3.8f, 3.8f, 16.4f, 16.4f, 4.6f), circle(12f, 12f, 3.6f))
    }
    val Route: ImageVector by lazy {
        outline(
            "Route",
            "M6 19.2 V9.2 C6 7.5 7.35 6.2 9 6.2 H18.2",
            "M15.4 3.6 L18.4 6.2 L15.4 8.8",
            "M6 12.6 H13.8 C15.5 12.6 16.8 13.9 16.8 15.6 V19.2",
            "M14.2 16.8 L16.8 19.6 L19.4 16.8",
        )
    }
    val Power: ImageVector by lazy {
        outline("Power", "M12 3.2 V11.4", "M7.2 5.5 A8 8 0 1 0 16.8 5.5")
    }
    val Filter: ImageVector by lazy {
        outline("Filter", "M4.4 5.4 H19.6 L14.1 11.8 V18.4 L9.9 20.2 V11.8 Z")
    }
    val Sort: ImageVector by lazy {
        outline("Sort", "M7.2 4.8 V19.2", "M4.2 7.8 L7.2 4.8 L10.2 7.8", "M16.8 19.2 V4.8", "M13.8 16.2 L16.8 19.2 L19.8 16.2")
    }
    val Transfer: ImageVector by lazy {
        outline("Transfer", "M4.4 8.2 H19.6", "M15.6 4.6 L19.6 8.2 L15.6 11.8", "M19.6 15.8 H4.4", "M8.4 12.2 L4.4 15.8 L8.4 19.4")
    }
    val QrCode: ImageVector by lazy {
        outline(
            "QrCode",
            roundedRect(3.8f, 3.8f, 6.4f, 6.4f, 1.2f),
            roundedRect(13.8f, 3.8f, 6.4f, 6.4f, 1.2f),
            roundedRect(3.8f, 13.8f, 6.4f, 6.4f, 1.2f),
            "M14.2 14.2 H16.8 V16.8 H14.2 Z",
            "M19.8 14.2 V19.8 H14.2",
        )
    }
    val Torch: ImageVector by lazy {
        outline(
            "Torch",
            "M8.4 4.2 H15.6 L14.4 9.2 V18.8 C14.4 19.46 13.86 20 13.2 20 H10.8 C10.14 20 9.6 19.46 9.6 18.8 V9.2 Z",
            "M9.8 9.2 H14.2",
            "M12 12.6 V14.6",
        )
    }
    val Photo: ImageVector by lazy {
        outline(
            "Photo",
            roundedRect(3.6f, 4.6f, 16.8f, 14.8f, 2.4f),
            circle(9.2f, 9.8f, 1.6f),
            "M4.6 17.2 L9.4 12.6 L13.1 16 L15.6 13.8 L19.6 17.4",
        )
    }
    val Pause: ImageVector by lazy {
        outline("Pause", roundedRect(6.2f, 4.8f, 3.8f, 14.4f, 1.2f), roundedRect(14.0f, 4.8f, 3.8f, 14.4f, 1.2f))
    }
    val Play: ImageVector by lazy {
        outline("Play", "M7.2 5.2 L18.6 12 L7.2 18.8 Z")
    }
    val CloudRules: ImageVector by lazy {
        outline(
            "CloudRules",
            "M6.8 18.4 H17.2 C19.3 18.4 20.8 16.9 20.8 14.9 C20.8 13.1 19.5 11.7 17.8 11.5 C17.3 8.1 14.4 5.6 10.9 5.6 C7.5 5.6 4.7 8.1 4.3 11.4 C3.6 12.1 3.2 13.1 3.2 14.3 C3.2 16.6 4.8 18.4 6.8 18.4 Z",
        )
    }
    val ArrowRight: ImageVector by lazy {
        outline("ArrowRight", "M5 12 H19", "M13.2 6.2 L19 12 L13.2 17.8", stroke = 2.0f)
    }
    val ExternalLink: ImageVector by lazy {
        outline(
            "ExternalLink",
            "M14.2 4.8 H19.2 V9.8",
            "M10.4 13.6 L19.2 4.8",
            "M18.2 13.8 V17.6 C18.2 18.6 17.4 19.4 16.4 19.4 H6.4 C5.4 19.4 4.6 18.6 4.6 17.6 V7.6 C4.6 6.6 5.4 5.8 6.4 5.8 H10.2",
        )
    }
    /** Official GitHub Invertocat mark scaled cleanly on the 24x24 optical grid. */
    val GitHub: ImageVector by lazy {
        solid(
            "GitHub",
            "M12 2.2 C6.58 2.2 2.2 6.58 2.2 12 C2.2 16.33 5.01 20 8.9 21.3 C9.39 21.39 9.57 21.09 9.57 20.83 C9.57 20.6 9.56 19.83 9.56 19.01 C7.1 19.46 6.46 18.41 6.27 17.86 C6.16 17.58 5.68 16.71 5.26 16.48 C4.92 16.3 4.43 15.85 5.25 15.84 C6.02 15.83 6.57 16.55 6.75 16.84 C7.63 18.32 9.04 17.9 9.61 17.65 C9.7 17.01 9.95 16.58 10.23 16.33 C8.05 16.08 5.77 15.24 5.77 11.49 C5.77 10.42 6.15 9.54 6.78 8.85 C6.68 8.6 6.34 7.59 6.88 6.23 C6.88 6.23 7.7 5.97 9.57 7.23 C10.35 7.01 11.18 6.9 12.01 6.9 C12.84 6.9 13.67 7.01 14.45 7.23 C16.32 5.96 17.14 6.23 17.14 6.23 C17.68 7.59 17.34 8.6 17.24 8.85 C17.87 9.54 18.25 10.41 18.25 11.49 C18.25 15.25 15.96 16.08 13.78 16.33 C14.13 16.64 14.44 17.23 14.44 18.15 C14.44 19.46 14.43 20.52 14.43 20.83 C14.43 21.09 14.61 21.4 15.1 21.3 C18.99 20 21.8 16.32 21.8 12 C21.8 6.58 17.42 2.2 12 2.2 Z",
        )
    }

    // ---- v1.8.0 Wisp Account & Cloud Sync symbols ----
    val User: ImageVector by lazy {
        outline(
            "User",
            circle(12f, 8.2f, 3.6f),
            "M5.2 19.6 C5.8 16.1 8.5 14.2 12 14.2 C15.5 14.2 18.2 16.1 18.8 19.6",
        )
    }
    val Lock: ImageVector by lazy {
        outline(
            "Lock",
            roundedRect(5.2f, 10.8f, 13.6f, 9.2f, 2.4f),
            "M8.2 10.8 V7.8 C8.2 5.7 9.9 4 12 4 C14.1 4 15.8 5.7 15.8 7.8 V10.8",
            circle(12f, 15.2f, 1.15f),
        )
    }
    val Devices: ImageVector by lazy {
        outline(
            "Devices",
            "M4 16.4 V6.4 C4 5.5 4.7 4.8 5.6 4.8 H17.4 C18.3 4.8 19 5.5 19 6.4 V8.6",
            "M2.8 16.4 H12.6",
            roundedRect(14.2f, 9.8f, 6.6f, 10.2f, 1.4f),
            "M16.8 17.8 H18.2",
        )
    }
    val Eye: ImageVector by lazy {
        outline(
            "Eye",
            "M2.6 12 C4.9 7.6 8.2 5.6 12 5.6 C15.8 5.6 19.1 7.6 21.4 12 C19.1 16.4 15.8 18.4 12 18.4 C8.2 18.4 4.9 16.4 2.6 12 Z",
            circle(12f, 12f, 2.7f),
        )
    }
    val EyeOff: ImageVector by lazy {
        outline(
            "EyeOff",
            "M3.8 3.8 L20.2 20.2",
            "M10.4 5.8 C10.9 5.7 11.4 5.6 12 5.6 C15.8 5.6 19.1 7.6 21.4 12 C20.5 13.7 19.3 15.1 17.9 16.1",
            "M6.5 8.1 C4.9 9.2 3.6 10.5 2.6 12 C4.9 16.4 8.2 18.4 12 18.4 C13.2 18.4 14.3 18.2 15.3 17.8",
        )
    }

    // ---- v2.0.0 Top-bar gear, Start/Stop FAB, density & locate symbols ----
    val Gear: ImageVector by lazy {
        outline(
            "Gear",
            circle(12f, 12f, 3.2f),
            "M12 3.4 V5.4", "M12 18.6 V20.6",
            "M3.4 12 H5.4", "M18.6 12 H20.6",
            "M5.9 5.9 L7.3 7.3", "M16.7 16.7 L18.1 18.1",
            "M18.1 5.9 L16.7 7.3", "M7.3 16.7 L5.9 18.1",
            circle(12f, 12f, 6.7f),
        )
    }
    val Stop: ImageVector by lazy {
        solid("Stop", roundedRect(6.2f, 6.2f, 11.6f, 11.6f, 2.8f))
    }
    val PlaySolid: ImageVector by lazy {
        solid("PlaySolid", "M7.6 5.2 C7.6 4.4 8.48 3.92 9.16 4.35 L19.1 10.85 C19.72 11.25 19.72 12.15 19.1 12.55 L9.16 19.05 C8.48 19.48 7.6 19.0 7.6 18.2 Z")
    }
    val GridView: ImageVector by lazy {
        outline(
            "GridView",
            roundedRect(4f, 4f, 6.8f, 6.8f, 1.8f),
            roundedRect(13.2f, 4f, 6.8f, 6.8f, 1.8f),
            roundedRect(4f, 13.2f, 6.8f, 6.8f, 1.8f),
            roundedRect(13.2f, 13.2f, 6.8f, 6.8f, 1.8f),
        )
    }
    val ListView: ImageVector by lazy {
        outline(
            "ListView",
            "M4.2 6.8 H19.8",
            "M4.2 12 H19.8",
            "M4.2 17.2 H19.8",
        )
    }
    val Locate: ImageVector by lazy {
        outline(
            "Locate",
            circle(12f, 12f, 5.2f),
            circle(12f, 12f, 1.2f),
            "M12 3.2 V5.6", "M12 18.4 V20.8",
            "M3.2 12 H5.6", "M18.4 12 H20.8",
        )
    }
    val RoutingOutline: ImageVector by lazy {
        outline(
            "RoutingOutline",
            "M5 6.5 H11.2 C13.2 6.5 14.5 7.8 14.5 9.8 V17.5",
            "M11.8 14.8 L14.5 17.8 L17.2 14.8",
            "M5 17.5 H9.2",
            "M14.5 9.2 C14.5 7.6 15.8 6.5 17.4 6.5 H19.2",
            circle(5f, 6.5f, 1.4f),
            circle(5f, 17.5f, 1.4f),
        )
    }
    val RoutingSolid: ImageVector by lazy {
        outline(
            "RoutingSolid",
            "M5 6.5 H11.2 C13.2 6.5 14.5 7.8 14.5 9.8 V17.5",
            "M11.8 14.8 L14.5 17.8 L17.2 14.8",
            "M5 17.5 H9.2",
            "M14.5 9.2 C14.5 7.6 15.8 6.5 17.4 6.5 H19.2",
            circle(5f, 6.5f, 1.5f),
            circle(5f, 17.5f, 1.5f),
            stroke = STROKE_BOLD,
        )
    }
    /** Standard circular info symbol (`i`) for About & info rows. */
    val Info: ImageVector by lazy {
        outline(
            "Info",
            circle(12f, 12f, 8.8f),
            "M12 11.2 V16.2",
            "M12 8.1 H12.01",
        )
    }
    /** Standard 6-dot vertical drag handle (`⋮⋮`) for reorderable cards & categories. */
    val DragHandle: ImageVector by lazy {
        solid(
            "DragHandle",
            circle(9.0f, 6.2f, 1.45f),
            circle(15.0f, 6.2f, 1.45f),
            circle(9.0f, 12.0f, 1.45f),
            circle(15.0f, 12.0f, 1.45f),
            circle(9.0f, 17.8f, 1.45f),
            circle(15.0f, 17.8f, 1.45f),
        )
    }
    /** Official 24x24 4-color Google "G" vector mark for OAuth buttons. */
    val Google: ImageVector by lazy {
        ImageVector.Builder(
            name = "GoogleBrand",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            addPath(
                pathData = addPathNodes("M22.56 12.25c0-.78-.07-1.53-.2-2.25H12v4.26h5.92c-.26 1.37-1.04 2.53-2.21 3.31v2.77h3.57c2.08-1.92 3.28-4.74 3.28-8.09z"),
                fill = SolidColor(Color(0xFF4285F4)),
            )
            addPath(
                pathData = addPathNodes("M12 23c2.97 0 5.46-.98 7.28-2.66l-3.57-2.77c-.98.66-2.23 1.06-3.71 1.06-2.86 0-5.29-1.93-6.16-4.53H2.18v2.84C3.99 20.53 7.7 23 12 23z"),
                fill = SolidColor(Color(0xFF34A853)),
            )
            addPath(
                pathData = addPathNodes("M5.84 14.09c-.22-.66-.35-1.36-.35-2.09s.13-1.43.35-2.09V7.07H2.18C1.43 8.55 1 10.22 1 12s.43 3.45 1.18 4.93l2.85-2.22.81-.62z"),
                fill = SolidColor(Color(0xFFFBBC05)),
            )
            addPath(
                pathData = addPathNodes("M12 5.38c1.62 0 3.06.56 4.21 1.64l3.15-3.15C17.45 2.09 14.97 1 12 1 7.7 1 3.99 3.47 2.18 7.07l3.66 2.84c.87-2.6 3.3-4.53 6.16-4.53z"),
                fill = SolidColor(Color(0xFFEA4335)),
            )
        }.build()
    }

    /** Radar sweep symbol for comprehensive node diagnostics (distinct from Gauge & Pulse). */
    val Radar: ImageVector by lazy {
        outline(
            "Radar",
            "M19.8 12 A7.8 7.8 0 1 1 12 4.2",
            "M16.2 12 A4.2 4.2 0 1 1 12 7.8",
            "M12 12 L18.2 5.8",
            circle(12f, 12f, 1.15f),
        )
    }
}
