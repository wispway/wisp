package com.wisp.desktop.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.WispDesktopType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.util.Locale
import javax.swing.Icon
import javax.swing.filechooser.FileSystemView

/**
 * Bounded LRU cache extracting real Windows `.exe` application icons asynchronously on `Dispatchers.IO`.
 * Strictly skips UNC/network paths and non-existent files so connection lists never stall.
 */
object WindowsAppIconCache {
    private const val MAX_ENTRIES = 96

    private data class CachedEntry(val bitmap: ImageBitmap?)

    private val lock = Any()
    private val cache = object : LinkedHashMap<String, CachedEntry>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedEntry>?): Boolean =
            size > MAX_ENTRIES
    }

    internal fun isSafeLocalExecutablePath(rawPath: String): Boolean {
        val trimmed = rawPath.trim()
        if (trimmed.length < 4 || trimmed.startsWith("\\\\") || trimmed.startsWith("//")) return false
        val lower = trimmed.lowercase(Locale.US)
        return lower.endsWith(".exe") || lower.endsWith(".com") || lower.endsWith(".msc")
    }

    fun getCached(rawPath: String): ImageBitmap? {
        val key = rawPath.trim().lowercase(Locale.US)
        if (key.isEmpty()) return null
        return synchronized(lock) { cache[key]?.bitmap }
    }

    suspend fun load(rawPath: String): ImageBitmap? {
        val trimmed = rawPath.trim()
        if (!isSafeLocalExecutablePath(trimmed)) return null
        val key = trimmed.lowercase(Locale.US)
        synchronized(lock) {
            cache[key]?.let { return it.bitmap }
        }
        val extracted = withContext(Dispatchers.IO) { extractIcon(trimmed) }
        synchronized(lock) {
            cache[key] = CachedEntry(extracted)
        }
        return extracted
    }

    private fun extractIcon(path: String): ImageBitmap? = runCatching {
        val file = File(path)
        if (!file.isFile) return@runCatching null
        val fsv = FileSystemView.getFileSystemView()
        val swingIcon: Icon = runCatching { fsv.getSystemIcon(file, 32, 32) }.getOrNull()
            ?: fsv.getSystemIcon(file)
            ?: return@runCatching null
        val w = swingIcon.iconWidth.coerceIn(16, 64)
        val h = swingIcon.iconHeight.coerceIn(16, 64)
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g: Graphics2D = img.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            swingIcon.paintIcon(null, g, 0, 0)
        } finally {
            g.dispose()
        }
        img.toComposeImageBitmap()
    }.getOrNull()

    internal fun monogramFor(processName: String): String {
        val clean = processName.trim().substringBeforeLast('.')
        val first = clean.firstOrNull { it.isLetterOrDigit() } ?: clean.firstOrNull()
        return first?.uppercaseChar()?.toString() ?: "?"
    }
}

/**
 * Restrained 20dp application icon for Recent Connections and Activity rows.
 * Renders the genuine Windows `.exe` icon when available, falling back to a calm monochrome monogram squircle.
 */
@Composable
fun WindowsAppBadge(
    processName: String,
    processPath: String,
    size: Dp = 20.dp,
    modifier: Modifier = Modifier,
) {
    val c = LocalDesktopColors.current
    val normalizedKey = remember(processPath) { processPath.trim() }
    var bitmap by remember(normalizedKey) { mutableStateOf(WindowsAppIconCache.getCached(normalizedKey)) }

    LaunchedEffect(normalizedKey) {
        if (bitmap == null && normalizedKey.isNotEmpty()) {
            bitmap = WindowsAppIconCache.load(normalizedKey)
        }
    }

    val shape = RoundedCornerShape(5.5.dp)
    val loaded = bitmap
    if (loaded != null) {
        Box(
            modifier = modifier
                .size(size)
                .clip(shape),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                bitmap = loaded,
                contentDescription = processName,
                filterQuality = FilterQuality.Medium,
                modifier = Modifier.size(size),
            )
        }
    } else {
        Box(
            modifier = modifier
                .size(size)
                .clip(shape)
                .background(c.surfaceSubtle)
                .border(0.75.dp, c.surfaceBorder, shape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = WindowsAppIconCache.monogramFor(processName),
                style = WispDesktopType.small.copy(
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = c.mid,
            )
        }
    }
}
