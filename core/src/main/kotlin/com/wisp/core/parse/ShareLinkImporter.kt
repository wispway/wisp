package com.wisp.core.parse

import com.wisp.core.convert.Normalizer
import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.DnsConfig
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.Obfs
import com.wisp.core.model.ParseOutcome
import com.wisp.core.model.Reality
import com.wisp.core.model.Targets
import com.wisp.core.model.TlsConfig
import com.wisp.core.model.Transport
import com.wisp.core.util.NetUtil
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

object ShareLinkImporter {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(text: String, ctx: ImportContext): ParseOutcome {
        val warnings = mutableListOf<Diagnostic>()
        val nodes = mutableListOf<Node>()
        val identities = HashSet<String>()
        val usedIds = HashSet<String>()

        val content = ProfileParser.shareLinkContent(text)
        val inlineMeta = SubscriptionIntelligence.parseInlineMeta(content)

        var lineNo = 0
        for (rawLine in content.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#") || line.startsWith("//") ||
                line.startsWith("STATUS=", ignoreCase = true) ||
                line.startsWith("REMARKS=", ignoreCase = true)
            ) continue
            lineNo++
            val where = "line[$lineNo]"
            val idx = line.indexOf("://")
            if (idx <= 0) {
                warnings += Diagnostic(Codes.W_IMPORT_UNKNOWN_LINK, where, "无法识别的分享链接，已跳过")
                continue
            }
            val scheme = line.substring(0, idx).lowercase()
            val result: ParsedNode? = when (scheme) {
                "vmess" -> parseVmess(line, where, warnings)
                "vless" -> parseVless(line, where, warnings)
                "trojan" -> parseTrojan(line, where, warnings)
                "ss" -> parseShadowsocks(line, where, warnings)
                "hysteria2", "hy2" -> parseHysteria2(line, where, warnings)
                "tuic" -> parseTuic(line, where, warnings)
                "anytls" -> parseAnyTls(line, where, warnings)
                "wireguard", "wg" -> parseWireGuard(line, where, warnings)
                "socks", "socks5", "socks5h" -> parseSocksOrHttp(line, NodeTypes.SOCKS, where, warnings)
                "http", "https" -> parseSocksOrHttp(line, NodeTypes.HTTP, where, warnings)
                else -> {
                    warnings += Diagnostic(Codes.W_IMPORT_UNKNOWN_LINK, where, "不支持的链接协议，已跳过")
                    null
                }
            }
            if (result == null) continue
            val node = result.node
            val identity = ParseUtil.nodeIdentity(node)
            if (!identities.add(identity)) {
                warnings += Diagnostic(Codes.W_IMPORT_DUPLICATE, where, "重复节点「${node.name}」已跳过")
                continue
            }
            val id = ParseUtil.newNodeId(node, usedIds, warnings, where)
            nodes += node.copy(id = id)
        }

        if (nodes.isEmpty()) {
            val inlineNotices = SubscriptionIntelligence.noticesFromInlineMeta(inlineMeta)
            val errors = listOf(Diagnostic(Codes.E_IMPORT_001, "input", "没有可用节点：所有链接均无法解析", Diagnostic.SEV_ERROR))
            return ParseOutcome.fail(
                errors,
                warnings,
                notices = inlineNotices,
                inlineMeta = inlineMeta,
                validFormatEmptyNodes = inlineMeta != null,
            )
        }
        return Normalizer.complete(ctx, nodes, emptyList(), emptyList(), emptyList(), DnsConfig(), warnings, inlineMeta = inlineMeta)
    }

    private fun parseSocksOrHttp(line: String, nodeType: String, where: String, warnings: MutableList<Diagnostic>): ParsedNode? {
        val link = ParseUtil.parseLink(line) ?: run {
            warn(warnings, Codes.W_IMPORT_LINK_PARSE, where, "$nodeType 链接格式无效")
            return null
        }
        if (nodeType == NodeTypes.HTTP && ProfileParser.httpLinkKind(link) != ProfileParser.HttpLinkKind.PROXY) {
            warn(warnings, Codes.W_IMPORT_UNKNOWN_LINK, where, "不是明确的 HTTP(S) 代理链接，已跳过")
            return null
        }
        val port = link.port
        if (!NetUtil.isValidHost(link.host) || !ParseUtil.isValidPort(port)) {
            warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "$nodeType 服务器或端口无效，已跳过")
            return null
        }
        val tls = if (nodeType == NodeTypes.HTTP && link.scheme == "https") {
            val parsed = tlsFromQuery(link.query, warnings, where)
            if (parsed.insecure == null && link.query["allowInsecure"] == "0") parsed.copy(insecure = false) else parsed
        } else null
        val node = Node(
            name = ParseUtil.displayName(link.fragment, null, link.host, port!!),
            type = nodeType,
            server = link.host,
            port = port,
            params = proxyCredentials(line, link),
            tls = tls,
        )
        return ParsedNode(node)
    }

    private fun proxyCredentials(line: String, link: RawLink): NodeParams {
        val userInfo = link.userInfo ?: return NodeParams()
        // Split before percent-decoding: an escaped colon may belong to the username.
        val raw = line.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').substringBeforeLast('@')
        if (':' in raw || link.query[ProfileParser.HTTP_PROXY_MARKER] == "1") {
            return NodeParams(
                username = ParseUtil.percentDecode(raw.substringBefore(':')).ifEmpty { null },
                password = ParseUtil.percentDecode(raw.substringAfter(':', "")).ifEmpty { null },
            )
        }
        val decoded = if (':' in userInfo) userInfo else ParseUtil.decodeBase64Text(userInfo)?.takeIf { ':' in it } ?: userInfo
        return NodeParams(
            username = decoded.substringBefore(':').ifEmpty { null },
            password = decoded.substringAfter(':', "").ifEmpty { null },
        )
    }

    private data class ParsedNode(val node: Node)

    private fun warn(warnings: MutableList<Diagnostic>, code: String, where: String, message: String) {
        warnings += Diagnostic(code, where, message)
    }

    private fun str(obj: JsonObject, key: String): String? {
        val el = obj[key] ?: return null
        return when (el) {
            is JsonPrimitive -> el.content
            else -> null
        }
    }

    private fun intLike(obj: JsonObject, key: String): Int? {
        val el = obj[key] as? JsonPrimitive ?: return null
        return el.intOrNull ?: el.content.trim().toIntOrNull()
    }

    private fun parseVmess(line: String, where: String, warnings: MutableList<Diagnostic>): ParsedNode? {
        val payload = line.removePrefix("vmess://").trim()
        val decoded = ParseUtil.decodeBase64Text(payload)
        if (decoded == null) {
            warn(warnings, Codes.W_IMPORT_LINK_PARSE, where, "vmess 链接 Base64 解码失败")
            return null
        }
        val obj = try {
            json.parseToJsonElement(decoded) as? JsonObject
        } catch (_: Exception) {
            null
        }
        if (obj == null) {
            warn(warnings, Codes.W_IMPORT_LINK_PARSE, where, "vmess 链接内容不是有效 JSON")
            return null
        }
        val add = str(obj, "add")?.trim().orEmpty()
        val port = intLike(obj, "port")
        val uuid = str(obj, "id")?.trim().orEmpty()
        if (add.isEmpty() || !NetUtil.isValidHost(add) || !ParseUtil.isValidPort(port) || !NetUtil.isUuid(uuid)) {
            warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "vmess 关键参数无效，已跳过")
            return null
        }
        val securityRaw = str(obj, "scy")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "auto" }
        val security = when {
            securityRaw == null -> "auto"
            securityRaw in setOf("none", "zero", "aes-128-gcm", "chacha20-poly1305", "aes-128-ctr") -> securityRaw
            else -> {
                warn(warnings, Codes.W_IMPORT_LINK_DEGRADED, where, "不支持的 vmess 加密方式，已按 auto 处理")
                "auto"
            }
        }
        val tlsField = str(obj, "tls")?.trim()?.lowercase()
        val tlsEnabled = tlsField == "tls" || tlsField == "true" || tlsField == "1"
        if (tlsField != null && tlsField.isNotEmpty() && !tlsEnabled && tlsField !in setOf("none", "false", "0")) {
            warn(warnings, Codes.W_IMPORT_LINK_DEGRADED, where, "未知 vmess TLS 选项，已按不启用 TLS 处理")
        }
        val net = str(obj, "net")?.trim()?.lowercase().orEmpty().ifEmpty { "tcp" }
        val host = str(obj, "host")?.trim().orEmpty()
        val path = str(obj, "path")?.trim().orEmpty()
        val headerType = str(obj, "type")?.trim()?.lowercase().orEmpty()
        if (headerType.isNotEmpty() && headerType != "none") {
            warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "不支持的 vmess 伪装类型，已跳过")
            return null
        }
        val transport = when (net) {
            "tcp" -> null
            "ws" -> Transport(type = "ws", path = path.ifEmpty { "/" }, host = host.ifEmpty { null })
            "grpc" -> {
                if (path.isEmpty()) {
                    warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "vmess gRPC 缺少服务名，已跳过")
                    return null
                }
                Transport(type = "grpc", serviceName = path)
            }
            "h2", "http" -> Transport(type = "http", path = path.ifEmpty { null }, host = host.ifEmpty { null })
            "httpupgrade" -> Transport(type = "httpupgrade", path = path.ifEmpty { "/" }, host = host.ifEmpty { null })
            else -> {
                warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "不支持的 vmess 传输类型 $net，已跳过")
                return null
            }
        }
        val fp = ParseUtil.normalizeFingerprint(str(obj, "fp"))
        val alpn = ParseUtil.normalizeAlpn(str(obj, "alpn"))
        val sni = str(obj, "sni")?.trim()?.ifEmpty { null }
        val tls = if (tlsEnabled) TlsConfig(enabled = true, sni = sni, insecure = false, alpn = alpn, fingerprint = fp) else null
        val name = ParseUtil.displayName(str(obj, "ps"), null, add, port!!)
        val node = Node(
            name = name, type = NodeTypes.VMESS, server = add, port = port,
            params = NodeParams(uuid = uuid, alterId = intLike(obj, "aid") ?: 0, security = security),
            tls = tls, transport = transport,
        )
        return ParsedNode(node)
    }

    private fun parseVless(line: String, where: String, warnings: MutableList<Diagnostic>): ParsedNode? {
        val link = ParseUtil.parseLink(line)
        if (link == null) {
            warn(warnings, Codes.W_IMPORT_LINK_PARSE, where, "vless 链接格式无效")
            return null
        }
        val uuid = link.userInfo?.trim().orEmpty()
        val port = link.port
        if (!NetUtil.isUuid(uuid) || !ParseUtil.isValidPort(port) || !NetUtil.isValidHost(link.host)) {
            warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "vless 关键参数无效，已跳过")
            return null
        }
        val q = link.query
        val encryption = q["encryption"]
        if (!encryption.isNullOrBlank() && encryption != "none") {
            warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "不支持 vless 加密参数，已跳过")
            return null
        }
        val security = q["security"]?.lowercase().orEmpty().ifEmpty { "none" }
        var tls: TlsConfig? = null
        when (security) {
            "none", "" -> tls = null
            "tls" -> tls = tlsFromQuery(q, warnings, where)
            "reality" -> {
                val pb = ParseUtil.firstNonBlank(q["pbk"], q["pb"])?.trim().orEmpty()
                if (pb.isEmpty()) {
                    warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "Reality 缺少公钥，已跳过")
                    return null
                }
                tls = TlsConfig(
                    enabled = true,
                    sni = q["sni"]?.trim()?.ifEmpty { null },
                    insecure = false,
                    alpn = ParseUtil.normalizeAlpn(q["alpn"]),
                    fingerprint = ParseUtil.normalizeFingerprint(q["fp"]),
                    reality = Reality(publicKey = pb, shortId = q["sid"]?.trim()?.ifEmpty { null }),
                )
            }
            else -> {
                warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "不支持的 vless 安全类型 $security，已跳过")
                return null
            }
        }
        val (transportOk, transport) = parseTransport(q, where, warnings)
        if (!transportOk) return null
        val node = Node(
            name = ParseUtil.displayName(link.fragment, null, link.host, port!!),
            type = NodeTypes.VLESS, server = link.host, port = port,
            params = NodeParams(uuid = uuid, flow = q["flow"]?.trim()?.ifEmpty { null }),
            tls = tls, transport = transport,
        )
        return ParsedNode(node)
    }

    private fun parseTrojan(line: String, where: String, warnings: MutableList<Diagnostic>): ParsedNode? {
        val link = ParseUtil.parseLink(line)
        if (link == null) {
            warn(warnings, Codes.W_IMPORT_LINK_PARSE, where, "trojan 链接格式无效")
            return null
        }
        val password = link.userInfo?.trim().orEmpty()
        val port = link.port
        if (password.isEmpty() || !ParseUtil.isValidPort(port) || !NetUtil.isValidHost(link.host)) {
            warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "trojan 关键参数无效，已跳过")
            return null
        }
        val q = link.query
        val (transportOk, transport) = parseTransport(q, where, warnings)
        if (!transportOk) return null
        val tls = tlsFromQuery(q, warnings, where).copy(enabled = true)
        val node = Node(
            name = ParseUtil.displayName(link.fragment, null, link.host, port!!),
            type = NodeTypes.TROJAN, server = link.host, port = port,
            params = NodeParams(password = password),
            tls = tls, transport = transport,
        )
        return ParsedNode(node)
    }

    private fun tlsFromQuery(q: Map<String, String>, warnings: MutableList<Diagnostic>, where: String): TlsConfig {
        val alpn = ParseUtil.normalizeAlpn(q["alpn"])
        val rawFp = q["fp"] ?: q["fingerprint"]
        val fp = ParseUtil.normalizeFingerprint(rawFp)
        if (!rawFp.isNullOrBlank() && fp == null) {
            warn(warnings, Codes.W_IMPORT_FIELD_IGNORED, where, "无法识别的 TLS 指纹已忽略")
        }
        val insecure = q["allowInsecure"]?.lowercase() in setOf("1", "true") || q["insecure"]?.lowercase() in setOf("1", "true")
        return TlsConfig(
            enabled = true,
            sni = (q["sni"] ?: q["peer"])?.trim()?.ifEmpty { null },
            insecure = if (insecure) true else null,
            alpn = alpn,
            fingerprint = fp,
        )
    }

    private fun parseTransport(q: Map<String, String>, where: String, warnings: MutableList<Diagnostic>): Pair<Boolean, Transport?> {
        val type = q["type"]?.trim()?.lowercase().orEmpty().ifEmpty { "tcp" }
        val headerType = q["headerType"]?.trim()?.lowercase().orEmpty()
        if (headerType.isNotEmpty() && headerType != "none") {
            warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "不支持的传输伪装类型，已跳过")
            return false to null
        }
        return when (type) {
            "tcp" -> true to null
            "ws" -> true to Transport(type = "ws", path = q["path"]?.ifEmpty { null } ?: "/", host = q["host"]?.ifEmpty { null })
            "grpc" -> {
                val service = q["serviceName"]?.ifEmpty { null } ?: q["path"]?.ifEmpty { null }
                if (service == null) {
                    warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "gRPC 传输缺少服务名，已跳过")
                    false to null
                } else {
                    true to Transport(type = "grpc", serviceName = service)
                }
            }
            "http", "h2" -> true to Transport(type = "http", path = q["path"]?.ifEmpty { null }, host = q["host"]?.ifEmpty { null })
            "httpupgrade" -> true to Transport(type = "httpupgrade", path = q["path"]?.ifEmpty { null } ?: "/", host = q["host"]?.ifEmpty { null })
            else -> {
                warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "不支持的传输类型 $type，已跳过")
                false to null
            }
        }
    }

    private fun parseShadowsocks(line: String, where: String, warnings: MutableList<Diagnostic>): ParsedNode? {
        var body = line.removePrefix("ss://")
        var fragment: String? = null
        val hash = body.indexOf('#')
        if (hash >= 0) {
            fragment = ParseUtil.percentDecode(body.substring(hash + 1))
            body = body.substring(0, hash)
        }
        var queryStr = ""
        val qIdx = body.indexOf('?')
        if (qIdx >= 0) {
            queryStr = body.substring(qIdx + 1)
            body = body.substring(0, qIdx)
        }
        // Strip a trailing slash before query (SIP002 form host:port/?plugin=...).
        var userInfoPart: String
        var hostPart: String
        if (body.contains('@')) {
            val at = body.lastIndexOf('@')
            userInfoPart = body.substring(0, at)
            hostPart = body.substring(at + 1)
        } else {
            // Legacy base64 payload: base64(method:password@host:port)
            val decoded = ParseUtil.decodeBase64Text(body)
            if (decoded == null || !decoded.contains('@')) {
                warn(warnings, Codes.W_IMPORT_LINK_PARSE, where, "ss 链接解析失败")
                return null
            }
            val at = decoded.lastIndexOf('@')
            userInfoPart = decoded.substring(0, at)
            hostPart = decoded.substring(at + 1)
        }
        hostPart = hostPart.trim().removeSuffix("/")
        // hostPart may still contain a path (SIP002 allows "/" after port); strip it.
        hostPart = hostPart.substringBefore('/')
        val (host, port) = splitHostPort(hostPart)
        if (host.isEmpty() || !NetUtil.isValidHost(host) || !ParseUtil.isValidPort(port)) {
            warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "ss 服务器或端口无效，已跳过")
            return null
        }
        val methodPassword: String? = if (userInfoPart.contains(':')) {
            ParseUtil.percentDecode(userInfoPart)
        } else {
            ParseUtil.decodeBase64Text(userInfoPart) ?: ParseUtil.percentDecode(userInfoPart)
        }
        if (methodPassword == null || !methodPassword.contains(':')) {
            warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "ss 认证信息无法解析，已跳过")
            return null
        }
        var method = methodPassword.substringBefore(':').trim()
        if (com.wisp.core.model.Shadowsocks2022.is2022Method(method)) method = method.lowercase()
        val password = methodPassword.substringAfter(':')
        if (method.isEmpty() || password.isEmpty()) {
            warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "ss 加密方式或密码缺失，已跳过")
            return null
        }
        if (com.wisp.core.model.Shadowsocks2022.is2022Method(method)) {
            val expected = com.wisp.core.model.Shadowsocks2022.requiredKeyBytes(method)
            if (expected == null || !com.wisp.core.model.Shadowsocks2022.isValidPassword(method, password)) {
                warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "ss 2022 加密方式或 Base64 密钥无效，已跳过")
                return null
            }
        }
        var plugin: String? = null
        var pluginOpts: String? = null
        val q = ParseUtil.parseQuery(queryStr)
        val pluginRaw = q["plugin"]?.trim()
        if (!pluginRaw.isNullOrEmpty()) {
            val parts = pluginRaw.split(';')
            val rawName = parts.firstOrNull()?.trim()?.lowercase().orEmpty()
            val mapped = when (rawName) {
                "obfs-local", "simple-obfs", "obfs" -> "obfs-local"
                "v2ray-plugin" -> "v2ray-plugin"
                else -> null
            }
            if (mapped == null) {
                warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "不支持的 ss 插件 $rawName，已跳过")
                return null
            }
            plugin = mapped
            val opts = parts.drop(1).filter { it.isNotBlank() }.joinToString(";")
            pluginOpts = opts.ifEmpty { null }
        }
        val node = Node(
            name = ParseUtil.displayName(fragment, null, host, port!!),
            type = NodeTypes.SHADOWSOCKS, server = host, port = port,
            params = NodeParams(method = method, password = password, plugin = plugin, pluginOpts = pluginOpts),
        )
        return ParsedNode(node)
    }

    private fun splitHostPort(value: String): Pair<String, Int?> {
        if (value.startsWith("[")) {
            val close = value.indexOf(']')
            if (close < 0) return value to null
            val host = value.substring(1, close)
            val port = value.substring(close + 1).removePrefix(":").toIntOrNull()
            return host to port
        }
        val colon = value.lastIndexOf(':')
        if (colon < 0) return value to null
        return value.substring(0, colon) to value.substring(colon + 1).toIntOrNull()
    }

    private fun parseHysteria2(line: String, where: String, warnings: MutableList<Diagnostic>): ParsedNode? {
        val link = ParseUtil.parseLink(line) ?: run {
            warn(warnings, Codes.W_IMPORT_LINK_PARSE, where, "hysteria2 链接格式无效")
            return null
        }
        val q = link.query
        val password = (link.userInfo ?: q["password"])?.trim().orEmpty()
        if (password.isEmpty() || !NetUtil.isValidHost(link.host)) {
            warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "hysteria2 关键参数无效，已跳过")
            return null
        }
        val (port, hopPorts) = resolveHysteria2Ports(link.portString, q["mport"])
        if (port == null) {
            warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "hysteria2 缺少可用端口，已跳过")
            return null
        }
        val hopInterval = (q["hop-interval"] ?: q["hop_interval"])?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            if (raw.all(Char::isDigit)) "${raw}s" else raw
        }
        var obfs: Obfs? = null
        val obfsType = q["obfs"]?.trim()?.lowercase().orEmpty()
        if (obfsType.isNotEmpty()) {
            val obfsPassword = q["obfs-password"] ?: q["obfs_password"] ?: ""
            if (obfsType != "salamander" || obfsPassword.isEmpty()) {
                warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "不支持的 hysteria2 混淆参数，已跳过")
                return null
            }
            obfs = Obfs(type = obfsType, password = obfsPassword)
        }
        if (!q["pinSHA256"].isNullOrBlank()) {
            warn(warnings, Codes.W_IMPORT_LINK_DEGRADED, where, "hysteria2 证书固定参数无法保留，已忽略")
        }
        val tls = TlsConfig(
            enabled = true,
            sni = q["sni"]?.trim()?.ifEmpty { null },
            insecure = if (q["insecure"]?.lowercase() in setOf("1", "true")) true else null,
            alpn = ParseUtil.normalizeAlpn(q["alpn"]),
            fingerprint = ParseUtil.normalizeFingerprint(q["fp"]),
        )
        val node = Node(
            name = ParseUtil.displayName(link.fragment, null, link.host, port),
            type = NodeTypes.HYSTERIA2, server = link.host, port = port,
            params = NodeParams(
                password = password, obfs = obfs,
                upMbps = ParseUtil.parseBandwidthMbps(q["up"]),
                downMbps = ParseUtil.parseBandwidthMbps(q["down"]),
                serverPorts = hopPorts,
                hopInterval = if (hopPorts != null) hopInterval else null,
            ),
            tls = tls,
        )
        return ParsedNode(node)
    }

    /** Preserves Hysteria2 port-hopping lists (mport / comma-separated port ranges) natively for sing-box 1.14. */
    private fun resolveHysteria2Ports(portString: String?, mport: String?): Pair<Int?, List<String>?> {
        val single = portString?.trim()?.toIntOrNull()?.takeIf { it in 1..65535 }
        val mportRanges = ParseUtil.parsePortHoppingRanges(mport)
        if (single != null) {
            return single to mportRanges
        }
        val portRanges = ParseUtil.parsePortHoppingRanges(portString)
        val firstNumeric = portRanges?.firstOrNull()?.substringBefore(':')?.toIntOrNull()?.takeIf { it in 1..65535 }
        return firstNumeric to (mportRanges ?: portRanges)
    }

    private fun parseAnyTls(line: String, where: String, warnings: MutableList<Diagnostic>): ParsedNode? {
        val link = ParseUtil.parseLink(line) ?: run {
            warn(warnings, Codes.W_IMPORT_LINK_PARSE, where, "anytls 链接格式无效")
            return null
        }
        val password = link.userInfo?.trim().orEmpty()
        val port = link.port
        if (password.isEmpty() || !ParseUtil.isValidPort(port) || !NetUtil.isValidHost(link.host)) {
            warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "anytls 关键参数无效，已跳过")
            return null
        }
        val q = link.query
        val tls = tlsFromQuery(q, warnings, where).copy(enabled = true)
        val checkInt = (q["idle_session_check_interval"] ?: q["idle-session-check-interval"])?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { if (it.all(Char::isDigit)) "${it}s" else it }
        val timeout = (q["idle_session_timeout"] ?: q["idle-session-timeout"])?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { if (it.all(Char::isDigit)) "${it}s" else it }
        val minIdle = (q["min_idle_session"] ?: q["min-idle-session"])?.trim()?.toIntOrNull()?.takeIf { it >= 0 }
        val node = Node(
            name = ParseUtil.displayName(link.fragment, null, link.host, port!!),
            type = NodeTypes.ANYTLS,
            server = link.host,
            port = port,
            params = NodeParams(
                password = password,
                idleSessionCheckInterval = checkInt,
                idleSessionTimeout = timeout,
                minIdleSession = minIdle,
            ),
            tls = tls,
        )
        return ParsedNode(node)
    }

    private fun parseWireGuard(line: String, where: String, warnings: MutableList<Diagnostic>): ParsedNode? {
        val link = ParseUtil.parseLink(line) ?: run {
            warn(warnings, Codes.W_IMPORT_LINK_PARSE, where, "wireguard 链接格式无效")
            return null
        }
        val q = link.query
        val privateKey = (link.userInfo ?: q["privatekey"] ?: q["private_key"])?.trim().orEmpty()
        val publicKey = (q["publickey"] ?: q["public_key"] ?: q["peer_public_key"] ?: q["pbk"])?.trim().orEmpty()
        val port = link.port
        val rawAddrs = (q["address"] ?: q["ip"])?.split(',')?.mapNotNull { ParseUtil.normalizeLocalAddress(it) }.orEmpty()
        if (privateKey.isEmpty() || publicKey.isEmpty() || rawAddrs.isEmpty() || !ParseUtil.isValidPort(port) || !NetUtil.isValidHost(link.host)) {
            warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "wireguard 关键参数无效，已跳过")
            return null
        }
        val psk = (q["presharedkey"] ?: q["pre_shared_key"] ?: q["psk"])?.trim()?.ifEmpty { null }
        val reserved = ParseUtil.parseWireGuardReserved(q["reserved"])
        val mtu = q["mtu"]?.trim()?.toIntOrNull()?.takeIf { it in 1280..9000 }
        val node = Node(
            name = ParseUtil.displayName(link.fragment, null, link.host, port!!),
            type = NodeTypes.WIREGUARD,
            server = link.host,
            port = port,
            params = NodeParams(
                privateKey = privateKey,
                peerPublicKey = publicKey,
                preSharedKey = psk,
                localAddress = rawAddrs.distinct(),
                reserved = reserved,
                mtu = mtu,
            ),
        )
        return ParsedNode(node)
    }

    private fun parseTuic(line: String, where: String, warnings: MutableList<Diagnostic>): ParsedNode? {
        val link = ParseUtil.parseLink(line) ?: run {
            warn(warnings, Codes.W_IMPORT_LINK_PARSE, where, "tuic 链接格式无效")
            return null
        }
        val userInfo = link.userInfo?.trim().orEmpty()
        val q = link.query
        var uuid = ""
        var password = ""
        if (userInfo.contains(':')) {
            uuid = userInfo.substringBefore(':')
            password = userInfo.substringAfter(':')
        } else {
            uuid = userInfo
            password = q["password"] ?: ""
        }
        val port = link.port
        if (!NetUtil.isUuid(uuid) || password.isEmpty() || !ParseUtil.isValidPort(port) || !NetUtil.isValidHost(link.host)) {
            warn(warnings, Codes.W_IMPORT_NODE_INVALID, where, "tuic 关键参数无效，已跳过")
            return null
        }
        val fpRaw = q["fp"] ?: q["fingerprint"]
        val tls = TlsConfig(
            enabled = true,
            sni = q["sni"]?.trim()?.ifEmpty { null },
            insecure = if (q["allow_insecure"]?.lowercase() in setOf("1", "true") || q["allowInsecure"]?.lowercase() in setOf("1", "true")) true else null,
            alpn = ParseUtil.normalizeAlpn(q["alpn"]),
            fingerprint = ParseUtil.normalizeFingerprint(fpRaw),
        )
        val node = Node(
            name = ParseUtil.displayName(link.fragment, null, link.host, port!!),
            type = NodeTypes.TUIC, server = link.host, port = port,
            params = NodeParams(
                uuid = uuid, password = password,
                congestionControl = (q["congestion_control"] ?: q["congestion-controller"])?.trim()?.ifEmpty { null },
                udpRelayMode = (q["udp_relay_mode"] ?: q["udp-relay-mode"])?.trim()?.ifEmpty { null },
            ),
            tls = tls,
        )
        return ParsedNode(node)
    }
}
