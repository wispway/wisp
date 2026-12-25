package com.wisp.core.policy

import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Pure JVM personal policy export/import format and deterministic Smart Restore planner (v0.9.0).
 *
 * Security & honesty invariants:
 * - Strictly excludes node credentials, server hosts, subscription URLs, VPN per-app scope, and flow history.
 * - Read-only hints (`targetHint`, `appLabelHint`, `profileNameHint`) are display-only and NEVER used
 *   to guess or auto-match nodes/groups by display name.
 * - Rejects malformed JSON, oversized payloads, future incompatible schema versions, and accidental
 *   profile/Clash/sing-box configs with clear, actionable diagnostics.
 */

@Serializable
data class PolicyBackupRule(
    val type: String,
    val value: String,
    val target: String,
    val enabled: Boolean = true,
    /** Read-only display hint for NODE:/GROUP: targets; NEVER used for matching. */
    val targetHint: String? = null,
)

@Serializable
data class PolicyBackupApp(
    val packageName: String,
    val target: String,
    /** Read-only display hint for human-readable restore preview. */
    val appLabelHint: String? = null,
    val targetHint: String? = null,
)

@Serializable
data class PolicyBackupProfileSection(
    val profileNameHint: String? = null,
    val personalRules: List<PolicyBackupRule>? = null,
    val appPolicies: List<PolicyBackupApp>? = null,
)

@Serializable
data class PolicyBackupDesktopApp(
    val processName: String,
    val target: String,
    val displayHint: String? = null,
)

/** Cross-platform portable routing policies shared cleanly between Android and future Windows clients (v1.6.0). */
@Serializable
data class PolicyPortableSection(
    val globalRules: List<PolicyBackupRule>? = null,
    val adSettings: AdSettings? = null,
)

/** Platform-scoped app/process routing separated from portable domain/IP rules (v1.6.0). */
@Serializable
data class PolicyPlatformAppsSection(
    val androidGlobal: List<PolicyBackupApp>? = null,
    val androidProfile: List<PolicyBackupApp>? = null,
    val windowsGlobal: List<PolicyBackupDesktopApp>? = null,
)

@Serializable
data class PolicyBackup(
    val format: String = PolicyTransfer.FORMAT,
    val version: Int = PolicyTransfer.VERSION,
    /** Source client platform ("android" | "windows" | ...), defaults to "android" for v1 backups. */
    val platform: String = PolicyTransfer.PLATFORM_ANDROID,
    val exportedAtMs: Long = 0L,
    val appVersion: String? = null,
    // v1 & v2 unified fields (kept populated for seamless migration; v2 also mirrors portable/platformApps).
    val globalRules: List<PolicyBackupRule>? = null,
    val globalApps: List<PolicyBackupApp>? = null,
    val profileSection: PolicyBackupProfileSection? = null,
    val adSettings: AdSettings? = null,
    val portable: PolicyPortableSection? = null,
    val platformApps: PolicyPlatformAppsSection? = null,
) {
    val totalItemCount: Int
        get() = globalRules.orEmpty().size + globalApps.orEmpty().size +
            (profileSection?.personalRules?.size ?: 0) +
            (profileSection?.appPolicies?.size ?: 0) +
            (if (adSettings != null) 1 else 0)
}

sealed interface PolicyParseResult {
    data class Ok(val backup: PolicyBackup) : PolicyParseResult
    data class Error(val message: String) : PolicyParseResult
}

enum class PolicyImportMode { MERGE, REPLACE }

enum class ConflictResolution { KEEP_LOCAL, USE_BACKUP }

sealed interface MissingTargetResolution {
    data object Skip : MissingTargetResolution
    data object UseDefaultProxy : MissingTargetResolution
    data class Repick(val target: String) : MissingTargetResolution
}

enum class PolicyItemKind { PERSONAL_RULE, APP_POLICY, AD_ENABLED }

data class PlannedRuleItem(
    val id: String,
    val scope: PolicyScope,
    val type: String,
    val value: String,
    val target: String,
    val enabled: Boolean,
    val targetHint: String? = null,
    val originalIndex: Int = 0,
    val localId: String? = null,
)

data class PlannedAppItem(
    val id: String,
    val scope: PolicyScope,
    val packageName: String,
    val target: String,
    val appLabelHint: String? = null,
    val targetHint: String? = null,
    val installed: Boolean = true,
    val existingLocalTarget: String? = null,
)

data class PlannedConflictItem(
    val id: String,
    val kind: PolicyItemKind,
    val scope: PolicyScope,
    val title: String,
    val subtitle: String? = null,
    val localSummary: String,
    val backupSummary: String,
    val rule: PlannedRuleItem? = null,
    val app: PlannedAppItem? = null,
    val backupAdEnabled: Boolean? = null,
)

data class PlannedMissingTargetItem(
    val id: String,
    val kind: PolicyItemKind,
    val scope: PolicyScope,
    val title: String,
    val originalTarget: String,
    val targetHint: String?,
    val allowProfileRepick: Boolean,
    val rule: PlannedRuleItem? = null,
    val app: PlannedAppItem? = null,
)

data class PlannedAdSummary(
    val backup: AdSettings,
    val enabledDiffers: Boolean,
    val newBlockDomains: List<String>,
    val newAllowDomains: List<String>,
    val duplicateDomainCount: Int,
) {
    val hasChanges: Boolean
        get() = enabledDiffers || newBlockDomains.isNotEmpty() || newAllowDomains.isNotEmpty()
}

data class PolicyImportPlan(
    val mode: PolicyImportMode,
    val backup: PolicyBackup,
    val targetProfileId: String?,
    val targetProfileName: String?,
    val readyRules: List<PlannedRuleItem>,
    val readyApps: List<PlannedAppItem>,
    val conflicts: List<PlannedConflictItem>,
    val missingTargets: List<PlannedMissingTargetItem>,
    val uninstalledApps: List<PlannedAppItem>,
    val adSummary: PlannedAdSummary?,
    val duplicateCount: Int,
    val skippedInvalidCount: Int,
    val skippedProfileBecauseNoConfig: Boolean,
    val skippedAppsBecauseUnsupported: Int,
    val appRoutingSupported: Boolean,
    val duplicateRules: List<PlannedRuleItem>,
) {
    val unsafeReplacement: Boolean get() = mode == PolicyImportMode.REPLACE && skippedInvalidCount > 0

    val hasAnythingToImport: Boolean
        get() = readyRules.isNotEmpty() ||
            readyApps.isNotEmpty() ||
            conflicts.isNotEmpty() ||
            missingTargets.isNotEmpty() ||
            uninstalledApps.isNotEmpty() ||
            (adSummary != null && (mode == PolicyImportMode.REPLACE || adSummary.hasChanges))
}

data class PolicyImportDecisions(
    val defaultConflict: ConflictResolution = ConflictResolution.KEEP_LOCAL,
    val conflictOverrides: Map<String, ConflictResolution> = emptyMap(),
    val defaultMissingTarget: MissingTargetResolution = MissingTargetResolution.Skip,
    val missingTargetOverrides: Map<String, MissingTargetResolution> = emptyMap(),
    val keepUninstalledApps: Boolean = false,
    val includeProfileSection: Boolean = true,
    val includeAdSettings: Boolean = true,
) {
    fun conflictFor(id: String): ConflictResolution = conflictOverrides[id] ?: defaultConflict
    fun missingTargetFor(id: String): MissingTargetResolution = missingTargetOverrides[id] ?: defaultMissingTarget
}

data class PolicyImportSummary(
    val appliedRules: Int,
    val appliedApps: Int,
    val appliedAdSettings: Boolean,
    val skippedDuplicates: Int,
    val skippedUnresolved: Int,
    val keptUninstalledApps: Int,
    val removedItems: Int,
) {
    val totalApplied: Int get() = appliedRules + appliedApps + removedItems + if (appliedAdSettings) 1 else 0
}

data class PolicyImportApplication(
    val nextGlobal: ProfilePolicy,
    val nextProfile: ProfilePolicy?,
    val nextAdSettings: AdSettings,
    val affectedPackages: Set<String>,
    val newlyAssignedInstalledPackages: Set<String>,
    val summary: PolicyImportSummary,
)

object PolicyTransfer {
    const val FORMAT = "wisp-policy"
    const val VERSION = 2
    const val MIN_SUPPORTED_VERSION = 1
    const val PLATFORM_ANDROID = "android"
    const val PLATFORM_WINDOWS = "windows"
    const val MAX_IMPORT_BYTES = 1024 * 1024 // 1 MB
    const val MAX_RULES_PER_TIER = 2000
    const val MAX_APPS_PER_TIER = 2000
    const val MAX_AD_DOMAINS = 10000

    private val DOMAIN_RE = Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$")
    private val PACKAGE_RE = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")

    @OptIn(ExperimentalSerializationApi::class)
    private val prettyJson = Json {
        prettyPrint = true
        prettyPrintIndent = "  "
        encodeDefaults = true
        explicitNulls = false
        ignoreUnknownKeys = true
    }

    private val compactJson = Json {
        encodeDefaults = true
        explicitNulls = false
    }

    private val parseJson = Json {
        ignoreUnknownKeys = true
        isLenient = false
        coerceInputValues = false
    }

    /**
     * Builds a clean, credential-free [PolicyBackup] snapshot from local policy tiers.
     * Global tier strictly filters to abstract targets; optional profile section includes read-only hints.
     */
    fun exportBackup(
        globalPolicy: ProfilePolicy,
        adSettings: AdSettings,
        profilePolicy: ProfilePolicy? = null,
        profileConfig: WispConfig? = null,
        appLabels: Map<String, String> = emptyMap(),
        includeProfile: Boolean = false,
        exportedAtMs: Long = 0L,
        appVersion: String? = null,
    ): PolicyBackup {
        val gRules = globalPolicy.personalRules
            .filter { PolicyTargets.isGlobalAllowed(it.target) }
            .map { r ->
                PolicyBackupRule(
                    type = canonicalRuleType(r.type),
                    value = r.value.trim(),
                    target = r.target.trim(),
                    enabled = r.enabled,
                )
            }
        val gApps = globalPolicy.appPolicies.entries
            .filter { (_, tgt) -> tgt.isNotBlank() && tgt != APP_FOLLOW && PolicyTargets.isGlobalAllowed(tgt) }
            .sortedBy { it.key }
            .map { (pkg, tgt) ->
                PolicyBackupApp(
                    packageName = pkg.trim(),
                    target = tgt.trim(),
                    appLabelHint = appLabels[pkg]?.takeIf { it.isNotBlank() && it != pkg },
                )
            }

        val profSection = if (includeProfile && profilePolicy != null &&
            (profilePolicy.personalRules.isNotEmpty() || profilePolicy.appPolicies.isNotEmpty())
        ) {
            val hints = PolicyExportHints(profileConfig)
            val pRules = profilePolicy.personalRules.map { r ->
                PolicyBackupRule(
                    type = canonicalRuleType(r.type),
                    value = r.value.trim(),
                    target = hints.target(r.target.trim()),
                    enabled = r.enabled,
                    targetHint = hints.targetName(r.target),
                )
            }
            val pApps = profilePolicy.appPolicies.entries
                .sortedBy { it.key }
                .map { (pkg, tgt) ->
                    val normTgt = tgt.trim().ifEmpty { APP_FOLLOW }
                    PolicyBackupApp(
                        packageName = pkg.trim(),
                        target = hints.target(normTgt),
                        appLabelHint = appLabels[pkg]?.takeIf { it.isNotBlank() && it != pkg },
                        targetHint = hints.targetName(normTgt),
                    )
                }
            PolicyBackupProfileSection(
                profileNameHint = hints.displayName(profileConfig?.name),
                personalRules = pRules,
                appPolicies = pApps,
            )
        } else null

        val cleanAds = AdSettings(
            enabled = adSettings.enabled,
            allowDomains = adSettings.allowDomains.map(::normalizeDomain).filter { DOMAIN_RE.matches(it) }.distinct(),
            blockDomains = adSettings.blockDomains.map(::normalizeDomain).filter { DOMAIN_RE.matches(it) }.distinct(),
        )

        return PolicyBackup(
            format = FORMAT,
            version = VERSION,
            platform = PLATFORM_ANDROID,
            exportedAtMs = exportedAtMs,
            appVersion = appVersion,
            globalRules = gRules,
            globalApps = gApps,
            profileSection = profSection,
            adSettings = cleanAds,
            portable = PolicyPortableSection(
                globalRules = gRules,
                adSettings = cleanAds,
            ),
            platformApps = PolicyPlatformAppsSection(
                androidGlobal = gApps,
                androidProfile = profSection?.appPolicies,
            ),
        )
    }

    private fun withinLimits(backup: PolicyBackup): Boolean =
        backup.globalRules.orEmpty().size <= MAX_RULES_PER_TIER &&
            backup.profileSection?.personalRules.orEmpty().size <= MAX_RULES_PER_TIER &&
            backup.globalApps.orEmpty().size <= MAX_APPS_PER_TIER &&
            backup.profileSection?.appPolicies.orEmpty().size <= MAX_APPS_PER_TIER &&
            backup.adSettings?.blockDomains.orEmpty().size <= MAX_AD_DOMAINS &&
            backup.adSettings?.allowDomains.orEmpty().size <= MAX_AD_DOMAINS

    fun encode(backup: PolicyBackup): String {
        require(withinLimits(backup)) { "策略条目过多，超出可恢复数量" }
        val pretty = prettyJson.encodeToString(PolicyBackup.serializer(), backup)
        if (pretty.toByteArray().size <= MAX_IMPORT_BYTES) return pretty
        val compact = compactJson.encodeToString(PolicyBackup.serializer(), backup)
        require(compact.toByteArray().size <= MAX_IMPORT_BYTES) { "策略备份超过 1 MB，请减少条目后重试" }
        return compact
    }

    fun parse(raw: String): PolicyParseResult {
        if (raw.length > MAX_IMPORT_BYTES || raw.toByteArray().size > MAX_IMPORT_BYTES) {
            return PolicyParseResult.Error("备份文件过大（超过 1 MB 上限）")
        }
        val text = raw.trim().removePrefix("\uFEFF").trimStart()
        if (text.isEmpty()) return PolicyParseResult.Error("备份内容为空")
        // Detect accidental Clash YAML / share URI before JSON parsing for clearer user guidance.
        if (!text.startsWith("{")) {
            val lower = text.lowercase()
            if (lower.contains("proxies:") || lower.contains("://")) {
                return PolicyParseResult.Error("这是节点或订阅配置，不是个人策略备份；导入配置请前往「配置」页")
            }
            return PolicyParseResult.Error("文件不是有效的个人策略 JSON 备份")
        }
        val obj = runCatching { parseJson.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: return PolicyParseResult.Error("JSON 格式损坏，无法解析策略备份")

        val format = (obj["format"] as? JsonPrimitive)?.content
        if (format != FORMAT) {
            // Detect Wisp IR profile export / sing-box config JSON
            if ("nodes" in obj || "outbounds" in obj || "inbounds" in obj) {
                return PolicyParseResult.Error("这是节点配置文件，不是个人策略备份；导入配置请前往「配置」页")
            }
            return PolicyParseResult.Error("不支持的备份格式，请确认选择的是 Wisp 个人策略文件")
        }
        val version = (obj["version"] as? JsonPrimitive)?.intOrNull
            ?: return PolicyParseResult.Error("备份缺少有效的版本号")
        if (version < MIN_SUPPORTED_VERSION || version > VERSION) {
            return PolicyParseResult.Error("此备份版本（v$version）不受当前应用支持，请更新 Wisp 后重试")
        }

        val rawBackup = runCatching { parseJson.decodeFromString(PolicyBackup.serializer(), text) }.getOrNull()
            ?: return PolicyParseResult.Error("策略备份字段格式不正确，无法解析")

        // Normalize v2 cross-platform sections (e.g., backups exported from future Windows client
        // carrying only `portable` + `platformApps` without legacy top-level mirrors).
        val backup = if (version >= 2) {
            val portable = rawBackup.portable
            val apps = rawBackup.platformApps
            val profile = rawBackup.profileSection
            // Only Android legacy fields refer to packages. In REPLACE, [] explicitly clears a tier.
            val android = rawBackup.platform.equals(PLATFORM_ANDROID, ignoreCase = true)
            val legacyGlobal = rawBackup.globalApps.takeIf { android }
            val legacyProfile = profile?.appPolicies?.takeIf { android }
            fun <T> conflict(a: T?, b: T?) = a != null && b != null && a != b
            if (conflict(rawBackup.globalRules, portable?.globalRules) || conflict(rawBackup.adSettings, portable?.adSettings) ||
                conflict(legacyGlobal, apps?.androidGlobal) || conflict(legacyProfile, apps?.androidProfile)
            ) return PolicyParseResult.Error("备份中的重复策略内容不一致，请检查文件后重试")
            val profileApps = apps?.androidProfile ?: legacyProfile
            rawBackup.copy(
                globalRules = portable?.globalRules ?: rawBackup.globalRules,
                globalApps = apps?.androidGlobal ?: legacyGlobal,
                adSettings = portable?.adSettings ?: rawBackup.adSettings,
                profileSection = profile?.copy(appPolicies = profileApps)
                    ?: profileApps?.let { PolicyBackupProfileSection(appPolicies = it) },
            )
        } else rawBackup

        if (backup.globalRules == null && backup.globalApps == null && backup.profileSection?.personalRules == null &&
            backup.profileSection?.appPolicies == null && backup.adSettings == null
        ) return PolicyParseResult.Error("备份缺少个人策略内容")
        val adObj = (obj["adSettings"] as? JsonObject)
            ?: ((obj["portable"] as? JsonObject)?.get("adSettings") as? JsonObject)
        val adKeys = adObj?.keys.orEmpty()
        if (backup.adSettings != null && !adKeys.containsAll(listOf("enabled", "allowDomains", "blockDomains"))) {
            return PolicyParseResult.Error("广告拦截设置不完整")
        }
        if (!withinLimits(backup)) {
            return PolicyParseResult.Error("备份包含的规则或域名数量超出安全上限")
        }

        return PolicyParseResult.Ok(backup)
    }

    /**
     * Produces a deterministic, non-destructive restoration preview plan.
     * Exact duplicates are auto-skipped; conflicts, missing targets, and uninstalled apps are
     * isolated cleanly without guessing node names or silently mutating user intent.
     */
    fun planImport(
        backup: PolicyBackup,
        currentGlobal: ProfilePolicy,
        currentProfile: ProfilePolicy?,
        currentAdSettings: AdSettings,
        targetConfig: WispConfig?,
        installedPackages: Set<String>,
        appRoutingSupported: Boolean,
        mode: PolicyImportMode,
        localAppLabels: Map<String, String> = emptyMap(),
        excludedPackage: String? = null,
    ): PolicyImportPlan {
        val readyRules = mutableListOf<PlannedRuleItem>()
        val duplicateRules = mutableListOf<PlannedRuleItem>()
        val readyApps = mutableListOf<PlannedAppItem>()
        val conflicts = mutableListOf<PlannedConflictItem>()
        val missingTargets = mutableListOf<PlannedMissingTargetItem>()
        val uninstalledApps = mutableListOf<PlannedAppItem>()
        var duplicateCount = 0
        var invalidCount = 0
        var skippedUnsupportedApps = 0

        fun planRules(scope: PolicyScope, incoming: List<PolicyBackupRule>, localRules: List<PersonalRule>) {
            val localByKey = localRules.groupBy { ruleCanonicalKey(it.type, it.value) }
            val matched = HashSet<String>()
            val seenBackupKeys = HashSet<Triple<Pair<String, String>, String, Boolean>>()
            // Reserve exact matches before assigning conflicts: a paused variant must not
            // consume the active local rule that matches a later entry in the same file.
            val normalizedKeys = incoming.map { normalizeRule(it.type, it.value) }
            val identities = incoming.indices.mapNotNullTo(HashSet()) { i ->
                normalizedKeys[i]?.let { Triple(it, incoming[i].target.trim(), incoming[i].enabled) }
            }
            incoming.forEachIndexed { idx, raw ->
                val normalized = normalizedKeys[idx]
                if (normalized == null || !PolicyTargets.isValid(raw.target.trim())) {
                    invalidCount++
                    return@forEachIndexed
                }
                val (normType, normVal) = normalized
                val target = raw.target.trim()
                val key = normalized
                if (!seenBackupKeys.add(Triple(key, target, raw.enabled))) {
                    duplicateCount++
                    return@forEachIndexed
                }
                val candidates = localByKey[key].orEmpty()
                val existing = candidates.firstOrNull { it.target == target && it.enabled == raw.enabled && it.id !in matched }
                    ?: candidates.firstOrNull { it.id !in matched && Triple(key, it.target, it.enabled) !in identities }
                if (existing != null) matched += existing.id
                val itemId = "rule-${scope.name.lowercase()}-$idx"
                val planned = PlannedRuleItem(
                    id = itemId,
                    scope = scope,
                    type = normType,
                    value = normVal,
                    target = target,
                    enabled = raw.enabled,
                    targetHint = raw.targetHint,
                    originalIndex = idx,
                    localId = existing?.id,
                )

                val targetValid = isTargetAvailable(scope, target, targetConfig, allowFollow = false)
                if (!targetValid) {
                    missingTargets += PlannedMissingTargetItem(
                        id = itemId,
                        kind = PolicyItemKind.PERSONAL_RULE,
                        scope = scope,
                        title = normVal,
                        originalTarget = target,
                        targetHint = raw.targetHint,
                        allowProfileRepick = scope == PolicyScope.PROFILE && targetConfig != null,
                        rule = planned,
                    )
                }

                if (mode == PolicyImportMode.MERGE && existing != null) {
                    if (existing.target == target && existing.enabled == raw.enabled) {
                        if (targetValid) {
                            duplicateRules += planned
                            duplicateCount++
                        }
                    } else {
                        conflicts += PlannedConflictItem(
                            id = itemId,
                            kind = PolicyItemKind.PERSONAL_RULE,
                            scope = scope,
                            title = normVal,
                            subtitle = ruleTypeLabel(normType),
                            localSummary = formatRuleState(targetConfig, existing.target, existing.enabled),
                            backupSummary = formatRuleState(targetConfig, target, raw.enabled),
                            rule = planned,
                        )
                    }
                    return@forEachIndexed
                }
                if (targetValid) readyRules += planned
            }
        }

        fun planApps(scope: PolicyScope, incoming: List<PolicyBackupApp>, localApps: Map<String, String>) {
            if (!appRoutingSupported) {
                skippedUnsupportedApps += incoming.size
                return
            }
            val seenPkgs = HashSet<String>()
            incoming.forEachIndexed { idx, raw ->
                val pkg = raw.packageName.trim()
                val target = raw.target.trim().ifEmpty { APP_FOLLOW }
                val validTargetSyntax = (scope == PolicyScope.PROFILE && target == APP_FOLLOW) || PolicyTargets.isValid(target)
                if (pkg == excludedPackage || !isValidPackageName(pkg) || !validTargetSyntax) {
                    invalidCount++
                    return@forEachIndexed
                }
                if (!seenPkgs.add(pkg)) {
                    duplicateCount++
                    return@forEachIndexed
                }
                val installed = pkg in installedPackages
                val itemId = "app-${scope.name.lowercase()}-$idx-$pkg"
                val displayName = localAppLabels[pkg]?.takeIf { it.isNotBlank() }
                    ?: raw.appLabelHint?.takeIf { it.isNotBlank() }
                    ?: pkg
                val planned = PlannedAppItem(
                    id = itemId,
                    scope = scope,
                    packageName = pkg,
                    target = target,
                    appLabelHint = displayName,
                    targetHint = raw.targetHint,
                    installed = installed,
                    existingLocalTarget = localApps[pkg],
                )

                val targetValid = isTargetAvailable(scope, target, targetConfig, allowFollow = scope == PolicyScope.PROFILE)
                if (!targetValid) {
                    missingTargets += PlannedMissingTargetItem(
                        id = itemId,
                        kind = PolicyItemKind.APP_POLICY,
                        scope = scope,
                        title = displayName,
                        originalTarget = target,
                        targetHint = raw.targetHint,
                        allowProfileRepick = scope == PolicyScope.PROFILE && targetConfig != null,
                        app = planned,
                    )
                }

                val existing = localApps[pkg]
                if (mode == PolicyImportMode.MERGE && existing == target && targetValid) {
                    duplicateCount++
                    return@forEachIndexed
                }
                if (!installed) uninstalledApps += planned
                if (mode == PolicyImportMode.MERGE && existing != null && existing != target) {
                    conflicts += PlannedConflictItem(
                        id = itemId,
                        kind = PolicyItemKind.APP_POLICY,
                        scope = scope,
                        title = displayName,
                        subtitle = if (displayName != pkg) pkg else null,
                        localSummary = formatTargetLabel(targetConfig, existing),
                        backupSummary = formatTargetLabel(targetConfig, target),
                        app = planned,
                    )
                    return@forEachIndexed
                }
                if (!targetValid || !installed) return@forEachIndexed
                readyApps += planned
            }
        }

        // Global tier
        planRules(PolicyScope.GLOBAL, backup.globalRules.orEmpty(), currentGlobal.personalRules)
        planApps(PolicyScope.GLOBAL, backup.globalApps.orEmpty(), currentGlobal.appPolicies)

        // Optional profile tier
        val profSec = backup.profileSection
        val skippedNoConfig = profSec != null && targetConfig == null
        if (profSec != null && targetConfig != null) {
            val localProf = currentProfile ?: ProfilePolicy()
            planRules(PolicyScope.PROFILE, profSec.personalRules.orEmpty(), localProf.personalRules)
            planApps(PolicyScope.PROFILE, profSec.appPolicies.orEmpty(), localProf.appPolicies)
        }

        // Ad settings
        var adSummary: PlannedAdSummary? = null
        val bAds = backup.adSettings
        if (bAds != null) {
            val normBlock = bAds.blockDomains.map(::normalizeDomain).filter { DOMAIN_RE.matches(it) }.distinct()
            val normAllow = bAds.allowDomains.map(::normalizeDomain).filter { DOMAIN_RE.matches(it) }.distinct()
            invalidCount += (bAds.blockDomains.size - bAds.blockDomains.count { DOMAIN_RE.matches(normalizeDomain(it)) }) +
                (bAds.allowDomains.size - bAds.allowDomains.count { DOMAIN_RE.matches(normalizeDomain(it)) })
            val cleanBackupAds = AdSettings(enabled = bAds.enabled, allowDomains = normAllow, blockDomains = normBlock)
            val localBlockSet = currentAdSettings.blockDomains.map(::normalizeDomain).toSet()
            val localAllowSet = currentAdSettings.allowDomains.map(::normalizeDomain).toSet()
            val newBlocks = normBlock.filterNot { it in localBlockSet }
            val newAllows = normAllow.filterNot { it in localAllowSet }
            val dupDomains = (normBlock.size - newBlocks.size) + (normAllow.size - newAllows.size)
            val enabledDiffers = cleanBackupAds.enabled != currentAdSettings.enabled
            if (mode == PolicyImportMode.MERGE) {
                duplicateCount += dupDomains
                if (enabledDiffers) {
                    conflicts += PlannedConflictItem(
                        id = "ad-enabled",
                        kind = PolicyItemKind.AD_ENABLED,
                        scope = PolicyScope.GLOBAL,
                        title = "广告拦截开关",
                        localSummary = if (currentAdSettings.enabled) "开启" else "关闭",
                        backupSummary = if (cleanBackupAds.enabled) "开启" else "关闭",
                        backupAdEnabled = cleanBackupAds.enabled,
                    )
                }
            }
            adSummary = PlannedAdSummary(
                backup = cleanBackupAds,
                enabledDiffers = enabledDiffers,
                newBlockDomains = newBlocks,
                newAllowDomains = newAllows,
                duplicateDomainCount = dupDomains,
            )
        }

        return PolicyImportPlan(
            mode = mode,
            backup = backup,
            targetProfileId = targetConfig?.id,
            targetProfileName = targetConfig?.name,
            readyRules = readyRules,
            readyApps = readyApps,
            conflicts = conflicts,
            missingTargets = missingTargets,
            uninstalledApps = uninstalledApps,
            adSummary = adSummary,
            duplicateCount = duplicateCount,
            skippedInvalidCount = invalidCount,
            skippedProfileBecauseNoConfig = skippedNoConfig,
            skippedAppsBecauseUnsupported = skippedUnsupportedApps,
            appRoutingSupported = appRoutingSupported,
            duplicateRules = duplicateRules,
        )
    }

    /**
     * Applies user [decisions] to a [PolicyImportPlan], returning exact candidate policy tiers
     * ready for a single atomic commit.
     */
    fun applyPlan(
        plan: PolicyImportPlan,
        currentGlobal: ProfilePolicy,
        currentProfile: ProfilePolicy?,
        currentAdSettings: AdSettings,
        decisions: PolicyImportDecisions,
        idFactory: () -> String,
    ): PolicyImportApplication {
        val includeProfile = decisions.includeProfileSection && plan.targetProfileId != null && plan.backup.profileSection != null
        val includeAds = decisions.includeAdSettings && plan.adSummary != null

        val baseProfile = currentProfile ?: ProfilePolicy()
        val replacing = plan.mode == PolicyImportMode.REPLACE
        val nextGlobalApps = LinkedHashMap(currentGlobal.appPolicies)
        val nextProfileApps = LinkedHashMap(baseProfile.appPolicies)
        if (replacing && plan.appRoutingSupported) {
            if (plan.backup.globalApps != null) nextGlobalApps.clear()
            if (includeProfile && plan.backup.profileSection?.appPolicies != null) nextProfileApps.clear()
        }

        var appliedApps = 0
        var skippedUnresolved = 0
        var keptUninstalled = 0
        val affectedPackages = LinkedHashSet<String>()
        val newlyAssignedInstalled = LinkedHashSet<String>()
        val pendingRules = mutableListOf<PlannedRuleItem>()
        val unresolved = plan.missingTargets.associateBy { it.id }
        val conflicts = plan.conflicts.associateBy { it.id }
        fun selected(scope: PolicyScope) = scope == PolicyScope.GLOBAL || includeProfile
        fun putApp(app: PlannedAppItem, target: String = app.target) {
            val map = if (app.scope == PolicyScope.GLOBAL) nextGlobalApps else nextProfileApps
            if (map.put(app.packageName, target) == target) return
            affectedPackages += app.packageName
            if (app.installed) newlyAssignedInstalled += app.packageName else keptUninstalled++
            appliedApps++
        }

        pendingRules += plan.readyRules.filter { selected(it.scope) }
        for (app in plan.readyApps) if (selected(app.scope)) putApp(app)
        var adEnabledFromConflict: Boolean? = null
        for (conflict in plan.conflicts) {
            if (!selected(conflict.scope) || conflict.id in unresolved) continue
            if (conflict.kind == PolicyItemKind.AD_ENABLED && !includeAds) continue
            if (decisions.conflictFor(conflict.id) != ConflictResolution.USE_BACKUP ||
                (conflict.app?.installed == false && !decisions.keepUninstalledApps)
            ) {
                skippedUnresolved++
                continue
            }
            conflict.rule?.let { pendingRules += it }
            conflict.app?.let { putApp(it) }
            conflict.backupAdEnabled?.let { adEnabledFromConflict = it }
        }

        // Missing target, local conflict and app availability are independent decisions.
        for (missing in plan.missingTargets) {
            if (!selected(missing.scope)) continue
            val target = when (val choice = decisions.missingTargetFor(missing.id)) {
                MissingTargetResolution.Skip -> null
                MissingTargetResolution.UseDefaultProxy -> PolicyTargets.PROXY
                is MissingTargetResolution.Repick -> choice.target.trim().takeIf {
                    PolicyTargets.isValid(it) && (missing.scope == PolicyScope.PROFILE || PolicyTargets.isGlobalAllowed(it))
                }
            }
            if (target == null || (missing.app?.installed == false && !decisions.keepUninstalledApps) ||
                (missing.id in conflicts && decisions.conflictFor(missing.id) == ConflictResolution.KEEP_LOCAL)
            ) {
                skippedUnresolved++
                continue
            }
            missing.rule?.let { pendingRules += it.copy(target = target) }
            missing.app?.let { putApp(it, target) }
        }
        for (app in plan.uninstalledApps) {
            if (!selected(app.scope) || app.id in unresolved || app.id in conflicts) continue
            if (decisions.keepUninstalledApps) putApp(app) else skippedUnresolved++
        }

        val nextGlobalRules = restoreRules(PolicyScope.GLOBAL, currentGlobal.personalRules, pendingRules,
            plan.duplicateRules, replacing && plan.backup.globalRules != null, idFactory)
        val nextProfileRules = if (includeProfile) restoreRules(PolicyScope.PROFILE, baseProfile.personalRules,
            pendingRules, plan.duplicateRules, replacing && plan.backup.profileSection?.personalRules != null, idFactory)
        else baseProfile.personalRules
        fun removed(old: ProfilePolicy, rules: List<PersonalRule>, apps: Map<String, String>): Int {
            val removedApps = old.appPolicies.keys - apps.keys
            affectedPackages += removedApps
            val remaining = rules.mapTo(HashSet()) { it.id }
            return removedApps.size + old.personalRules.count { it.id !in remaining }
        }
        val removedCount = removed(currentGlobal, nextGlobalRules, nextGlobalApps) +
            if (includeProfile) removed(baseProfile, nextProfileRules, nextProfileApps) else 0

        // Ad settings
        var appliedAd = false
        val adSum = plan.adSummary
        val nextAd = if (decisions.includeAdSettings && adSum != null) {
            val bAds = adSum.backup
            if (plan.mode == PolicyImportMode.REPLACE) {
                appliedAd = bAds != currentAdSettings
                bAds
            } else {
                val mergedBlock = (currentAdSettings.blockDomains.map(::normalizeDomain) + bAds.blockDomains)
                    .filter { it.isNotEmpty() }.distinct()
                val mergedAllow = (currentAdSettings.allowDomains.map(::normalizeDomain) + bAds.allowDomains)
                    .filter { it.isNotEmpty() }.distinct()
                val mergedEnabled = adEnabledFromConflict ?: currentAdSettings.enabled
                val candidate = AdSettings(enabled = mergedEnabled, allowDomains = mergedAllow, blockDomains = mergedBlock)
                appliedAd = candidate != currentAdSettings
                candidate
            }
        } else currentAdSettings

        return PolicyImportApplication(
            nextGlobal = ProfilePolicy(personalRules = nextGlobalRules, appPolicies = nextGlobalApps),
            nextProfile = if (includeProfile) {
                // Node attachments belong to this device, not the imported rules/apps.
                baseProfile.copy(personalRules = nextProfileRules, appPolicies = nextProfileApps)
            } else null,
            nextAdSettings = nextAd,
            affectedPackages = affectedPackages,
            newlyAssignedInstalledPackages = newlyAssignedInstalled,
            summary = PolicyImportSummary(
                appliedRules = pendingRules.size,
                removedItems = removedCount,
                appliedApps = appliedApps,
                appliedAdSettings = appliedAd,
                skippedDuplicates = plan.duplicateCount,
                skippedUnresolved = skippedUnresolved,
                keptUninstalledApps = keptUninstalled,
            ),
        )
    }

    internal fun canonicalRuleType(type: String): String =
        if (type == RuleTypes.IP_CIDR6) RuleTypes.IP_CIDR else type.trim()

    internal fun normalizeRule(type: String, rawValue: String): Pair<String, String>? {
        val t = canonicalRuleType(type)
        val v = rawValue.trim()
        if (v.isEmpty()) return null
        return when (t) {
            RuleTypes.DOMAIN, RuleTypes.DOMAIN_SUFFIX -> {
                val lower = v.lowercase().removePrefix("*.").trimEnd('.')
                if (DOMAIN_RE.matches(lower)) t to lower else null
            }
            RuleTypes.DOMAIN_KEYWORD -> {
                val lower = v.lowercase()
                if (lower.none { it.isWhitespace() }) t to lower else null
            }
            RuleTypes.IP_CIDR -> {
                val parsed = if (v.contains('/')) {
                    IpPrefix.parse(v)
                } else {
                    val addr = parseIpAddress(v) ?: return null
                    IpPrefix.parse("$v/${if (addr.size == 4) 32 else 128}")
                }
                parsed?.let { t to it.text }
            }
            else -> null
        }
    }

    private fun ruleCanonicalKey(type: String, rawValue: String): Pair<String, String>? =
        normalizeRule(type, rawValue)

    internal fun isValidPackageName(pkg: String): Boolean =
        pkg.length in 3..255 && PACKAGE_RE.matches(pkg)

    private fun isTargetAvailable(
        scope: PolicyScope,
        target: String,
        config: WispConfig?,
        allowFollow: Boolean,
    ): Boolean {
        if (allowFollow && target == APP_FOLLOW) return true
        if (PolicyTargets.isGlobalAllowed(target)) return true
        if (scope == PolicyScope.GLOBAL) return false
        if (config == null) return false
        return when {
            target.startsWith("NODE:") -> config.nodes.any { it.id == target.removePrefix("NODE:") }
            target.startsWith("GROUP:") -> config.groups.any { it.id == target.removePrefix("GROUP:") }
            else -> false
        }
    }

    private fun ruleTypeLabel(type: String): String = when (canonicalRuleType(type)) {
        RuleTypes.DOMAIN -> "域名"
        RuleTypes.DOMAIN_SUFFIX -> "域名及子域名"
        RuleTypes.DOMAIN_KEYWORD -> "关键词"
        RuleTypes.IP_CIDR -> "IP / 网段"
        else -> type
    }

    private fun formatTargetLabel(config: WispConfig?, raw: String): String = when {
        raw == APP_FOLLOW || raw.isBlank() -> "跟随规则"
        raw == Targets.DIRECT -> "直连"
        raw == Targets.REJECT -> "拒绝"
        raw == PolicyTargets.PROXY -> "默认代理"
        raw.startsWith("NODE:") -> config?.nodes?.firstOrNull { it.id == raw.removePrefix("NODE:") }?.name ?: "已失效节点"
        raw.startsWith("GROUP:") -> config?.groups?.firstOrNull { it.id == raw.removePrefix("GROUP:") }?.name ?: "已失效策略组"
        else -> raw
    }

    private fun formatRuleState(config: WispConfig?, target: String, enabled: Boolean): String {
        val label = formatTargetLabel(config, target)
        return if (enabled) label else "$label（已停用）"
    }
}
