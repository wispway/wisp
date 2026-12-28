package com.wisp.core.util

import java.net.URI

/** Shared by the Android and desktop clients, including sessions restored from disk. */
object AvatarPolicy {
    fun trustedUrl(raw: String?): String? {
        val url = raw?.trim()?.takeIf { it.length in 1..512 } ?: return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.rawUserInfo != null ||
            uri.rawAuthority.endsWith(':') || (uri.port != -1 && uri.port != 443)
        ) return null
        return url.takeIf {
            host == "avatars.githubusercontent.com" || host == "googleusercontent.com" || host.endsWith(".googleusercontent.com")
        }
    }

    // A small compressed response can still expand into a very large bitmap.
    fun canDecode(width: Int, height: Int): Boolean = width in 1..1024 && height in 1..1024
}
