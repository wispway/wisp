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
import kotlinx.serialization.json.jsonPrimitive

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
    val personalRules: List<PolicyBackupRule> = emptyList(),
    val appPolicies: List<PolicyBackupApp> = emptyList(),
)

@Serializable
data class PolicyBackup(
    val format: String = PolicyTransfer.FORMAT,
    val version: Int = PolicyTransfer.VERSION,
    val exportedAtMs: Long = 0L,
    val appVersion: String? = null,
    val globalRules: List<PolicyBackupRule> = emptyList(),
    val globalApps: List<PolicyBackupApp> = emptyList(),
    val profileSection: PolicyBackupProfileSection? = null,
    val adSettings: AdSettings? = null,
) {
    val totalItemCount: Int
        get() = globalRules.size + globalApps.size +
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
) {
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
) {
    val totalApplied: Int get() = appliedRules + appliedApps + if (appliedAdSettings) 1 else 0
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
    const val VERSION = 1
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
            val pRules = profilePolicy.personalRules.map { r ->
                PolicyBackupRule(
                    type = canonicalRuleType(r.type),
                    value = r.value.trim(),
                    target = r.target.trim(),
                    enabled = r.enabled,
                    targetHint = targetHintFor(profileConfig, r.target),
                )
            }
            val pApps = profilePolicy.appPolicies.entries
                .sortedBy { it.key }
                .map { (pkg, tgt) ->
                    val normTgt = tgt.trim().ifEmpty { APP_FOLLOW }
                    PolicyBackupApp(
                        packageName = pkg.trim(),
                        target = normTgt,
                        appLabelHint = appLabels[pkg]?.takeIf { it.isNotBlank() && it != pkg },
                        targetHint = targetHintFor(profileConfig, normTgt),
                    )
                }
            PolicyBackupProfileSection(
                profileNameHint = profileConfig?.name?.takeIf { it.isNotBlank() },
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
            exportedAtMs = exportedAtMs,
            appVersion = appVersion,
            globalRules = gRules,
            globalApps = gApps,
            profileSection = profSection,
            adSettings = cleanAds,
        )
    }

    fun encode(backup: PolicyBackup): String = prettyJson.encodeToString(PolicyBackup.serializer(), backup)

    fun parse(raw: String): PolicyParseResult {
        val text = raw.trim()
        if (text.isEmpty()) return PolicyParseResult.Error("备份内容为空")
        if (text.toByteArray(Charsets.UTF_8).size > MAX_IMPORT_BYTES) {
            return PolicyParseResult.Error("备份文件过大（超过 1 MB 上限）")
        }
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
        if (version < 1 || version > VERSION) {
            return PolicyParseResult.Error("此备份版本（v$version）不受当前应用支持，请更新 Wisp 后重试")
        }

        val backup = runCatching { parseJson.decodeFromString(PolicyBackup.serializer(), text) }.getOrNull()
            ?: return PolicyParseResult.Error("策略备份字段格式不正确，无法解析")

        if (backup.globalRules.size > MAX_RULES_PER_TIER ||
            (backup.profileSection?.personalRules?.size ?: 0) > MAX_RULES_PER_TIER ||
            backup.globalApps.size > MAX_APPS_PER_TIER ||
            (backup.profileSection?.appPolicies?.size ?: 0) > MAX_APPS_PER_TIER ||
            (backup.adSettings?.blockDomains?.size ?: 0) > MAX_AD_DOMAINS ||
            (backup.adSettings?.allowDomains?.size ?: 0) > MAX_AD_DOMAINS
        ) {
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
    ): PolicyImportPlan {
        val readyRules = mutableListOf<PlannedRuleItem>()
        val readyApps = mutableListOf<PlannedAppItem>()
        val conflicts = mutableListOf<PlannedConflictItem>()
        val missingTargets = mutableListOf<PlannedMissingTargetItem>()
        val uninstalledApps = mutableListOf<PlannedAppItem>()
        var duplicateCount = 0
        var invalidCount = 0
        var skippedUnsupportedApps = 0

        fun planRules(scope: PolicyScope, incoming: List<PolicyBackupRule>, localRules: List<PersonalRule>) {
            val localByKey = LinkedHashMap<Pair<String, String>, PersonalRule>()
            for (r in localRules) {
                val key = ruleCanonicalKey(r.type, r.value) ?: continue
                localByKey.putIfAbsent(key, r)
            }
            val seenBackupKeys = HashSet<Pair<String, String>>()
            incoming.forEachIndexed { idx, raw ->
                val normalized = normalizeRule(raw.type, raw.value)
                if (normalized == null || !PolicyTargets.isValid(raw.target.trim())) {
                    invalidCount++
                    return@forEachIndexed
                }
                val (normType, normVal) = normalized
                val target = raw.target.trim()
                val key = canonicalRuleType(normType) to normVal
                if (!seenBackupKeys.add(key)) {
                    duplicateCount++
                    return@forEachIndexed
                }
                val itemId = "rule-${scope.name.lowercase()}-$idx-$normVal"
                val planned = PlannedRuleItem(
                    id = itemId,
                    scope = scope,
                    type = normType,
                    value = normVal,
                    target = target,
                    enabled = raw.enabled,
                    targetHint = raw.targetHint,
                    originalIndex = idx,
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
                    return@forEachIndexed
                }

                if (mode == PolicyImportMode.MERGE) {
                    val existing = localByKey[key]
                    if (existing != null) {
                        if (existing.target == target && existing.enabled == raw.enabled) {
                            duplicateCount++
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
                }
                readyRules += planned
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
                if (!isValidPackageName(pkg) || !validTargetSyntax) {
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
                    return@forEachIndexed
                }

                if (!installed) {
                    if (mode == PolicyImportMode.MERGE && localApps[pkg] == target) {
                        duplicateCount++
                    } else {
                        uninstalledApps += planned
                    }
                    return@forEachIndexed
                }

                if (mode == PolicyImportMode.MERGE) {
                    val existing = localApps[pkg]
                    if (existing != null) {
                        if (existing == target) {
                            duplicateCount++
                        } else {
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
                        }
                        return@forEachIndexed
                    }
                }
                readyApps += planned
            }
        }

        // Global tier
        planRules(PolicyScope.GLOBAL, backup.globalRules, currentGlobal.personalRules)
        planApps(PolicyScope.GLOBAL, backup.globalApps, currentGlobal.appPolicies)

        // Optional profile tier
        val profSec = backup.profileSection
        val skippedNoConfig = profSec != null && targetConfig == null
        if (profSec != null && targetConfig != null) {
            val localProf = currentProfile ?: ProfilePolicy()
            planRules(PolicyScope.PROFILE, profSec.personalRules, localProf.personalRules)
            planApps(PolicyScope.PROFILE, profSec.appPolicies, localProf.appPolicies)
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

        val nextGlobalRules = if (plan.mode == PolicyImportMode.REPLACE) mutableListOf() else currentGlobal.personalRules.toMutableList()
        val nextGlobalApps = if (plan.mode == PolicyImportMode.REPLACE) LinkedHashMap() else LinkedHashMap(currentGlobal.appPolicies)

        val baseProfile = currentProfile ?: ProfilePolicy()
        val nextProfileRules = if (includeProfile) {
            if (plan.mode == PolicyImportMode.REPLACE) mutableListOf() else baseProfile.personalRules.toMutableList()
        } else null
        val nextProfileApps = if (includeProfile) {
            if (plan.mode == PolicyImportMode.REPLACE) LinkedHashMap() else LinkedHashMap(baseProfile.appPolicies)
        } else null

        var appliedRules = 0
        var appliedApps = 0
        var skippedUnresolved = 0
        var keptUninstalled = 0
        val affectedPackages = LinkedHashSet<String>()
        val newlyAssignedInstalled = LinkedHashSet<String>()

        fun targetListFor(scope: PolicyScope): MutableList<PersonalRule>? =
            if (scope == PolicyScope.GLOBAL) nextGlobalRules else nextProfileRules

        fun targetAppsFor(scope: PolicyScope): MutableMap<String, String>? =
            if (scope == PolicyScope.GLOBAL) nextGlobalApps else nextProfileApps

        fun upsertRule(scope: PolicyScope, type: String, value: String, target: String, enabled: Boolean) {
            val list = targetListFor(scope) ?: return
            val key = canonicalRuleType(type) to value
            val idx = list.indexOfFirst { ruleCanonicalKey(it.type, it.value) == key }
            if (idx >= 0) {
                list[idx] = list[idx].copy(type = type, value = value, target = target, enabled = enabled)
            } else {
                list += PersonalRule(id = idFactory(), type = type, value = value, target = target, enabled = enabled)
            }
            appliedRules++
        }

        fun putApp(scope: PolicyScope, pkg: String, target: String, installed: Boolean) {
            val map = targetAppsFor(scope) ?: return
            map[pkg] = target
            affectedPackages += pkg
            if (installed && target != APP_FOLLOW) newlyAssignedInstalled += pkg
            appliedApps++
        }

        // Collect all rule mutations ordered by originalIndex so backup priority order is preserved
        // even when earlier rules went through conflict resolution or missing-target repicking.
        data class ResolvedRule(
            val scope: PolicyScope,
            val originalIndex: Int,
            val type: String,
            val value: String,
            val target: String,
            val enabled: Boolean,
        )
        val pendingRules = mutableListOf<ResolvedRule>()

        // 1. Ready rules
        for (r in plan.readyRules) {
            if (r.scope == PolicyScope.PROFILE && !includeProfile) continue
            pendingRules += ResolvedRule(r.scope, r.originalIndex, r.type, r.value, r.target, r.enabled)
        }

        // 2. Ready installed apps
        for (a in plan.readyApps) {
            if (a.scope == PolicyScope.PROFILE && !includeProfile) continue
            putApp(a.scope, a.packageName, a.target, installed = true)
        }

        // 3. Conflicts
        var adEnabledFromConflict: Boolean? = null
        for (conflict in plan.conflicts) {
            if (conflict.scope == PolicyScope.PROFILE && !includeProfile) continue
            if (conflict.kind == PolicyItemKind.AD_ENABLED && !includeAds) continue
            val choice = decisions.conflictFor(conflict.id)
            if (choice == ConflictResolution.USE_BACKUP) {
                when (conflict.kind) {
                    PolicyItemKind.PERSONAL_RULE -> conflict.rule?.let {
                        pendingRules += ResolvedRule(it.scope, it.originalIndex, it.type, it.value, it.target, it.enabled)
                    }
                    PolicyItemKind.APP_POLICY -> conflict.app?.let {
                        putApp(it.scope, it.packageName, it.target, installed = it.installed)
                    }
                    PolicyItemKind.AD_ENABLED -> adEnabledFromConflict = conflict.backupAdEnabled
                }
            } else {
                skippedUnresolved++
            }
        }

        // 4. Missing targets
        for (missing in plan.missingTargets) {
            if (missing.scope == PolicyScope.PROFILE && !includeProfile) continue
            // If an app is uninstalled and user opted to skip uninstalled apps, never install it via missing-target fallback.
            if (missing.app != null && !missing.app.installed && !decisions.keepUninstalledApps) {
                skippedUnresolved++
                continue
            }
            val resolvedTarget: String? = when (val res = decisions.missingTargetFor(missing.id)) {
                MissingTargetResolution.Skip -> null
                MissingTargetResolution.UseDefaultProxy -> PolicyTargets.PROXY
                is MissingTargetResolution.Repick -> {
                    val t = res.target.trim()
                    if (missing.scope == PolicyScope.GLOBAL && !PolicyTargets.isGlobalAllowed(t)) PolicyTargets.PROXY
                    else t.takeIf { PolicyTargets.isValid(it) }
                }
            }
            if (resolvedTarget == null) {
                skippedUnresolved++
                continue
            }
            when (missing.kind) {
                PolicyItemKind.PERSONAL_RULE -> missing.rule?.let {
                    pendingRules += ResolvedRule(it.scope, it.originalIndex, it.type, it.value, resolvedTarget, it.enabled)
                }
                PolicyItemKind.APP_POLICY -> missing.app?.let {
                    if (plan.mode == PolicyImportMode.MERGE && it.existingLocalTarget != null &&
                        it.existingLocalTarget != resolvedTarget && decisions.defaultConflict == ConflictResolution.KEEP_LOCAL
                    ) {
                        skippedUnresolved++
                    } else {
                        putApp(it.scope, it.packageName, resolvedTarget, installed = it.installed)
                        if (!it.installed) keptUninstalled++
                    }
                }
                PolicyItemKind.AD_ENABLED -> Unit
            }
        }

        // Apply all resolved rules in deterministic backup priority order per scope.
        pendingRules.sortedBy { it.originalIndex }.forEach { r ->
            upsertRule(r.scope, r.type, r.value, r.target, r.enabled)
        }

        // 5. Uninstalled apps (explicit opt-in; in MERGE mode respects KEEP_LOCAL if package already exists locally)
        for (app in plan.uninstalledApps) {
            if (app.scope == PolicyScope.PROFILE && !includeProfile) continue
            if (!decisions.keepUninstalledApps) {
                skippedUnresolved++
                continue
            }
            if (plan.mode == PolicyImportMode.MERGE && app.existingLocalTarget != null &&
                app.existingLocalTarget != app.target && decisions.defaultConflict == ConflictResolution.KEEP_LOCAL
            ) {
                skippedUnresolved++
                continue
            }
            putApp(app.scope, app.packageName, app.target, installed = false)
            keptUninstalled++
        }

        // Track packages removed by REPLACE mode so connection generations still advance accurately.
        if (plan.mode == PolicyImportMode.REPLACE) {
            affectedPackages += currentGlobal.appPolicies.keys
            if (includeProfile) affectedPackages += baseProfile.appPolicies.keys
        }

        // 6. Ad settings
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
            nextProfile = if (includeProfile && nextProfileRules != null && nextProfileApps != null) {
                ProfilePolicy(personalRules = nextProfileRules, appPolicies = nextProfileApps)
            } else null,
            nextAdSettings = nextAd,
            affectedPackages = affectedPackages,
            newlyAssignedInstalledPackages = newlyAssignedInstalled,
            summary = PolicyImportSummary(
                appliedRules = appliedRules,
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

    private fun targetHintFor(config: WispConfig?, target: String): String? {
        if (config == null) return null
        return when {
            target.startsWith("NODE:") -> config.nodes.firstOrNull { it.id == target.removePrefix("NODE:") }?.name
            target.startsWith("GROUP:") -> config.groups.firstOrNull { it.id == target.removePrefix("GROUP:") }?.name
            else -> null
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
