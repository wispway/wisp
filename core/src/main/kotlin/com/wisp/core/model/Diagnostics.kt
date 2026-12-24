package com.wisp.core.model

import kotlinx.serialization.Serializable

@Serializable
data class Diagnostic(
    val code: String,
    val where: String = "",
    val message: String = "",
    val severity: String = SEV_WARNING,
) {
    companion object {
        const val SEV_WARNING = "warning"
        const val SEV_ERROR = "error"
        const val SEV_INFO = "info"
    }
}

@Serializable
data class ImportCounts(
    val nodes: Int = 0,
    val groups: Int = 0,
    val rules: Int = 0,
    val ruleSets: Int = 0,
) {
    companion object {
        fun of(config: WispConfig) = ImportCounts(
            nodes = config.nodes.size,
            groups = config.groups.size,
            rules = config.rules.size,
            ruleSets = config.ruleSets.size,
        )
    }
}

@Serializable
data class ImportReport(
    val ok: Boolean = false,
    val profileId: String? = null,
    val counts: ImportCounts? = null,
    val warnings: List<Diagnostic> = emptyList(),
    val errors: List<Diagnostic> = emptyList(),
    /** Added/removed/changed summary for updates; empty for new imports. */
    val changes: ChangeSummary = ChangeSummary(),
) {
    companion object {
        fun failure(errors: List<Diagnostic>, warnings: List<Diagnostic> = emptyList()) =
            ImportReport(ok = false, warnings = warnings, errors = errors)
    }
}

enum class ResourceKind { GEOSITE, GEOIP, RULE_SET }

/**
 * A resource required by an imported config before it can be compiled.
 * For RULE_SET, [ruleSetId] identifies the IR rule set and [url]/[format]/[behavior] come from it.
 */
data class ResourceNeed(
    val kind: ResourceKind,
    val key: String,
    val url: String? = null,
    val format: String? = null,
    val behavior: String? = null,
    val ruleSetId: String? = null,
    val displayName: String? = null,
)

object ResourceUrls {
    private const val GEOSITE_BASE = "https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/geosite-%s.srs"
    private const val GEOIP_BASE = "https://raw.githubusercontent.com/SagerNet/sing-geoip/rule-set/geoip-%s.srs"

    fun geosite(code: String): String = GEOSITE_BASE.format(code)
    fun geoip(code: String): String = GEOIP_BASE.format(code)
}

/** Parse outcome returned by the pure-JVM core importers. */
data class ParseOutcome(
    val config: WispConfig?,
    val warnings: List<Diagnostic>,
    val errors: List<Diagnostic>,
    val resourceNeeds: List<ResourceNeed> = emptyList(),
    /** True when the input itself provided a valid MATCH rule (not auto-completed). */
    val explicitMatch: Boolean = false,
) {
    val ok: Boolean get() = config != null && errors.isEmpty()

    companion object {
        fun fail(errors: List<Diagnostic>, warnings: List<Diagnostic> = emptyList()) =
            ParseOutcome(null, warnings, errors)

        fun success(config: WispConfig, warnings: List<Diagnostic>, needs: List<ResourceNeed>, explicitMatch: Boolean = false) =
            ParseOutcome(config, warnings, emptyList(), needs, explicitMatch)
    }
}

object Codes {
    // Import warnings: nodes
    const val W_IMPORT_NODE_TYPE = "W-IMPORT-101"
    const val W_IMPORT_FIELD_IGNORED = "W-IMPORT-102"
    const val W_IMPORT_NODE_INVALID = "W-IMPORT-103"
    const val W_IMPORT_DUPLICATE = "W-IMPORT-104"
    const val W_IMPORT_UNKNOWN_LINK = "W-IMPORT-111"
    const val W_IMPORT_LINK_PARSE = "W-IMPORT-112"
    const val W_IMPORT_LINK_DEGRADED = "W-IMPORT-113"

    // Import warnings: rules
    const val W_IMPORT_RULE_TYPE = "W-IMPORT-210"
    const val W_IMPORT_RULE_SOURCE_MISSING = "W-IMPORT-211"
    const val W_IMPORT_AFTER_MATCH = "W-IMPORT-212"
    const val W_IMPORT_TARGET_MISSING = "W-IMPORT-213"
    const val W_IMPORT_MATCH_ADDED = "W-IMPORT-214"
    const val W_IMPORT_RULE_OPTION = "W-IMPORT-215"

    // Import warnings: groups
    const val W_IMPORT_GROUP_DEGRADED = "W-IMPORT-301"
    const val W_IMPORT_MEMBER_MISSING = "W-IMPORT-302"
    const val W_IMPORT_MEMBER_INCOMPATIBLE = "W-IMPORT-303"
    const val W_IMPORT_GROUP_EMPTY = "W-IMPORT-304"
    const val W_IMPORT_GROUP_ADDED = "W-IMPORT-305"
    const val W_IMPORT_SELECTION_INVALID = "W-IMPORT-306"

    // Import warnings: resources & DNS
    const val W_IMPORT_DNS_DEGRADED = "W-IMPORT-401"
    const val W_IMPORT_RESOURCE_SKIPPED = "W-IMPORT-501"
    const val W_IMPORT_PROVIDER_UNSUPPORTED = "W-IMPORT-502"
    const val W_IMPORT_RESOURCE_CACHED = "W-IMPORT-503"

    // Compile warnings
    const val W_COMPILE_RESOURCE_MISSING = "W-COMPILE-001"
    const val W_COMPILE_GEOSITE_CN_MISSING = "W-COMPILE-002"
    const val W_POLICY_TARGET_FALLBACK = "W-POLICY-001"
    const val W_POLICY_DATA_MISSING = "W-POLICY-002"

    // Import / validation errors
    const val E_IMPORT_001 = "E-IMPORT-001"
    const val E_IMPORT_002 = "E-IMPORT-002"
    const val E_VALIDATE_001 = "E-VALIDATE-001"
    const val E_VALIDATE_002 = "E-VALIDATE-002"
    const val E_VALIDATE_003 = "E-VALIDATE-003"
    const val E_VALIDATE_004 = "E-VALIDATE-004"
    const val E_VALIDATE_005 = "E-VALIDATE-005"
    const val E_VALIDATE_006 = "E-VALIDATE-006"
    const val E_VALIDATE_007 = "E-VALIDATE-007"

    // Subscription errors
    const val E_SUB_001 = "E-SUB-001"
    const val E_SUB_002 = "E-SUB-002"
    const val E_SUB_003 = "E-SUB-003"
    const val E_SUB_004 = "E-SUB-004"
    const val E_SUB_005 = "E-SUB-005"

    // Core errors
    const val E_CORE_001 = "E-CORE-001"
    const val E_CORE_002 = "E-CORE-002"
    const val E_CORE_003 = "E-CORE-003"
    const val E_CORE_004 = "E-CORE-004"
    const val E_CORE_005 = "E-CORE-005"
    const val E_CORE_006 = "E-CORE-006"
    const val E_CORE_007 = "E-CORE-007"

    // App errors
    const val E_APP_001 = "E-APP-001"
    const val E_APP_002 = "E-APP-002"
    const val E_APP_003 = "E-APP-003"
    const val E_APP_004 = "E-APP-004"
}
