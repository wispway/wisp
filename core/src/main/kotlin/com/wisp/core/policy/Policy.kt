package com.wisp.core.policy

import kotlinx.serialization.Serializable

/** Rule-mode routing scheme chosen per profile (PRD §3.5 B). */
object Scheme {
    /** Domestic domains/IPs direct, everything else through the default proxy. */
    const val SMART = "smart"
    /** The subscription's own rules and MATCH. */
    const val ORIGINAL = "original"
    /** Everything through the default proxy (except personal rules/ads). */
    const val PROXY_ONLY = "proxy_only"

    fun normalize(value: String?): String = when (value) {
        SMART, ORIGINAL, PROXY_ONLY -> value
        // Profiles created before v0.3.0 keep their original behavior until the user switches.
        else -> ORIGINAL
    }

    fun label(value: String?): String = when (normalize(value)) {
        SMART -> "智能分流"
        PROXY_ONLY -> "仅指定代理"
        else -> "原配置"
    }
}

/** Target notation for policy overrides. */
object PolicyTargets {
    /** Use the profile's default proxy (resolved at compile time). */
    const val PROXY = "PROXY"
    fun node(id: String): String = "NODE:$id"
    fun group(id: String): String = "GROUP:$id"
    fun isValid(value: String): Boolean =
        value == com.wisp.core.model.Targets.DIRECT || value == com.wisp.core.model.Targets.REJECT ||
            value == PROXY || value.startsWith("NODE:") || value.startsWith("GROUP:")
}

@Serializable
data class PersonalRule(
    val id: String,
    /** DOMAIN / DOMAIN_SUFFIX / DOMAIN_KEYWORD / IP_CIDR / IP_CIDR6 */
    val type: String,
    val value: String,
    val target: String,
    val enabled: Boolean = true,
)

/** Global ad blocking preferences; profile rules and app exceptions stay per profile. */
@Serializable
data class AdSettings(
    val enabled: Boolean = false,
    /** Domains that skip the ad layer only (never force direct). */
    val allowDomains: List<String> = emptyList(),
    /** Extra domains to reject while ad blocking is enabled. */
    val blockDomains: List<String> = emptyList(),
)

/** Per-profile policy overrides stored separately from the imported WispConfig. */
@Serializable
data class ProfilePolicy(
    val personalRules: List<PersonalRule> = emptyList(),
    /** packageName -> PolicyTargets value. Absent = follow rules. */
    val appPolicies: Map<String, String> = emptyMap(),
)
