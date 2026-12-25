package com.wisp.app.data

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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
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
    ) : PrepareOutcome()
    data class Failed(val errors: List<Diagnostic>, val warnings: List<Diagnostic> = emptyList()) : PrepareOutcome()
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

    private suspend fun loadProviders(text: String): Pair<Map<String, String>, List<Diagnostic>> {
        val refs = runCatching { ClashImporter.listProxyProviderRefs(text) }.getOrDefault(emptyList())
        if (refs.isEmpty()) return emptyMap<String, String>() to emptyList()
        val warnings = mutableListOf<Diagnostic>()
        val semaphore = Semaphore(4)
        val loaded = coroutineScope {
            refs.map { ref ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        val content = try {
                            http.fetchSubscription(ref.url)
                        } catch (_: Throwable) {
                            null
                        }
                        ref.name to content
                    }
                }
            }.awaitAll()
        }
        val map = LinkedHashMap<String, String>()
        for ((name, content) in loaded) {
            if (content != null) {
                map[name] = content
            } else {
                warnings += warn(Codes.W_IMPORT_RESOURCE_SKIPPED, "proxy-providers.$name", "节点来源加载失败，已跳过：$name")
            }
        }
        return map to warnings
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
    ): PrepareOutcome {
        val format = ProfileParser.detect(text)
        var providerWarnings: List<Diagnostic> = emptyList()
        var providers: Map<String, String> = emptyMap()
        if (format == ProfileParser.Format.CLASH_YAML) {
            val (map, warnings) = loadProviders(text)
            providers = map
            providerWarnings = warnings
        }
        val now = Instant.now().toString()
        val outcome = ProfileParser.parse(text, profileId, name, now, sourceUrl, providers)
        val parsedConfig = outcome.config
        if (!outcome.ok || parsedConfig == null) {
            return PrepareOutcome.Failed(outcome.errors.ifEmpty { listOf(error(Codes.E_IMPORT_001, "input", "导入失败")) }, providerWarnings + outcome.warnings)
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
        val warnings = (providerWarnings + outcome.warnings + resolved.warnings).toMutableList()
        val sameAsCurrent = previousConfig != null &&
            replacementEquivalent(previousConfig, config, fetchedAt) &&
            resolved.entries.toSet() == currentManifest.toSet()
        if (sameAsCurrent) {
            return PrepareOutcome.Unchanged(
                profileId, fetchedAt, userinfo, refreshUserinfo, warnings,
                clearsPending = pendingConfig != null, baseRevision = baseRevision,
            )
        }
        val sameAsPending = !applyIfPending && pendingConfig != null &&
            replacementEquivalent(pendingConfig, config, fetchedAt) &&
            resolved.entries.toSet() == pendingManifest.toSet()
        if (sameAsPending) {
            return PrepareOutcome.Unchanged(
                profileId, fetchedAt, userinfo, refreshUserinfo, warnings,
                pendingKept = true, baseRevision = baseRevision,
            )
        }
        val changes = if (previousConfig != null) ConfigDiff.between(previousConfig, config) else ChangeSummary()
        return checkAndStage(
            config, profileId, resolved, warnings, userinfo, refreshUserinfo,
            scheme = scheme, changes = changes, baseRevision = baseRevision, fetchedAt = fetchedAt,
            previousConfig = previousConfig,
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
    ): PrepareOutcome {
        val settings = settingsStore.current()
        // Validate the profile independently of a temporarily empty device allowlist.
        val effective = SettingsResolver.effectiveSettings(config, settings).copy(perAppMode = com.wisp.core.compile.PerAppMode.ALL)
        val cleaned = SettingsResolver.cleanSelections(config, settings.savedSelections[profileId].orEmpty(), previousConfig)
        val compiled = compileWith(
            config, resolved.entries, ProxyMode.RULE, effective, cleaned.selections, RuntimeSlot.VERIFY,
            scheme = scheme, remappedNodeIds = cleaned.remappedNodeIds,
        )
        val checkError = try {
            writeRuntimeFiles(compiled)
            kernelCheck(compiled.configJson)
            null
        } catch (t: Throwable) {
            t
        } finally {
            withContext(Dispatchers.IO) {
                runCatching { java.io.File(store.filesDir, RuntimeSlot.VERIFY.path).deleteRecursively() }
            }
        }
        if (checkError != null) {
            return PrepareOutcome.Failed(
                listOf(error(Codes.E_CORE_002, "kernel", "配置未通过内核检查：${checkError.message ?: checkError.javaClass.simpleName}")),
                warnings + compiled.warnings,
            )
        }
        warnings += compiled.warnings

        val revision = ProfileStore.newRevision()
        try {
            withContext(Dispatchers.IO) {
                store.writeRevision(profileId, revision, config, resolved.entries)
            }
        } catch (t: Throwable) {
            return PrepareOutcome.Failed(
                listOf(error(Codes.E_APP_003, "storage", "配置写入失败：${t.message ?: "存储错误"}")),
                warnings,
            )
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

    suspend fun prepareNew(
        text: String,
        requestedName: String?,
        sourceUrl: String?,
        userinfo: SubscriptionUserinfo? = null,
        refreshUserinfo: Boolean = false,
    ): PrepareOutcome = mutex.withLock {
        val fallbackName = "配置 ${_index.value.profiles.size + 1}"
        val name = ProfileStore.sanitizeName(requestedName, fallbackName)
        val profileId = ProfileStore.newProfileId()
        prepareLocked(
            text, profileId, name, sourceUrl, emptyList(),
            userinfo = userinfo, refreshUserinfo = refreshUserinfo,
            fixedScheme = null, preserveScheme = false,
        )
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
    ): PrepareOutcome {
        return withContext(Dispatchers.Default) {
            parseAndResolve(
                text, profileId, name, sourceUrl, previousManifest,
                previousConfig, fetchedAt, userinfo, refreshUserinfo, fixedScheme, preserveScheme,
                currentManifest, pendingConfig, pendingManifest, baseRevision, applyIfPending,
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

        var text: String
        var fetchedAt: String? = null
        var userinfo: SubscriptionUserinfo? = null
        var refreshUserinfo = false
        if (replacementText != null) {
            text = replacementText
        } else {
            val url = summary.sourceUrl
                ?: return@withLock PrepareOutcome.Failed(
                    listOf(error(Codes.E_SUB_005, "subscription", "该配置没有订阅地址，请重新选择文件或粘贴内容")),
                )
            try {
                val response = http.fetchSubscriptionWithHeader(url)
                text = response.text
                fetchedAt = Instant.now().toString()
                refreshUserinfo = true
                userinfo = SubscriptionUserinfo.parse(response.userinfoHeader)
            } catch (e: SubFetchException) {
                return@withLock PrepareOutcome.Failed(listOf(Diagnostic(e.code, "subscription", e.message ?: "订阅更新失败", Diagnostic.SEV_ERROR)))
            } catch (e: Throwable) {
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
            // A manual refresh must apply even when the server still returns the staged bytes.
            pendingConfig = pendingConfig, pendingManifest = pendingManifest, applyIfPending = applyIfPending,
            baseRevision = summary.revision,
        )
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
            check(prepared.baseRevision == null || prepared.baseRevision == existing?.revision) { "配置已更改，请重新更新" }
            // Retrying the live rules must not discard a separately staged subscription.
            val pending = existing?.pendingUpdate?.takeIf { prepared.resourceRetry }
            val lastSuccessAt = when {
                prepared.resourceRetry -> existing?.lastSuccessAt ?: prepared.config.updatedAt
                else -> Instant.now().toString()
            }
            val userinfo = if (prepared.refreshUserinfo) prepared.userinfo else existing?.userinfo
            val summary = ProfileSummary(
                id = prepared.profileId,
                name = prepared.config.name,
                updatedAt = prepared.config.updatedAt,
                sourceKind = prepared.config.source.kind,
                sourceUrl = prepared.config.source.url,
                sourceHost = hostOfUrl(prepared.config.source.url),
                nodes = prepared.config.nodes.size,
                groups = prepared.config.groups.size,
                rules = prepared.config.rules.size,
                ruleSets = prepared.config.ruleSets.size,
                revision = prepared.revision,
                warningCount = prepared.warnings.count { it.severity == Diagnostic.SEV_WARNING },
                lastSuccessAt = lastSuccessAt,
                resourceWarnings = prepared.warnings.resourceWarnings(),
                userinfo = userinfo,
                scheme = if (existing != null) existing.scheme else prepared.scheme,
                pendingUpdate = pending,
                lastChanges = if (prepared.resourceRetry) existing?.lastChanges else prepared.changes.takeIf { !it.isEmpty },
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
    suspend fun stagePending(prepared: PreparedProfile): Boolean = withContext(Dispatchers.IO) {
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
            )
            val lastSuccessAt = prepared.fetchedAt ?: summary.lastSuccessAt
            val userinfo = if (prepared.refreshUserinfo) prepared.userinfo else summary.userinfo
            val updated = summary.copy(
                pendingUpdate = pending,
                lastSuccessAt = lastSuccessAt ?: summary.lastSuccessAt,
                userinfo = userinfo,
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
    suspend fun promotePending(profileId: String, expectedRevision: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val index = _index.value
            val summary = index.profiles.firstOrNull { it.id == profileId } ?: return@withLock false
            val pending = summary.pendingUpdate ?: return@withLock false
            if (pending.revision != expectedRevision) return@withLock false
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
                resourceWarnings = pending.warnings.resourceWarnings(),
                pendingUpdate = null,
                lastChanges = pending.changes.takeIf { !it.isEmpty } ?: summary.lastChanges,
            )
            val newProfiles = index.profiles.map { if (it.id == profileId) updated else it }
            store.writeIndex(index.copy(profiles = newProfiles))
            runCatching { store.pruneRevisions(profileId, setOf(expectedRevision)) }
            _index.value = store.readIndex()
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
    ): CompiledRuntime = compileWith(
        config, manifest, mode, settings, selections, slot,
        scheme = scheme, policy = policy, adSettings = adSettings,
        temporaryRules = temporaryRules, globalPolicy = globalPolicy,
        customRuleSets = customRuleSets, sceneAppOverrides = sceneAppOverrides, sceneName = sceneName,
        remappedNodeIds = remappedNodeIds,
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
    ): CompiledRuntime = withContext(Dispatchers.Default) {
        val entries = resources.readEntries(manifest)
        val geoip = LinkedHashMap<String, ByteArray>()
        val geosite = LinkedHashMap<String, ByteArray>()
        val ruleSets = LinkedHashMap<String, String>()
        for ((entry, bytes) in entries) {
            when (entry.kind) {
                SummaryFields.KIND_GEOIP -> geoip[entry.key] = bytes
                SummaryFields.KIND_GEOSITE -> geosite[entry.key] = bytes
                SummaryFields.KIND_RULESET -> entry.ruleSetId?.let { ruleSets[it] = bytes.toString(Charsets.UTF_8) }
            }
        }
        // A candidate may still roll back. Project the new IDs without mutating the live stores.
        val bindings = policyStore.current().remapNodeIds(config.id, remappedNodeIds)
        val effectiveCustomSets = (customRuleSets ?: bindings.customRuleSets)
            .filter { it.profileId == null || it.profileId == config.id }
        val customBlobs = customRuleSetService?.readVerifiedBlobs(effectiveCustomSets)
        val effectivePolicy = policy ?: bindings.policyFor(config.id)
        val attachedResolution = resolveAttachedNodesSync(config.id, effectivePolicy.attachedNodes)
        val effectiveScheme = scheme ?: _index.value.profiles.firstOrNull { it.id == config.id }?.scheme
        val appliedConfig = config.withNodePrefs(nodePrefs.prefsFor(config.id).remapPrefs(remappedNodeIds))
        val result: CompileResult = Compiler.compile(
            config = appliedConfig,
            mode = mode,
            settings = settings,
            selections = selections,
            resources = ResourceSnapshot(
                workDirRel = slot.path,
                geoipFiles = geoip,
                geositeFiles = geosite,
                ruleSetContents = ruleSets,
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
        )
        CompiledRuntime(appliedConfig, slot, result.configJson, result.ruleSetFiles, result.warnings, result.appliedPolicy, attachedResolution)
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
