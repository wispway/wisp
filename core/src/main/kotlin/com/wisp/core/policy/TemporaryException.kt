package com.wisp.core.policy

import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import java.net.InetAddress
import kotlinx.serialization.Serializable

/**
 * Per-profile temporary routing exception (PRD §3.6 C, CONTRACT §11 C).
 * Applies only in rule mode, after the ad layer and before personal rules.
 * - expiresAtMs == null: scoped to one VPN session ([sessionId]); internal reloads keep it,
 *   manual disconnect / reconnect / revoke ends it.
 * - expiresAtMs != null: absolute deadline; process restarts never extend it.
 */
@Serializable
data class TemporaryException(
    val id: String,
    val profileId: String,
    /** RuleTypes.DOMAIN, RuleTypes.IP_CIDR, or RuleTypes.PACKAGE_NAME (v1.3.0 temporary app policy). */
    val type: String,
    val value: String,
    /** Targets.DIRECT, Targets.REJECT or PolicyTargets.PROXY. */
    val target: String,
    val port: Int? = null,
    val expiresAtMs: Long? = null,
    val sessionId: String = "",
) {
    val isAppRule: Boolean get() = type == RuleTypes.PACKAGE_NAME
    fun isExpired(nowMs: Long): Boolean = expiresAtMs != null && nowMs >= expiresAtMs
}

object TemporaryRules {
    val allowedTargets = setOf(Targets.DIRECT, Targets.REJECT, PolicyTargets.PROXY)

    fun isFakeIpHost(host: String): Boolean {
        val bytes = parseIpAddress(host.trim().removeSurrounding("[", "]")) ?: return false
        return PolicyQuery.isFakeIp(bytes)
    }

    /** Extracts a bare host from `domain:443`, `ip:port`, `[v6]:port`, URL or bare literal. */
    fun extractHost(raw: String): String? {
        var s = raw.trim()
        if (s.isEmpty() || s == "未知") return null
        if (s.contains("://")) {
            return PolicyQuery.normalizeQueryHost(s)
        }
        if (s.startsWith("[")) {
            val end = s.indexOf(']')
            if (end <= 1) return null
            val inside = s.substring(1, end)
            return inside.takeIf { parseIpAddress(it) != null }
        }
        val colons = s.count { it == ':' }
        if (colons == 1) {
            val p = s.substringAfter(':')
            if (p.all { it.isDigit() } && p.isNotEmpty()) s = s.substringBefore(':')
        }
        return s.takeIf { it.isNotEmpty() }
    }

    /**
     * Builds an exact temporary exception. Never builds from Fake-IP space; domains are exact
     * (not suffix), IP literals become /32 (IPv4) or /128 (IPv6).
     */
    fun create(
        id: String,
        profileId: String,
        host: String,
        target: String,
        nowMs: Long,
        expiresAtMs: Long?,
        sessionId: String,
        port: Int? = null,
        fakeIpInet4Range: String = EffectiveSettings.DEFAULT_FAKEIP_RANGE,
    ): TemporaryException? {
        if (profileId.isBlank() || id.isBlank()) return null
        if (target !in allowedTargets) return null
        if (port != null && port !in 1..65535) return null
        if (expiresAtMs != null && expiresAtMs <= nowMs) return null
        val rawBare = extractHost(host) ?: return null
        // Accept a canonical single-host CIDR (e.g. UI preview "10.0.2.2/32") without ever widening.
        val bare = if (rawBare.contains('/')) {
            val prefix = IpPrefix.parse(rawBare) ?: return null
            val hostBits = if (prefix.bytes.size == 4) 32 else 128
            if (prefix.bits != hostBits) return null
            val addr = InetAddress.getByAddress(prefix.bytes).hostAddress ?: return null
            addr
        } else {
            rawBare
        }
        val ip = parseIpAddress(bare)
        if (ip != null) {
            if (PolicyQuery.isFakeIp(ip, fakeIpInet4Range)) return null
            val canonical = runCatching { InetAddress.getByAddress(ip).hostAddress }.getOrNull() ?: return null
            val cidr = "$canonical/" + if (ip.size == 4) "32" else "128"
            IpPrefix.parse(cidr) ?: return null
            return TemporaryException(
                id = id,
                profileId = profileId,
                type = RuleTypes.IP_CIDR,
                value = cidr,
                target = target,
                port = port,
                expiresAtMs = expiresAtMs,
                sessionId = sessionId,
            )
        }
        val domain = PolicyQuery.normalizeQueryHost(bare) ?: return null
        return TemporaryException(
            id = id,
            profileId = profileId,
            type = RuleTypes.DOMAIN,
            value = domain,
            target = target,
            port = port,
            expiresAtMs = expiresAtMs,
            sessionId = sessionId,
        )
    }

    /**
     * Builds a temporary per-app routing exception (v1.3.0).
     * Applies only in rule mode, takes priority over permanent app policies, and expires automatically.
     */
    fun createForApp(
        id: String,
        profileId: String,
        packageName: String,
        target: String,
        nowMs: Long,
        expiresAtMs: Long?,
        sessionId: String,
    ): TemporaryException? {
        if (profileId.isBlank() || id.isBlank()) return null
        if (target !in allowedTargets) return null
        if (expiresAtMs != null && expiresAtMs <= nowMs) return null
        val clean = packageName.trim()
        if (clean.isEmpty() || clean.length > 255) return null
        if (!clean.matches(Regex("^[a-zA-Z0-9._-]+$"))) return null
        return TemporaryException(
            id = id,
            profileId = profileId,
            type = RuleTypes.PACKAGE_NAME,
            value = clean,
            target = target,
            port = null,
            expiresAtMs = expiresAtMs,
            sessionId = sessionId,
        )
    }

    /** Formats remaining validity for UI pills (e.g. "本次连接", "剩余 15 分", "剩余 1 时 20 分"). */
    fun formatRemaining(expiresAtMs: Long?, nowMs: Long): String {
        if (expiresAtMs == null) return "本次连接"
        val remMs = (expiresAtMs - nowMs).coerceAtLeast(0L)
        val totalMin = (remMs + 59_999L) / 60_000L
        return when {
            totalMin <= 1L -> "不足 1 分"
            totalMin < 60L -> "剩余 $totalMin 分"
            else -> {
                val h = totalMin / 60L
                val m = totalMin % 60L
                if (m == 0L) "剩余 $h 小时" else "剩余 $h 时 $m 分"
            }
        }
    }

    /** Active rules for one profile: timed items by absolute expiry, session items by current VPN session token. */
    fun activeFor(
        all: List<TemporaryException>,
        profileId: String,
        sessionId: String,
        nowMs: Long,
    ): List<TemporaryException> = all.filter { item ->
        item.profileId == profileId && !item.isExpired(nowMs) &&
            (item.expiresAtMs != null || (sessionId.isNotEmpty() && item.sessionId == sessionId))
    }

    fun targetLabel(target: String): String = when (target) {
        Targets.DIRECT -> "直连"
        Targets.REJECT -> "拒绝"
        PolicyTargets.PROXY -> "代理"
        else -> target
    }

    /** Converts host/IP exceptions to a permanent personal rule; app rules convert via PolicyStore app policies. */
    fun toPersonalRule(item: TemporaryException, newId: String): PersonalRule? {
        if (item.port != null || item.isAppRule) return null
        return PersonalRule(id = newId, type = item.type, value = item.value, target = item.target, enabled = true)
    }
}
