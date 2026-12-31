package com.wisp.app.data

import com.wisp.core.sync.VaultPayload
import com.wisp.core.sync.VaultProfileEntry
import com.wisp.core.compile.CompileResult
import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.compile.ResourceSnapshot
import com.wisp.core.convert.Normalizer
import com.wisp.core.model.ChangeSummary
import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.ImportCounts
import com.wisp.core.model.ImportReport
import com.wisp.core.model.ProfileSource
import com.wisp.core.model.ResourceKind
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.WispConfig
import com.wisp.core.model.ConfigDiff
import com.wisp.core.model.WispJson
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.EffectivePolicy
import com.wisp.core.policy.BundledPolicyData
import com.wisp.core.policy.PolicyData
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.Scheme
import com.wisp.core.parse.ClashImporter
import com.wisp.core.parse.ProfileParser
import com.wisp.core.parse.WispJsonImporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant

enum class RuntimeSlot(val path: String) {
    FIRST("work/session-a"), SECOND("work/session-b"), VERIFY("work/verify");

    fun alternate() = if (this == FIRST) SECOND else FIRST
}

data class AttachableSource(
    val profileId: String,
    val profileName: String,
    val nodes: List<com.wisp.core.model.Node>,
)

data class CompiledRuntime(
    /** Immutable input of this slot, distinct from edits still waiting to be applied. */
    val appliedConfig: WispConfig,
    val slot: RuntimeSlot,
    val configJson: String,
    val ruleSetFiles: Map<String, ByteArray>,
    val warnings: List<Diagnostic>,
    val appliedPolicy: EffectivePolicy?,
    val attachedNodes: com.wisp.core.policy.AttachedNodeResolution = com.wisp.core.policy.AttachedNodeResolution(),
    val customGroups: com.wisp.core.policy.CustomGroupResolution = com.wisp.core.policy.CustomGroupResolution(),
    val proxyChains: com.wisp.core.policy.ProxyChainResolution = com.wisp.core.policy.ProxyChainResolution(),
)

internal fun List<Diagnostic>.resourceWarnings(): List<Diagnostic> = filter {
    it.where.startsWith("resources.") || it.where.startsWith("proxy-providers.") ||
        it.code == Codes.W_COMPILE_GEOSITE_CN_MISSING
}.map { Diagnostic(it.code, it.where) }.distinct()

/**
 * Resource warnings that still apply to the profile's current scheme. Smart scheme resolves
 * domestic DNS exceptions from bundled policy data, so a stored geosite-cn warning from an
 * earlier original-scheme compile is stale and must not surface as a resource problem.
 */
internal fun ProfileSummary.activeResourceWarnings(policyData: PolicyData = BundledPolicyData.data): List<Diagnostic> =
    resourceWarnings.filterNot { w ->
        val staleGeositeCn = w.code == Codes.W_COMPILE_GEOSITE_CN_MISSING ||
            (w.code == Codes.W_IMPORT_RESOURCE_SKIPPED && w.where == "resources.geosite.cn")
        staleGeositeCn && Scheme.normalize(scheme) == Scheme.SMART && policyData.hasDomesticDomains
    }

data class PreparedProfile(
    val profileId: String,
    val revision: String,
    val config: WispConfig,
    val manifest: List<CachedResource>,
    val warnings: List<Diagnostic>,
    /** `Subscription-Userinfo` parsed from this fetch when [refreshUserinfo] is true. */
    val userinfo: SubscriptionUserinfo? = null,
    val resourceRetry: Boolean = false,
    /** True when the subscription was fetched now; replaces any stored userinfo (even with null). */
    val refreshUserinfo: Boolean = false,
    /** Initial rule-mode scheme for a new profile; existing profiles keep theirs. */
    val scheme: String? = null,
    /** Node/group/rule changes compared with the currently applied revision. */
    val changes: ChangeSummary = ChangeSummary(),
    /** Current revision observed before preparing; staging aborts if it moved. */
    val baseRevision: String? = null,
    val fetchedAt: String? = null,
    /** v1.9.0: verbatim notices from Announce header, inline STATUS=, or placeholder nodes. */
    val notices: List<com.wisp.core.parse.SubscriptionNotice> = emptyList(),
    val refreshNotices: Boolean = false,
    val webPageUrl: String? = null,
    val suggestedIntervalHours: Int? = null,
    val vaultEntry: VaultProfileEntry? = null,
)

sealed class PrepareOutcome {
    data class Ready(val prepared: PreparedProfile) : PrepareOutcome()
    /** Downloaded content is equivalent to the stored revision: refresh metadata only, no reload. */
    data class Unchanged(
        val profileId: String,
        val fetchedAt: String?,
        val userinfo: SubscriptionUserinfo?,
        val refreshUserinfo: Boolean,
        val warnings: List<Diagnostic> = emptyList(),
        /** Incoming matches the stored current revision: any pending update is stale. */
        val clearsPending: Boolean = false,
        /** Incoming matches the already staged pending revision: keep it, refresh metadata only. */
        val pendingKept: Boolean = false,
        val baseRevision: String? = null,
        val notices: List<com.wisp.core.parse.SubscriptionNotice> = emptyList(),
        val refreshNotices: Boolean = false,
        val webPageUrl: String? = null,
        val suggestedIntervalHours: Int? = null,
    ) : PrepareOutcome()
    data class Failed(
        val errors: List<Diagnostic>,
        val warnings: List<Diagnostic> = emptyList(),
        val profileId: String? = null,
        val updatedUserinfo: SubscriptionUserinfo? = null,
        val refreshUserinfo: Boolean = false,
        val updatedNotices: List<com.wisp.core.parse.SubscriptionNotice>? = null,
        val webPageUrl: String? = null,
    ) : PrepareOutcome()
}

private fun PrepareOutcome.withProviderInterval(hours: Int?): PrepareOutcome = when (this) {
    is PrepareOutcome.Ready -> copy(prepared = prepared.copy(suggestedIntervalHours = hours))
    is PrepareOutcome.Unchanged -> copy(suggestedIntervalHours = hours)
    is PrepareOutcome.Failed -> this
}

data class PendingPayload(
    val profileId: String,
    val config: WispConfig,
    val manifest: List<CachedResource>,
    val pending: PendingUpdate,
)

data class CurrentProfile(
    val summary: ProfileSummary,
    val config: WispConfig,
    val manifest: List<CachedResource>,
)

/**
 * Profile lifecycle: parse -> resolve resources -> compile & kernel check -> atomic commit (CONTRACT §3, §7).
 * Candidate revisions are written to an unreferenced revision directory and only linked by index.json
 * on [promote].
 */
class ProfileRepository(
    private val store: ProfileStore,
    private val resources: ResourceService,
    private val http: WispHttp,
    private val settingsStore: SettingsPort,
    private val policyStore: PolicyStore,
    private val nodePrefs: NodePrefsStore,
    private val kernelCheck: suspend (String) -> Unit,
    private val temporaryRuleStore: TemporaryRuleStore? = null,
    private val customRuleSetService: CustomRuleSetService? = null,
    private val nodeTestStore: NodeTestStore? = null,
    private val nodeQualityStore: NodeQualityStore? = null,
) {
    private val mutex = Mutex()
    private val _index = MutableStateFlow(ProfileIndex())
    val index: StateFlow<ProfileIndex> = _index.asStateFlow()
    private val _currentConfig = MutableStateFlow<WispConfig?>(null)
    val currentConfig: StateFlow<WispConfig?> = _currentConfig.asStateFlow()

    fun exportsDir() = store.exportsDir()

    fun exposePolicyStore(): PolicyStore = policyStore

    private fun effective(config: WispConfig): WispConfig = config.withNodePrefs(nodePrefs.prefsFor(config.id))

    private fun cachedManifests(): List<List<CachedResource>> = _index.value.profiles.flatMap { p ->
        listOfNotNull(p.revision, p.pendingUpdate?.revision).map { store.readManifest(p.id, it) }
    }

    private fun cleanupCaches() {
        runCatching { store.cleanupUnreferencedCache(cachedManifests()) }
    }

    /** Drops a pending pointer whose revision is unreadable (crash/interrupted cleanup). */
    private fun repairPending(index: ProfileIndex): ProfileIndex {
        var changed = false
        val fixed = index.profiles.map { p ->
            val pending = p.pendingUpdate
            if (pending != null && !store.revisionExists(p.id, pending.revision)) {
                changed = true
                p.copy(pendingUpdate = null)
            } else p
        }
        if (!changed) return index
        val next = index.copy(profiles = fixed)
        runCatching { store.writeIndex(next) }
        return next
    }

    private fun error(code: String, where: String, message: String) =
        Diagnostic(code, where, Redactor.sanitize(message), Diagnostic.SEV_ERROR)

    private fun warn(code: String, where: String, message: String) =
        Diagnostic(code, where, Redactor.sanitize(message), Diagnostic.SEV_WARNING)

    suspend fun initialize() = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching { store.cleanupOnStartup() }
            val index = repairPending(store.readIndex())
            _index.value = index
            _currentConfig.value = index.currentId?.let { id ->
                index.profiles.firstOrNull { it.id == id }?.let { store.readConfig(id, it.revision)?.let(::effective) }
            }
            cleanupCaches()
        }
    }

    suspend fun reloadState() = withContext(Dispatchers.IO) {
        val index = repairPending(store.readIndex())
        _index.value = index
        _currentConfig.value = index.currentId?.let { id ->
            index.profiles.firstOrNull { it.id == id }?.let { store.readConfig(id, it.revision)?.let(::effective) }
        }
    }

    fun currentProfileSync(): CurrentProfile? {
        val index = _index.value
        val id = index.currentId ?: return null
        val summary = index.profiles.firstOrNull { it.id == id } ?: return null
        val config = store.readConfig(id, summary.revision) ?: return null
        val manifest = store.readManifest(id, summary.revision)
        return CurrentProfile(summary, effective(config), manifest)
    }

    suspend fun loadProfile(id: String, applyPrefs: Boolean = true): CurrentProfile? = withContext(Dispatchers.IO) {
        val summary = _index.value.profiles.firstOrNull { it.id == id } ?: return@withContext null
        val config = store.readConfig(id, summary.revision) ?: return@withContext null
        val manifest = store.readManifest(id, summary.revision)
        CurrentProfile(summary, if (applyPrefs) effective(config) else config, manifest)
    }

    suspend fun loadCurrent(): CurrentProfile? = withContext(Dispatchers.IO) { currentProfileSync() }

    /** Lists all other stored profiles and their nodes available for cross-profile attachment (v1.6.0). */
    suspend fun listAttachableSources(excludeProfileId: String): List<AttachableSource> = withContext(Dispatchers.IO) {
        _index.value.profiles
            .filter { it.id != excludeProfileId }
            .mapNotNull { summary ->
                val cfg = store.readConfig(summary.id, summary.revision)?.let(::effective) ?: return@mapNotNull null
                if (cfg.nodes.isEmpty()) null else AttachableSource(summary.id, summary.name, cfg.nodes)
            }
    }

    /** Resolves cross-profile attached node references live from disk without copying credentials into host configs. */
    fun resolveAttachedNodesSync(
        hostProfileId: String,
        refs: List<com.wisp.core.policy.AttachedNodeRef> = policyStore.attachedNodesFor(hostProfileId),
    ): com.wisp.core.policy.AttachedNodeResolution {
        if (refs.isEmpty()) return com.wisp.core.policy.AttachedNodeResolution()
        val summariesById = _index.value.profiles.associateBy { it.id }
        val neededIds = refs.mapTo(LinkedHashSet()) { it.sourceProfileId }
        val sourceConfigs = LinkedHashMap<String, WispConfig>()
        val sourceNames = LinkedHashMap<String, String>()
        for (srcId in neededIds) {
            if (srcId == hostProfileId) continue
            val summary = summariesById[srcId] ?: continue
            val raw = store.readConfig(srcId, summary.revision) ?: continue
            sourceConfigs[srcId] = effective(raw)
            sourceNames[srcId] = summary.name
        }
        return com.wisp.core.policy.AttachedNodeResolver.resolve(hostProfileId, refs, sourceConfigs, sourceNames)
    }

    suspend fun resolveAttachedNodes(
        hostProfileId: String,
        refs: List<com.wisp.core.policy.AttachedNodeRef> = policyStore.attachedNodesFor(hostProfileId),
    ): com.wisp.core.policy.AttachedNodeResolution = withContext(Dispatchers.IO) {
        resolveAttachedNodesSync(hostProfileId, refs)
    }

    /** Loads all stored effective configs and display names for cross-subscription custom strategy groups. */
    fun loadAllSourceConfigsSync(): Pair<Map<String, WispConfig>, Map<String, String>> {
        val configs = LinkedHashMap<String, WispConfig>()
        val names = LinkedHashMap<String, String>()
        for (summary in _index.value.profiles) {
            val raw = store.readConfig(summary.id, summary.revision) ?: continue
            configs[summary.id] = effective(raw)
            names[summary.id] = summary.name
        }
        return configs to names
    }

    suspend fun loadAllSourceConfigs(): Pair<Map<String, WispConfig>, Map<String, String>> =
        withContext(Dispatchers.IO) { loadAllSourceConfigsSync() }

    /**
     * Resolves cross-subscription custom strategy groups and two-hop proxy chains in one deterministic
     * 3-phase cycle-free pass (groups -> chains -> group.chainIds attachment).
     */
    fun resolveOrchestrationSync(
        hostProfileId: String,
        hostConfig: WispConfig,
        groupDefs: List<com.wisp.core.policy.CustomGroupDef> = policyStore.customGroups(),
        chainDefs: List<com.wisp.core.policy.ProxyChainDef> = policyStore.proxyChains(),
    ): Pair<com.wisp.core.policy.CustomGroupResolution, com.wisp.core.policy.ProxyChainResolution> {
        if (groupDefs.isEmpty() && chainDefs.isEmpty()) {
            return com.wisp.core.policy.CustomGroupResolution() to com.wisp.core.policy.ProxyChainResolution()
        }
        val (sourceConfigs, sourceNames) = loadAllSourceConfigsSync()
        val perfByKey = nodeTestStore?.allSnapshots().orEmpty()
        val histLat = LinkedHashMap<String, Int>()
        val histRate = LinkedHashMap<String, Float>()
        if (nodeQualityStore != null) {
            for (pid in sourceConfigs.keys) {
                for ((nid, summary) in nodeQualityStore.summariesFor(pid)) {
                    val key = "$pid|$nid"
                    summary.medianLatencyMs?.let { histLat[key] = it }
                    histRate[key] = summary.successRate
                }
            }
        }
        val rawGroups = if (groupDefs.isEmpty()) com.wisp.core.policy.CustomGroupResolution()
        else com.wisp.core.policy.CustomGroupResolver.resolve(
            hostProfileId = hostProfileId,
            hostConfig = hostConfig,
            customGroups = groupDefs,
            sourceConfigs = sourceConfigs,
            sourceNames = sourceNames,
            perfByKey = perfByKey,
            historyLatencyByKey = histLat,
            historySuccessRateByKey = histRate,
        )
        val chains = if (chainDefs.isEmpty()) com.wisp.core.policy.ProxyChainResolution()
        else com.wisp.core.policy.ProxyChainResolver.resolve(
            hostProfileId = hostProfileId,
            hostConfig = hostConfig,
            chains = chainDefs,
            customGroups = rawGroups,
            sourceConfigs = sourceConfigs,
            sourceNames = sourceNames,
            testSnapshots = perfByKey,
        )
        val finalGroups = com.wisp.core.policy.CustomGroupResolver.attachChains(
            rawGroups, chains, hostConfig.defaultProxy,
        )
        return finalGroups to chains
    }

    suspend fun resolveOrchestration(
        hostProfileId: String,
        hostConfig: WispConfig,
        groupDefs: List<com.wisp.core.policy.CustomGroupDef> = policyStore.customGroups(),
        chainDefs: List<com.wisp.core.policy.ProxyChainDef> = policyStore.proxyChains(),
    ): Pair<com.wisp.core.policy.CustomGroupResolution, com.wisp.core.policy.ProxyChainResolution> =
        withContext(Dispatchers.IO) { resolveOrchestrationSync(hostProfileId, hostConfig, groupDefs, chainDefs) }

    /** Resolves autonomous cross-subscription custom strategy groups live from disk and test metrics. */
    fun resolveCustomGroupsSync(
        hostProfileId: String,
        hostConfig: WispConfig,
        defs: List<com.wisp.core.policy.CustomGroupDef> = policyStore.customGroups(),
    ): com.wisp.core.policy.CustomGroupResolution =
        resolveOrchestrationSync(hostProfileId, hostConfig, defs, policyStore.proxyChains()).first

    suspend fun resolveCustomGroups(
        hostProfileId: String,
        hostConfig: WispConfig,
        defs: List<com.wisp.core.policy.CustomGroupDef> = policyStore.customGroups(),
    ): com.wisp.core.policy.CustomGroupResolution = withContext(Dispatchers.IO) {
        resolveCustomGroupsSync(hostProfileId, hostConfig, defs)
    }

    suspend fun resolveProxyChains(
        hostProfileId: String,
        hostConfig: WispConfig,
        chainDefs: List<com.wisp.core.policy.ProxyChainDef> = policyStore.proxyChains(),
        groupDefs: List<com.wisp.core.policy.CustomGroupDef> = policyStore.customGroups(),
    ): com.wisp.core.policy.ProxyChainResolution = withContext(Dispatchers.IO) {
        resolveOrchestrationSync(hostProfileId, hostConfig, groupDefs, chainDefs).second
    }

    /** Finds an existing profile whose node parameter fingerprints exactly match [incomingHashes]. */
    suspend fun findDuplicateByNodeHashes(incomingHashes: Set<String>): ProfileSummary? = withContext(Dispatchers.IO) {
        if (incomingHashes.isEmpty()) return@withContext null
        val profiles = _index.value.profiles
        for (summary in profiles) {
            if (summary.nodes != incomingHashes.size) continue
            val cfg = store.readConfig(summary.id, summary.revision) ?: continue
            val existing = cfg.nodes.mapTo(LinkedHashSet()) { nodeParamHash(it) }
            if (existing == incomingHashes) return@withContext summary
        }
        null
    }

    private suspend fun loadProviders(text: String, fetchProxyMode: String?): Map<String, String> {
        val refs = ClashImporter.listProxyProviderRefs(text)
        val loaded = LinkedHashMap<String, String>()
        var remaining = 2 * WispHttp.MAX_SUBSCRIPTION_BYTES
        withTimeoutOrNull(60_000L) {
            for (batch in refs.take(32).chunked(4)) {
                if (remaining == 0) break
                val results = coroutineScope {
                    batch.map { ref ->
                        async(Dispatchers.IO) {
                            try {
                                http.fetchSubscription(ref.url, fetchProxyMode = fetchProxyMode)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }.awaitAll()
                }
                for ((index, content) in results.withIndex()) {
                    if (content == null || content.length > remaining) continue
                    val size = content.toByteArray().size
                    if (size > remaining) continue
                    loaded[batch[index].name] = content
                    remaining -= size
                }
            }
        }
        return loaded
    }

    private suspend fun parseAndResolve(
        text: String,
        profileId: String,
        name: String,
        sourceUrl: String?,
        previousManifest: List<CachedResource>,
        previousConfig: WispConfig? = null,
        fetchedAt: String? = null,
        userinfo: SubscriptionUserinfo? = null,
        refreshUserinfo: Boolean = false,
        fixedScheme: String? = null,
        preserveScheme: Boolean = false,
        currentManifest: List<CachedResource> = previousManifest,
        pendingConfig: WispConfig? = null,
        pendingManifest: List<CachedResource> = emptyList(),
        baseRevision: String? = null,
        applyIfPending: Boolean = false,
        excludeKeywords: List<String> = emptyList(),
        stripInfoNodes: Boolean = false,
        excludeRegex: String? = null,
        renameRules: List<com.wisp.core.parse.NodeRenameRule> = emptyList(),
        contentType: String? = null,
        headerAnnounce: String? = null,
        headerWebUrl: String? = null,
        existingExpired: Boolean = false,
        existingExhausted: Boolean = false,
        fetchProxyMode: String? = null,
    ): PrepareOutcome {
        if (ProfileParser.exceedsInputLimit(text)) {
            return PrepareOutcome.Failed(listOf(error(Codes.E_SUB_003, "input", "订阅内容超过 10 MB 上限")))
        }
        val format = ProfileParser.detect(text)
        val providers = if (format == ProfileParser.Format.CLASH_YAML) loadProviders(text, fetchProxyMode) else emptyMap()
        val now = Instant.now().toString()
        val outcome = ProfileParser.parse(
            text, profileId, name, now, sourceUrl, providers,
            excludeKeywords = excludeKeywords,
            stripInfoNodes = stripInfoNodes,
            excludeRegex = excludeRegex,
            renameRules = renameRules,
        )
        val effectiveUserinfo = userinfo ?: outcome.inlineMeta?.userinfoHeader?.let(SubscriptionUserinfo::parse)
        val effectiveRefreshUserinfo = refreshUserinfo || outcome.inlineMeta?.userinfoHeader != null
        val effectiveWebUrl = headerWebUrl ?: outcome.inlineMeta?.webUrl
        val allNotices = buildList {
            headerAnnounce?.takeIf { it.isNotBlank() }?.let {
                add(com.wisp.core.parse.SubscriptionNotice(it, com.wisp.core.parse.SubscriptionNotice.SOURCE_HEADER))
            }
            outcome.notices.forEach { n ->
                if (none { it.text.equals(n.text, ignoreCase = true) }) add(n)
            }
        }
        val parsedConfig = outcome.config
        if (!outcome.ok || parsedConfig == null) {
            val classified = if (!sourceUrl.isNullOrBlank()) {
                com.wisp.core.parse.SubscriptionIntelligence.classifyFailure(
                    rawBody = text,
                    notices = allNotices,
                    userinfoExpired = effectiveUserinfo?.isExpired() == true,
                    userinfoExhausted = effectiveUserinfo?.exhausted == true,
                    existingExpired = existingExpired && effectiveUserinfo?.hasExpire != true,
                    existingExhausted = existingExhausted && effectiveUserinfo?.hasQuota != true,
                    contentType = contentType,
                    validFormatEmptyNodes = outcome.validFormatEmptyNodes,
                )
            } else null
            val errs = when {
                effectiveUserinfo?.let { it.isExpired() || it.exhausted } == true && classified != null -> listOf(classified)
                outcome.errors.any { it.code == Codes.E_SUB_FILTERED } -> outcome.errors
                outcome.errors.any { it.code == Codes.E_VALIDATE_004 && it.where.startsWith("route") } -> outcome.errors
                classified != null -> listOf(classified)
                outcome.errors.isNotEmpty() -> outcome.errors
                else -> listOf(error(Codes.E_IMPORT_001, "input", "导入失败"))
            }
            return PrepareOutcome.Failed(
                errors = errs,
                warnings = outcome.warnings,
                profileId = profileId,
                updatedUserinfo = effectiveUserinfo,
                refreshUserinfo = effectiveRefreshUserinfo,
                updatedNotices = allNotices.takeIf { it.isNotEmpty() || effectiveRefreshUserinfo },
                webPageUrl = effectiveWebUrl,
            )
        }
        var config: WispConfig = parsedConfig
        if (format != ProfileParser.Format.WISP_JSON) {
            // ProfileParser already stores sourceUrl for clash/share links; keep source fields explicit.
            if (sourceUrl != null) {
                config = config.copy(source = ProfileSource(config.source.kind, sourceUrl))
            }
        }
        if (config.name != name) config = config.copy(name = name)
        // Normalization appends MATCH even to a nodes-only input. Other rules are always user-supplied.
        val scheme = when {
            preserveScheme -> fixedScheme
            outcome.explicitMatch || config.rules.any { it.type != RuleTypes.MATCH } -> Scheme.ORIGINAL
            else -> Scheme.SMART
        }

        // Referenced rule sets can change even when the subscription itself is byte-identical.
        // Smart scheme uses bundled domestic data and its own DNS exception, so geosite-cn is not required.
        val needs = if (scheme == Scheme.SMART && BundledPolicyData.data.hasDomesticDomains) {
            outcome.resourceNeeds.filterNot { it.kind == ResourceKind.GEOSITE && it.key == "cn" }
        } else outcome.resourceNeeds
        val resolved = resources.resolve(needs, previousManifest)
        val warnings = (outcome.warnings + resolved.warnings).toMutableList()
        val sameAsCurrent = previousConfig != null &&
            replacementEquivalent(previousConfig, config, fetchedAt) &&
            resolved.entries.toSet() == currentManifest.toSet()
        if (sameAsCurrent) {
            return PrepareOutcome.Unchanged(
                profileId, fetchedAt, effectiveUserinfo, effectiveRefreshUserinfo, warnings,
                clearsPending = pendingConfig != null, baseRevision = baseRevision,
                notices = allNotices, refreshNotices = fetchedAt != null, webPageUrl = effectiveWebUrl,
            )
        }
        val sameAsPending = !applyIfPending && pendingConfig != null &&
            replacementEquivalent(pendingConfig, config, fetchedAt) &&
            resolved.entries.toSet() == pendingManifest.toSet()
        if (sameAsPending) {
            return PrepareOutcome.Unchanged(
                profileId, fetchedAt, effectiveUserinfo, effectiveRefreshUserinfo, warnings,
                pendingKept = true, baseRevision = baseRevision,
                notices = allNotices, refreshNotices = fetchedAt != null, webPageUrl = effectiveWebUrl,
            )
        }
        val changes = if (previousConfig != null) ConfigDiff.between(previousConfig, config) else ChangeSummary()
        return checkAndStage(
            config, profileId, resolved, warnings, effectiveUserinfo, effectiveRefreshUserinfo,
            scheme = scheme, changes = changes, baseRevision = baseRevision, fetchedAt = fetchedAt,
            previousConfig = previousConfig,
            notices = allNotices,
            refreshNotices = fetchedAt != null || allNotices.isNotEmpty(),
            webPageUrl = effectiveWebUrl,
        )
    }

    private suspend fun checkAndStage(
        config: WispConfig,
        profileId: String,
        resolved: ResolvedResources,
        warnings: MutableList<Diagnostic>,
        userinfo: SubscriptionUserinfo? = null,
        refreshUserinfo: Boolean = false,
        resourceRetry: Boolean = false,
        scheme: String? = null,
        changes: ChangeSummary = ChangeSummary(),
        baseRevision: String? = null,
        fetchedAt: String? = null,
        previousConfig: WispConfig? = null,
        notices: List<com.wisp.core.parse.SubscriptionNotice> = emptyList(),
        refreshNotices: Boolean = false,
        webPageUrl: String? = null,
    ): PrepareOutcome {
        val settings = settingsStore.current()
        // Validate the profile independently of a temporarily empty device allowlist.
        val effective = SettingsResolver.effectiveSettings(config, settings).copy(perAppMode = com.wisp.core.compile.PerAppMode.ALL)
        val cleaned = SettingsResolver.cleanSelections(config, settings.savedSelections[profileId].orEmpty(), previousConfig)
        fun failed(diagnostic: Diagnostic) = PrepareOutcome.Failed(
            errors = listOf(diagnostic), warnings = warnings, profileId = profileId,
            updatedUserinfo = userinfo, refreshUserinfo = refreshUserinfo,
            updatedNotices = notices.takeIf { refreshNotices }, webPageUrl = webPageUrl,
        )
        try {
            val compiled = compileWith(
                config, resolved.entries, ProxyMode.RULE, effective, cleaned.selections, RuntimeSlot.VERIFY,
                scheme = scheme, remappedNodeIds = cleaned.remappedNodeIds,
            )
            warnings += compiled.warnings
            writeRuntimeFiles(compiled)
            kernelCheck(compiled.configJson)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return failed(error(Codes.E_CORE_002, "kernel", "配置未通过内核检查：${e.message ?: e.javaClass.simpleName}"))
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { java.io.File(store.filesDir, RuntimeSlot.VERIFY.path).deleteRecursively() }
            }
        }

        val revision = ProfileStore.newRevision()
        try {
            withContext(Dispatchers.IO) {
                store.writeRevision(profileId, revision, config, resolved.entries)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return failed(error(Codes.E_APP_003, "storage", "配置写入失败：${e.message ?: "存储错误"}"))
        }
        return PrepareOutcome.Ready(
            PreparedProfile(
                profileId = profileId,
                revision = revision,
                config = config,
                manifest = resolved.entries,
                warnings = warnings,
                userinfo = userinfo,
                refreshUserinfo = refreshUserinfo,
                resourceRetry = resourceRetry,
                scheme = scheme,
                changes = changes,
                baseRevision = baseRevision,
                fetchedAt = fetchedAt,
                notices = notices,
                refreshNotices = refreshNotices,
                webPageUrl = webPageUrl,
            ),
        )
    }

    /**
     * Compares the semantic content of two revisions, ignoring timestamps and the source URL.
     * Normalized nodes/groups/rules/DNS and name are what the user actually runs.
     */
    private fun replacementEquivalent(previous: WispConfig?, incoming: WispConfig, fetchedAt: String?): Boolean {
        if (previous == null || fetchedAt == null) return false
        if (previous.name != incoming.name) return false
        val a = WispJson.compact.encodeToString(WispConfig.serializer(), previous.copy(updatedAt = "", source = ProfileSource()))
        val b = WispJson.compact.encodeToString(WispConfig.serializer(), incoming.copy(updatedAt = "", source = ProfileSource()))
        return a == b
    }

    suspend fun exportVaultPayload(): VaultPayload = withContext(Dispatchers.IO) {
        mutex.withLock {
            val entries = _index.value.profiles.map { summary ->
                val raw = if (summary.sourceUrl.isNullOrBlank()) {
                    val config = checkNotNull(store.readConfig(summary.id, summary.revision))
                    WispJson.compact.encodeToString(WispConfig.serializer(), config)
                        .takeIf { it.toByteArray(Charsets.UTF_8).size <= VaultPayload.MAX_MANUAL_RAW_BYTES }
                } else null
                VaultProfileEntry(
                    id = summary.vaultId ?: summary.id,
                    name = summary.name,
                    sourceUrl = summary.sourceUrl,
                    rawContent = raw,
                    updatedAtMs = runCatching { Instant.parse(summary.updatedAt).toEpochMilli() }.getOrDefault(0L),
                )
            }
            VaultPayload(updatedAtMs = entries.maxOfOrNull { it.updatedAtMs } ?: 0L, profiles = entries)
        }
    }

    suspend fun prepareNew(
        text: String,
        requestedName: String?,
        sourceUrl: String?,
        userinfo: SubscriptionUserinfo? = null,
        refreshUserinfo: Boolean = false,
        contentType: String? = null,
        headerAnnounce: String? = null,
        headerWebUrl: String? = null,
        suggestedIntervalHours: Int? = null,
        vaultEntry: VaultProfileEntry? = null,
    ): PrepareOutcome = mutex.withLock {
        if (vaultEntry != null && _index.value.profiles.any {
                it.id == vaultEntry.id || vaultEntry.matches(it.vaultId ?: it.id, it.sourceUrl)
            }) {
            return@withLock PrepareOutcome.Failed(listOf(error(Codes.E_APP_003, "vault", "配置已存在")))
        }
        val fallbackName = "配置 ${_index.value.profiles.size + 1}"
        val name = ProfileStore.sanitizeName(requestedName, fallbackName)
        val profileId = vaultEntry?.localIdOrNull() ?: ProfileStore.newProfileId()
        val result = prepareLocked(
            text, profileId, name, sourceUrl, emptyList(),
            userinfo = userinfo, refreshUserinfo = refreshUserinfo,
            fixedScheme = null, preserveScheme = false,
            contentType = contentType,
            headerAnnounce = headerAnnounce,
            headerWebUrl = headerWebUrl,
        ).withProviderInterval(suggestedIntervalHours)
        if (result is PrepareOutcome.Ready && vaultEntry != null) {
            result.copy(prepared = result.prepared.copy(vaultEntry = vaultEntry))
        } else result
    }

    private suspend fun prepareLocked(
        text: String,
        profileId: String,
        name: String,
        sourceUrl: String?,
        previousManifest: List<CachedResource>,
        previousConfig: WispConfig? = null,
        fetchedAt: String? = null,
        userinfo: SubscriptionUserinfo? = null,
        refreshUserinfo: Boolean = false,
        fixedScheme: String? = null,
        preserveScheme: Boolean = false,
        currentManifest: List<CachedResource> = previousManifest,
        pendingConfig: WispConfig? = null,
        pendingManifest: List<CachedResource> = emptyList(),
        baseRevision: String? = null,
        applyIfPending: Boolean = false,
        excludeKeywords: List<String> = emptyList(),
        stripInfoNodes: Boolean = false,
        excludeRegex: String? = null,
        renameRules: List<com.wisp.core.parse.NodeRenameRule> = emptyList(),
        contentType: String? = null,
        headerAnnounce: String? = null,
        headerWebUrl: String? = null,
        existingExpired: Boolean = false,
        existingExhausted: Boolean = false,
        fetchProxyMode: String? = null,
    ): PrepareOutcome {
        return withContext(Dispatchers.Default) {
            parseAndResolve(
                text, profileId, name, sourceUrl, previousManifest,
                previousConfig, fetchedAt, userinfo, refreshUserinfo, fixedScheme, preserveScheme,
                currentManifest, pendingConfig, pendingManifest, baseRevision, applyIfPending,
                excludeKeywords = excludeKeywords,
                stripInfoNodes = stripInfoNodes,
                excludeRegex = excludeRegex,
                renameRules = renameRules,
                contentType = contentType,
                headerAnnounce = headerAnnounce,
                headerWebUrl = headerWebUrl,
                existingExpired = existingExpired,
                existingExhausted = existingExhausted,
                fetchProxyMode = fetchProxyMode,
            )
        }
    }

    suspend fun prepareUpdate(
        id: String,
        replacementText: String?,
        applyIfPending: Boolean = false,
    ): PrepareOutcome = mutex.withLock {
        val index = _index.value
        val summary = index.profiles.firstOrNull { it.id == id }
            ?: return@withLock PrepareOutcome.Failed(listOf(error(Codes.E_APP_003, "profiles", "配置不存在")))
        val previousConfig = withContext(Dispatchers.IO) { store.readConfig(id, summary.revision) }
            ?: return@withLock PrepareOutcome.Failed(listOf(error(Codes.E_APP_003, "profiles", "当前配置内容不可读")))
        val previousManifest = withContext(Dispatchers.IO) { store.readManifest(id, summary.revision) }
        val pending = summary.pendingUpdate?.takeIf { withContext(Dispatchers.IO) { store.revisionExists(id, it.revision) } }
        val pendingConfig = pending?.let { withContext(Dispatchers.IO) { store.readConfig(id, it.revision) } }
        val pendingManifest = pending?.let { withContext(Dispatchers.IO) { store.readManifest(id, it.revision) } }.orEmpty()
        val knownResources = (previousManifest + pendingManifest).distinct()
        val existingExpired = summary.userinfo?.isExpired() == true
        val existingExhausted = summary.userinfo?.exhausted == true

        var text: String
        var fetchedAt: String? = null
        var userinfo: SubscriptionUserinfo? = null
        var refreshUserinfo = false
        var contentType: String? = null
        var headerAnnounce: String? = null
        var headerWebUrl: String? = null
        var interval = summary.suggestedIntervalHours
        if (replacementText != null) {
            text = replacementText
        } else {
            val url = summary.sourceUrl
                ?: return@withLock PrepareOutcome.Failed(
                    listOf(error(Codes.E_SUB_005, "subscription", "该配置没有订阅地址，请重新选择文件或粘贴内容")),
                )
            try {
                val response = http.fetchSubscriptionWithHeader(
                    url = url,
                    uaMode = summary.userAgentMode,
                    customUa = summary.customUserAgent,
                    fetchProxyMode = summary.fetchProxyMode,
                )
                text = response.text
                fetchedAt = Instant.now().toString()
                refreshUserinfo = true
                userinfo = SubscriptionUserinfo.parse(response.userinfoHeader)
                contentType = response.contentType
                headerAnnounce = response.announce
                headerWebUrl = response.webPageUrl
                interval = response.updateIntervalHours
            } catch (e: SubFetchException) {
                val freshInfo = SubscriptionUserinfo.parse(e.userinfoHeader)
                val headerNotices = e.announce?.let {
                    listOf(com.wisp.core.parse.SubscriptionNotice(it, com.wisp.core.parse.SubscriptionNotice.SOURCE_HEADER))
                }.orEmpty()
                val refined = if (e.code == Codes.E_SUB_004 || e.code == Codes.E_SUB_002) {
                    com.wisp.core.parse.SubscriptionIntelligence.classifyFailure(
                        rawBody = e.bodySample,
                        notices = headerNotices,
                        userinfoExpired = freshInfo?.isExpired() == true,
                        userinfoExhausted = freshInfo?.exhausted == true,
                        existingExpired = existingExpired && freshInfo?.hasExpire != true,
                        existingExhausted = existingExhausted && freshInfo?.hasQuota != true,
                        httpCode = e.httpCode,
                        contentType = e.contentType,
                    )
                } else null
                val diag = refined ?: Diagnostic(e.code, "subscription", e.message ?: "订阅更新失败", Diagnostic.SEV_ERROR)
                return@withLock PrepareOutcome.Failed(
                    errors = listOf(diag),
                    profileId = id,
                    updatedUserinfo = freshInfo,
                    refreshUserinfo = e.userinfoHeader != null,
                    updatedNotices = if (headerNotices.isNotEmpty() || e.httpCode in 200..299 || e.userinfoHeader != null) headerNotices else null,
                    webPageUrl = e.webPageUrl,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@withLock PrepareOutcome.Failed(listOf(error(Codes.E_SUB_005, "subscription", "订阅更新失败")))
            }
        }
        val name = ProfileStore.sanitizeName(summary.name, summary.name)
        prepareLocked(
            text, id, name, summary.sourceUrl, knownResources,
            previousConfig = previousConfig, fetchedAt = fetchedAt,
            userinfo = userinfo, refreshUserinfo = refreshUserinfo,
            fixedScheme = summary.scheme, preserveScheme = true,
            currentManifest = previousManifest,
            // Refresh is not confirmation of a change that would break attached nodes.
            pendingConfig = pendingConfig, pendingManifest = pendingManifest,
            applyIfPending = applyIfPending && pending?.requiresConfirmation != true,
            baseRevision = summary.revision,
            excludeKeywords = summary.excludeKeywords,
            stripInfoNodes = summary.stripInfoNodes,
            excludeRegex = summary.excludeRegex,
            renameRules = summary.renameRules,
            contentType = contentType,
            headerAnnounce = headerAnnounce,
            headerWebUrl = headerWebUrl,
            existingExpired = existingExpired,
            existingExhausted = existingExhausted,
            fetchProxyMode = summary.fetchProxyMode,
        ).withProviderInterval(interval)
    }

    /**
     * Retries only the downloadable resources a stored profile still lacks or previously fell back
     * to cache for (PRD §3.3 C: 支持重试缺失资源, 重试失败不破坏旧配置). The config itself never changes;
     * identical bytes only refresh the warning state, without replacing a running revision.
     */
    suspend fun retryResources(id: String): PrepareOutcome = mutex.withLock {
        val summary = _index.value.profiles.firstOrNull { it.id == id }
            ?: return@withLock PrepareOutcome.Failed(listOf(error(Codes.E_APP_003, "profiles", "配置不存在")))
        val config = withContext(Dispatchers.IO) { store.readConfig(id, summary.revision) }
            ?: return@withLock PrepareOutcome.Failed(listOf(error(Codes.E_APP_003, "profiles", "当前配置内容不可读")))
        val previousManifest = withContext(Dispatchers.IO) { store.readManifest(id, summary.revision) }
        val rawNeeds = Normalizer.buildResourceNeeds(config)
        val needs = if (Scheme.normalize(summary.scheme) == Scheme.SMART && BundledPolicyData.data.hasDomesticDomains) {
            rawNeeds.filterNot { it.kind == ResourceKind.GEOSITE && it.key == "cn" }
        } else rawNeeds
        if (needs.isEmpty()) {
            return@withLock PrepareOutcome.Failed(listOf(error(Codes.W_IMPORT_RESOURCE_SKIPPED, "resources", "该配置没有需要下载的资源")))
        }
        val retryOnly = summary.resourceWarnings.mapTo(mutableSetOf()) { it.where }
        val resolved = resources.resolve(needs, previousManifest, retryOnly)
        // Proxy providers are part of the source document, not the rule cache.
        val warnings = summary.resourceWarnings.filter { it.where.startsWith("proxy-providers.") }.toMutableList()
        warnings += resolved.warnings
        if (resolved.entries.toSet() == previousManifest.toSet()) {
            return@withLock PrepareOutcome.Unchanged(id, null, null, false, warnings, baseRevision = summary.revision)
        }
        withContext(Dispatchers.Default) {
            checkAndStage(config, id, resolved, warnings, resourceRetry = true, scheme = summary.scheme, baseRevision = summary.revision)
        }
    }

    /** Links a prepared revision in index.json atomically. */
    suspend fun promote(prepared: PreparedProfile, selection: SelectionResult) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val index = store.readIndex()
            val existing = index.profiles.firstOrNull { it.id == prepared.profileId }
            val entry = prepared.vaultEntry
            if (entry != null) {
                check(existing == null && index.profiles.none { entry.matches(it.vaultId ?: it.id, it.sourceUrl) })
            }
            check(prepared.baseRevision == null || prepared.baseRevision == existing?.revision) { "配置已更改，请重新更新" }
            // Retrying the live rules must not discard a separately staged subscription.
            val pending = existing?.pendingUpdate?.takeIf { prepared.resourceRetry }
            val lastSuccessAt = when {
                prepared.resourceRetry -> existing?.lastSuccessAt ?: prepared.config.updatedAt
                else -> Instant.now().toString()
            }
            val userinfo = if (prepared.refreshUserinfo) prepared.userinfo else existing?.userinfo
            val notices = if (prepared.refreshNotices) prepared.notices else existing?.notices.orEmpty()
            val webPageUrl = prepared.webPageUrl ?: existing?.webPageUrl
            val summary = ProfileSummary(
                id = prepared.profileId,
                name = prepared.config.name,
                updatedAt = entry?.let { Instant.ofEpochMilli(it.updatedAtMs).toString() } ?: prepared.config.updatedAt,
                vaultId = entry?.id?.takeUnless { it == prepared.profileId } ?: existing?.vaultId,
                sourceKind = prepared.config.source.kind,
                sourceUrl = prepared.config.source.url,
                sourceHost = hostOfUrl(prepared.config.source.url),
                nodes = prepared.config.nodes.size,
                groups = prepared.config.groups.size,
                rules = prepared.config.rules.size,
                ruleSets = prepared.config.ruleSets.size,
                revision = prepared.revision,
                warningCount = prepared.warnings.count { it.severity == Diagnostic.SEV_WARNING },
                importWarnings = prepared.warnings
                    .filter { it.severity == Diagnostic.SEV_WARNING }
                    .map { "[${it.code}] ${it.message}" }
                    .distinct()
                    .take(12),
                lastSuccessAt = lastSuccessAt,
                resourceWarnings = prepared.warnings.resourceWarnings(),
                userinfo = userinfo,
                scheme = if (existing != null) existing.scheme else prepared.scheme,
                pendingUpdate = pending,
                lastChanges = if (prepared.resourceRetry) existing?.lastChanges else prepared.changes.takeIf { !it.isEmpty },
                notices = notices,
                webPageUrl = webPageUrl,
                excludeKeywords = existing?.excludeKeywords.orEmpty(),
                userAgentMode = existing?.userAgentMode,
                fetchProxyMode = existing?.fetchProxyMode,
                customUserAgent = existing?.customUserAgent,
                stripInfoNodes = existing?.stripInfoNodes ?: false,
                excludeRegex = existing?.excludeRegex,
                renameRules = existing?.renameRules.orEmpty(),
                suggestedIntervalHours = if (prepared.resourceRetry) existing?.suggestedIntervalHours else prepared.suggestedIntervalHours,
            )
            val others = index.profiles.filter { it.id != prepared.profileId }
            val newProfiles = (others + summary).sortedBy { it.id }
            val newCurrent = if (index.currentId == null || index.currentId == prepared.profileId) prepared.profileId else index.currentId
            store.writeIndex(index.copy(currentId = newCurrent, profiles = newProfiles))
            runCatching { store.pruneRevisions(prepared.profileId, setOfNotNull(prepared.revision, pending?.revision)) }
            if (selection.changed) {
                runCatching { settingsStore.replaceSelections(prepared.profileId, selection.selections) }
            }
            _index.value = ProfileIndex(newCurrent, newProfiles)
            nodePrefs.restorePortableFavorites(prepared.profileId, prepared.config.nodes)
            if (newCurrent == prepared.profileId) _currentConfig.value = effective(prepared.config)
            cleanupCaches()
        }
    }

    /**
     * Reconcile resource warnings on every check. Only subscription fetches replace quota and time.
     * The stored revision and running session stay untouched (PRD §3.3 C: no change, no reconnect).
     */
    suspend fun markUnchanged(outcome: PrepareOutcome.Unchanged) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val index = store.readIndex()
                val id = outcome.profileId
                val current = index.profiles.firstOrNull { it.id == id } ?: return@withLock
                check(outcome.baseRevision == null || current.revision == outcome.baseRevision) { "配置已更改，请重新更新" }
                val newProfiles = index.profiles.map { p ->
                    if (p.id != id) p else {
                        val cleared = if (outcome.clearsPending) p.copy(pendingUpdate = null) else p
                        cleared.copy(
                            lastSuccessAt = outcome.fetchedAt ?: cleared.lastSuccessAt,
                            userinfo = if (outcome.refreshUserinfo) outcome.userinfo else cleared.userinfo,
                            resourceWarnings = if (outcome.pendingKept) cleared.resourceWarnings else outcome.warnings.resourceWarnings(),
                            notices = if (outcome.refreshNotices) outcome.notices else cleared.notices,
                            webPageUrl = outcome.webPageUrl ?: cleared.webPageUrl,
                            suggestedIntervalHours = outcome.suggestedIntervalHours,
                        )
                    }
                }
                store.writeIndex(index.copy(profiles = newProfiles))
                _index.value = ProfileIndex(index.currentId, newProfiles)
                if (outcome.clearsPending) {
                    val p = newProfiles.firstOrNull { it.id == id }
                    if (p != null) {
                        runCatching { store.pruneRevisions(id, setOf(p.revision)) }
                        cleanupCaches()
                    }
                }
            }
        }

    fun isCommitted(prepared: PreparedProfile): Boolean = _index.value.profiles.any {
        it.id == prepared.profileId && it.revision == prepared.revision
    }

    private fun isReferenced(prepared: PreparedProfile): Boolean = _index.value.profiles.any {
        it.id == prepared.profileId &&
            (it.revision == prepared.revision || it.pendingUpdate?.revision == prepared.revision)
    }

    suspend fun discardIfUncommitted(prepared: PreparedProfile) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!isReferenced(prepared)) store.deleteRevision(prepared.profileId, prepared.revision)
        }
    }

    suspend fun deleteProfile(id: String): String? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val index = store.readIndex()
            val remaining = index.profiles.filter { it.id != id }
            val newCurrent = when {
                index.currentId != id -> index.currentId
                remaining.isNotEmpty() -> remaining.first().id
                else -> null
            }
            store.writeIndex(index.copy(currentId = newCurrent, profiles = remaining))
            store.deleteProfile(id)
            runCatching { settingsStore.clearSelections(id) }
            runCatching { policyStore.clearProfile(id) }
            runCatching { nodePrefs.clearProfile(id) }
            _index.value = store.readIndex()
            _currentConfig.value = newCurrent?.let { cid ->
                remaining.firstOrNull { it.id == cid }?.let { store.readConfig(cid, it.revision)?.let(::effective) }
            }
            cleanupCaches()
            newCurrent
        }
    }

    suspend fun renameProfile(id: String, newName: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val name = ProfileStore.sanitizeName(newName, "")
            if (name.isEmpty()) return@withLock false
            val index = store.readIndex()
            val summary = index.profiles.firstOrNull { it.id == id } ?: return@withLock false
            val config = store.readConfig(id, summary.revision) ?: return@withLock false
            store.updateConfigInPlace(id, summary.revision, config.copy(name = name))
            val newProfiles = index.profiles.map { if (it.id == id) it.copy(name = name) else it }
            store.writeIndex(index.copy(profiles = newProfiles))
            _index.value = store.readIndex()
            if (_index.value.currentId == id) _currentConfig.value = effective(config.copy(name = name))
            true
        }
    }

    /**
     * Persists fresh subscription metadata (userinfo, notices, portal URL) observed during a failed
     * refresh without altering the stored revision, working nodes, or lastSuccessAt (v1.9.0).
     */
    suspend fun updateMetadataOnFailure(
        profileId: String,
        userinfo: SubscriptionUserinfo?,
        refreshUserinfo: Boolean,
        notices: List<com.wisp.core.parse.SubscriptionNotice>?,
        webPageUrl: String?,
    ) = withContext(Dispatchers.IO) {
        if (!refreshUserinfo && notices == null && webPageUrl == null) return@withContext
        mutex.withLock {
            val index = store.readIndex()
            if (index.profiles.none { it.id == profileId }) return@withLock
            var changed = false
            val updated = index.profiles.map { p ->
                if (p.id != profileId) p else {
                    val nextInfo = if (refreshUserinfo && userinfo != null) userinfo else p.userinfo
                    val nextNotices = notices ?: p.notices
                    val nextWeb = webPageUrl ?: p.webPageUrl
                    if (nextInfo != p.userinfo || nextNotices != p.notices || nextWeb != p.webPageUrl) {
                        changed = true
                        p.copy(userinfo = nextInfo, notices = nextNotices, webPageUrl = nextWeb)
                    } else p
                }
            }
            if (changed) {
                store.writeIndex(index.copy(profiles = updated))
                _index.value = ProfileIndex(index.currentId, updated)
            }
        }
    }

    /** Updates per-profile exclusion keywords, preprocessing rules, UA and proxy fetch mode (v2.2.0). */
    suspend fun updateProfileOptions(
        profileId: String,
        excludeKeywords: List<String>? = null,
        userAgentMode: String? = null,
        clearUserAgentMode: Boolean = false,
        fetchProxyMode: String? = null,
        clearFetchProxyMode: Boolean = false,
        customUserAgent: String? = null,
        clearCustomUserAgent: Boolean = false,
        stripInfoNodes: Boolean? = null,
        excludeRegex: String? = null,
        clearExcludeRegex: Boolean = false,
        renameRules: List<com.wisp.core.parse.NodeRenameRule>? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val index = store.readIndex()
            if (index.profiles.none { it.id == profileId }) return@withLock false
            val cleanedKeywords = excludeKeywords?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct()
            val cleanedUa = customUserAgent?.replace(Regex("[\\r\\n]"), " ")?.trim()?.take(180)?.takeIf { it.isNotEmpty() }
            val cleanedRegex = excludeRegex?.trim()?.takeIf { it.isNotEmpty() }
            val updated = index.profiles.map { p ->
                if (p.id != profileId) p else p.copy(
                    excludeKeywords = cleanedKeywords ?: p.excludeKeywords,
                    userAgentMode = if (clearUserAgentMode) null else (userAgentMode ?: p.userAgentMode),
                    fetchProxyMode = if (clearFetchProxyMode) null else (fetchProxyMode ?: p.fetchProxyMode),
                    customUserAgent = if (clearCustomUserAgent) null else (cleanedUa ?: p.customUserAgent),
                    stripInfoNodes = stripInfoNodes ?: p.stripInfoNodes,
                    excludeRegex = if (clearExcludeRegex) null else (cleanedRegex ?: p.excludeRegex),
                    renameRules = renameRules ?: p.renameRules,
                )
            }
            store.writeIndex(index.copy(profiles = updated))
            _index.value = ProfileIndex(index.currentId, updated)
            true
        }
    }

    suspend fun setScheme(profileId: String, scheme: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val index = store.readIndex()
            if (index.profiles.none { it.id == profileId }) return@withLock false
            val updated = index.profiles.map { if (it.id == profileId) it.copy(scheme = scheme) else it }
            store.writeIndex(index.copy(profiles = updated))
            _index.value = store.readIndex()
            true
        }
    }

    /** Publish exactly the revision that was compiled, never a replacement with the same profile id. */
    suspend fun setCurrent(profile: CurrentProfile, expectedCurrentId: String?) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val index = store.readIndex()
            val id = profile.summary.id
            val summary = index.profiles.firstOrNull { it.id == id }
            check(index.currentId == expectedCurrentId && summary?.revision == profile.summary.revision) {
                "配置已变更，请重选"
            }
            val config = checkNotNull(store.readConfig(id, profile.summary.revision)) { "配置不可读" }
            val nextConfig = effective(config)
            check(nextConfig.copy(name = profile.config.name) == profile.config) { "节点已变更，请重选" }
            val next = index.copy(currentId = id)
            if (index != next) store.writeIndex(next)
            _index.value = next
            _currentConfig.value = nextConfig
        }
    }

    suspend fun exportConfig(id: String): String? = withContext(Dispatchers.IO) {
        val summary = _index.value.profiles.firstOrNull { it.id == id } ?: return@withContext null
        val config = store.readConfig(id, summary.revision) ?: return@withContext null
        WispJsonImporter.export(config, stripSourceUrl = true)
    }

    /**
     * Persists one validated background update for a running profile without touching the running
     * revision or session. Only the latest pending revision is kept; its resources stay referenced.
     */
    suspend fun stagePending(prepared: PreparedProfile, requiresConfirmation: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val index = _index.value
            val summary = index.profiles.firstOrNull { it.id == prepared.profileId } ?: return@withLock false
            if (prepared.baseRevision != null && summary.revision != prepared.baseRevision) return@withLock false
            if (!store.revisionExists(prepared.profileId, prepared.revision)) return@withLock false
            val pending = PendingUpdate(
                revision = prepared.revision,
                createdAt = Instant.now().toString(),
                changes = prepared.changes,
                warnings = prepared.warnings,
                fetchedAt = prepared.fetchedAt,
                requiresConfirmation = requiresConfirmation,
            )
            val lastSuccessAt = prepared.fetchedAt ?: summary.lastSuccessAt
            val userinfo = if (prepared.refreshUserinfo) prepared.userinfo else summary.userinfo
            val notices = if (prepared.refreshNotices) prepared.notices else summary.notices
            val webPageUrl = prepared.webPageUrl ?: summary.webPageUrl
            val updated = summary.copy(
                pendingUpdate = pending,
                suggestedIntervalHours = prepared.suggestedIntervalHours,
                lastSuccessAt = lastSuccessAt ?: summary.lastSuccessAt,
                userinfo = userinfo,
                notices = notices,
                webPageUrl = webPageUrl,
            )
            val newProfiles = index.profiles.map { if (it.id == summary.id) updated else it }
            store.writeIndex(index.copy(profiles = newProfiles))
            runCatching { store.pruneRevisions(summary.id, setOf(summary.revision, prepared.revision)) }
            _index.value = store.readIndex()
            cleanupCaches()
            true
        }
    }

    /** Applies the staged revision after the caller re-validated it; clears pending atomically. */
    suspend fun promotePending(profileId: String, expectedRevision: String, confirmed: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val index = _index.value
            val summary = index.profiles.firstOrNull { it.id == profileId } ?: return@withLock false
            val pending = summary.pendingUpdate ?: return@withLock false
            if (pending.revision != expectedRevision || (pending.requiresConfirmation && !confirmed)) return@withLock false
            val stored = store.readConfig(profileId, expectedRevision) ?: return@withLock false
            val config = if (stored.name == summary.name) stored else stored.copy(name = summary.name).also {
                store.updateConfigInPlace(profileId, expectedRevision, it)
            }
            val updated = summary.copy(
                revision = expectedRevision,
                updatedAt = config.updatedAt,
                nodes = config.nodes.size,
                groups = config.groups.size,
                rules = config.rules.size,
                ruleSets = config.ruleSets.size,
                warningCount = pending.warnings.count { it.severity == Diagnostic.SEV_WARNING },
                importWarnings = pending.warnings
                    .filter { it.severity == Diagnostic.SEV_WARNING }
                    .map { "[${it.code}] ${it.message}" }
                    .distinct()
                    .take(12),
                resourceWarnings = pending.warnings.resourceWarnings(),
                pendingUpdate = null,
                lastChanges = pending.changes.takeIf { !it.isEmpty } ?: summary.lastChanges,
            )
            val newProfiles = index.profiles.map { if (it.id == profileId) updated else it }
            store.writeIndex(index.copy(profiles = newProfiles))
            runCatching { store.pruneRevisions(profileId, setOf(expectedRevision)) }
            _index.value = store.readIndex()
            nodePrefs.restorePortableFavorites(profileId, config.nodes)
            if (_index.value.currentId == profileId) _currentConfig.value = effective(config)
            cleanupCaches()
            true
        }
    }

    suspend fun clearPending(profileId: String, revision: String? = null): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val index = _index.value
            val summary = index.profiles.firstOrNull { it.id == profileId } ?: return@withLock false
            val pending = summary.pendingUpdate ?: return@withLock false
            if (revision != null && pending.revision != revision) return@withLock false
            val newProfiles = index.profiles.map { if (it.id == profileId) it.copy(pendingUpdate = null) else it }
            store.writeIndex(index.copy(profiles = newProfiles))
            runCatching { store.pruneRevisions(profileId, setOf(summary.revision)) }
            _index.value = store.readIndex()
            cleanupCaches()
            true
        }
    }

    /** Reads the staged pending revision (raw config + manifest) if it still exists. */
    suspend fun loadPending(profileId: String): PendingPayload? = withContext(Dispatchers.IO) {
        val summary = _index.value.profiles.firstOrNull { it.id == profileId } ?: return@withContext null
        val pending = summary.pendingUpdate ?: return@withContext null
        val config = store.readConfig(profileId, pending.revision) ?: return@withContext null
        val manifest = store.readManifest(profileId, pending.revision)
        PendingPayload(profileId, config.copy(name = summary.name), manifest, pending)
    }

    /** Re-publishes the effective config after node prefs change (alias / local edit). */
    suspend fun refreshEffective() = withContext(Dispatchers.IO) {
        val index = _index.value
        _currentConfig.value = index.currentId?.let { id ->
            index.profiles.firstOrNull { it.id == id }?.let { store.readConfig(id, it.revision)?.let(::effective) }
        }
    }

    /** Compiles a stored/prepared config against its resource manifest. */
    suspend fun compileRuntime(
        config: WispConfig,
        manifest: List<CachedResource>,
        mode: ProxyMode,
        settings: EffectiveSettings,
        selections: Map<String, String>,
        slot: RuntimeSlot = RuntimeSlot.FIRST,
        scheme: String? = null,
        policy: ProfilePolicy? = null,
        adSettings: AdSettings? = null,
        temporaryRules: List<com.wisp.core.policy.TemporaryException>? = null,
        globalPolicy: ProfilePolicy? = null,
        customRuleSets: List<com.wisp.core.policy.CustomRuleSet>? = null,
        sceneAppOverrides: Map<String, String> = emptyMap(),
        sceneName: String? = null,
        remappedNodeIds: Map<String, String> = emptyMap(),
        candidateState: PolicyState? = null,
    ): CompiledRuntime = compileWith(
        config, manifest, mode, settings, selections, slot,
        scheme = scheme, policy = policy, adSettings = adSettings,
        temporaryRules = temporaryRules, globalPolicy = globalPolicy,
        customRuleSets = customRuleSets, sceneAppOverrides = sceneAppOverrides, sceneName = sceneName,
        remappedNodeIds = remappedNodeIds, candidateState = candidateState,
    )

    /** Only for an inactive slot: never overwrite the current service's rules or cache. */
    suspend fun writeRuntimeFiles(compiled: CompiledRuntime) = withContext(Dispatchers.IO) {
        val root = java.io.File(store.filesDir, compiled.slot.path).canonicalFile
        check(root.isDirectory || root.mkdirs()) { "无法创建运行目录" }
        val cache = root.resolve("selector.db")
        check(!cache.exists() || cache.delete()) { "无法清理旧选择缓存" }
        for ((rel, bytes) in compiled.ruleSetFiles) {
            val dest = java.io.File(store.filesDir, rel).canonicalFile
            check(dest.parentFile == root.resolve("rule_sets")) { "非法的规则文件路径" }
            dest.parentFile?.mkdirs()
            dest.writeBytes(bytes)
        }
    }

    private suspend fun compileWith(
        config: WispConfig,
        manifest: List<CachedResource>,
        mode: ProxyMode,
        settings: EffectiveSettings,
        selections: Map<String, String>,
        slot: RuntimeSlot,
        scheme: String? = null,
        policy: ProfilePolicy? = null,
        adSettings: AdSettings? = null,
        temporaryRules: List<com.wisp.core.policy.TemporaryException>? = null,
        globalPolicy: ProfilePolicy? = null,
        customRuleSets: List<com.wisp.core.policy.CustomRuleSet>? = null,
        sceneAppOverrides: Map<String, String> = emptyMap(),
        sceneName: String? = null,
        remappedNodeIds: Map<String, String> = emptyMap(),
        candidateState: PolicyState? = null,
    ): CompiledRuntime = withContext(Dispatchers.Default) {
        val entries = resources.readEntries(manifest)
        val geoip = LinkedHashMap<String, ByteArray>()
        val geosite = LinkedHashMap<String, ByteArray>()
        val ruleSets = LinkedHashMap<String, String>()
        val ruleSetBinary = LinkedHashMap<String, ByteArray>()
        for ((entry, bytes) in entries) {
            when (entry.kind) {
                SummaryFields.KIND_GEOIP -> geoip[entry.key] = bytes
                SummaryFields.KIND_GEOSITE -> geosite[entry.key] = bytes
                SummaryFields.KIND_RULESET -> entry.ruleSetId?.let { id ->
                    if (entry.format == com.wisp.core.model.RuleSet.FORMAT_SRS) ruleSetBinary[id] = bytes
                    else ruleSets[id] = bytes.toString(Charsets.UTF_8)
                }
            }
        }
        // A candidate may still roll back. Project the new IDs without mutating the live stores.
        val bindings = (candidateState ?: policyStore.current()).remapNodeIds(config.id, remappedNodeIds)
        val effectiveCustomSets = (customRuleSets ?: bindings.customRuleSets)
            .filter { it.profileId == null || it.profileId == config.id }
        val customBlobs = customRuleSetService?.readVerifiedBlobs(
            effectiveCustomSets, MAX_COMPILED_RESOURCE_BYTES - entries.sumOf { it.second.size },
        )
        val effectivePolicy = policy ?: bindings.policyFor(config.id)
        val attachedResolution = resolveAttachedNodesSync(config.id, effectivePolicy.attachedNodes)
        val effectiveScheme = scheme ?: _index.value.profiles.firstOrNull { it.id == config.id }?.scheme
        val appliedConfig = config.withNodePrefs(nodePrefs.prefsFor(config.id).remapPrefs(remappedNodeIds))
        val (customGroupsResolution, proxyChainsResolution) = resolveOrchestrationSync(
            config.id, appliedConfig, bindings.customGroups, bindings.proxyChains,
        )
        val effectiveSettings = if (settings.dnsMappings.isEmpty() && bindings.dnsMappings.isNotEmpty()) {
            settings.copy(dnsMappings = bindings.dnsMappings)
        } else settings
        val result: CompileResult = Compiler.compile(
            config = appliedConfig,
            mode = mode,
            settings = effectiveSettings,
            selections = selections,
            resources = ResourceSnapshot(
                workDirRel = slot.path,
                geoipFiles = geoip,
                geositeFiles = geosite,
                ruleSetContents = ruleSets,
                ruleSetBinary = ruleSetBinary,
                customRuleSetBinary = customBlobs?.binary.orEmpty(),
                customRuleSetContents = customBlobs?.source.orEmpty(),
            ),
            policy = effectivePolicy,
            adSettings = adSettings ?: bindings.adSettings,
            scheme = effectiveScheme,
            temporaryRules = temporaryRules ?: temporaryRuleStore?.activeFor(config.id).orEmpty(),
            globalPolicy = globalPolicy ?: bindings.global,
            customRuleSets = effectiveCustomSets,
            sceneAppOverrides = sceneAppOverrides,
            sceneName = sceneName,
            attachedNodes = attachedResolution,
            customGroups = customGroupsResolution,
            servicePolicies = bindings.activeServicePolicies(config.id),
            serviceCatalog = com.wisp.core.policy.BundledServiceCatalog.data,
            proxyChains = proxyChainsResolution,
        )
        CompiledRuntime(
            appliedConfig, slot, result.configJson, result.ruleSetFiles,
            result.warnings, result.appliedPolicy, attachedResolution, customGroupsResolution, proxyChainsResolution,
        )
    }

    fun reportFor(prepared: PreparedProfile): ImportReport = ImportReport(
        ok = true,
        profileId = prepared.profileId,
        counts = ImportCounts.of(prepared.config),
        warnings = prepared.warnings,
        errors = emptyList(),
        changes = prepared.changes,
    )
}
