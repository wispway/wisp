package com.wisp.core.policy

import kotlinx.serialization.Serializable

/** Rule-mode routing scheme chosen per profile (PRD §3.5 B). */
object Scheme {
    /** Local networks, domestic destinations and supported domestic apps direct; otherwise proxy. */
    const val SMART = "smart"
    /** The subscription's own rules and MATCH. */
    const val ORIGINAL = "original"
    /** Only explicitly selected traffic uses a proxy. */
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

/** Scope of a personal rule or app policy override (v0.8.0 two-tier policy model). */
enum class PolicyScope {
    /** Applies across all profiles; only abstract targets (DIRECT, REJECT, PROXY) are allowed. */
    GLOBAL,
    /** Applies only to one profile; overrides GLOBAL and may reference profile-specific nodes/groups. */
    PROFILE,
}

/** Target notation for policy overrides. */
object PolicyTargets {
    /** Use the profile's default proxy (resolved at compile time). */
    const val PROXY = "PROXY"
    fun node(id: String): String = "NODE:$id"
    fun group(id: String): String = "GROUP:$id"
    fun chain(id: String): String = "CHAIN:$id"
    fun isValid(value: String): Boolean =
        value == com.wisp.core.model.Targets.DIRECT || value == com.wisp.core.model.Targets.REJECT ||
            value == PROXY || value.startsWith("NODE:") || value.startsWith("GROUP:") || value.startsWith("CHAIN:")

    fun isCustomGroup(value: String): Boolean =
        value.startsWith("GROUP:${CustomGroupResolver.GROUP_ID_PREFIX}") ||
            value.startsWith(CustomGroupResolver.GROUP_ID_PREFIX)

    fun isChain(value: String): Boolean =
        value.startsWith("CHAIN:${ProxyChainResolver.CHAIN_ID_PREFIX}") ||
            value.startsWith(ProxyChainResolver.CHAIN_ID_PREFIX)

    /** Targets allowed in the cross-profile GLOBAL tier (abstract targets + autonomous cross-profile groups & chains). */
    fun isGlobalAllowed(value: String): Boolean =
        value == com.wisp.core.model.Targets.DIRECT || value == com.wisp.core.model.Targets.REJECT ||
            value == PROXY || isCustomGroup(value) || isChain(value)
}

@Serializable
data class PersonalRule(
    val id: String,
    /** DOMAIN / DOMAIN_SUFFIX / DOMAIN_KEYWORD / IP_CIDR / IP_CIDR6 / COMPOSITE */
    val type: String,
    val value: String,
    val target: String,
    val enabled: Boolean = true,
    /** Optional display name for composite rules (v1.11.0). */
    val name: String? = null,
    /** Logical condition tree when type == COMPOSITE (v1.11.0). */
    val composite: RuleConditionGroup? = null,
) {
    val isComposite: Boolean get() = type == com.wisp.core.model.RuleTypes.COMPOSITE && composite != null
    fun displayTitle(ruleSetName: (String) -> String = { it }, appName: (String) -> String = { it }): String =
        if (isComposite) name?.trim()?.takeIf { it.isNotEmpty() } ?: CompositeRuleHelper.summarize(composite!!, ruleSetName, appName)
        else value
}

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
    /** v1.6.0: cross-profile node references usable as outbound targets without merging configs. */
    val attachedNodes: List<AttachedNodeRef> = emptyList(),
)

/** Independently managed remote rule-set (v1.0.0), supporting sing-box .srs and Clash yaml/text. */
@Serializable
data class CustomRuleSet(
    val id: String,
    val name: String,
    val url: String,
    /** "srs" | "yaml" | "text" */
    val format: String = "srs",
    /** For yaml/text: "domain" | "ipcidr" | "classical"; empty for srs. */
    val behavior: String = "",
    /** PolicyTargets value: DIRECT / PROXY / REJECT / GROUP:<id> / NODE:<id> */
    val target: String = PolicyTargets.PROXY,
    /** Null = global (all profiles, abstract targets only); non-null = scoped to one profile. */
    val profileId: String? = null,
    val enabled: Boolean = true,
    val autoUpdate: Boolean = true,
    val updatedAtMs: Long = 0L,
    /** Parsed entry count for yaml/text; -1 for binary .srs; 0 when never downloaded. */
    val entryCount: Int = 0,
    val sizeBytes: Long = 0L,
    val cachePath: String? = null,
    val sha256: String? = null,
    val lastError: String? = null,
) {
    val scope: PolicyScope get() = if (profileId == null) PolicyScope.GLOBAL else PolicyScope.PROFILE
    companion object {
        val SAFE_ID = Regex("[A-Za-z0-9_-]{1,64}")
    }

    val hasCache: Boolean get() = !cachePath.isNullOrBlank() && !sha256.isNullOrBlank()
}
