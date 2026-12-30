package com.wisp.core.util

import java.net.InetAddress
import java.security.MessageDigest
import java.util.Locale

object NetUtil {
    private val IPV4_RE = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

    fun isIpv4(value: String): Boolean {
        val m = IPV4_RE.matchEntire(value) ?: return false
        return m.groupValues.drop(1).all { it.toIntOrNull() in 0..255 && (it.length == 1 || !it.startsWith("0")) }
    }

    fun isIpv6(value: String): Boolean {
        if (!value.contains(':')) return false
        if (value.any { !it.isLetterOrDigit() && it != ':' && it != '.' && it != '%' }) return false
        return try {
            // Avoid DNS lookups: an IPv6 literal is parsed directly.
            val addr = InetAddress.getByName(value.removePrefix("[").removeSuffix("]"))
            addr is java.net.Inet6Address
        } catch (_: Exception) {
            false
        }
    }

    fun isIp(value: String): Boolean = isIpv4(value) || isIpv6(value)

    fun isValidHost(value: String): Boolean {
        if (value.isBlank() || value.length > 253) return false
        if (isIpv4(value) || isIpv6(value)) return true
        val host = value.trimEnd('.')
        if (host.isEmpty()) return false
        val labels = host.split('.')
        return labels.all { label ->
            label.isNotEmpty() && label.length <= 63 &&
                label.all { it.isLetterOrDigit() || it == '-' || it == '_' } &&
                !label.startsWith('-') && !label.endsWith('-')
        }
    }

    fun isCidr(value: String, ipv6: Boolean): Boolean {
        val idx = value.indexOf('/')
        if (idx <= 0 || idx == value.length - 1) return false
        val addr = value.substring(0, idx)
        val prefix = value.substring(idx + 1).toIntOrNull() ?: return false
        return if (ipv6) isIpv6(addr) && prefix in 0..128 else isIpv4(addr) && prefix in 0..32
    }

    // sing-box parses prefixes with netip: no signs, padded lengths or IPv6 zones.
    fun isSingBoxCidr(value: String, ipv6: Boolean): Boolean {
        if ('%' in value || !isCidr(value, ipv6)) return false
        val prefix = value.substringAfter('/')
        return prefix == prefix.toInt().toString()
    }

    fun isUuid(value: String): Boolean =
        Regex("""^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$""").matches(value)

    /** Browser sign-in links, unlike DNS endpoints, may include an encoded query and fragment. */
    fun providerBrowserUrl(value: String): String? {
        val url = value.trim()
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return null
        val host = uri.host?.removeSurrounding("[", "]") ?: return null
        if (host.isBlank() || uri.rawUserInfo != null || uri.rawAuthority.endsWith(':') ||
            (uri.port != -1 && uri.port !in 1..65535)) return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val local = host.equals("localhost", true) || host == "127.0.0.1" || host == "::1"
        if (scheme != "https" && !(scheme == "http" && local)) return null
        // Android intent scheme matching is case-sensitive. Keep the rest byte-for-byte.
        return scheme + url.substring(uri.scheme.length)
    }

    fun isValidHttpsUrl(value: String): Boolean = parseHttps(value) != null

    /** Direct DNS supports IPv4 UDP (e.g. 223.5.5.5), DoH (https://...) and DoT (tls://...). */
    fun isValidDirectDns(value: String): Boolean =
        isIpv4(value) || parseHttps(value) != null || parseTlsDns(value) != null

    /** DoT transport (tls://host[:port], default port 853). */
    fun parseTlsDns(value: String): TlsDnsUrl? {
        val uri = runCatching { java.net.URI(value) }.getOrNull() ?: return null
        if (!uri.scheme.equals("tls", ignoreCase = true) || uri.rawUserInfo != null ||
            uri.rawFragment != null || uri.rawQuery != null || !uri.rawPath.isNullOrEmpty() ||
            uri.rawAuthority?.endsWith(':') == true
        ) return null
        val host = uri.host?.removeSurrounding("[", "]") ?: return null
        val port = if (uri.port == -1) 853 else uri.port
        if (!isValidHost(host) || port !in 1..65535) return null
        return TlsDnsUrl(host, port)
    }

    /** DoH transport takes a server, port and path. Never silently drop unsupported URL parts. */
    fun parseHttps(value: String): HttpsUrl? {
        val uri = runCatching { java.net.URI(value) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.rawUserInfo != null ||
            uri.rawFragment != null || uri.rawQuery != null || uri.rawAuthority?.endsWith(':') == true) return null
        val host = uri.host?.removeSurrounding("[", "]") ?: return null
        val port = if (uri.port == -1) 443 else uri.port
        if (!isValidHost(host) || port !in 1..65535) return null
        return HttpsUrl(host, port, uri.rawPath.orEmpty().ifEmpty { "/dns-query" })
    }

    data class HttpsUrl(val host: String, val port: Int, val path: String)
    data class TlsDnsUrl(val host: String, val port: Int)
}

object Hashing {
    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun shortId(prefix: String, identity: String): String = prefix + sha256Hex(identity).take(16)

    fun simpleHash(text: String): String = sha256Hex(text).take(16)
}

fun String.lowerAscii(): String = lowercase(Locale.ROOT)
