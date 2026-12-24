package com.wisp.app.data

import com.wisp.core.compile.CompileResult
import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.compile.ResourceSnapshot
import com.wisp.core.convert.Normalizer
import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.ImportCounts
import com.wisp.core.model.ImportReport
import com.wisp.core.model.ProfileSource
import com.wisp.core.model.ResourceKind
import com.wisp.core.model.WispConfig
import com.wisp.core.model.WispJson
import com.wisp.core.policy.AdSettings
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

data class CompiledRuntime(
    val slot: RuntimeSlot,
    val configJson: String,
    val ruleSetFiles: Map<String, ByteArray>,
    val warnings: List<Diagnostic>,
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
    ) : PrepareOutcome()
    data class Failed(val errors: List<Diagnostic>, val warnings: List<Diagnostic> = emptyList()) : PrepareOutcome()
}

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
    private val settingsStore: SettingsStore,
    private val policyStore: PolicyStore,
    private val kernelCheck: suspend (String) -> Unit,
) {
    private val mutex = Mutex()
    private val _index = MutableStateFlow(ProfileIndex())
    val index: StateFlow<ProfileIndex> = _index.asStateFlow()
    private val _currentConfig = MutableStateFlow<WispConfig?>(null)
    val currentConfig: StateFlow<WispConfig?> = _currentConfig.asStateFlow()

    fun exportsDir() = store.exportsDir()

    private fun error(code: String, where: String, message: String) =
        Diagnostic(code, where, Redactor.sanitize(message), Diagnostic.SEV_ERROR)

    private fun warn(code: String, where: String, message: String) =
        Diagnostic(code, where, Redactor.sanitize(message), Diagnostic.SEV_WARNING)

    suspend fun initialize() = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching { store.cleanupOnStartup() }
            val index = store.readIndex()
            _index.value = index
            _currentConfig.value = index.currentId?.let { id ->
                index.profiles.firstOrNull { it.id == id }?.let { store.readConfig(id, it.revision) }
            }
            runCatching {
                val manifests = index.profiles.map { store.readManifest(it.id, it.revision) }
                store.cleanupUnreferencedCache(manifests)
            }
        }
    }

    suspend fun reloadState() = withContext(Dispatchers.IO) {
        val index = store.readIndex()
        _index.value = index
        _currentConfig.value = index.currentId?.let { id ->
            index.profiles.firstOrNull { it.id == id }?.let { store.readConfig(id, it.revision) }
        }
    }

    fun currentProfileSync(): CurrentProfile? {
        val index = _index.value
        val id = index.currentId ?: return null
        val summary = index.profiles.firstOrNull { it.id == id } ?: return null
        val config = store.readConfig(id, summary.revision) ?: return null
        val manifest = store.readManifest(id, summary.revision)
        return CurrentProfile(summary, config, manifest)
    }

    suspend fun loadProfile(id: String): CurrentProfile? = withContext(Dispatchers.IO) {
        val summary = _index.value.profiles.firstOrNull { it.id == id } ?: return@withContext null
        val config = store.readConfig(id, summary.revision) ?: return@withContext null
        val manifest = store.readManifest(id, summary.revision)
        CurrentProfile(summary, config, manifest)
    }

    suspend fun loadCurrent(): CurrentProfile? = withContext(Dispatchers.IO) { currentProfileSync() }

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
        val scheme = if (preserveScheme) fixedScheme else if (outcome.explicitMatch) Scheme.ORIGINAL else Scheme.SMART

        // Referenced rule sets can change even when the subscription itself is byte-identical.
        // Smart scheme uses bundled domestic data and its own DNS exception, so geosite-cn is not required.
        val needs = if (scheme == Scheme.SMART && BundledPolicyData.data.hasDomesticDomains) {
            outcome.resourceNeeds.filterNot { it.kind == ResourceKind.GEOSITE && it.key == "cn" }
        } else outcome.resourceNeeds
        val resolved = resources.resolve(needs, previousManifest)
        val warnings = (providerWarnings + outcome.warnings + resolved.warnings).toMutableList()
        if (replacementEquivalent(previousConfig, config, fetchedAt) && resolved.entries.toSet() == previousManifest.toSet()) {
            return PrepareOutcome.Unchanged(profileId, fetchedAt, userinfo, refreshUserinfo, warnings)
        }

        return checkAndStage(config, profileId, resolved, warnings, userinfo, refreshUserinfo, scheme = scheme)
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
    ): PrepareOutcome {
        val settings = settingsStore.current()
        // Validate the profile independently of a temporarily empty device allowlist.
        val effective = SettingsResolver.effectiveSettings(config, settings).copy(perAppMode = com.wisp.core.compile.PerAppMode.ALL)
        val cleaned = SettingsResolver.cleanSelections(config, settings.savedSelections[profileId].orEmpty())
        val compiled = compileWith(config, resolved.entries, ProxyMode.RULE, effective, cleaned.selections, RuntimeSlot.VERIFY, scheme = scheme)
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
    ): PrepareOutcome {
        return withContext(Dispatchers.Default) {
            parseAndResolve(
                text, profileId, name, sourceUrl, previousManifest,
                previousConfig, fetchedAt, userinfo, refreshUserinfo, fixedScheme, preserveScheme,
            )
        }
    }

    suspend fun prepareUpdate(id: String, replacementText: String?): PrepareOutcome = mutex.withLock {
        val index = _index.value
        val summary = index.profiles.firstOrNull { it.id == id }
            ?: return@withLock PrepareOutcome.Failed(listOf(error(Codes.E_APP_003, "profiles", "配置不存在")))
        val previousConfig = withContext(Dispatchers.IO) { store.readConfig(id, summary.revision) }
            ?: return@withLock PrepareOutcome.Failed(listOf(error(Codes.E_APP_003, "profiles", "当前配置内容不可读")))
        val previousManifest = withContext(Dispatchers.IO) { store.readManifest(id, summary.revision) }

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
            text, id, name, summary.sourceUrl, previousManifest,
            previousConfig = previousConfig, fetchedAt = fetchedAt,
            userinfo = userinfo, refreshUserinfo = refreshUserinfo,
            fixedScheme = summary.scheme, preserveScheme = true,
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
            return@withLock PrepareOutcome.Unchanged(id, null, null, false, warnings)
        }
        withContext(Dispatchers.Default) {
            checkAndStage(config, id, resolved, warnings, resourceRetry = true, scheme = summary.scheme)
        }
    }

    /** Links a prepared revision in index.json atomically. */
    suspend fun promote(prepared: PreparedProfile, selection: SelectionResult) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val index = store.readIndex()
            val existing = index.profiles.firstOrNull { it.id == prepared.profileId }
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
                scheme = if (prepared.scheme != null) prepared.scheme else existing?.scheme,
            )
            val others = index.profiles.filter { it.id != prepared.profileId }
            val newProfiles = (others + summary).sortedBy { it.id }
            val newCurrent = if (index.currentId == null || index.currentId == prepared.profileId) prepared.profileId else index.currentId
            store.writeIndex(index.copy(currentId = newCurrent, profiles = newProfiles))
            runCatching { store.pruneRevisions(prepared.profileId, prepared.revision) }
            if (selection.changed) {
                runCatching { settingsStore.replaceSelections(prepared.profileId, selection.selections) }
            }
            _index.value = ProfileIndex(newCurrent, newProfiles)
            if (newCurrent == prepared.profileId) _currentConfig.value = prepared.config
            runCatching {
                val manifests = _index.value.profiles.map { store.readManifest(it.id, it.revision) }
                store.cleanupUnreferencedCache(manifests)
            }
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
                if (index.profiles.none { it.id == id }) return@withLock
                val newProfiles = index.profiles.map { p ->
                    if (p.id != id) p else p.copy(
                        lastSuccessAt = outcome.fetchedAt ?: p.lastSuccessAt,
                        userinfo = if (outcome.refreshUserinfo) outcome.userinfo else p.userinfo,
                        resourceWarnings = outcome.warnings.resourceWarnings(),
                    )
                }
                store.writeIndex(index.copy(profiles = newProfiles))
                _index.value = ProfileIndex(index.currentId, newProfiles)
            }
        }

    fun isCommitted(prepared: PreparedProfile): Boolean = _index.value.profiles.any {
        it.id == prepared.profileId && it.revision == prepared.revision
    }

    suspend fun discardIfUncommitted(prepared: PreparedProfile) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!isCommitted(prepared)) store.deleteRevision(prepared.profileId, prepared.revision)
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
            _index.value = store.readIndex()
            _currentConfig.value = newCurrent?.let { cid ->
                remaining.firstOrNull { it.id == cid }?.let { store.readConfig(cid, it.revision) }
            }
            runCatching {
                val manifests = _index.value.profiles.map { store.readManifest(it.id, it.revision) }
                store.cleanupUnreferencedCache(manifests)
            }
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
            if (_index.value.currentId == id) _currentConfig.value = config.copy(name = name)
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

    suspend fun setCurrent(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val index = store.readIndex()
            check(index.profiles.any { it.id == id }) { "配置不存在" }
            if (index.currentId != id) store.writeIndex(index.copy(currentId = id))
            _index.value = store.readIndex()
            _currentConfig.value = index.profiles.firstOrNull { it.id == id }?.let { store.readConfig(id, it.revision) }
        }
    }

    suspend fun exportConfig(id: String): String? = withContext(Dispatchers.IO) {
        val summary = _index.value.profiles.firstOrNull { it.id == id } ?: return@withContext null
        val config = store.readConfig(id, summary.revision) ?: return@withContext null
        WispJsonImporter.export(config, stripSourceUrl = true)
    }

    /** Compiles a stored/prepared config against its resource manifest. */
    suspend fun compileRuntime(
        config: WispConfig,
        manifest: List<CachedResource>,
        mode: ProxyMode,
        settings: EffectiveSettings,
        selections: Map<String, String>,
        slot: RuntimeSlot = RuntimeSlot.FIRST,
    ): CompiledRuntime = compileWith(config, manifest, mode, settings, selections, slot)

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
        val effectiveScheme = scheme ?: _index.value.profiles.firstOrNull { it.id == config.id }?.scheme
        val result: CompileResult = Compiler.compile(
            config = config,
            mode = mode,
            settings = settings,
            selections = selections,
            resources = ResourceSnapshot(
                workDirRel = slot.path,
                geoipFiles = geoip,
                geositeFiles = geosite,
                ruleSetContents = ruleSets,
            ),
            policy = policy ?: policyStore.policyFor(config.id),
            adSettings = adSettings ?: policyStore.adSettings(),
            scheme = effectiveScheme,
        )
        CompiledRuntime(slot, result.configJson, result.ruleSetFiles, result.warnings)
    }

    fun reportFor(prepared: PreparedProfile): ImportReport = ImportReport(
        ok = true,
        profileId = prepared.profileId,
        counts = ImportCounts.of(prepared.config),
        warnings = prepared.warnings,
        errors = emptyList(),
    )
}
