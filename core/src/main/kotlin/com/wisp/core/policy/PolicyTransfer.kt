package com.wisp.core.policy

import com.wisp.core.model.Group
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.util.Hashing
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
    /** Optional display title for COMPOSITE rules (v3). */
    val name: String? = null,
    /** Logical condition tree when type == COMPOSITE (v3). */
    val composite: RuleConditionGroup? = null,
)

/** Credential-free backup of an autonomous cross-subscription custom strategy group (v3). */
@Serializable
data class PolicyBackupCustomGroup(
    val id: String,
    val name: String,
    val icon: String = CustomGroupIcon.GLOBE,
    val strategy: String = CustomGroupStrategy.SMART,
    val smartPreference: String = SmartPreference.BALANCED,
    val order: Int = 0,
    val dynamicEnabled: Boolean = true,
    val filter: CustomNodeFilter = CustomNodeFilter(),
    val nestedGroupIds: List<String> = emptyList(),
    val chainIds: List<String> = emptyList(),
    val probeServiceId: String? = null,
    val enabled: Boolean = true,
    val manualNodeHashes: List<String> = emptyList(),
    val selectedNodeHash: String? = null,
    val selectedMemberTag: String? = null,
    /** null = all sources; an unmatched restriction must never turn into all sources. */
    val sourceHashes: List<String>? = null,
)

/** Credential-free backup of a global service-level routing policy (v3). */
@Serializable
data class PolicyBackupServicePolicy(
    val serviceId: String,
    val target: String,
    val customAddDomains: List<String> = emptyList(),
    val disabledDefaultDomains: List<String> = emptyList(),
    val includeApps: Boolean = true,
    val pinnedOnHome: Boolean = false,
    val targetHint: String? = null,
)

/** Zero-credential hop descriptor inside a v3 proxy chain backup (NEVER stores host/port/password). */
@Serializable
data class PolicyBackupChainHop(
    val kind: String,
    val groupId: String? = null,
    /** SHA-256 fingerprint of node parameters; matched ONLY on exact unique local hit, never by name. */
    val nodeParamHash: String? = null,
    val labelHint: String? = null,
    val profileSourceHash: String? = null,
    val profileGroupHash: String? = null,
)

@Serializable
data class PolicyBackupChain(
    val id: String,
    val name: String,
    val front: PolicyBackupChainHop,
    val exit: PolicyBackupChainHop,
    val onMissing: AttachedMissingPolicy = AttachedMissingPolicy.FALLBACK_DEFAULT,
    val enabled: Boolean = true,
    val order: Int = 0,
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
    // v3 orchestration fields (optional, fully backward-compatible with v1/v2).
    val customGroups: List<PolicyBackupCustomGroup>? = null,
    val servicePolicies: List<PolicyBackupServicePolicy>? = null,
    val proxyChains: List<PolicyBackupChain>? = null,
) {
    val totalItemCount: Int
        get() = globalRules.orEmpty().size + globalApps.orEmpty().size +
            (profileSection?.personalRules?.size ?: 0) +
            (profileSection?.appPolicies?.size ?: 0) +
            (if (adSettings != null) 1 else 0) +
            customGroups.orEmpty().size +
            servicePolicies.orEmpty().size +
            proxyChains.orEmpty().size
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

enum class PolicyItemKind { PERSONAL_RULE, APP_POLICY, AD_ENABLED, SERVICE }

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
    val name: String? = null,
    val composite: RuleConditionGroup? = null,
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
    val service: ServicePolicy? = null,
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
    val readyCustomGroups: List<CustomGroupDef> = emptyList(),
    val readyServicePolicies: List<ServicePolicy> = emptyList(),
    val readyProxyChains: List<ProxyChainDef> = emptyList(),
    val unresolvedProxyChains: List<PolicyBackupChain> = emptyList(),
    val incompleteGroups: List<String> = emptyList(),
    val unresolvedServices: Int = 0,
) {
    val unsafeReplacement: Boolean get() = mode == PolicyImportMode.REPLACE && skippedInvalidCount > 0

    val hasAnythingToImport: Boolean
        get() = readyRules.isNotEmpty() ||
            readyApps.isNotEmpty() ||
            conflicts.isNotEmpty() ||
            missingTargets.isNotEmpty() ||
            uninstalledApps.isNotEmpty() ||
            readyCustomGroups.isNotEmpty() ||
            readyServicePolicies.isNotEmpty() ||
            readyProxyChains.isNotEmpty() ||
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
    val appliedCustomGroups: Int = 0,
    val appliedServicePolicies: Int = 0,
    val appliedProxyChains: Int = 0,
    val skippedUnresolvedChains: Int = 0,
) {
    val totalApplied: Int
        get() = appliedRules + appliedApps + removedItems +
            appliedCustomGroups + appliedServicePolicies + appliedProxyChains +
            if (appliedAdSettings) 1 else 0
}

data class PolicyImportApplication(
    val nextGlobal: ProfilePolicy,
    val nextProfile: ProfilePolicy?,
    val nextAdSettings: AdSettings,
    val affectedPackages: Set<String>,
    val newlyAssignedInstalledPackages: Set<String>,
    val summary: PolicyImportSummary,
    val nextCustomGroups: List<CustomGroupDef>? = null,
    val nextServicePolicies: Map<String, ServicePolicy>? = null,
    val nextProxyChains: List<ProxyChainDef>? = null,
)

object PolicyTransfer {
    const val FORMAT = "wisp-policy"
    const val VERSION = 3
    const val MIN_SUPPORTED_VERSION = 1
    const val PLATFORM_ANDROID = "android"
    const val PLATFORM_WINDOWS = "windows"
    const val MAX_IMPORT_BYTES = 1024 * 1024 // 1 MB
    const val MAX_RULES_PER_TIER = 2000
    const val MAX_APPS_PER_TIER = 2000
    const val MAX_AD_DOMAINS = 10000
    const val MAX_CUSTOM_GROUPS = 200
    const val MAX_SERVICE_POLICIES = 200
    const val MAX_PROXY_CHAINS = 100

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

    private fun sourceHash(nodeHashes: List<String>): String = Hashing.sha256Hex(nodeHashes.sorted().joinToString())

    // Group IDs such as g_default recur across subscriptions. Match the source separately and
    // require the same normalized group definition, including the order of fallback members.
    private fun groupHash(group: Group): String =
        Hashing.sha256Hex(compactJson.encodeToString(Group.serializer(), group.copy(name = "")))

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
        customGroups: List<CustomGroupDef> = emptyList(),
        servicePolicies: Map<String, ServicePolicy> = emptyMap(),
        proxyChains: List<ProxyChainDef> = emptyList(),
        allSourceConfigs: Collection<WispConfig> = emptyList(),
    ): PolicyBackup {
        val hints = PolicyExportHints(profileConfig, allSourceConfigs, customGroups, proxyChains)
        val gRules = globalPolicy.personalRules
            .filter { PolicyTargets.isGlobalAllowed(it.target) }
            .map { r ->
                PolicyBackupRule(
                    type = canonicalRuleType(r.type),
                    value = r.value.trim(),
                    target = r.target.trim(),
                    enabled = r.enabled,
                    targetHint = hints.targetName(r.target),
                    name = r.name?.trim()?.takeIf { it.isNotEmpty() },
                    composite = if (r.type == RuleTypes.COMPOSITE) r.composite else null,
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
                    targetHint = hints.targetName(tgt),
                )
            }

        val profSection = if (includeProfile && profilePolicy != null &&
            (profilePolicy.personalRules.isNotEmpty() || profilePolicy.appPolicies.isNotEmpty())
        ) {
            val pRules = profilePolicy.personalRules.map { r ->
                PolicyBackupRule(
                    type = canonicalRuleType(r.type),
                    value = r.value.trim(),
                    target = hints.target(r.target.trim()),
                    enabled = r.enabled,
                    targetHint = hints.targetName(r.target),
                    name = r.name?.trim()?.takeIf { it.isNotEmpty() },
                    composite = if (r.type == RuleTypes.COMPOSITE) r.composite else null,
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

        val sources = (listOfNotNull(profileConfig) + allSourceConfigs).associateBy { it.id }
        val sourceHashes = mutableMapOf<String, String>()
        fun sourceFingerprint(cfg: WispConfig): String = sourceHashes.getOrPut(cfg.id) {
            sourceHash(cfg.nodes.map(AttachedNodeResolver::nodeParamHash))
        }
        fun fingerprint(ref: CustomNodeRef): String? = ref.paramHash.takeIf { it.isNotBlank() }
            ?: sources[ref.sourceProfileId]?.nodes?.firstOrNull { it.id == ref.sourceNodeId }
                ?.let(AttachedNodeResolver::nodeParamHash)
        val backupGroups = customGroups.takeIf { it.isNotEmpty() }?.map { g ->
            PolicyBackupCustomGroup(
                id = g.id,
                name = g.name.trim(),
                icon = g.icon,
                strategy = CustomGroupStrategy.normalize(g.strategy),
                smartPreference = SmartPreference.normalize(g.smartPreference),
                order = g.order,
                dynamicEnabled = g.dynamicEnabled,
                // Strip profile-local subscription IDs so restored groups never point to dead UUIDs.
                filter = g.filter.copy(sourceProfileIds = emptyList()),
                sourceHashes = g.filter.sourceProfileIds.takeIf { it.isNotEmpty() }?.mapNotNull { id ->
                    sources[id]?.let(::sourceFingerprint)
                },
                manualNodeHashes = g.manualMembers.mapNotNull(::fingerprint),
                selectedNodeHash = g.selectedNode?.let(::fingerprint),
                selectedMemberTag = g.selectedMemberTag?.takeIf { it in g.nestedGroupIds || it in g.chainIds },
                nestedGroupIds = g.nestedGroupIds.filter { CustomGroupResolver.isCustomGroupId(it) }.distinct(),
                chainIds = g.chainIds.filter { ProxyChainResolver.isChainId(it) }.distinct(),
                probeServiceId = g.probeServiceId?.trim()?.takeIf { it.isNotEmpty() },
                enabled = g.enabled,
            )
        }

        val backupServices = servicePolicies.values
            .filter { !it.isActive || PolicyTargets.isGlobalAllowed(it.target) }
            .sortedBy { it.serviceId }
            .takeIf { it.isNotEmpty() }
            ?.map { sp ->
                PolicyBackupServicePolicy(
                    serviceId = sp.serviceId,
                    target = sp.target,
                    customAddDomains = sp.customAddDomains,
                    disabledDefaultDomains = sp.disabledDefaultDomains,
                    includeApps = sp.includeApps,
                    pinnedOnHome = sp.pinnedOnHome,
                    targetHint = hints.targetName(sp.target),
                )
            }

        fun exportHop(hop: ChainHop): PolicyBackupChainHop = when (hop.kind) {
            ChainHopKind.CUSTOM_GROUP -> PolicyBackupChainHop(
                kind = ChainHopKind.CUSTOM_GROUP,
                groupId = hop.groupId,
                labelHint = hints.displayName(hop.cachedLabel),
            )
            ChainHopKind.PROFILE_GROUP -> {
                val cfg = sources[hop.profileId]
                val group = cfg?.groups?.singleOrNull { it.id == hop.groupId }
                PolicyBackupChainHop(
                    kind = ChainHopKind.PROFILE_GROUP,
                    profileSourceHash = cfg?.let(::sourceFingerprint),
                    profileGroupHash = group?.let(::groupHash),
                    labelHint = hints.displayName(hop.cachedLabel),
                )
            }
            ChainHopKind.NODE -> PolicyBackupChainHop(
                kind = ChainHopKind.NODE,
                nodeParamHash = hop.node?.let(::fingerprint),
                labelHint = hints.displayName(hop.node?.cachedNodeName?.ifBlank { hop.cachedLabel }),
            )
            else -> PolicyBackupChainHop(
                kind = hop.kind,
                labelHint = hints.displayName(hop.cachedLabel),
            )
        }
        val backupChains = proxyChains.takeIf { it.isNotEmpty() }?.map { ch ->
            PolicyBackupChain(
                id = ch.id,
                name = ch.name.trim(),
                front = exportHop(ch.front),
                exit = exportHop(ch.exit),
                onMissing = ch.onMissing,
                enabled = ch.enabled,
                order = ch.order,
            )
        }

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
            customGroups = backupGroups,
            servicePolicies = backupServices,
            proxyChains = backupChains,
        )
    }

    private fun withinLimits(backup: PolicyBackup): Boolean =
        backup.globalRules.orEmpty().size <= MAX_RULES_PER_TIER &&
            backup.profileSection?.personalRules.orEmpty().size <= MAX_RULES_PER_TIER &&
            backup.globalApps.orEmpty().size <= MAX_APPS_PER_TIER &&
            backup.profileSection?.appPolicies.orEmpty().size <= MAX_APPS_PER_TIER &&
            backup.adSettings?.blockDomains.orEmpty().size <= MAX_AD_DOMAINS &&
            backup.adSettings?.allowDomains.orEmpty().size <= MAX_AD_DOMAINS &&
            backup.customGroups.orEmpty().size <= MAX_CUSTOM_GROUPS &&
            backup.servicePolicies.orEmpty().size <= MAX_SERVICE_POLICIES &&
            backup.proxyChains.orEmpty().size <= MAX_PROXY_CHAINS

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
            backup.profileSection?.appPolicies == null && backup.adSettings == null &&
            backup.customGroups == null && backup.servicePolicies == null && backup.proxyChains == null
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
        currentCustomGroups: List<CustomGroupDef> = emptyList(),
        currentServicePolicies: Map<String, ServicePolicy> = emptyMap(),
        currentProxyChains: List<ProxyChainDef> = emptyList(),
        allLocalConfigs: Map<String, WispConfig> = emptyMap(),
    ): PolicyImportPlan {
        val readyRules = mutableListOf<PlannedRuleItem>()
        val duplicateRules = mutableListOf<PlannedRuleItem>()
        val readyApps = mutableListOf<PlannedAppItem>()
        val conflicts = mutableListOf<PlannedConflictItem>()
        val missingTargets = mutableListOf<PlannedMissingTargetItem>()
        val uninstalledApps = mutableListOf<PlannedAppItem>()
        val readyCustomGroups = mutableListOf<CustomGroupDef>()
        val readyServicePolicies = mutableListOf<ServicePolicy>()
        val readyProxyChains = mutableListOf<ProxyChainDef>()
        val unresolvedProxyChains = mutableListOf<PolicyBackupChain>()
        var duplicateCount = 0
        var invalidCount = 0
        var skippedUnsupportedApps = 0

        // A name or a host-relative node ID is not a portable identity. Index each node once.
        val configsById = listOfNotNull(targetConfig).associateBy { it.id } + allLocalConfigs
        val nodesByHash = mutableMapOf<String, MutableList<CustomNodeRef>>()
        val sourcesByHash = mutableMapOf<String, MutableList<String>>()
        if (!backup.proxyChains.isNullOrEmpty() || !backup.customGroups.isNullOrEmpty()) {
            for ((pid, cfg) in configsById) {
                val hashes = cfg.nodes.map { node ->
                    val hash = AttachedNodeResolver.nodeParamHash(node)
                    nodesByHash.getOrPut(hash) { mutableListOf() } += CustomNodeRef(pid, node.id, hash, node.name, cfg.name)
                    hash
                }
                sourcesByHash.getOrPut(sourceHash(hashes)) { mutableListOf() } += pid
            }
        }
        fun matchNode(hash: String): CustomNodeRef? = nodesByHash[hash]?.singleOrNull()
        val incompleteGroups = mutableListOf<String>()
        var unresolvedServices = 0

        // v3: Plan custom groups first so rules, services, and chains can see restored group IDs.
        val localGroupById = currentCustomGroups.associateBy { it.id }
        val seenGroupIds = HashSet<String>()
        for (bg in backup.customGroups.orEmpty()) {
            if (!CustomGroupResolver.isCustomGroupId(bg.id) || bg.name.isBlank()) {
                invalidCount++
                continue
            }
            if (!seenGroupIds.add(bg.id)) {
                duplicateCount++
                continue
            }
            if (mode == PolicyImportMode.MERGE && bg.id in localGroupById) {
                duplicateCount++
                continue
            }
            val sources = bg.sourceHashes.orEmpty().mapNotNull { sourcesByHash[it]?.singleOrNull() }.distinct()
            val members = bg.manualNodeHashes.mapNotNull(::matchNode).distinct()
            val selected = bg.selectedNodeHash?.let(::matchNode)
            if ((bg.sourceHashes != null && (sources.isEmpty() || sources.size != bg.sourceHashes.size)) ||
                members.size != bg.manualNodeHashes.size || (bg.selectedNodeHash != null && selected == null)
            ) incompleteGroups += bg.name
            val def = CustomGroupDef(
                id = bg.id,
                name = bg.name.trim(),
                icon = bg.icon,
                strategy = CustomGroupStrategy.normalize(bg.strategy),
                smartPreference = SmartPreference.normalize(bg.smartPreference),
                order = bg.order,
                dynamicEnabled = bg.dynamicEnabled && (bg.sourceHashes == null || sources.isNotEmpty()),
                filter = bg.filter.copy(sourceProfileIds = sources),
                manualMembers = members,
                selectedNode = selected,
                selectedMemberTag = bg.selectedMemberTag?.takeIf { it in bg.nestedGroupIds || it in bg.chainIds },
                nestedGroupIds = bg.nestedGroupIds.filter { CustomGroupResolver.isCustomGroupId(it) }.distinct(),
                chainIds = bg.chainIds.filter { ProxyChainResolver.isChainId(it) }.distinct(),
                probeServiceId = bg.probeServiceId?.takeIf { it.isNotBlank() },
                enabled = bg.enabled,
            )
            readyCustomGroups += def
        }
        val availableGroupIds = buildSet {
            if (mode == PolicyImportMode.MERGE || backup.customGroups == null) {
                currentCustomGroups.filter { it.enabled }.forEach { add(it.id) }
            }
            readyCustomGroups.filter { it.enabled }.forEach { add(it.id) }
        }

        fun resolveBackupHop(hop: PolicyBackupChainHop): ChainHop? = when (hop.kind) {
            ChainHopKind.CUSTOM_GROUP -> {
                val gid = hop.groupId?.takeIf { it in availableGroupIds } ?: return null
                ChainHop(kind = ChainHopKind.CUSTOM_GROUP, groupId = gid, cachedLabel = hop.labelHint.orEmpty())
            }
            ChainHopKind.PROFILE_GROUP -> {
                val pid = sourcesByHash[hop.profileSourceHash]?.singleOrNull() ?: return null
                val cfg = configsById[pid] ?: return null
                val hash = hop.profileGroupHash ?: return null
                val group = cfg.groups.singleOrNull { groupHash(it) == hash } ?: return null
                ChainHop(ChainHopKind.PROFILE_GROUP, groupId = group.id, profileId = pid,
                    cachedLabel = group.name, cachedSourceName = cfg.name)
            }
            ChainHopKind.NODE -> {
                val ref = hop.nodeParamHash?.let(::matchNode) ?: return null
                ChainHop(kind = ChainHopKind.NODE, node = ref, cachedLabel = ref.cachedNodeName, cachedSourceName = ref.cachedSourceName)
            }
            else -> null
        }
        val localChainById = currentProxyChains.associateBy { it.id }
        val seenChainIds = HashSet<String>()
        for (bc in backup.proxyChains.orEmpty()) {
            if (!ProxyChainResolver.isChainId(bc.id) || bc.name.isBlank()) {
                invalidCount++
                continue
            }
            if (!seenChainIds.add(bc.id)) {
                duplicateCount++
                continue
            }
            val front = resolveBackupHop(bc.front)
            val exit = bc.exit.takeUnless { it.kind == ChainHopKind.PROFILE_GROUP }?.let(::resolveBackupHop)
            if (front == null || exit == null) {
                unresolvedProxyChains += bc
                continue
            }
            val def = ProxyChainDef(
                id = bc.id,
                name = bc.name.trim(),
                front = front,
                exit = exit,
                onMissing = bc.onMissing,
                enabled = bc.enabled,
                order = bc.order,
            )
            if (mode == PolicyImportMode.MERGE && localChainById[def.id] != null) {
                duplicateCount++
            } else {
                readyProxyChains += def
            }
        }
        val availableChainIds = buildSet {
            if (mode == PolicyImportMode.MERGE || backup.proxyChains == null) {
                currentProxyChains.filter { it.enabled }.forEach { add(it.id) }
            }
            readyProxyChains.filter { it.enabled }.forEach { add(it.id) }
        }

        // v3: Plan global service policies
        val seenSvcIds = HashSet<String>()
        for (bs in backup.servicePolicies.orEmpty()) {
            val sid = bs.serviceId.trim()
            val tgt = bs.target.trim()
            if (sid.isEmpty() || (tgt != SERVICE_FOLLOW && !PolicyTargets.isValid(tgt))) {
                invalidCount++
                continue
            }
            if (!seenSvcIds.add(sid)) {
                duplicateCount++
                continue
            }
            val targetOk = tgt == SERVICE_FOLLOW || isTargetAvailable(
                PolicyScope.GLOBAL, tgt, targetConfig, allowFollow = false,
                customGroupIds = availableGroupIds, chainIds = availableChainIds,
            )
            if (!targetOk) {
                unresolvedServices++
                continue
            }
            val sp = ServicePolicy(
                serviceId = sid,
                target = tgt,
                customAddDomains = bs.customAddDomains,
                disabledDefaultDomains = bs.disabledDefaultDomains,
                includeApps = bs.includeApps,
                pinnedOnHome = bs.pinnedOnHome,
            )
            val local = currentServicePolicies[sid]
            when {
                mode != PolicyImportMode.MERGE || local == null -> readyServicePolicies += sp
                local == sp -> duplicateCount++
                else -> conflicts += PlannedConflictItem(
                    id = "service-$sid", kind = PolicyItemKind.SERVICE, scope = PolicyScope.GLOBAL,
                    title = BundledServiceCatalog.data.byId(sid)?.name ?: sid,
                    localSummary = serviceSummary(local, currentCustomGroups, currentProxyChains),
                    backupSummary = serviceSummary(sp, readyCustomGroups + currentCustomGroups, readyProxyChains + currentProxyChains),
                    service = sp,
                )
            }
        }

        fun planRules(scope: PolicyScope, incoming: List<PolicyBackupRule>, localRules: List<PersonalRule>) {
            val localByKey = localRules.groupBy { ruleCanonicalKey(it.type, it.value, it.composite) }
            val matched = HashSet<String>()
            val seenBackupKeys = HashSet<Triple<Pair<String, String>, String, Boolean>>()
            // Reserve exact matches before assigning conflicts: a paused variant must not
            // consume the active local rule that matches a later entry in the same file.
            val normalizedKeys = incoming.map { normalizeRule(it.type, it.value, it.composite) }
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
                val normComposite = if (normType == RuleTypes.COMPOSITE) raw.composite?.let { CompositeRuleHelper.normalize(it) } else null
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
                val displayVal = if (normType == RuleTypes.COMPOSITE) {
                    raw.name?.trim()?.takeIf { it.isNotEmpty() }
                        ?: normComposite?.let { CompositeRuleHelper.summarize(it) } ?: raw.value
                } else normVal
                val planned = PlannedRuleItem(
                    id = itemId,
                    scope = scope,
                    type = normType,
                    value = if (normType == RuleTypes.COMPOSITE) displayVal else normVal,
                    target = target,
                    enabled = raw.enabled,
                    targetHint = raw.targetHint,
                    originalIndex = idx,
                    localId = existing?.id,
                    name = raw.name?.trim()?.takeIf { it.isNotEmpty() },
                    composite = normComposite,
                )

                val targetValid = isTargetAvailable(
                    scope, target, targetConfig, allowFollow = false,
                    customGroupIds = availableGroupIds, chainIds = availableChainIds,
                )
                if (!targetValid) {
                    missingTargets += PlannedMissingTargetItem(
                        id = itemId,
                        kind = PolicyItemKind.PERSONAL_RULE,
                        scope = scope,
                        title = displayVal,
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
                            title = displayVal,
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

                val targetValid = isTargetAvailable(
                    scope, target, targetConfig, allowFollow = scope == PolicyScope.PROFILE,
                    customGroupIds = availableGroupIds, chainIds = availableChainIds,
                )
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
            readyCustomGroups = readyCustomGroups,
            readyServicePolicies = readyServicePolicies,
            readyProxyChains = readyProxyChains,
            unresolvedProxyChains = unresolvedProxyChains,
            incompleteGroups = incompleteGroups,
            unresolvedServices = unresolvedServices,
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
    ): PolicyImportApplication = applyPlan(
        plan = plan,
        currentGlobal = currentGlobal,
        currentProfile = currentProfile,
        currentAdSettings = currentAdSettings,
        decisions = decisions,
        currentCustomGroups = emptyList(),
        currentServicePolicies = emptyMap(),
        currentProxyChains = emptyList(),
        idFactory = idFactory,
    )

    fun applyPlan(
        plan: PolicyImportPlan,
        currentGlobal: ProfilePolicy,
        currentProfile: ProfilePolicy?,
        currentAdSettings: AdSettings,
        decisions: PolicyImportDecisions,
        currentCustomGroups: List<CustomGroupDef>,
        currentServicePolicies: Map<String, ServicePolicy>,
        currentProxyChains: List<ProxyChainDef>,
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
        val pendingServices = plan.readyServicePolicies.toMutableList()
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
            conflict.service?.let { pendingServices += it }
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

        // v3: Orchestration layers (custom groups, service policies, proxy chains)
        val nextCustomGroups: List<CustomGroupDef>? = if (plan.backup.customGroups != null) {
            if (replacing) plan.readyCustomGroups.mapIndexed { i, g -> g.copy(order = i) }
            else {
                val merged = LinkedHashMap<String, CustomGroupDef>()
                currentCustomGroups.forEach { merged[it.id] = it }
                plan.readyCustomGroups.forEach { if (it.id !in merged) merged[it.id] = it }
                merged.values.mapIndexed { i, g -> g.copy(order = i) }
            }
        } else null

        val nextProxyChains: List<ProxyChainDef>? = if (plan.backup.proxyChains != null) {
            if (replacing) plan.readyProxyChains.mapIndexed { i, ch -> ch.copy(order = i) }
            else {
                val merged = LinkedHashMap<String, ProxyChainDef>()
                currentProxyChains.forEach { merged[it.id] = it }
                plan.readyProxyChains.forEach { if (it.id !in merged) merged[it.id] = it }
                merged.values.mapIndexed { i, ch -> ch.copy(order = i) }
            }
        } else null

        val nextServicePolicies: Map<String, ServicePolicy>? = if (plan.backup.servicePolicies != null) {
            val base = if (replacing) LinkedHashMap() else LinkedHashMap(currentServicePolicies)
            pendingServices.forEach { base[it.serviceId] = it }
            base
        } else null

        val removedGroups = nextCustomGroups?.let { groups -> currentCustomGroups.count { g -> groups.none { it.id == g.id } } } ?: 0
        val removedChains = nextProxyChains?.let { chains -> currentProxyChains.count { c -> chains.none { it.id == c.id } } } ?: 0
        val removedServices = nextServicePolicies?.let { currentServicePolicies.keys.minus(it.keys).size } ?: 0
        return PolicyImportApplication(
            nextGlobal = ProfilePolicy(personalRules = nextGlobalRules, appPolicies = nextGlobalApps),
            nextProfile = if (includeProfile) {
                // Node attachments belong to this device, not the imported rules/apps.
                baseProfile.copy(personalRules = nextProfileRules, appPolicies = nextProfileApps)
            } else null,
            nextAdSettings = nextAd,
            affectedPackages = affectedPackages,
            newlyAssignedInstalledPackages = newlyAssignedInstalled,
            nextCustomGroups = nextCustomGroups,
            nextServicePolicies = nextServicePolicies,
            nextProxyChains = nextProxyChains,
            summary = PolicyImportSummary(
                appliedRules = pendingRules.size,
                removedItems = removedCount + removedGroups + removedChains + removedServices,
                appliedApps = appliedApps,
                appliedAdSettings = appliedAd,
                skippedDuplicates = plan.duplicateCount,
                skippedUnresolved = skippedUnresolved,
                keptUninstalledApps = keptUninstalled,
                appliedCustomGroups = plan.readyCustomGroups.size,
                appliedServicePolicies = pendingServices.size,
                appliedProxyChains = plan.readyProxyChains.size,
                skippedUnresolvedChains = plan.unresolvedProxyChains.size,
            ),
        )
    }

    internal fun canonicalRuleType(type: String): String =
        if (type == RuleTypes.IP_CIDR6) RuleTypes.IP_CIDR else type.trim()

    internal fun normalizeRule(
        type: String,
        rawValue: String,
        composite: RuleConditionGroup? = null,
    ): Pair<String, String>? {
        val t = canonicalRuleType(type)
        if (t == RuleTypes.COMPOSITE) {
            val norm = composite?.let { CompositeRuleHelper.normalize(it) } ?: return null
            return t to CompositeRuleHelper.canonicalSignature(norm)
        }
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

    private fun ruleCanonicalKey(
        type: String,
        rawValue: String,
        composite: RuleConditionGroup? = null,
    ): Pair<String, String>? = normalizeRule(type, rawValue, composite)

    internal fun isValidPackageName(pkg: String): Boolean =
        pkg.length in 3..255 && PACKAGE_RE.matches(pkg)

    private fun isTargetAvailable(
        scope: PolicyScope,
        target: String,
        config: WispConfig?,
        allowFollow: Boolean,
        customGroupIds: Set<String> = emptySet(),
        chainIds: Set<String> = emptySet(),
    ): Boolean {
        if (allowFollow && target == APP_FOLLOW) return true
        if (PolicyTargets.isCustomGroup(target)) {
            val gid = target.removePrefix("GROUP:")
            return gid in customGroupIds || config?.groups?.any { it.id == gid } == true
        }
        if (PolicyTargets.isChain(target)) {
            val cid = target.removePrefix("CHAIN:")
            return cid in chainIds
        }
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
        RuleTypes.COMPOSITE -> "组合规则"
        else -> type
    }

    private fun serviceSummary(policy: ServicePolicy, groups: List<CustomGroupDef>, chains: List<ProxyChainDef>): String {
        val label = groups.firstOrNull { it.policyTarget == policy.target }?.name
            ?: chains.firstOrNull { it.policyTarget == policy.target }?.name
            ?: formatTargetLabel(null, policy.target)
        return buildList {
            add(label)
            if (!policy.includeApps) add("不含应用")
            if (policy.pinnedOnHome) add("已置顶")
            if (policy.customAddDomains.isNotEmpty()) add("新增 ${policy.customAddDomains.size} 个域名")
            if (policy.disabledDefaultDomains.isNotEmpty()) add("排除 ${policy.disabledDefaultDomains.size} 个域名")
        }.joinToString(" ")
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
