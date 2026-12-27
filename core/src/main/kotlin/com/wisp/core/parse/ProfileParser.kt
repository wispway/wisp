package com.wisp.core.parse

import com.wisp.core.model.Codes
import com.wisp.core.model.ParseOutcome
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.ProfileSource
import com.wisp.core.model.SourceKind
import com.wisp.core.util.NetUtil

/**
 * Entry point: detect the input format and dispatch to the matching importer.
 */
object ProfileParser {

    const val MAX_INPUT_BYTES = 10 * 1024 * 1024

    fun exceedsInputLimit(text: String): Boolean = text.length > MAX_INPUT_BYTES ||
        (text.length > MAX_INPUT_BYTES / 3 && text.toByteArray().size > MAX_INPUT_BYTES)

    enum class Format { WISP_JSON, SING_BOX_JSON, CLASH_YAML, SHARE_LINKS }

    enum class HttpLinkKind { SUBSCRIPTION, PROXY, INVALID }

    internal const val HTTP_PROXY_MARKER = "wisp-proxy"
    private val tlsKeys = setOf("sni", "peer", "alpn", "fp", "fingerprint", "allowInsecure", "insecure")

    /** The explicit subscription form can disambiguate a root URL with HTTP Basic credentials. */
    fun httpLinkKind(text: String, preferSubscription: Boolean = false): HttpLinkKind {
        val link = ParseUtil.parseLink(text) ?: return HttpLinkKind.INVALID
        return httpLinkKind(link, preferSubscription)
    }

    internal fun httpLinkKind(link: RawLink, preferSubscription: Boolean = false): HttpLinkKind {
        val https = link.scheme == "https"
        if ((!https && link.scheme != "http") || !NetUtil.isValidHost(link.host) ||
            (link.portString != null && !ParseUtil.isValidPort(link.port))
        ) return HttpLinkKind.INVALID

        val proxyShape = link.port != null && (link.path.isEmpty() || link.path == "/") &&
            link.query.keys.all { it == HTTP_PROXY_MARKER || (https && it in tlsKeys) }
        // A port or a fragment alone is common on subscriptions. Never download a malformed Wisp link.
        if (HTTP_PROXY_MARKER in link.query) {
            return if (proxyShape && link.query[HTTP_PROXY_MARKER] == "1") HttpLinkKind.PROXY else HttpLinkKind.INVALID
        }
        if (!proxyShape || preferSubscription) return HttpLinkKind.SUBSCRIPTION
        val hasAuth = !link.userInfo.isNullOrBlank() && link.userInfo != ":"
        val hasSni = !link.query["sni"].isNullOrBlank() || !link.query["peer"].isNullOrBlank()
        return if (hasAuth || hasSni) HttpLinkKind.PROXY else HttpLinkKind.SUBSCRIPTION
    }

    /** Unwrap a whole link list, not URLs embedded in individual lines or metadata. */
    fun shareLinkContent(text: String): String {
        val input = text.trim().removePrefix("\uFEFF").trimStart()
        if (input.length < 16 || input.contains("://") ||
            input.any { !it.isWhitespace() && !it.isLetterOrDigit() && it !in "+/=-_" }
        ) return input
        val decoded = ParseUtil.decodeBase64Text(input) ?: return input
        return if (decoded.contains("://") || decoded.contains("STATUS=", true) || decoded.contains("REMARKS=", true)) {
            decoded.trim().removePrefix("\uFEFF").trimStart()
        } else input
    }

    fun detect(text: String): Format {
        val trimmed = text.trim().removePrefix("\uFEFF").trimStart()
        if (trimmed.startsWith("{")) {
            return if (SingBoxJsonImporter.isSingBoxJson(trimmed)) Format.SING_BOX_JSON else Format.WISP_JSON
        }
        val lines = trimmed.lineSequence().map { it.trim() }
        val yamlSignals = setOf("proxies:", "proxy-groups:", "rules:", "proxy-providers:", "rule-providers:")
        if (lines.any { line -> yamlSignals.any { line.startsWith(it) } }) return Format.CLASH_YAML
        return Format.SHARE_LINKS
    }

    fun isLikelyClash(text: String): Boolean = detect(text) == Format.CLASH_YAML

    fun parse(
        text: String,
        profileId: String,
        name: String,
        updatedAt: String,
        sourceUrl: String? = null,
        externalProviders: Map<String, String> = emptyMap(),
        excludeKeywords: List<String> = emptyList(),
        stripInfoNodes: Boolean = false,
        excludeRegex: String? = null,
        renameRules: List<NodeRenameRule> = emptyList(),
    ): ParseOutcome {
        if (exceedsInputLimit(text)) {
            return ParseOutcome.fail(listOf(Diagnostic(Codes.E_SUB_003, "input", "订阅内容超过 10 MB 上限", Diagnostic.SEV_ERROR)))
        }
        if (text.isBlank()) {
            return ParseOutcome.fail(
                listOf(Diagnostic(Codes.E_IMPORT_001, "input", "输入内容为空", Diagnostic.SEV_ERROR)),
            )
        }
        val input = text.trim().removePrefix("\uFEFF").trimStart()
        return when (detect(input)) {
            Format.WISP_JSON -> WispJsonImporter.parse(
                input,
                ImportContext(
                    profileId, name, updatedAt, ProfileSource(SourceKind.WISP, null),
                    excludeKeywords = excludeKeywords,
                    stripInfoNodes = stripInfoNodes,
                    excludeRegex = excludeRegex,
                    renameRules = renameRules,
                ),
            )
            Format.SING_BOX_JSON -> SingBoxJsonImporter.parse(
                input,
                ImportContext(
                    profileId, name, updatedAt, ProfileSource(SourceKind.SING_BOX, sourceUrl),
                    excludeKeywords = excludeKeywords,
                    stripInfoNodes = stripInfoNodes,
                    excludeRegex = excludeRegex,
                    renameRules = renameRules,
                ),
            )
            Format.CLASH_YAML -> ClashImporter.parse(
                input,
                ImportContext(
                    profileId, name, updatedAt, ProfileSource(SourceKind.CLASH, sourceUrl),
                    externalProviders,
                    excludeKeywords = excludeKeywords,
                    stripInfoNodes = stripInfoNodes,
                    excludeRegex = excludeRegex,
                    renameRules = renameRules,
                ),
            )
            Format.SHARE_LINKS -> ShareLinkImporter.parse(
                input,
                ImportContext(
                    profileId, name, updatedAt, ProfileSource(SourceKind.SHARE_LINKS, sourceUrl),
                    excludeKeywords = excludeKeywords,
                    stripInfoNodes = stripInfoNodes,
                    excludeRegex = excludeRegex,
                    renameRules = renameRules,
                ),
            )
        }
    }
}
