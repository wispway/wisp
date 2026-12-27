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
import com.sun.jna.Platform
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinBase
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.WispDesktopType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
internal class AppIconLoader(private val extract: (String) -> ImageBitmap?) {
    private val capacity = 96
    private val lanes = Array(8) { Mutex() }

    private data class CachedEntry(val bitmap: ImageBitmap?)

    private val lock = Any()
    private val cache = object : LinkedHashMap<String, CachedEntry>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedEntry>?): Boolean =
            size > capacity
    }

    fun getCached(rawPath: String): ImageBitmap? {
        val key = rawPath.trim().lowercase(Locale.US)
        if (key.isEmpty()) return null
        return synchronized(lock) { cache[key]?.bitmap }
    }

    suspend fun load(rawPath: String): ImageBitmap? {
        val trimmed = rawPath.trim()
        if (!WindowsAppIconCache.isSafeLocalExecutablePath(trimmed)) return null
        val key = trimmed.lowercase(Locale.US)
        // Rows for one process commonly appear in the same frame. Coalesce
        // misses without holding the UI cache lock across shell I/O.
        return lanes[key.hashCode().mod(lanes.size)].withLock {
            synchronized(lock) { cache[key] }?.let { return@withLock it.bitmap }
            withContext(Dispatchers.IO) {
                val extracted = extract(trimmed)
                synchronized(lock) { cache[key] = CachedEntry(extracted) }
                extracted
            }
        }
    }
}

object WindowsAppIconCache {
    private val loader = AppIconLoader(::extractIcon)

    internal fun isSafeLocalExecutablePath(rawPath: String): Boolean {
        val path = rawPath.trim().replace('/', '\\')
        if (path.length < 8 || path[0].lowercaseChar() !in 'a'..'z' || !path.startsWith(":\\", 1)) return false
        val parts = path.substring(3).split('\\')
        if (parts.any { it.isEmpty() || it.endsWith('.') || it.endsWith(' ') || ':' in it || '\u0000' in it }) return false
        return parts.last().length > 4 && parts.last().takeLast(4).lowercase(Locale.US) in setOf(".exe", ".com", ".msc")
    }

    fun getCached(rawPath: String): ImageBitmap? = loader.getCached(rawPath)
    suspend fun load(rawPath: String): ImageBitmap? = loader.load(rawPath)

    private fun extractIcon(path: String): ImageBitmap? = runCatching {
        if (!Platform.isWindows()) return@runCatching null
        // A drive-qualified path may still refer to a mapped network share.
        val type = Kernel32.INSTANCE.GetDriveType(path.take(2) + "\\")
        if (type != WinBase.DRIVE_FIXED && type != WinBase.DRIVE_REMOVABLE) return@runCatching null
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
        if (clean.isEmpty()) return "?"
        val first = clean.codePoints().filter(Character::isLetterOrDigit).findFirst().orElse(clean.codePointAt(0))
        return Character.toString(Character.toUpperCase(first))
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
