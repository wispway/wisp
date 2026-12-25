package com.wisp.app.feature.profiles

import com.wisp.app.data.ProfileSummary
import com.wisp.app.data.nodeParamHash
import com.wisp.core.model.WispConfig
import com.wisp.core.parse.ProfileParser
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Pure duplicate matcher for subscription URLs and local/share-link imports (v1.0.0).
 * Never matches by display name alone: subscriptions match by canonical URL; local imports
 * match by exact set of canonical node parameter fingerprints.
 */
object ImportDuplicateMatcher {

    /** Canonicalizes an HTTP(S) subscription URL for stable equality without leaking tokens. */
    fun canonicalUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val parsed = trimmed.toHttpUrlOrNull() ?: return trimmed.substringBefore('#').trimEnd('/')
        val defaultPort = (parsed.scheme == "http" && parsed.port == 80) ||
            (parsed.scheme == "https" && parsed.port == 443)
        val authority = if (defaultPort) parsed.host.lowercase() else "${parsed.host.lowercase()}:${parsed.port}"
        val path = parsed.encodedPath.ifEmpty { "/" }
        val query = parsed.encodedQuery?.let { "?$it" }.orEmpty()
        return "${parsed.scheme.lowercase()}://$authority$path$query"
    }

    fun findSubscriptionDuplicate(rawUrl: String, profiles: List<ProfileSummary>): ProfileSummary? {
        val target = canonicalUrl(rawUrl) ?: return null
        return profiles.firstOrNull { summary ->
            val existing = summary.sourceUrl?.let(::canonicalUrl)
            existing != null && existing == target
        }
    }

    /** Computes the canonical set of node connection fingerprints from raw config text, or empty if unparseable. */
    fun nodeFingerprintSet(rawText: String): Set<String> {
        val outcome = runCatching {
            ProfileParser.parse(rawText, "p_dupcheck", "dup", "1970-01-01T00:00:00Z", null)
        }.getOrNull() ?: return emptySet()
        val cfg = outcome.config ?: return emptySet()
        if (!outcome.ok || cfg.nodes.isEmpty()) return emptySet()
        return cfg.nodes.mapTo(LinkedHashSet()) { nodeParamHash(it) }
    }

    fun nodeFingerprintSet(config: WispConfig): Set<String> =
        config.nodes.mapTo(LinkedHashSet()) { nodeParamHash(it) }

    fun findContentDuplicate(
        incomingFingerprints: Set<String>,
        existingConfigs: List<Pair<ProfileSummary, WispConfig>>,
    ): ProfileSummary? {
        if (incomingFingerprints.isEmpty()) return null
        return existingConfigs.firstOrNull { (_, cfg) ->
            cfg.nodes.isNotEmpty() && nodeFingerprintSet(cfg) == incomingFingerprints
        }?.first
    }
}
