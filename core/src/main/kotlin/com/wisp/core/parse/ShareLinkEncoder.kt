package com.wisp.core.parse

import com.wisp.core.model.Node
import com.wisp.core.model.NodeTypes
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URLEncoder
import java.util.Base64

/**
 * Pure JVM single-node share-link encoder for Wisp protocols.
 * Encoded links round-trip through [ShareLinkImporter] without losing supported fields.
 */
object ShareLinkEncoder {

    fun encode(node: Node): String? {
        // A single-node URI cannot represent a required relay or selector.
        if (node.detour != null) return null
        if (node.server.isBlank() || node.port !in 1..65535) return null
        return when (node.type) {
            NodeTypes.VLESS -> encodeVless(node)
            NodeTypes.VMESS -> encodeVmess(node)
            NodeTypes.TROJAN -> encodeTrojan(node)
            NodeTypes.SHADOWSOCKS -> encodeShadowsocks(node)
            NodeTypes.HYSTERIA2 -> encodeHysteria2(node)
            NodeTypes.TUIC -> encodeTuic(node)
            NodeTypes.ANYTLS -> encodeAnyTls(node)
            NodeTypes.WIREGUARD -> encodeWireGuard(node)
            NodeTypes.SOCKS -> encodeSocksOrHttp(node, "socks5")
            NodeTypes.HTTP -> encodeSocksOrHttp(node, if (node.tls?.enabled == true) "https" else "http")
            else -> null
        }
    }

    private fun encodeSocksOrHttp(node: Node, scheme: String): String {
        val user = node.params.username?.takeIf { it.isNotEmpty() }
        val pass = node.params.password?.takeIf { it.isNotEmpty() }
        val auth = when {
            pass != null -> "${encodeUriPart(user.orEmpty())}:${encodeUriPart(pass)}@"
            user != null -> "${encodeUriPart(user)}@"
            else -> ""
        }
        val q = LinkedHashMap<String, String>()
        if (node.type == NodeTypes.HTTP) {
            q[ProfileParser.HTTP_PROXY_MARKER] = "1"
            node.tls?.takeIf { it.enabled }?.let { tls ->
                tls.sni?.takeIf { it.isNotBlank() }?.let { q["sni"] = it }
                tls.alpn?.takeIf { it.isNotEmpty() }?.let { q["alpn"] = it.joinToString(",") }
                tls.fingerprint?.takeIf { it.isNotBlank() }?.let { q["fp"] = it }
                tls.insecure?.let { q["allowInsecure"] = if (it) "1" else "0" }
            }
        }
        return "$scheme://$auth${formatHost(node.server)}:${node.port}${formatQuery(q)}${formatFragment(node.name)}"
    }

    private fun encodeVless(node: Node): String? {
        val uuid = node.params.uuid?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val q = LinkedHashMap<String, String>()
        q["encryption"] = "none"
        node.params.flow?.trim()?.takeIf { it.isNotEmpty() }?.let { q["flow"] = it }
        val tls = node.tls
        when {
            tls?.reality != null -> {
                q["security"] = "reality"
                q["pbk"] = tls.reality.publicKey
                tls.reality.shortId?.takeIf { it.isNotBlank() }?.let { q["sid"] = it }
                tls.sni?.takeIf { it.isNotBlank() }?.let { q["sni"] = it }
                tls.fingerprint?.takeIf { it.isNotBlank() }?.let { q["fp"] = it }
                tls.alpn?.takeIf { it.isNotEmpty() }?.let { q["alpn"] = it.joinToString(",") }
            }
            tls?.enabled == true -> {
                q["security"] = "tls"
                tls.sni?.takeIf { it.isNotBlank() }?.let { q["sni"] = it }
                tls.fingerprint?.takeIf { it.isNotBlank() }?.let { q["fp"] = it }
                tls.alpn?.takeIf { it.isNotEmpty() }?.let { q["alpn"] = it.joinToString(",") }
                if (tls.insecure == true) q["allowInsecure"] = "1"
            }
            else -> q["security"] = "none"
        }
        appendTransport(node, q)
        return "vless://${encodeUriPart(uuid)}@${formatHost(node.server)}:${node.port}${formatQuery(q)}${formatFragment(node.name)}"
    }

    private fun encodeTrojan(node: Node): String? {
        val password = node.params.password?.takeIf { it.isNotEmpty() } ?: return null
        val q = LinkedHashMap<String, String>()
        val tls = node.tls
        tls?.sni?.takeIf { it.isNotBlank() }?.let { q["sni"] = it }
        tls?.fingerprint?.takeIf { it.isNotBlank() }?.let { q["fp"] = it }
        tls?.alpn?.takeIf { it.isNotEmpty() }?.let { q["alpn"] = it.joinToString(",") }
        if (tls?.insecure == true) q["allowInsecure"] = "1"
        appendTransport(node, q)
        return "trojan://${encodeUriPart(password)}@${formatHost(node.server)}:${node.port}${formatQuery(q)}${formatFragment(node.name)}"
    }

    private fun encodeVmess(node: Node): String? {
        val uuid = node.params.uuid?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val tr = node.transport
        val net = when (tr?.type) {
            "ws" -> "ws"
            "grpc" -> "grpc"
            "http" -> "h2"
            "httpupgrade" -> "httpupgrade"
            else -> "tcp"
        }
        val path = when (tr?.type) {
            "grpc" -> tr.serviceName.orEmpty()
            "ws", "httpupgrade" -> tr.path?.ifBlank { "/" } ?: "/"
            "http" -> tr.path.orEmpty()
            else -> ""
        }
        val host = when (tr?.type) {
            "ws", "http", "httpupgrade" -> tr.host.orEmpty()
            else -> ""
        }
        val tls = node.tls
        val obj = buildJsonObject {
            put("v", "2")
            put("ps", node.name)
            put("add", node.server)
            put("port", node.port.toString())
            put("id", uuid)
            put("aid", (node.params.alterId ?: 0).toString())
            put("scy", node.params.security?.takeIf { it.isNotBlank() } ?: "auto")
            put("net", net)
            put("type", "none")
            put("host", host)
            put("path", path)
            put("tls", if (tls?.enabled == true) "tls" else "")
            if (tls?.enabled == true) {
                tls.sni?.takeIf { it.isNotBlank() }?.let { put("sni", it) }
                tls.alpn?.takeIf { it.isNotEmpty() }?.let { put("alpn", it.joinToString(",")) }
                tls.fingerprint?.takeIf { it.isNotBlank() }?.let { put("fp", it) }
            }
        }
        val encoded = Base64.getEncoder().encodeToString(obj.toString().toByteArray(Charsets.UTF_8))
        return "vmess://$encoded"
    }

    private fun encodeShadowsocks(node: Node): String? {
        val rawMethod = node.params.method?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val is2022 = com.wisp.core.model.Shadowsocks2022.is2022Method(rawMethod)
        val method = if (is2022) rawMethod.lowercase() else rawMethod
        val password = node.params.password?.takeIf { it.isNotEmpty() } ?: return null
        val userInfo = if (is2022) {
            if (!com.wisp.core.model.Shadowsocks2022.isValidPassword(method, password)) return null
            // SIP002 percent-encodes the complete password, including EIH separators.
            "${encodeUriPart(method)}:${encodeUriPart(password)}"
        } else {
            Base64.getUrlEncoder().withoutPadding()
                .encodeToString("$method:$password".toByteArray(Charsets.UTF_8))
        }
        val q = LinkedHashMap<String, String>()
        val plugin = node.params.plugin?.trim()?.takeIf { it.isNotEmpty() }
        if (plugin != null) {
            val opts = node.params.pluginOpts?.trim()?.takeIf { it.isNotEmpty() }
            q["plugin"] = if (opts != null) "$plugin;$opts" else plugin
        }
        val slashQuery = if (q.isEmpty()) "" else "/${formatQuery(q)}"
        return "ss://$userInfo@${formatHost(node.server)}:${node.port}$slashQuery${formatFragment(node.name)}"
    }

    private fun encodeHysteria2(node: Node): String? {
        val password = node.params.password?.takeIf { it.isNotEmpty() } ?: return null
        val q = LinkedHashMap<String, String>()
        node.tls?.sni?.takeIf { it.isNotBlank() }?.let { q["sni"] = it }
        if (node.tls?.insecure == true) q["insecure"] = "1"
        node.tls?.alpn?.takeIf { it.isNotEmpty() }?.let { q["alpn"] = it.joinToString(",") }
        node.tls?.fingerprint?.takeIf { it.isNotBlank() }?.let { q["fp"] = it }
        node.params.obfs?.let { obfs ->
            q["obfs"] = obfs.type
            q["obfs-password"] = obfs.password
        }
        node.params.upMbps?.takeIf { it > 0 }?.let { q["up"] = "${it}mbps" }
        node.params.downMbps?.takeIf { it > 0 }?.let { q["down"] = "${it}mbps" }
        node.params.serverPorts?.takeIf { it.isNotEmpty() }?.let { ports ->
            q["mport"] = ports.joinToString(",") { it.replace(':', '-') }
        }
        node.params.hopInterval?.takeIf { it.isNotBlank() }?.let { q["hop-interval"] = it }
        return "hysteria2://${encodeUriPart(password)}@${formatHost(node.server)}:${node.port}${formatQuery(q)}${formatFragment(node.name)}"
    }

    private fun encodeAnyTls(node: Node): String? {
        val password = node.params.password?.takeIf { it.isNotEmpty() } ?: return null
        val q = LinkedHashMap<String, String>()
        node.tls?.sni?.takeIf { it.isNotBlank() }?.let { q["sni"] = it }
        if (node.tls?.insecure == true) q["insecure"] = "1"
        node.tls?.alpn?.takeIf { it.isNotEmpty() }?.let { q["alpn"] = it.joinToString(",") }
        node.tls?.fingerprint?.takeIf { it.isNotBlank() }?.let { q["fp"] = it }
        node.params.idleSessionCheckInterval?.takeIf { it.isNotBlank() }?.let { q["idle_session_check_interval"] = it }
        node.params.idleSessionTimeout?.takeIf { it.isNotBlank() }?.let { q["idle_session_timeout"] = it }
        node.params.minIdleSession?.takeIf { it >= 0 }?.let { q["min_idle_session"] = it.toString() }
        return "anytls://${encodeUriPart(password)}@${formatHost(node.server)}:${node.port}${formatQuery(q)}${formatFragment(node.name)}"
    }

    private fun encodeWireGuard(node: Node): String? {
        val priv = node.params.privateKey?.takeIf { it.isNotBlank() } ?: return null
        val pub = node.params.peerPublicKey?.takeIf { it.isNotBlank() } ?: return null
        val addrs = node.params.localAddress?.takeIf { it.isNotEmpty() } ?: return null
        val q = LinkedHashMap<String, String>()
        q["publickey"] = pub
        q["address"] = addrs.joinToString(",")
        node.params.preSharedKey?.takeIf { it.isNotBlank() }?.let { q["presharedkey"] = it }
        node.params.reserved?.takeIf { it.size == 3 }?.let { q["reserved"] = it.joinToString(",") }
        node.params.mtu?.takeIf { it in 1280..9000 }?.let { q["mtu"] = it.toString() }
        return "wireguard://${encodeUriPart(priv)}@${formatHost(node.server)}:${node.port}${formatQuery(q)}${formatFragment(node.name)}"
    }

    private fun encodeTuic(node: Node): String? {
        val uuid = node.params.uuid?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val password = node.params.password?.takeIf { it.isNotEmpty() } ?: return null
        val q = LinkedHashMap<String, String>()
        node.tls?.sni?.takeIf { it.isNotBlank() }?.let { q["sni"] = it }
        if (node.tls?.insecure == true) q["allow_insecure"] = "1"
        node.tls?.alpn?.takeIf { it.isNotEmpty() }?.let { q["alpn"] = it.joinToString(",") }
        node.tls?.fingerprint?.takeIf { it.isNotBlank() }?.let { q["fp"] = it }
        node.params.congestionControl?.takeIf { it.isNotBlank() }?.let { q["congestion_control"] = it }
        node.params.udpRelayMode?.takeIf { it.isNotBlank() }?.let { q["udp_relay_mode"] = it }
        return "tuic://${encodeUriPart(uuid)}:${encodeUriPart(password)}@${formatHost(node.server)}:${node.port}${formatQuery(q)}${formatFragment(node.name)}"
    }

    private fun appendTransport(node: Node, q: MutableMap<String, String>) {
        val tr = node.transport ?: return
        when (tr.type) {
            "ws" -> {
                q["type"] = "ws"
                tr.path?.takeIf { it.isNotBlank() }?.let { q["path"] = it }
                tr.host?.takeIf { it.isNotBlank() }?.let { q["host"] = it }
            }
            "grpc" -> {
                q["type"] = "grpc"
                tr.serviceName?.takeIf { it.isNotBlank() }?.let { q["serviceName"] = it }
            }
            "http" -> {
                q["type"] = "http"
                tr.path?.takeIf { it.isNotBlank() }?.let { q["path"] = it }
                tr.host?.takeIf { it.isNotBlank() }?.let { q["host"] = it }
            }
            "httpupgrade" -> {
                q["type"] = "httpupgrade"
                tr.path?.takeIf { it.isNotBlank() }?.let { q["path"] = it }
                tr.host?.takeIf { it.isNotBlank() }?.let { q["host"] = it }
            }
        }
    }

    private fun formatHost(host: String): String =
        if (host.contains(':') && !host.startsWith("[")) "[$host]" else host

    private fun formatQuery(params: Map<String, String>): String {
        if (params.isEmpty()) return ""
        return "?" + params.entries.joinToString("&") { (k, v) -> "${encodeUriPart(k)}=${encodeUriPart(v)}" }
    }

    private fun formatFragment(name: String): String {
        val trimmed = name.trim()
        return if (trimmed.isEmpty()) "" else "#${encodeUriPart(trimmed)}"
    }

    private fun encodeUriPart(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")
}
