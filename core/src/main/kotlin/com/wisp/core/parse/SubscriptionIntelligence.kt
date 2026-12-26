package com.wisp.core.parse

import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.Group
import com.wisp.core.model.Node
import com.wisp.core.model.NodeTypes
import com.wisp.core.policy.IpPrefix
import com.wisp.core.policy.parseIpAddress
import com.wisp.core.util.NetUtil
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI

/**
 * Verbatim notice surfaced by a subscription provider through standard protocol channels:
 * - [SOURCE_HEADER]: HTTP `Announce` header
 * - [SOURCE_INLINE]: inline `STATUS=` / `#announce:` metadata line
 * - [SOURCE_NODE]: structurally non-routable / placeholder node entry (name preserved verbatim)
 */
@Serializable
data class SubscriptionNotice(
    val text: String,
    val source: String = SOURCE_NODE,
) {
    companion object {
        const val SOURCE_HEADER = "header"
        const val SOURCE_INLINE = "inline"
        const val SOURCE_NODE = "node"
    }
}

data class SubscriptionInlineMeta(
    val title: String? = null,
    val status: String? = null,
    val announce: String? = null,
    val userinfoHeader: String? = null,
    val webUrl: String? = null,
    val updateIntervalHours: Int? = null,
)

@Serializable
data class NodeRenameRule(
    val pattern: String,
    val replacement: String = "",
    val isRegex: Boolean = false,
) {
    companion object {
        /**
         * Parses user-entered lines of the form `pattern => replacement` (or bare `pattern` to strip it).
         * Prefix `re:` enables regular-expression matching.
         */
        fun parseLines(raw: String): List<NodeRenameRule> = raw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull { line ->
                val sepIdx = line.indexOf("=>")
                val left = (if (sepIdx >= 0) line.substring(0, sepIdx) else line).trim()
                val right = if (sepIdx >= 0) line.substring(sepIdx + 2).trim() else ""
                if (left.isEmpty()) return@mapNotNull null
                val isRegex = left.startsWith("re:", ignoreCase = true)
                val pat = if (isRegex) left.substring(3).trim() else left
                if (pat.isEmpty()) return@mapNotNull null
                if (isRegex && runCatching { Regex(pat) }.isFailure) return@mapNotNull null
                NodeRenameRule(pattern = pat, replacement = right, isRegex = isRegex)
            }
            .distinct()
            .toList()

        fun formatLines(rules: List<NodeRenameRule>): String = rules.joinToString("\n") { r ->
            val lhs = if (r.isRegex) "re:${r.pattern}" else r.pattern
            if (r.replacement.isEmpty()) "$lhs => " else "$lhs => ${r.replacement}"
        }
    }
}

data class NodeFilterResult(
    val nodes: List<Node>,
    val groups: List<Group>,
    val notices: List<SubscriptionNotice>,
    val placeholderNodesRemoved: Int,
    val keywordFilteredCount: Int,
)

/**
 * Pure-JVM, protocol-first subscription intelligence (v1.9.0):
 * - Zero hardcoded airport/language copywriting dictionaries.
 * - Identifies structurally non-proxy placeholder nodes purely from network & protocol properties
 *   (unroutable/reserved IPs, well-known public non-proxy endpoints, invalid ports, nil/dummy credentials)
 *   on remote subscriptions and preserves their display names verbatim as [SubscriptionNotice] entries.
 * - Parses standard inline subscription metadata (`STATUS=`, `REMARKS=`, `#profile-title:`,
 *   `#profile-web-page-url:`, `#profile-update-interval:`, `#subscription-userinfo:`, `#announce:`)
 *   and RFC 5987 `Content-Disposition` filenames.
 * - Classifies refresh failures strictly from HTTP status codes, structured `Subscription-Userinfo`,
 *   `Content-Type` / HTML structure, valid-format 0-node payloads, and verbatim JSON/plain-text server errors.
 */
object SubscriptionIntelligence {

    private val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }

    /** Public DNS resolvers and major web portals that never host user proxy protocols. */
    private val publicNonProxyHosts = setOf(
        "1.1.1.1", "1.0.0.1", "8.8.8.8", "8.8.4.4", "9.9.9.9",
        "114.114.114.114", "223.5.5.5", "223.6.6.6",
        "baidu.com", "www.baidu.com", "qq.com", "www.qq.com",
        "google.com", "www.google.com", "bing.com", "www.bing.com",
        "apple.com", "www.apple.com", "github.com", "www.github.com",
    )

    private val rfc2606ExactHosts = setOf("example.com", "example.org", "example.net")
    private val reservedNetworks = listOf(
        "0.0.0.0/8", "169.254.0.0/16", "192.0.2.0/24", "198.51.100.0/24", "203.0.113.0/24",
        "255.255.255.255/32", "::/128", "2001:db8::/32",
    ).map { requireNotNull(IpPrefix.parse(it)) }
    private val loopbackNetworks = listOf("127.0.0.0/8", "::1/128").map { requireNotNull(IpPrefix.parse(it)) }
    private val dummyPasswords = setOf("0", "none", "null", "dummy")
    private val allSameHexUuid = Regex("""^([0-9a-f])\1{7}-\1{4}-\1{4}-\1{4}-\1{12}$""", RegexOption.IGNORE_CASE)
    private val urlPattern = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val infoNodeNamePattern = Regex(
        """(剩余流量|流量剩余|已用流量|套餐到期|到期时间|过期时间|有效期限|距离下次重置|下次重置|最新官网|官方网址|官网地址|防失联|失联地址|更新订阅|重新订阅|订阅更新|通知群|电报群|TG群|客服|traffic\s*[:：]|expire[sd]?\s*[:：]|remaining\s*[:：]|reset\s+in)""",
        RegexOption.IGNORE_CASE,
    )

    fun isLikelyInfoNodeName(name: String): Boolean {
        val clean = name.trim()
        if (clean.isEmpty()) return false
        return infoNodeNamePattern.containsMatchIn(clean)
    }

    fun applyRenameRules(name: String, rules: List<NodeRenameRule>): String {
        if (rules.isEmpty()) return name
        var cur = name
        for (rule in rules) {
            if (rule.pattern.isEmpty()) continue
            cur = if (rule.isRegex) {
                runCatching { Regex(rule.pattern).replace(cur, rule.replacement) }.getOrDefault(cur)
            } else {
                cur.replace(rule.pattern, rule.replacement)
            }
        }
        val cleaned = cur.replace(Regex("""\s{2,}"""), " ").trim()
        return cleaned.ifEmpty { name }
    }

    /**
     * Returns true when [node] inside a remote subscription (`sourceUrl != null`) is structurally
     * incapable of being a real remote proxy server (unroutable/placeholder host, dummy port,
     * or nil/placeholder credentials). Local manual imports (`sourceUrl == null`) are never stripped.
     */
    fun isStructuralPlaceholderNode(node: Node, sourceUrl: String?): Boolean {
        if (sourceUrl.isNullOrBlank()) return false
        val host = node.server.trim().lowercase().removeSurrounding("[", "]")
        if (host.isEmpty()) return true

        // Port <= 1 is non-connectable on public proxy servers and universally used for info placeholders.
        if (node.port <= 1) return true

        val address = literalAddress(host)
        if (address != null && reservedNetworks.any { it.contains(address) }) return true
        if (host.endsWith(".invalid")) return true
        if ((host == "localhost" || host.endsWith(".localhost") || isLoopbackIp(address)) && !isLoopbackUrl(sourceUrl)) return true
        if (host in publicNonProxyHosts) return true

        val dummyCred = hasPlaceholderCredential(node)
        if (dummyCred) return true
        if (host in rfc2606ExactHosts && (node.port == 80 || node.port == 65535)) return true

        return false
    }

    private fun isLoopbackUrl(url: String): Boolean {
        val h = runCatching { URI(url).host?.lowercase()?.removeSurrounding("[", "]") }.getOrNull() ?: return false
        return h == "localhost" || isLoopbackIp(literalAddress(h))
    }

    // A numeric DNS label is not an IP prefix. Never pass a hostname to the address parser.
    private fun literalAddress(host: String): ByteArray? =
        if (':' in host.substringBefore('%') || NetUtil.isIpv4(host)) parseIpAddress(host) else null

    private fun isLoopbackIp(address: ByteArray?): Boolean =
        address != null && loopbackNetworks.any { it.contains(address) }

    private fun hasPlaceholderCredential(node: Node): Boolean {
        val uuid = node.params.uuid?.trim()
        if (!uuid.isNullOrEmpty() && allSameHexUuid.matches(uuid)) return true
        if (node.type in setOf(NodeTypes.SHADOWSOCKS, NodeTypes.TROJAN, NodeTypes.HYSTERIA2, NodeTypes.TUIC)) {
            val pwd = node.params.password?.trim()?.lowercase()
            if (pwd != null && pwd in dummyPasswords) return true
        }
        return false
    }

    fun cleanNoticeText(raw: String): String =
        raw.replace(Regex("""\s+"""), " ").trim().take(120)

    /**
     * Separates structurally non-proxy placeholder nodes (preserving their names verbatim as
     * [SubscriptionNotice] entries) and applies optional user-defined [excludeKeywords],
     * [excludeRegex], [stripInfoNodes], and [renameRules].
     */
    fun extractPlaceholderNodesAndFilter(
        nodes: List<Node>,
        groups: List<Group>,
        sourceUrl: String?,
        excludeKeywords: List<String> = emptyList(),
        stripInfoNodes: Boolean = false,
        excludeRegex: String? = null,
        renameRules: List<NodeRenameRule> = emptyList(),
    ): NodeFilterResult {
        val cleanKeywords = excludeKeywords.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val compiledExcludeRegex = excludeRegex?.trim()?.takeIf { it.isNotEmpty() }?.let {
            runCatching { Regex(it, RegexOption.IGNORE_CASE) }.getOrNull()
        }
        val keptNodes = ArrayList<Node>(nodes.size)
        val notices = ArrayList<SubscriptionNotice>()
        val removedIds = HashSet<String>()
        var placeholderRemoved = 0
        var keywordFiltered = 0
        var renamedAny = false

        for (node in nodes) {
            if (isStructuralPlaceholderNode(node, sourceUrl)) {
                val text = cleanNoticeText(node.name)
                if (text.isNotEmpty()) {
                    notices += SubscriptionNotice(text, SubscriptionNotice.SOURCE_NODE)
                }
                removedIds += node.id
                placeholderRemoved++
                continue
            }
            if (stripInfoNodes && !sourceUrl.isNullOrBlank() && isLikelyInfoNodeName(node.name)) {
                val text = cleanNoticeText(node.name)
                if (text.isNotEmpty()) {
                    notices += SubscriptionNotice(text, SubscriptionNotice.SOURCE_NODE)
                }
                removedIds += node.id
                placeholderRemoved++
                continue
            }
            if (cleanKeywords.isNotEmpty()) {
                val lower = node.name.lowercase()
                if (cleanKeywords.any { lower.contains(it) }) {
                    removedIds += node.id
                    keywordFiltered++
                    continue
                }
            }
            if (compiledExcludeRegex != null && compiledExcludeRegex.containsMatchIn(node.name)) {
                removedIds += node.id
                keywordFiltered++
                continue
            }
            val finalName = applyRenameRules(node.name, renameRules)
            if (finalName != node.name) {
                renamedAny = true
                keptNodes += node.copy(name = finalName)
            } else {
                keptNodes += node
            }
        }

        if (removedIds.isEmpty() && !renamedAny) {
            return NodeFilterResult(nodes, groups, emptyList(), 0, 0)
        }
        val cleanedGroups = if (removedIds.isEmpty()) groups else groups.map { g ->
            g.copy(members = g.members.filterNot { it in removedIds })
        }
        return NodeFilterResult(
            nodes = keptNodes,
            groups = cleanedGroups,
            notices = notices.distinctBy { it.text },
            placeholderNodesRemoved = placeholderRemoved,
            keywordFilteredCount = keywordFiltered,
        )
    }

    /**
     * Builds verbatim notices from standard inline metadata (`STATUS=`, `#announce:`).
     */
    fun noticesFromInlineMeta(inlineMeta: SubscriptionInlineMeta?): List<SubscriptionNotice> {
        if (inlineMeta == null) return emptyList()
        val out = ArrayList<SubscriptionNotice>(2)
        inlineMeta.status?.let(::cleanNoticeText)?.takeIf { it.isNotEmpty() }?.let {
            out += SubscriptionNotice(it, SubscriptionNotice.SOURCE_INLINE)
        }
        inlineMeta.announce?.let(::cleanNoticeText)?.takeIf { it.isNotEmpty() }?.let { txt ->
            if (out.none { it.text.equals(txt, ignoreCase = true) }) {
                out += SubscriptionNotice(txt, SubscriptionNotice.SOURCE_INLINE)
            }
        }
        return out
    }

    /**
     * Parses standard inline metadata lines at the top of Base64/plain/YAML subscriptions:
     * `#profile-title:`, `#profile-web-page-url:`, `#profile-update-interval:`,
     * `#subscription-userinfo:`, `#announce:`, `STATUS=`, `REMARKS=`.
     */
    fun parseInlineMeta(text: String): SubscriptionInlineMeta? {
        var title: String? = null
        var status: String? = null
        var announce: String? = null
        var userinfoHeader: String? = null
        var webUrl: String? = null
        var intervalHours: Int? = null

        for (rawLine in text.lineSequence().take(30)) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#profile-title:", ignoreCase = true) -> {
                    title = decodeMaybeBase64Header(line.substringAfter(':').trim())
                }
                line.startsWith("#profile-web-page-url:", ignoreCase = true) -> {
                    webUrl = line.substringAfter(':').trim().takeIf {
                        it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
                    }
                }
                line.startsWith("#profile-update-interval:", ignoreCase = true) -> {
                    intervalHours = line.substringAfter(':').trim().toIntOrNull()?.takeIf { it in 1..720 }
                }
                line.startsWith("#subscription-userinfo:", ignoreCase = true) -> {
                    userinfoHeader = line.substringAfter(':').trim().takeIf { it.isNotEmpty() }
                }
                line.startsWith("#announce:", ignoreCase = true) -> {
                    announce = decodeMaybeBase64Header(line.substringAfter(':').trim())
                }
                line.startsWith("REMARKS=", ignoreCase = true) -> {
                    if (title == null) title = line.substringAfter('=').trim().takeIf { it.isNotEmpty() }
                }
                line.startsWith("STATUS=", ignoreCase = true) -> {
                    status = line.substringAfter('=').trim().takeIf { it.isNotEmpty() }
                }
            }
        }
        if (title == null && status == null && announce == null && userinfoHeader == null && webUrl == null && intervalHours == null) {
            return null
        }
        return SubscriptionInlineMeta(title, status, announce, userinfoHeader, webUrl, intervalHours)
    }

    fun decodeMaybeBase64Header(raw: String?): String? {
        val v = raw?.trim().orEmpty()
        if (v.isEmpty()) return null
        if (v.startsWith("base64:", ignoreCase = true)) {
            val payload = v.substringAfter(':').trim()
            return ParseUtil.decodeBase64Text(payload)?.trim()?.takeIf { it.isNotEmpty() }
        }
        return v
    }

    /** True when the response looks like an HTML document (web login wall, WAF challenge, landing page). */
    fun looksLikeHtml(text: String, contentType: String? = null): Boolean {
        if (contentType != null && contentType.contains("text/html", ignoreCase = true)) return true
        val head = text.trimStart().removePrefix("\uFEFF").take(512).lowercase()
        return head.startsWith("<!doctype html") ||
            head.startsWith("<html") ||
            (head.contains("<head") && head.contains("<body")) ||
            (head.contains("<title>") && head.contains("</title>"))
    }

    /**
     * Extracts a verbatim human-readable error message from a non-config JSON API payload
     * (`{"message":...}`, `{"msg":...}`, `{"error":...}`, `{"detail":...}`) or a short plain-text reply.
     * Strips URLs/query tokens and bounds length so credentials never leak into UI.
     */
    fun extractServerMessage(rawBody: String?, contentType: String? = null): String? {
        val trimmed = rawBody?.trim()?.removePrefix("\uFEFF")?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (looksLikeHtml(trimmed, contentType)) return null

        // 1. Non-config JSON API object: look for standard error message keys
        if (trimmed.startsWith("{")) {
            val obj = runCatching { lenientJson.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
            if (obj != null && obj["outbounds"] == null && obj["ir_version"] == null) {
                for (key in listOf("message", "msg", "error", "detail", "reason")) {
                    val el = obj[key]
                    val strVal = when (el) {
                        is JsonPrimitive -> if (el.isString) el.content else null
                        is JsonObject -> (el["message"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                        else -> null
                    }
                    val cleaned = sanitizeServerMessage(strVal)
                    if (cleaned != null) return cleaned
                }
            }
            return null
        }

        // 2. Short plain-text reply (not YAML config, not proxy URI list, not raw Base64 blob)
        if (trimmed.length in 2..180) {
            val lines = trimmed.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            if (lines.isEmpty() || lines.size > 4) return null
            val joined = lines.joinToString(" ")
            if (joined.contains("://")) return null
            val looksYaml = lines.any { l ->
                l.startsWith("proxies:") || l.startsWith("proxy-groups:") || l.startsWith("rules:") || l.startsWith("port:")
            }
            if (looksYaml) return null
            val looksBase64Blob = trimmed.length >= 24 && !trimmed.any { it.isWhitespace() } &&
                trimmed.all { it.isLetterOrDigit() || it in "+/=_-" }
            if (looksBase64Blob) return null
            return sanitizeServerMessage(joined)
        }
        return null
    }

    private fun sanitizeServerMessage(raw: String?): String? {
        val v = raw?.replace(urlPattern, "")?.replace(Regex("""[\r\n\t]+"""), " ")
            ?.replace(Regex("""\s+"""), " ")?.trim().orEmpty()
        if (v.length < 2) return null
        // Reject raw HTML fragments or stack-trace-like noise
        if (v.contains('<') && v.contains('>')) return null
        return v.take(88)
    }

    /**
     * Protocol-first failure classification (zero airport keyword guessing):
     * 1. Fresh numeric `Subscription-Userinfo` (expired / out of quota)
     * 2. HTTP status code (401/403/410/404/429/5xx) + optional verbatim server message
     * 3. HTML web page (`Content-Type: text/html` or HTML tags)
     * 4. Non-config JSON API error or short plain-text server message (verbatim!)
     * 5. Valid format with 0 usable nodes (stored userinfo -> verbatim notice -> generic 0-node)
     * 6. Stored expired/exhausted `Subscription-Userinfo` fallback
     */
    fun classifyFailure(
        rawBody: String?,
        notices: List<SubscriptionNotice>,
        userinfoExpired: Boolean,
        userinfoExhausted: Boolean,
        existingExpired: Boolean = false,
        existingExhausted: Boolean = false,
        httpCode: Int? = null,
        contentType: String? = null,
        validFormatEmptyNodes: Boolean = false,
    ): Diagnostic? {
        val firstNotice = notices.firstOrNull()?.text?.takeIf { it.isNotBlank() }

        // 1. Fresh structured Subscription-Userinfo numeric truth
        if (userinfoExpired) {
            val msg = if (firstNotice != null) "订阅已到期  $firstNotice" else "订阅已到期"
            return Diagnostic(Codes.E_SUB_EXPIRED, "subscription", msg, Diagnostic.SEV_ERROR)
        }
        if (userinfoExhausted) {
            val msg = if (firstNotice != null) "订阅流量已用尽  $firstNotice" else "订阅流量已用尽"
            return Diagnostic(Codes.E_SUB_EXHAUSTED, "subscription", msg, Diagnostic.SEV_ERROR)
        }

        val serverMsg = extractServerMessage(rawBody, contentType)

        // 2. Non-2xx HTTP status code
        if (httpCode != null && httpCode !in 200..299) {
            return when (httpCode) {
                401, 403, 410 -> {
                    val base = "订阅地址无权限或已失效（HTTP $httpCode）"
                    Diagnostic(Codes.E_SUB_AUTH, "subscription", if (serverMsg != null) "$base  $serverMsg" else base, Diagnostic.SEV_ERROR)
                }
                404 -> {
                    val base = "订阅地址不存在（HTTP 404）"
                    Diagnostic(Codes.E_SUB_AUTH, "subscription", if (serverMsg != null) "$base  $serverMsg" else base, Diagnostic.SEV_ERROR)
                }
                429 -> Diagnostic(Codes.E_SUB_002, "subscription", "订阅请求过于频繁（HTTP 429）", Diagnostic.SEV_ERROR)
                else -> {
                    val base = "订阅服务器返回 HTTP $httpCode"
                    Diagnostic(Codes.E_SUB_002, "subscription", if (serverMsg != null) "$base  $serverMsg" else base, Diagnostic.SEV_ERROR)
                }
            }
        }

        // 3. HTML web page instead of config
        if (rawBody != null && looksLikeHtml(rawBody, contentType)) {
            return when {
                existingExpired -> Diagnostic(Codes.E_SUB_EXPIRED, "subscription", "订阅已到期，地址当前返回了网页内容", Diagnostic.SEV_ERROR)
                existingExhausted -> Diagnostic(Codes.E_SUB_EXHAUSTED, "subscription", "订阅流量已用尽，地址当前返回了网页内容", Diagnostic.SEV_ERROR)
                else -> Diagnostic(Codes.E_SUB_HTML, "subscription", "订阅地址返回了网页内容", Diagnostic.SEV_ERROR)
            }
        }

        // 4. Non-config JSON API error or short plain-text server message (verbatim passthrough!)
        if (serverMsg != null && !validFormatEmptyNodes) {
            return Diagnostic(Codes.E_SUB_SERVER_MSG, "subscription", "订阅返回：$serverMsg", Diagnostic.SEV_ERROR)
        }

        // 5. Valid format or placeholder info nodes with 0 usable nodes
        if (validFormatEmptyNodes || notices.isNotEmpty()) {
            return when {
                existingExpired -> Diagnostic(
                    Codes.E_SUB_EXPIRED, "subscription",
                    if (firstNotice != null) "订阅已到期  $firstNotice" else "订阅已到期",
                    Diagnostic.SEV_ERROR,
                )
                existingExhausted -> Diagnostic(
                    Codes.E_SUB_EXHAUSTED, "subscription",
                    if (firstNotice != null) "订阅流量已用尽  $firstNotice" else "订阅流量已用尽",
                    Diagnostic.SEV_ERROR,
                )
                firstNotice != null -> Diagnostic(
                    Codes.E_SUB_EMPTY_NODES, "subscription",
                    "订阅暂无可用节点  $firstNotice",
                    Diagnostic.SEV_ERROR,
                )
                else -> Diagnostic(Codes.E_SUB_EMPTY_NODES, "subscription", "订阅未包含可用节点", Diagnostic.SEV_ERROR)
            }
        }

        // 6. Stored structured userinfo already proves expired / out of quota
        if (existingExpired) {
            return Diagnostic(Codes.E_SUB_EXPIRED, "subscription", "订阅已到期，服务器未返回有效节点", Diagnostic.SEV_ERROR)
        }
        if (existingExhausted) {
            return Diagnostic(Codes.E_SUB_EXHAUSTED, "subscription", "订阅流量已用尽，服务器未返回有效节点", Diagnostic.SEV_ERROR)
        }

        return null
    }

    /** Parses RFC 5987 `Content-Disposition` filename for automatic subscription naming. */
    fun parseContentDispositionName(header: String?): String? {
        val h = header?.trim().orEmpty()
        if (h.isEmpty()) return null
        val utf8Match = Regex("""filename\*\s*=\s*(?:UTF-8|utf-8)?''([^;]+)""").find(h)
        if (utf8Match != null) {
            val decoded = ParseUtil.percentDecode(utf8Match.groupValues[1].trim().trim('"'))
            return cleanProfileFilename(decoded)
        }
        val plainMatch = Regex("""filename\s*=\s*"([^"]+)"|filename\s*=\s*([^;\s]+)""").find(h)
        if (plainMatch != null) {
            val raw = plainMatch.groupValues[1].ifEmpty { plainMatch.groupValues[2] }
            val decoded = ParseUtil.percentDecode(raw.trim())
            return cleanProfileFilename(decoded)
        }
        return null
    }

    private fun cleanProfileFilename(raw: String): String? {
        val stripped = raw
            .replace(Regex("""\.(yaml|yml|json|txt|conf|sub)$""", RegexOption.IGNORE_CASE), "")
            .trim()
        return stripped.takeIf { it.isNotEmpty() && !it.equals("config", true) && !it.equals("subscription", true) }
    }
}
