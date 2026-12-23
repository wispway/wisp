package com.wisp.app.data

import com.wisp.core.compile.CompileResult
import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.compile.ResourceSnapshot
import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.ImportCounts
import com.wisp.core.model.ImportReport
import com.wisp.core.model.ProfileSource
import com.wisp.core.model.ResourceKind
import com.wisp.core.model.WispConfig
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

data class CompiledRuntime(
    val configJson: String,
    val ruleSetFiles: Map<String, ByteArray>,
    val warnings: List<Diagnostic>,
)

data class PreparedProfile(
    val profileId: String,
    val revision: String,
    val config: WispConfig,
    val manifest: List<CachedResource>,
    val warnings: List<Diagnostic>,
    val isUpdate: Boolean,
    val cleanedSelections: Map<String, String>,
    val selectionsChanged: Boolean,
)

sealed class PrepareOutcome {
    data class Ready(val prepared: PreparedProfile) : PrepareOutcome()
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
        cleanedSelections: Map<String, String>,
        selectionsChanged: Boolean,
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

        val resolved = resources.resolve(outcome.resourceNeeds, previousManifest)
        val warnings = (providerWarnings + outcome.warnings + resolved.warnings).toMutableList()

        val settings = settingsStore.current()
        val effective = SettingsResolver.effectiveSettings(config, settings, packageFilter = null, selfPackage = null)
        val compiled = compileWith(config, resolved.entries, ProxyMode.RULE, effective, cleanedSelections, VERIFY_DIR_REL)
        val checkError = try {
            writeRuntimeFiles(compiled)
            kernelCheck(compiled.configJson)
            null
        } catch (t: Throwable) {
            t
        } finally {
            withContext(Dispatchers.IO) {
                runCatching { java.io.File(store.filesDir, VERIFY_DIR_REL).deleteRecursively() }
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
                isUpdate = false,
                cleanedSelections = cleanedSelections,
                selectionsChanged = selectionsChanged,
            ),
        )
    }

    private suspend fun cleanSelectionsFor(config: WispConfig, profileId: String): SelectionResult {
        val settings = settingsStore.current()
        return SettingsResolver.cleanSelections(config, settings.savedSelections[profileId].orEmpty())
    }

    suspend fun prepareNew(text: String, requestedName: String?, sourceUrl: String?): PrepareOutcome = mutex.withLock {
        val fallbackName = "配置 ${_index.value.profiles.size + 1}"
        val name = ProfileStore.sanitizeName(requestedName, fallbackName)
        val profileId = ProfileStore.newProfileId()
        prepareLocked(text, profileId, name, sourceUrl, emptyList(), emptyMap(), false)
    }

    private suspend fun prepareLocked(
        text: String,
        profileId: String,
        name: String,
        sourceUrl: String?,
        previousManifest: List<CachedResource>,
        cleanedSelections: Map<String, String>,
        selectionsChanged: Boolean,
    ): PrepareOutcome {
        val outcome = parseAndResolve(text, profileId, name, sourceUrl, previousManifest, cleanedSelections, selectionsChanged)
        if (outcome is PrepareOutcome.Ready) {
            // Import format does not pre-clean selections for new profiles; update path performs its own cleanup.
        }
        return outcome
    }

    suspend fun prepareUpdate(id: String, replacementText: String?): PrepareOutcome = mutex.withLock {
        val index = _index.value
        val summary = index.profiles.firstOrNull { it.id == id }
            ?: return@withLock PrepareOutcome.Failed(listOf(error(Codes.E_APP_003, "profiles", "配置不存在")))
        val existing = withContext(Dispatchers.IO) { store.readConfig(id, summary.revision) }
            ?: return@withLock PrepareOutcome.Failed(listOf(error(Codes.E_APP_003, "profiles", "当前配置内容不可读")))
        val previousManifest = withContext(Dispatchers.IO) { store.readManifest(id, summary.revision) }

        val text: String
        if (replacementText != null) {
            text = replacementText
        } else {
            val url = summary.sourceUrl
                ?: return@withLock PrepareOutcome.Failed(
                    listOf(error(Codes.E_SUB_005, "subscription", "该配置没有订阅地址，请重新选择文件或粘贴内容")),
                )
            text = try {
                http.fetchSubscription(url)
            } catch (e: SubFetchException) {
                return@withLock PrepareOutcome.Failed(listOf(Diagnostic(e.code, "subscription", e.message ?: "订阅更新失败", Diagnostic.SEV_ERROR)))
            } catch (e: Throwable) {
                return@withLock PrepareOutcome.Failed(listOf(error(Codes.E_SUB_005, "subscription", "订阅更新失败")))
            }
        }
        val existingSelections = cleanSelectionsFor(existing, id)
        val name = ProfileStore.sanitizeName(summary.name, summary.name)
        val sourceUrl = summary.sourceUrl
        when (val outcome = prepareLocked(
            text = text,
            profileId = id,
            name = name,
            sourceUrl = sourceUrl,
            previousManifest = previousManifest,
            cleanedSelections = existingSelections.selections,
            selectionsChanged = existingSelections.changed,
        )) {
            is PrepareOutcome.Ready -> {
                val selRes = cleanSelectionsFor(outcome.prepared.config, id)
                if (selRes.changed || outcome.prepared.selectionsChanged) {
                    // Effective selections are validated against the new revision before commit.
                    val adjusted = outcome.prepared.copy(
                        cleanedSelections = selRes.selections,
                        selectionsChanged = true,
                    )
                    PrepareOutcome.Ready(adjusted)
                } else {
                    PrepareOutcome.Ready(
                        outcome.prepared.copy(cleanedSelections = selRes.selections, selectionsChanged = false),
                    )
                }
            }
            is PrepareOutcome.Failed -> outcome
        }
    }

    /** Links a prepared revision in index.json atomically. */
    suspend fun promote(prepared: PreparedProfile) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val index = store.readIndex()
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
            )
            val others = index.profiles.filter { it.id != prepared.profileId }
            val newProfiles = (others + summary).sortedBy { it.id }
            val newCurrent = if (index.currentId == null || index.currentId == prepared.profileId) prepared.profileId else index.currentId
            store.writeIndex(index.copy(currentId = newCurrent, profiles = newProfiles))
            store.pruneRevisions(prepared.profileId, prepared.revision)
            if (prepared.selectionsChanged || prepared.cleanedSelections.isNotEmpty()) {
                runCatching { settingsStore.replaceSelections(prepared.profileId, prepared.cleanedSelections) }
            }
            _index.value = store.readIndex()
            _currentConfig.value = _index.value.currentId?.let { cid ->
                _index.value.profiles.firstOrNull { it.id == cid }?.let { store.readConfig(cid, it.revision) }
            }
            runCatching {
                val manifests = _index.value.profiles.map { store.readManifest(it.id, it.revision) }
                store.cleanupUnreferencedCache(manifests)
            }
        }
    }

    suspend fun discard(prepared: PreparedProfile) {
        withContext(Dispatchers.IO) {
            store.deleteRevision(prepared.profileId, prepared.revision)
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

    suspend fun setCurrent(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val index = store.readIndex()
            if (index.profiles.none { it.id == id }) return@withLock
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
    ): CompiledRuntime = compile(config, manifest, mode, settings, selections)

    private suspend fun writeRuntimeFiles(compiled: CompiledRuntime) = withContext(Dispatchers.IO) {
        val root = store.filesDir.canonicalFile
        for ((rel, bytes) in compiled.ruleSetFiles) {
            val file = java.io.File(store.filesDir, rel)
            val canonical = file.canonicalFile
            if (!canonical.path.startsWith(root.path + java.io.File.separator)) {
                throw IllegalStateException("非法的规则文件路径")
            }
            canonical.parentFile?.mkdirs()
            canonical.writeBytes(bytes)
        }
    }

    private suspend fun compile(
        config: WispConfig,
        manifest: List<CachedResource>,
        mode: ProxyMode,
        settings: EffectiveSettings,
        selections: Map<String, String>,
    ): CompiledRuntime = compileWith(config, manifest, mode, settings, selections, WORK_DIR_REL)

    private suspend fun compileWith(
        config: WispConfig,
        manifest: List<CachedResource>,
        mode: ProxyMode,
        settings: EffectiveSettings,
        selections: Map<String, String>,
        workDirRel: String,
    ): CompiledRuntime {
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
        val result: CompileResult = Compiler.compile(
            config = config,
            mode = mode,
            settings = settings,
            selections = selections,
            resources = ResourceSnapshot(
                workDirRel = workDirRel,
                geoipFiles = geoip,
                geositeFiles = geosite,
                ruleSetContents = ruleSets,
            ),
        )
        return CompiledRuntime(result.configJson, result.ruleSetFiles, result.warnings)
    }

    fun reportFor(prepared: PreparedProfile): ImportReport = ImportReport(
        ok = true,
        profileId = prepared.profileId,
        counts = ImportCounts.of(prepared.config),
        warnings = prepared.warnings,
        errors = emptyList(),
    )

    companion object {
        const val WORK_DIR_REL = "work/session"
        const val VERIFY_DIR_REL = "work/verify"
    }
}
