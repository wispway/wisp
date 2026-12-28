package com.wisp.desktop.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.WispDesktopType
import com.wisp.core.util.AvatarPolicy
import com.wisp.core.util.Hashing
import com.wisp.desktop.data.writeBytesAtomic
import com.wisp.desktop.runtime.DesktopUpdateChecker
import com.wisp.desktop.runtime.DesktopUpdateHttp
import com.wisp.desktop.runtime.SystemProxySnapshot
import com.wisp.desktop.runtime.readUpdateNetwork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Locale
import java.util.Collections
import java.util.concurrent.TimeUnit

/** Official 24x24 GitHub Octocat vector silhouette. */
val GitHubBrandVector: ImageVector by lazy {
    ImageVector.Builder(
        name = "GitHubOctocat",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        addPath(
            pathData = addPathNodes(
                "M12 2C6.48 2 2 6.58 2 12.26C2 16.8 4.87 20.64 8.84 21.99C9.34 22.08 9.52 21.77 9.52 21.5C9.52 21.26 9.51 20.47 9.51 19.62C6.73 20.24 6.14 18.41 6.14 18.41C5.68 17.22 5.03 16.91 5.03 16.91C4.12 16.28 5.1 16.29 5.1 16.29C6.1 16.36 6.63 17.34 6.63 17.34C7.52 18.9 8.97 18.45 9.54 18.19C9.63 17.53 9.89 17.08 10.17 16.82C7.95 16.56 5.62 15.69 5.62 11.77C5.62 10.65 6.01 9.74 6.65 9.03C6.55 8.77 6.2 7.72 6.75 6.31C6.75 6.31 7.59 6.04 9.5 7.36C10.3 7.13 11.15 7.02 12 7.02C12.85 7.02 13.7 7.13 14.5 7.36C16.41 6.04 17.25 6.31 17.25 6.31C17.8 7.72 17.45 8.77 17.35 9.03C17.99 9.74 18.38 10.65 18.38 11.77C18.38 15.7 16.04 16.56 13.82 16.81C14.18 17.13 14.5 17.75 14.5 18.71C14.5 20.08 14.49 21.18 14.49 21.5C14.49 21.77 14.67 22.09 15.18 21.99C19.14 20.64 22 16.8 22 12.26C22 6.58 17.52 2 12 2Z",
            ),
            fill = SolidColor(Color.Black),
        )
    }.build()
}

/** Official 24x24 OpenAI Blossom SVG path (exact Simple Icons geometry). */
internal val OpenAIBrandVector: ImageVector by lazy {
    ImageVector.Builder(
        name = "OpenAIBrand",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        addPath(
            pathData = addPathNodes(
                "M22.2819 9.8211a5.9847 5.9847 0 0 0-.5157-4.9108 6.0462 6.0462 0 0 0-6.5098-2.9A6.0651 6.0651 0 0 0 4.9807 4.1818a5.9847 5.9847 0 0 0-3.9977 2.9 6.0462 6.0462 0 0 0 .7427 7.0966 5.98 5.98 0 0 0 .511 4.9107 6.051 6.051 0 0 0 6.5146 2.9001A5.9847 5.9847 0 0 0 13.2599 24a6.0557 6.0557 0 0 0 5.7718-4.2058 5.9894 5.9894 0 0 0 3.9977-2.9001 6.0557 6.0557 0 0 0-.7475-7.0729zm-9.022 12.6081a4.4755 4.4755 0 0 1-2.8764-1.0408l.1419-.0804 4.7783-2.7582a.7948.7948 0 0 0 .3927-.6813v-6.7369l2.02 1.1686a.071.071 0 0 1 .038.052v5.5826a4.504 4.504 0 0 1-4.4945 4.4944zm-9.6607-4.1254a4.4708 4.4708 0 0 1-.5346-3.0137l.142.0852 4.783 2.7582a.7712.7712 0 0 0 .7806 0l5.8428-3.3685v2.3324a.0804.0804 0 0 1-.0332.0615L9.74 19.9502a4.4992 4.4992 0 0 1-6.1408-1.6464zM2.3408 7.8956a4.485 4.485 0 0 1 2.3655-1.9728V11.6a.7664.7664 0 0 0 .3879.6765l5.8144 3.3543-2.0201 1.1685a.0757.0757 0 0 1-.071 0l-4.8303-2.7865A4.504 4.504 0 0 1 2.3408 7.872zm16.5963 3.8558L13.1038 8.364 15.1192 7.2a.0757.0757 0 0 1 .071 0l4.8303 2.7913a4.4944 4.4944 0 0 1-.6765 8.1042v-5.6772a.79.79 0 0 0-.407-.667zm2.0107-3.0231l-.142-.0852-4.7735-2.7818a.7759.7759 0 0 0-.7854 0L9.409 9.2297V6.8974a.0662.0662 0 0 1 .0284-.0615l4.8303-2.7866a4.4992 4.4992 0 0 1 6.6802 4.66zM8.3065 12.863l-2.02-1.1638a.0804.0804 0 0 1-.038-.0567V6.0742a4.4992 4.4992 0 0 1 7.3757-3.4537l-.142.0805L8.704 5.459a.7948.7948 0 0 0-.3927.6813zm1.0976-2.3654l2.602-1.4998 2.6069 1.4998v2.9994l-2.5974 1.4997-2.6067-1.4997Z",
            ),
            fill = SolidColor(Color.Black),
        )
    }.build()
}

/** Official 24x24 4-color Google "G" SVG vector. */
internal val GoogleBrandVector: ImageVector by lazy {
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

/** Official 24x24 YouTube SVG vector (red rounded plate + crisp white play arrow). */
internal val YouTubeBrandVector: ImageVector by lazy {
    ImageVector.Builder(
        name = "YouTubeBrand",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        addPath(
            pathData = addPathNodes("M23.498 6.186a3.016 3.016 0 0 0-2.122-2.136C19.505 3.545 12 3.545 12 3.545s-7.505 0-9.377.505A3.017 3.017 0 0 0 .502 6.186C0 8.07 0 12 0 12s0 3.93.502 5.814a3.016 3.016 0 0 0 2.122 2.136c1.871.505 9.376.505 9.376.505s7.505 0 9.377-.505a3.015 3.015 0 0 0 2.122-2.136C24 15.93 24 12 24 12s0-3.93-.502-5.814z"),
            fill = SolidColor(Color(0xFFFF0033)),
        )
        addPath(
            pathData = addPathNodes("M9.545 15.568V8.432L15.818 12l-6.273 3.568z"),
            fill = SolidColor(Color.White),
        )
    }.build()
}

/**
 * Authentic vector brand marks for the 2x2 Connectivity Probe grid (Google, GitHub, OpenAI, YouTube).
 * Always uses verified official SVG geometry — never approximate hand-coded shapes.
 */
@Composable
fun ConnectivityBrandIcon(
    probeName: String,
    size: Dp = 18.dp,
    modifier: Modifier = Modifier,
) {
    val c = LocalDesktopColors.current
    val key = probeName.trim().lowercase(Locale.US)
    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        when {
            key.contains("google") -> Image(
                imageVector = GoogleBrandVector,
                contentDescription = "Google",
                modifier = Modifier.size(size),
            )
            key.contains("github") -> Icon(
                imageVector = GitHubBrandVector,
                contentDescription = "GitHub",
                tint = c.ink,
                modifier = Modifier.size(size),
            )
            key.contains("openai") || key.contains("gpt") -> Icon(
                imageVector = OpenAIBrandVector,
                contentDescription = "OpenAI",
                tint = c.ink,
                modifier = Modifier.size(size),
            )
            key.contains("youtube") -> Image(
                imageVector = YouTubeBrandVector,
                contentDescription = "YouTube",
                modifier = Modifier.size(size),
            )
            else -> Icon(
                imageVector = Icons.Rounded.Public,
                contentDescription = probeName,
                tint = c.mid,
                modifier = Modifier.size(size),
            )
        }
    }
}

internal enum class ProxyGroupIconKind {
    AUTO_TEST,
    AI,
    MEDIA,
    GAMING,
    DIRECT,
    REJECT,
    SELECTOR,
    DEFAULT,
}

internal fun classifyProxyGroupIcon(group: Group): ProxyGroupIconKind {
    val n = group.name.trim().lowercase(Locale.US)
    return when {
        group.type == GroupType.URL_TEST || n.contains("自动") || n.contains("auto") || n.contains("测速") || n.contains("延迟") -> ProxyGroupIconKind.AUTO_TEST
        n.contains("ai") || n.contains("gpt") || n.contains("openai") || n.contains("claude") || n.contains("gemini") -> ProxyGroupIconKind.AI
        n.contains("流媒体") || n.contains("影音") || n.contains("视频") || n.contains("youtube") || n.contains("netflix") || n.contains("media") || n.contains("spotify") -> ProxyGroupIconKind.MEDIA
        n.contains("游戏") || n.contains("game") || n.contains("steam") -> ProxyGroupIconKind.GAMING
        n.contains("直连") || n.contains("国内") || n.contains("direct") || n.contains("china") -> ProxyGroupIconKind.DIRECT
        n.contains("拦截") || n.contains("广告") || n.contains("reject") || n.contains("block") -> ProxyGroupIconKind.REJECT
        n.contains("节点") || n.contains("选择") || n.contains("proxy") || n.contains("默认") || n.contains("主") -> ProxyGroupIconKind.SELECTOR
        else -> ProxyGroupIconKind.DEFAULT
    }
}

/**
 * Refined semantic vector badge for Proxy Groups Quick View (replaces crude single Chinese characters).
 */
@Composable
fun ProxyGroupSemanticIcon(
    group: Group,
    size: Dp = 28.dp,
    modifier: Modifier = Modifier,
) {
    val c = LocalDesktopColors.current
    val kind = classifyProxyGroupIcon(group)
    val (vector, tint) = when (kind) {
        ProxyGroupIconKind.AUTO_TEST -> Icons.Rounded.Bolt to c.amber
        ProxyGroupIconKind.AI -> Icons.Rounded.AutoAwesome to c.accent
        ProxyGroupIconKind.MEDIA -> Icons.Rounded.PlayArrow to Color(0xFFE11D48)
        ProxyGroupIconKind.GAMING -> Icons.Rounded.SportsEsports to c.success
        ProxyGroupIconKind.DIRECT -> Icons.Rounded.NearMe to c.success
        ProxyGroupIconKind.REJECT -> Icons.Rounded.Shield to c.red
        ProxyGroupIconKind.SELECTOR -> Icons.Rounded.Tune to c.accent
        ProxyGroupIconKind.DEFAULT -> Icons.Rounded.Public to c.mid
    }
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(tint.copy(alpha = if (c.dark) 0.16f else 0.10f))
            .border(0.75.dp, tint.copy(alpha = if (c.dark) 0.22f else 0.14f), shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = vector,
            contentDescription = group.name,
            tint = tint,
            modifier = Modifier.size(size * 0.56f),
        )
    }
}

/** Official vector logo for third-party OAuth buttons (GitHub / Google). */
@Composable
fun OAuthProviderIcon(
    providerId: String,
    size: Dp = 16.dp,
    modifier: Modifier = Modifier,
) {
    val c = LocalDesktopColors.current
    when (providerId.trim().lowercase(Locale.US)) {
        "google" -> Image(
            imageVector = GoogleBrandVector,
            contentDescription = "Google",
            modifier = modifier.size(size),
        )
        "github" -> Icon(
            imageVector = GitHubBrandVector,
            contentDescription = "GitHub",
            tint = c.ink,
            modifier = modifier.size(size),
        )
        else -> Icon(
            imageVector = Icons.Rounded.Public,
            contentDescription = providerId,
            tint = c.mid,
            modifier = modifier.size(size),
        )
    }
}

data class DesktopAvatarContext(
    val avatarsDir: File? = null,
    val localMixedPort: Int? = null,
)

val LocalDesktopAvatarContext = compositionLocalOf { DesktopAvatarContext() }

internal object DesktopAvatarCache {
    private const val MAX_BYTES = 2 * 1024 * 1024
    private const val MAX_DISK_ENTRIES = 8
    private val cache = Collections.synchronizedMap(object : LinkedHashMap<String, ImageBitmap>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?) = size > 8
    })
    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    fun get(url: String): ImageBitmap? = cache[url]

    internal fun clearMemoryForTests() {
        cache.clear()
    }

    internal fun diskFileFor(avatarsDir: File, url: String): File =
        File(avatarsDir, "${Hashing.sha256Hex(url.toByteArray(Charsets.UTF_8))}.img")

    private fun decodeTrustedBytes(bytes: ByteArray): ImageBitmap? {
        if (bytes.isEmpty() || bytes.size > MAX_BYTES) return null
        return runCatching {
            org.jetbrains.skia.Image.makeFromEncoded(bytes).use { image ->
                if (AvatarPolicy.canDecode(image.width, image.height)) image.toComposeImageBitmap() else null
            }
        }.getOrNull()
    }

    private fun pruneDiskCache(avatarsDir: File) {
        val files = avatarsDir.listFiles { f -> f.isFile && f.name.endsWith(".img") } ?: return
        if (files.size <= MAX_DISK_ENTRIES) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_DISK_ENTRIES)
            .forEach { runCatching { it.delete() } }
    }

    suspend fun load(
        url: String,
        localMixedPort: Int? = null,
        avatarsDir: File? = null,
        baseClient: OkHttpClient = client,
        systemProxy: () -> SystemProxySnapshot? = DesktopUpdateChecker::readWindowsSystemProxy,
    ): ImageBitmap? = withContext(Dispatchers.IO) {
        if (AvatarPolicy.trustedUrl(url) == null) return@withContext null
        cache[url]?.let { return@withContext it }

        if (avatarsDir != null) {
            val cachedFile = diskFileFor(avatarsDir, url)
            if (cachedFile.isFile && cachedFile.length() in 1..MAX_BYTES) {
                val diskBytes = runCatching { cachedFile.readBytes() }.getOrNull()
                val diskBitmap = diskBytes?.let(::decodeTrustedBytes)
                if (diskBitmap != null) {
                    runCatching { cachedFile.setLastModified(System.currentTimeMillis()) }
                    cache[url] = diskBitmap
                    return@withContext diskBitmap
                } else {
                    runCatching { cachedFile.delete() }
                }
            }
        }

        val http = DesktopUpdateHttp(baseClient, localMixedPort, systemProxy)
        val bytes = runCatching {
            val req = Request.Builder().url(url).get().build()
            http.execute(req, allowRedirects = false) { resp ->
                if (!resp.isSuccessful) return@execute ByteArray(0)
                val body = resp.body ?: return@execute ByteArray(0)
                readUpdateNetwork {
                    val stream = body.byteStream()
                    val buf = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val read = stream.read(chunk)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_BYTES) return@readUpdateNetwork ByteArray(0)
                        buf.write(chunk, 0, read)
                    }
                    buf.toByteArray()
                }
            }
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return@withContext null

        val bitmap = decodeTrustedBytes(bytes) ?: return@withContext null
        if (avatarsDir != null) {
            runCatching {
                writeBytesAtomic(diskFileFor(avatarsDir, url), bytes)
                pruneDiskCache(avatarsDir)
            }
        }
        cache[url] = bitmap
        bitmap
    }
}

/**
 * Circular user avatar displaying real OAuth profile photo when available,
 * gracefully falling back to a Cobalt gradient initial monogram.
 */
@Composable
fun DesktopAccountAvatar(
    username: String,
    avatarUrl: String?,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val c = LocalDesktopColors.current
    val avatarCtx = LocalDesktopAvatarContext.current
    val cleanUrl = AvatarPolicy.trustedUrl(avatarUrl)
    var bitmap by remember(cleanUrl) { mutableStateOf(cleanUrl?.let(DesktopAvatarCache::get)) }
    LaunchedEffect(cleanUrl, avatarCtx.localMixedPort, avatarCtx.avatarsDir) {
        if (cleanUrl != null && bitmap == null) {
            bitmap = DesktopAvatarCache.load(
                url = cleanUrl,
                localMixedPort = avatarCtx.localMixedPort,
                avatarsDir = avatarCtx.avatarsDir,
            )
        }
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF56B2FF), Color(0xFF0A7AFF), Color(0xFF004EC4)),
                ),
            )
            .border(0.75.dp, Color.White.copy(alpha = if (c.dark) 0.16f else 0.35f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        val img = bitmap
        if (img != null) {
            Image(
                bitmap = img,
                contentDescription = username,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(size).clip(CircleShape),
            )
        } else {
            Text(
                text = username.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "W",
                style = WispDesktopType.caption.copy(
                    fontSize = (size.value * 0.42f).sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = Color.White,
            )
        }
    }
}
