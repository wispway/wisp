package com.wisp.core.parse

import com.wisp.core.model.Node
import com.wisp.core.model.ProfileSource
import com.wisp.core.util.Hashing
import com.wisp.core.util.NetUtil
import java.net.URLDecoder
import java.util.Base64

data class ImportContext(
    val profileId: String,
    val name: String,
    val updatedAt: String,
    val source: ProfileSource,
    val externalProviders: Map<String, String> = emptyMap(),
    val excludeKeywords: List<String> = emptyList(),
    val stripInfoNodes: Boolean = false,
    val excludeRegex: String? = null,
    val renameRules: List<NodeRenameRule> = emptyList(),
)

data class RawLink(
    val scheme: String,
    val userInfo: String?,
    val host: String,
    val portString: String?,
    val path: String,
    val query: Map<String, String>,
    val fragment: String?,
) {
    val port: Int? get() = portString?.toIntOrNull()
}

object ParseUtil {
    fun decodeBase64Flexible(input: String): ByteArray? {
        var s = input.trim().replace("-", "+").replace("_", "/").filterNot { it.isWhitespace() }
        if (s.isEmpty()) return null
        val rem = s.length % 4
        if (rem == 1) return null
        if (rem > 0) s += "=".repeat(4 - rem)
        return try {
            Base64.getDecoder().decode(s)
        } catch (_: Exception) {
            try {
                Base64.getUrlDecoder().decode(s)
            } catch (_: Exception) {
                null
            }
        }
    }

    fun decodeBase64Text(input: String): String? = decodeBase64Flexible(input)?.toString(Charsets.UTF_8)

    fun percentDecode(value: String): String = try {
        URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
    } catch (_: Exception) {
        value
    }

    fun parseQuery(query: String): Map<String, String> {
        if (query.isEmpty()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        for (part in query.split('&')) {
            if (part.isEmpty()) continue
            val idx = part.indexOf('=')
            val key = percentDecode(if (idx >= 0) part.substring(0, idx) else part)
            val value = if (idx >= 0) percentDecode(part.substring(idx + 1)) else ""
            if (!map.containsKey(key)) map[key] = value
        }
        return map
    }

    /**
     * Parse scheme://[userinfo@]host[:port][/path][?query][#fragment].
     * Raw port string is preserved so callers can detect port-hopping lists.
     */
    fun parseLink(link: String): RawLink? {
        val idx = link.indexOf("://")
        if (idx <= 0) return null
        val scheme = link.substring(0, idx).lowercase()
        var rest = link.substring(idx + 3)
        var fragment: String? = null
        val hash = rest.indexOf('#')
        if (hash >= 0) {
            fragment = percentDecode(rest.substring(hash + 1))
            rest = rest.substring(0, hash)
        }
        var queryStr = ""
        val q = rest.indexOf('?')
        if (q >= 0) {
            queryStr = rest.substring(q + 1)
            rest = rest.substring(0, q)
        }
        var path = ""
        // Some WireGuard clients leave Base64 slashes in the key before the authority delimiter.
        val pathStart = if (scheme == "wg" || scheme == "wireguard") rest.lastIndexOf('@') + 1 else 0
        val slash = rest.indexOf('/', startIndex = pathStart)
        if (slash >= 0) {
            path = rest.substring(slash)
            rest = rest.substring(0, slash)
        }
        var userInfo: String? = null
        val at = rest.lastIndexOf('@')
        if (at >= 0) {
            userInfo = percentDecode(rest.substring(0, at))
            rest = rest.substring(at + 1)
        }
        var host: String
        var portString: String? = null
        if (rest.startsWith("[")) {
            val close = rest.indexOf(']')
            if (close < 0) return null
            host = rest.substring(1, close)
            val tail = rest.substring(close + 1)
            if (tail.startsWith(":")) portString = tail.substring(1)
            else if (tail.isNotEmpty()) return null
        } else {
            val colon = rest.lastIndexOf(':')
            if (colon >= 0 && rest.indexOf(':') == colon) {
                host = rest.substring(0, colon)
                portString = rest.substring(colon + 1)
            } else {
                host = rest
            }
        }
        host = host.trim().removePrefix("[").removeSuffix("]")
        if (host.isEmpty()) return null
        return RawLink(scheme, userInfo, host, portString, path.ifEmpty { "" }, parseQuery(queryStr), fragment)
    }

    fun displayName(fragment: String?, internalName: String?, host: String, port: Int): String {
        val f = fragment?.trim()
        if (!f.isNullOrEmpty()) return sanitizeName(f)
        val n = internalName?.trim()
        if (!n.isNullOrEmpty()) return sanitizeName(n)
        return sanitizeName("$host:$port")
    }

    fun sanitizeName(name: String): String = name.replace(Regex("[\\r\\n\\t]"), " ").trim().take(128)

    /** Stable identity digest for duplicate detection and node IDs (CONTRACT §1.1). */
    fun nodeIdentity(node: Node): String {
        val p = node.params
        val tls = node.tls
        val t = node.transport
        val fields = listOf(
            node.type, node.server.lowercase(), node.port.toString(),
            p.method ?: "", p.username ?: "", p.password ?: "", p.uuid ?: "", p.alterId?.toString() ?: "",
            p.security ?: "", p.flow ?: "", p.plugin ?: "", p.pluginOpts ?: "",
            p.obfs?.let { "${it.type}:${it.password}" } ?: "",
            p.upMbps?.toString() ?: "", p.downMbps?.toString() ?: "",
            p.congestionControl ?: "", p.udpRelayMode ?: "",
            tls?.let { "tls:${it.enabled}:${it.sni ?: ""}:${it.insecure ?: false}:${it.alpn?.joinToString(",") ?: ""}:${it.fingerprint ?: ""}:${it.reality?.let { r -> "${r.publicKey}:${r.shortId ?: ""}" } ?: ""}" } ?: "tls:null",
            t?.let { "tr:${it.type}:${it.path ?: ""}:${it.host ?: ""}:${it.headers?.toSortedMap()?.toString() ?: ""}:${it.serviceName ?: ""}" } ?: "tr:tcp",
        )
        // Empty extension fields must not change IDs stored by v1.11 and earlier.
        val extension = listOf(
            p.serverPorts?.joinToString(",") ?: "", p.hopInterval ?: "",
            p.privateKey ?: "", p.peerPublicKey ?: "", p.preSharedKey ?: "",
            p.localAddress?.joinToString(",") ?: "",
            p.reserved?.joinToString(",") ?: "", p.mtu?.toString() ?: "",
            p.idleSessionCheckInterval ?: "", p.idleSessionTimeout ?: "", p.minIdleSession?.toString() ?: "",
            node.detour ?: "",
        )
        if (fields.any { '|' in it } || extension.any { '|' in it }) {
            return "|v2|" + (fields + extension).joinToString("") { "${it.length}:$it" }
        }
        val base = fields.joinToString("|")
        return if (extension.all { it.isEmpty() }) base else base + "|v2|" + extension.joinToString("|")
    }

    fun newNodeId(node: Node, usedIds: MutableSet<String>, warnings: MutableList<com.wisp.core.model.Diagnostic>, where: String): String {
        val base = Hashing.shortId("n_", nodeIdentity(node))
        var id = base
        var suffix = 2
        while (!usedIds.add(id)) {
            id = "${base}_${suffix++}"
            if (suffix - 2 <= 8) {
                warnings += com.wisp.core.model.Diagnostic(
                    com.wisp.core.model.Codes.W_IMPORT_DUPLICATE, where,
                    "节点标识冲突，已添加后缀 ${id.removePrefix(base)}",
                )
            }
        }
        return id
    }

    fun normalizeAlpn(raw: String?): List<String>? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        return parts.ifEmpty { null }
    }

    fun normalizeFingerprint(raw: String?): String? {
        val v = raw?.trim()?.lowercase() ?: return null
        if (v.isEmpty()) return null
        return if (v in com.wisp.core.model.Reserved.UTLS_FINGERPRINTS) v else null
    }

    fun parseBandwidthMbps(raw: Any?): Int? {
        if (raw == null) return null
        val text = raw.toString().trim().lowercase()
        val num = Regex("""^(\d+)\s*(mbps|m|gbps|g)?""").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        return if (text.contains("gbps") || text.endsWith("g")) num * 1024 else num
    }

    fun isValidPort(port: Int?): Boolean = port != null && port in 1..65535

    fun firstNonBlank(vararg values: String?): String? = values.firstOrNull { !it.isNullOrBlank() }

    fun normalizeServerHost(host: String): String = host.trim().removePrefix("[").removeSuffix("]")

    fun isDomainOnly(host: String): Boolean = !NetUtil.isIp(host)

    /** Normalizes Hysteria2 port-hopping lists (e.g. "20000-30000,40000:45000") into sing-box "start:end" entries. */
    fun parsePortHoppingRanges(raw: String?): List<String>? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        val out = mutableListOf<String>()
        for (token in text.split(',', ';', '/')) {
            val s = token.trim()
            if (s.isEmpty()) continue
            val normalized = when {
                ':' in s -> com.wisp.core.policy.CompositeRuleHelper.normalizePortSpec(s)
                '-' in s -> com.wisp.core.policy.CompositeRuleHelper.normalizePortSpec(s)
                else -> s.toIntOrNull()?.takeIf { it in 1..65535 }?.let { "$it:$it" }
            } ?: continue
            if (':' in normalized) out += normalized
            else out += "$normalized:$normalized"
        }
        return out.distinct().takeIf { it.isNotEmpty() }
    }

    /** Parses WireGuard reserved field from int list, CSV string, or 3-byte Base64 string. */
    fun parseWireGuardReserved(raw: Any?): List<Int>? = when (raw) {
        null -> null
        is List<*> -> raw.mapNotNull { (it as? Number)?.toInt() ?: it?.toString()?.trim()?.toIntOrNull() }
            .takeIf { it.size == 3 && it.all { b -> b in 0..255 } }
        is String -> {
            val s = raw.trim()
            when {
                s.isEmpty() -> null
                ',' in s -> s.split(',').mapNotNull { it.trim().toIntOrNull() }
                    .takeIf { it.size == 3 && it.all { b -> b in 0..255 } }
                else -> decodeBase64Flexible(s)?.takeIf { it.size == 3 }?.map { it.toInt() and 0xFF }
            }
        }
        else -> null
    }

    /** Normalizes a bare IPv4/IPv6 or CIDR into a valid WireGuard local interface CIDR prefix. */
    fun normalizeLocalAddress(raw: String): String? {
        val s = raw.trim().removeSurrounding("[", "]")
        if (s.isEmpty()) return null
        return when {
            NetUtil.isCidr(s, false) || NetUtil.isCidr(s, true) -> s
            NetUtil.isIpv4(s) -> "$s/32"
            NetUtil.isIpv6(s) -> "$s/128"
            else -> null
        }
    }
}
