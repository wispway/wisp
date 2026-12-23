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

    fun isUuid(value: String): Boolean =
        Regex("""^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$""").matches(value)

    fun isValidHttpsUrl(value: String): Boolean {
        if (!value.startsWith("https://", ignoreCase = true)) return false
        val rest = value.substring(8)
        if (rest.isBlank() || rest.any { it.isWhitespace() }) return false
        val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty()) return false
        val host = when {
            authority.startsWith("[") -> authority.substringAfter('[').substringBefore(']')
            else -> authority.substringBefore(':')
        }
        if (authority.contains('@')) return false
        return isValidHost(host)
    }

    /** Return host/port/path from an https URL, or null when malformed. */
    fun parseHttps(value: String): HttpsUrl? {
        if (!isValidHttpsUrl(value)) return null
        val rest = value.substring(8)
        val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        val hostPart: String
        val portPart: String?
        if (authority.startsWith("[")) {
            hostPart = authority.substringAfter('[').substringBefore(']')
            portPart = authority.substringAfter(']', "").removePrefix(":").ifEmpty { null }
        } else if (authority.contains(':')) {
            hostPart = authority.substringBefore(':')
            portPart = authority.substringAfter(':')
        } else {
            hostPart = authority
            portPart = null
        }
        val port = portPart?.toIntOrNull() ?: 443
        if (port !in 1..65535) return null
        val afterAuthority = rest.removePrefix(authority)
        val path = afterAuthority.substringBefore('?').substringBefore('#').ifEmpty { "/dns-query" }
        return HttpsUrl(hostPart, port, path)
    }

    data class HttpsUrl(val host: String, val port: Int, val path: String)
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
