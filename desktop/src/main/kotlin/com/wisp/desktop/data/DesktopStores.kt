package com.wisp.desktop.data

import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.Reserved
import com.wisp.core.model.WispConfig
import com.wisp.core.model.WispJson
import com.wisp.core.parse.ProfileParser
import com.wisp.core.parse.SubscriptionIntelligence
import com.wisp.core.parse.SubscriptionQuota
import com.wisp.core.sync.SyncPayload
import com.wisp.core.sync.VaultPayload
import com.wisp.core.sync.VaultProfileEntry
import com.wisp.core.util.NetUtil
import com.wisp.core.validate.Validator
import com.wisp.desktop.runtime.DesktopUpdateChecker
import com.wisp.desktop.runtime.DesktopUpdateHttp
import com.wisp.desktop.runtime.SystemProxySnapshot
import com.wisp.desktop.runtime.readUpdateNetwork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.TimeUnit

// Missing data is a first launch. Unreadable data is not: an empty policy would
// otherwise generate tombstones for every previously synced record.
private inline fun <reified T> readStored(file: File): T? {
    if (Files.notExists(file.toPath())) return null
    return try {
        WispJson.json.decodeFromString<T>(file.readText(Charsets.UTF_8))
    } catch (ex: Exception) {
        throw IOException("无法读取 ${file.name}，请修复或从备份恢复该文件。", ex)
    }
}

class DesktopSettingsStore(private val paths: DesktopPaths) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow(DesktopSettings())
    val state: StateFlow<DesktopSettings> = _state.asStateFlow()

    fun current(): DesktopSettings = _state.value

    /** Fast synchronous peek (<1ms) used on cold launch to avoid white-to-dark or white-to-cobalt frame-0 flashes. */
    fun peekInitial(): DesktopSettings = runCatching {
        if (Files.notExists(paths.settingsFile.toPath())) DesktopSettings()
        else WispJson.json.decodeFromString<DesktopSettings>(paths.settingsFile.readText(Charsets.UTF_8))
    }.getOrDefault(DesktopSettings())

    suspend fun initialize() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val loaded = readStored<DesktopSettings>(paths.settingsFile) ?: DesktopSettings()
            val migrated = if (!loaded.tunStackMigratedV291 && loaded.tunStack == EffectiveSettings.TUN_STACK_MIXED) {
                loaded.copy(tunStack = EffectiveSettings.TUN_STACK_GVISOR, tunStackMigratedV291 = true).also { next ->
                    runCatching {
                        writeTextAtomic(paths.settingsFile, WispJson.json.encodeToString(DesktopSettings.serializer(), next))
                    }
                }
            } else if (!loaded.tunStackMigratedV291) {
                loaded.copy(tunStackMigratedV291 = true)
            } else {
                loaded
            }
            _state.value = migrated
        }
    }

    suspend fun update(transform: (DesktopSettings) -> DesktopSettings): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val next = transform(_state.value)
            val ok = runCatching {
                writeTextAtomic(paths.settingsFile, WispJson.json.encodeToString(DesktopSettings.serializer(), next))
            }.isSuccess
            if (ok) _state.value = next
            ok
        }
    }
}

@Serializable
private data class ProfileIndexFile(
    val activeProfileId: String? = null,
    val profiles: List<DesktopProfileMeta> = emptyList(),
)

class DesktopProfileStore(
    private val paths: DesktopPaths,
    private val localMixedPortProvider: () -> Int? = { null },
    private val systemProxyProvider: () -> SystemProxySnapshot? = DesktopUpdateChecker::readWindowsSystemProxy,
) {
    private val mutex = Mutex()
    private val indexFile = File(paths.profilesDir, "index.json")
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val _state = MutableStateFlow(DesktopProfileState())
    val state: StateFlow<DesktopProfileState> = _state.asStateFlow()

    fun current(): DesktopProfileState = _state.value

    suspend fun initialize() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val idx = readStored<ProfileIndexFile>(indexFile) ?: ProfileIndexFile()
            val activeId = idx.activeProfileId?.takeIf { id -> idx.profiles.any { it.id == id } }
                ?: idx.profiles.firstOrNull()?.id
            val loaded = activeId?.let { id ->
                val meta = idx.profiles.firstOrNull { it.id == id } ?: return@let null
                loadConfigLocked(meta)?.let { LoadedDesktopProfile(meta, it) }
            }
            _state.value = DesktopProfileState(
                profiles = idx.profiles,
                activeProfileId = activeId,
                activeProfile = loaded,
            )
        }
    }

    suspend fun importFromText(
        rawText: String,
        name: String,
        sourceUrl: String? = null,
        existingId: String? = null,
        activate: Boolean = true,
        vaultEntry: VaultProfileEntry? = null,
        quota: SubscriptionQuota? = null,
    ): Result<LoadedDesktopProfile> = withContext(Dispatchers.IO) {
        val id = existingId ?: vaultEntry?.localIdOrNull() ?: "p_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val parsed = ProfileParser.parse(
            text = rawText,
            profileId = id,
            name = name.trim().ifBlank { "未命名配置" },
            updatedAt = java.time.Instant.now().toString(),
            sourceUrl = sourceUrl,
        )
        val rawConfig = parsed.config ?: return@withContext Result.failure(
            IllegalArgumentException(parsed.errors.firstOrNull()?.message ?: "无法解析该配置内容"),
        )
        if (rawConfig.nodes.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("配置中未包含可用节点"))
        }

        mutex.withLock {
            val cur = _state.value
            val existing = cur.profiles.firstOrNull { it.id == id }
            currentCoroutineContext().ensureActive()
            // Network I/O and parsing run outside the lock. Recheck identity and activation at commit.
            if (vaultEntry != null && (existing != null || cur.containsEntry(vaultEntry))) {
                return@withLock Result.failure(IllegalStateException("配置已存在"))
            }
            if (existingId != null && existing == null) {
                return@withLock Result.failure(IllegalStateException("配置已删除"))
            }
            val effectiveOverride = existing?.override ?: DesktopProfileOverride()
            val effectiveSourceUrl = sourceUrl?.trim()?.takeIf { it.isNotEmpty() } ?: existing?.sourceUrl
            val config = applyProfileOverride(rawConfig, effectiveSourceUrl, effectiveOverride)
                .getOrElse { return@withLock Result.failure(it) }
            val meta = DesktopProfileMeta(
                id = id,
                name = name.trim().ifBlank { config.name.ifBlank { "未命名配置" } },
                sourceUrl = effectiveSourceUrl,
                updatedAtMs = vaultEntry?.updatedAtMs ?: System.currentTimeMillis(),
                vaultId = vaultEntry?.id?.takeUnless { it == id } ?: existing?.vaultId,
                nodeCount = config.nodes.size,
                selections = existing?.selections.orEmpty().filter { (group, choice) ->
                    config.groups.any { it.id == group && it.type != GroupType.URL_TEST && choice in it.members }
                },
                configVersion = UUID.randomUUID().toString(),
                quota = quota ?: existing?.quota?.takeIf { sourceUrl.isNullOrBlank() },
                override = effectiveOverride,
                importWarnings = parsed.warnings.map { "[${it.code}] ${it.message}" }.distinct().take(12),
            )
            val nextList = if (existing == null) cur.profiles + meta else cur.profiles.map { if (it.id == id) meta else it }
            val shouldActivate = if (vaultEntry == null) activate else cur.profiles.isEmpty()
            val activeId = if (existing == null && shouldActivate) id else cur.activeProfileId
            publishProfileLocked(existing, LoadedDesktopProfile(meta, config), rawConfig, nextList, activeId)
        }
    }

    // Keep the unfiltered config only while needed, under the same generation as the
    // effective config. The index is the single commit point for both files.
    private fun baseFile(meta: DesktopProfileMeta) = File(paths.profilesDir, "${meta.configVersion}.base.json")
    private fun legacyRawFile(meta: DesktopProfileMeta) = File(paths.profilesDir, "${meta.id}.raw.txt")

    private fun deleteGeneration(meta: DesktopProfileMeta) {
        configFile(meta).delete()
        if (meta.override.isActive) baseFile(meta).delete()
        legacyRawFile(meta).delete()
    }

    private fun publishProfileLocked(
        existing: DesktopProfileMeta?,
        loaded: LoadedDesktopProfile,
        base: WispConfig,
        profiles: List<DesktopProfileMeta>,
        activeId: String?,
    ): Result<LoadedDesktopProfile> {
        val meta = loaded.meta
        try {
            if (meta.override.isActive) {
                writeTextAtomic(baseFile(meta), WispJson.compact.encodeToString(WispConfig.serializer(), base))
            }
            writeTextAtomic(configFile(meta), WispJson.compact.encodeToString(WispConfig.serializer(), loaded.config))
            persistIndexLocked(ProfileIndexFile(activeId, profiles))
        } catch (ex: Exception) {
            baseFile(meta).delete()
            configFile(meta).delete()
            return Result.failure(ex)
        }
        _state.value = DesktopProfileState(profiles, activeId, if (activeId == meta.id) loaded else _state.value.activeProfile)
        if (existing != null) deleteGeneration(existing)
        return Result.success(loaded)
    }

    private fun originalFile(meta: DesktopProfileMeta): File = when {
        !meta.override.isActive -> configFile(meta)
        baseFile(meta).isFile -> baseFile(meta)
        else -> legacyRawFile(meta)
    }

    private fun loadOriginalLocked(meta: DesktopProfileMeta): Result<WispConfig> = runCatching {
        val file = originalFile(meta)
        val text = file.readText(Charsets.UTF_8)
        if (file == legacyRawFile(meta)) {
            requireNotNull(ProfileParser.parse(text, meta.id, meta.name, java.time.Instant.now().toString(), meta.sourceUrl).config) {
                "无法读取原始配置内容"
            }
        } else {
            WispJson.json.decodeFromString(WispConfig.serializer(), text)
        }
    }

    private fun applyProfileOverride(
        config: WispConfig,
        sourceUrl: String?,
        override: DesktopProfileOverride,
    ): Result<WispConfig> {
        if (!override.isActive) return Result.success(config)
        val (extraRules, invalid) = parseExtraOverrideRules(
            override.extraRulesText, config.defaultProxy, config.rules.mapTo(mutableSetOf()) { it.id },
        )
        if (invalid.isNotEmpty()) return Result.failure(IllegalArgumentException("规则覆写格式无效：${invalid.first()}"))
        // A rules-only override must not run subscription placeholder filtering on manual nodes.
        val filtered = if (override.copy(extraRulesText = "").isActive) {
            SubscriptionIntelligence.extractPlaceholderNodesAndFilter(
                nodes = config.nodes,
                groups = config.groups,
                sourceUrl = sourceUrl ?: "https://override.local",
                excludeKeywords = override.excludeKeywords,
                stripInfoNodes = override.filterInfoNodes,
                excludeRegex = override.excludeRegex.takeIf { it.isNotBlank() },
                renameRules = override.renameRules,
            )
        } else null
        val effective = config.copy(
            nodes = filtered?.nodes ?: config.nodes,
            groups = filtered?.groups ?: config.groups,
            rules = extraRules + config.rules,
        )
        if (effective.nodes.isEmpty()) {
            return Result.failure(IllegalArgumentException("覆写规则过滤后无可用节点，请放宽排除条件"))
        }
        Validator.validate(effective).firstOrNull()?.let { return Result.failure(IllegalArgumentException(it.message)) }
        return Result.success(effective)
    }

    suspend fun updateNode(
        profileId: String,
        updated: Node,
        expected: DesktopProfileMeta? = null,
    ): Result<LoadedDesktopProfile> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            val existing = cur.profiles.firstOrNull { it.id == profileId }
                ?: return@withLock Result.failure(IllegalStateException("配置不存在"))
            if (expected != null && (expected.id != profileId || expected.configVersion != existing.configVersion)) {
                return@withLock Result.failure(IllegalStateException("配置已更新，请重新编辑节点"))
            }
            val currentConfig = cur.activeProfile?.takeIf { it.meta.id == profileId }?.config
                ?: loadConfigLocked(existing)
                ?: return@withLock Result.failure(IllegalStateException("配置内容缺失"))
            val current = currentConfig.nodes.singleOrNull { it.id == updated.id }
                ?: return@withLock Result.failure(IllegalArgumentException("节点不存在"))
            if (current.tls?.fingerprint != updated.tls?.fingerprint && updated.tls?.fingerprint != null &&
                updated.tls?.fingerprint !in Reserved.UTLS_FINGERPRINTS
            ) return@withLock Result.failure(IllegalArgumentException("不支持的 uTLS 指纹"))
            if (current.type == NodeTypes.HYSTERIA2 && !updated.params.serverPorts.isNullOrEmpty() && updated.port != current.port) {
                return@withLock Result.failure(IllegalArgumentException("启用端口跳跃时无法修改单个端口"))
            }
            // Always edit the original generation. Never promote filtered nodes or prepended rules to the base.
            val base = if (existing.override.isActive) {
                loadOriginalLocked(existing).getOrElse { return@withLock Result.failure(it) }
            } else currentConfig
            val original = base.nodes.singleOrNull { it.id == updated.id }
                ?: return@withLock Result.failure(IllegalStateException("原始配置中找不到节点"))
            val edit = if (updated.name == current.name) updated.copy(name = original.name) else updated
            val baseConfig = base.copy(nodes = base.nodes.map { if (it.id == edit.id) edit else it })
            Validator.validate(baseConfig).firstOrNull()?.let {
                return@withLock Result.failure(IllegalArgumentException(it.message))
            }
            val candidate = applyProfileOverride(baseConfig, existing.sourceUrl, existing.override)
                .getOrElse { return@withLock Result.failure(it) }
            if (candidate.nodes.none { it.id == edit.id }) {
                return@withLock Result.failure(IllegalArgumentException("编辑后的节点会被当前覆写规则过滤"))
            }
            val nextMeta = existing.copy(configVersion = UUID.randomUUID().toString(), updatedAtMs = System.currentTimeMillis())
            val nextList = cur.profiles.map { if (it.id == profileId) nextMeta else it }
            publishProfileLocked(existing, LoadedDesktopProfile(nextMeta, candidate), baseConfig, nextList, cur.activeProfileId)
        }
    }

    suspend fun updateProfileOverride(
        profileId: String,
        override: DesktopProfileOverride,
    ): Result<LoadedDesktopProfile> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            val existing = cur.profiles.firstOrNull { it.id == profileId }
                ?: return@withLock Result.failure(IllegalStateException("配置不存在"))
            val baseConfig = loadOriginalLocked(existing).getOrElse { return@withLock Result.failure(it) }
            val updatedConfig = applyProfileOverride(baseConfig, existing.sourceUrl, override)
                .getOrElse { return@withLock Result.failure(it) }
            val nextMeta = existing.copy(
                nodeCount = updatedConfig.nodes.size,
                selections = existing.selections.filter { (group, choice) ->
                    updatedConfig.groups.any { it.id == group && it.type != GroupType.URL_TEST && choice in it.members }
                },
                configVersion = UUID.randomUUID().toString(),
                override = override,
            )
            val nextList = cur.profiles.map { if (it.id == profileId) nextMeta else it }
            publishProfileLocked(existing, LoadedDesktopProfile(nextMeta, updatedConfig), baseConfig, nextList, cur.activeProfileId)
        }
    }

    suspend fun importFromUrl(
        url: String,
        name: String? = null,
        existingId: String? = null,
        activate: Boolean = true,
        vaultEntry: VaultProfileEntry? = null,
    ): Result<LoadedDesktopProfile> =
        withContext(Dispatchers.IO) {
            val cleanUrl = url.trim()
            if (ProfileParser.httpLinkKind(cleanUrl, preferSubscription = true) != ProfileParser.HttpLinkKind.SUBSCRIPTION ||
                (!cleanUrl.startsWith("https://", ignoreCase = true) && !DesktopHttp.isLoopbackUrl(cleanUrl))
            ) {
                return@withContext Result.failure(IllegalArgumentException("订阅地址需使用 HTTPS"))
            }
            val (body, quota) = runCatching {
                val req = Request.Builder()
                    .url(cleanUrl)
                    .header("User-Agent", "Wisp-Desktop/${DesktopUpdateChecker.CURRENT_VERSION} clash-verge")
                    .get()
                    .build()
                val http = DesktopUpdateHttp(httpClient, localMixedPortProvider(), systemProxyProvider)
                http.execute(
                    request = req,
                    allowRedirects = true,
                    redirectValidator = { DesktopUpdateChecker.isSafeHttpsUrl(it.toString()) },
                ) { resp ->
                    if (!resp.isSuccessful) error("订阅拉取失败（HTTP ${resp.code}）")
                    val b = resp.body ?: error("订阅返回为空")
                    val text = readUpdateNetwork {
                        DesktopHttp.readLimitedText(b, ProfileParser.MAX_INPUT_BYTES.toLong())
                    } ?: error("订阅文件过大（超过 10 MB）")
                    val parsedQuota = SubscriptionQuota.parse(resp.header("Subscription-Userinfo"))
                    text to parsedQuota
                }
            }.getOrElse { return@withContext Result.failure(it) }

            val derivedName = name?.trim()?.takeIf { it.isNotEmpty() }
                ?: runCatching { java.net.URI(cleanUrl).host?.removePrefix("www.") }.getOrNull()
                ?: "订阅配置"
            importFromText(body, derivedName, sourceUrl = cleanUrl, existingId = existingId, activate = activate, vaultEntry = vaultEntry, quota = quota)
        }

    suspend fun selectProfile(profileId: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            val meta = cur.profiles.firstOrNull { it.id == profileId } ?: return@withLock false
            val cfg = loadConfigLocked(meta) ?: return@withLock false
            if (!saveIndexLocked(ProfileIndexFile(profileId, cur.profiles))) return@withLock false
            _state.value = cur.copy(activeProfileId = profileId, activeProfile = LoadedDesktopProfile(meta, cfg))
            true
        }
    }

    suspend fun updateSelection(
        profileId: String,
        groupTag: String,
        targetTag: String,
        expected: DesktopProfileMeta? = null,
        automatic: Boolean = false,
    ): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            // A queued tray click may cross a batch activation or subscription refresh.
            if (expected != null) {
                val active = cur.activeProfile?.meta ?: return@withLock false
                // Automatic probes are valid only for the exact selection snapshot they measured.
                if (automatic && active !== expected) return@withLock false
                if (active.id != profileId || active.id != expected.id || active.configVersion != expected.configVersion) {
                    return@withLock false
                }
            }
            val idx = cur.profiles.indexOfFirst { it.id == profileId }
            if (idx < 0) return@withLock false
            val updated = cur.profiles[idx].let { m ->
                m.copy(selections = m.selections + (groupTag to targetTag))
            }
            val nextList = cur.profiles.toMutableList().apply { set(idx, updated) }
            if (!saveIndexLocked(ProfileIndexFile(cur.activeProfileId, nextList))) return@withLock false
            val nextActive = cur.activeProfile?.takeIf { it.meta.id == profileId }?.copy(meta = updated) ?: cur.activeProfile
            _state.value = cur.copy(profiles = nextList, activeProfile = nextActive)
            true
        }
    }

    suspend fun deleteProfile(profileId: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            val nextList = cur.profiles.filterNot { it.id == profileId }
            val removed = cur.profiles.firstOrNull { it.id == profileId } ?: return@withLock false
            val nextActiveId = if (cur.activeProfileId == profileId) nextList.firstOrNull()?.id else cur.activeProfileId
            val nextActive = nextActiveId?.let { id ->
                nextList.firstOrNull { it.id == id }?.let { meta ->
                    loadConfigLocked(meta)?.let { LoadedDesktopProfile(meta, it) }
                }
            }
            if (!saveIndexLocked(ProfileIndexFile(nextActiveId, nextList))) return@withLock false
            _state.value = DesktopProfileState(nextList, nextActiveId, nextActive)
            deleteGeneration(removed)
            true
        }
    }

    suspend fun exportVaultPayload(): VaultPayload = withContext(Dispatchers.IO) {
        val snapshot = mutex.withLock {
            _state.value.profiles.map { meta ->
                val raw = if (meta.sourceUrl.isNullOrBlank()) {
                    val f = originalFile(meta)
                    if (f.length() <= VaultPayload.MAX_MANUAL_RAW_BYTES) f.readText(Charsets.UTF_8) else null
                } else null
                VaultProfileEntry(
                    id = meta.vaultId ?: meta.id,
                    name = meta.name,
                    sourceUrl = meta.sourceUrl,
                    rawContent = raw,
                    updatedAtMs = meta.updatedAtMs,
                    deleted = false,
                )
            }
        }
        VaultPayload(
            schemaVersion = VaultPayload.SCHEMA_VERSION,
            updatedAtMs = snapshot.maxOfOrNull { it.updatedAtMs } ?: System.currentTimeMillis(),
            profiles = snapshot,
        )
    }

    private fun DesktopProfileState.containsEntry(entry: VaultProfileEntry) =
        profiles.any { entry.matches(it.vaultId ?: it.id, it.sourceUrl) }

    suspend fun importVaultEntries(entries: List<VaultProfileEntry>, reportFailures: Boolean = false): Int {
        var imported = 0
        var failed = 0
        for (entry in entries) {
            if (entry.deleted || current().containsEntry(entry)) continue
            val url = entry.sourceUrl?.trim()
            val raw = entry.rawContent
            val result = when {
                !url.isNullOrEmpty() -> importFromUrl(url, entry.name, vaultEntry = entry)
                !raw.isNullOrBlank() -> importFromText(raw, entry.name, vaultEntry = entry)
                else -> null
            }
            if (result?.isSuccess == true) imported++ else failed++
        }
        check(!reportFailures || failed == 0) { "规则已恢复，已导入 $imported 个配置，另有 $failed 个配置导入失败" }
        return imported
    }

    private fun saveIndexLocked(index: ProfileIndexFile) = runCatching { persistIndexLocked(index) }.isSuccess

    private fun configFile(meta: DesktopProfileMeta): File =
        File(paths.profilesDir, "${meta.configVersion ?: meta.id}.wisp.json")

    private fun loadConfigLocked(meta: DesktopProfileMeta): WispConfig? = runCatching {
        val f = configFile(meta)
        if (f.isFile) WispJson.json.decodeFromString(WispConfig.serializer(), f.readText(Charsets.UTF_8)) else null
    }.getOrNull()

    suspend fun loadAllConfigs(): Map<String, WispConfig> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val out = LinkedHashMap<String, WispConfig>()
            val snapshot = _state.value
            for (meta in snapshot.profiles) {
                currentCoroutineContext().ensureActive()
                val config = snapshot.activeProfile?.takeIf { it.meta.id == meta.id }?.config
                    ?: loadConfigLocked(meta)
                if (config != null) out[meta.id] = config
            }
            out
        }
    }

    private fun persistIndexLocked(index: ProfileIndexFile) {
        paths.profilesDir.mkdirs()
        writeTextAtomic(indexFile, WispJson.json.encodeToString(ProfileIndexFile.serializer(), index))
    }
}

internal fun parseExtraOverrideRules(
    raw: String,
    defaultProxy: String,
    existingIds: Set<String> = emptySet(),
): Pair<List<com.wisp.core.model.Rule>, List<String>> {
    val rules = mutableListOf<com.wisp.core.model.Rule>()
    val invalid = mutableListOf<String>()
    var nextId = 1
    raw.lineSequence().forEach { line ->
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) return@forEach
        val parts = trimmed.split(',').map { it.trim() }
        if (parts.size != 3) {
            invalid += trimmed
            return@forEach
        }
        val kindRaw = parts[0].uppercase().replace('-', '_')
        val value = parts[1]
        val targetRaw = parts[2].uppercase()
        val type = when (kindRaw) {
            "DOMAIN" -> com.wisp.core.model.RuleTypes.DOMAIN
            "DOMAIN_SUFFIX" -> com.wisp.core.model.RuleTypes.DOMAIN_SUFFIX
            "DOMAIN_KEYWORD" -> com.wisp.core.model.RuleTypes.DOMAIN_KEYWORD
            "IP_CIDR" -> com.wisp.core.model.RuleTypes.IP_CIDR
            "IP_CIDR6" -> com.wisp.core.model.RuleTypes.IP_CIDR6
            else -> null
        }
        val target = when (targetRaw) {
            "DIRECT" -> com.wisp.core.model.Targets.DIRECT
            "REJECT" -> com.wisp.core.model.Targets.REJECT
            "PROXY" -> defaultProxy
            else -> null
        }
        if (type == null || target == null || value.isEmpty()) {
            invalid += trimmed
            return@forEach
        }
        val okValue = when (type) {
            com.wisp.core.model.RuleTypes.IP_CIDR -> NetUtil.isSingBoxCidr(value, ipv6 = false)
            com.wisp.core.model.RuleTypes.IP_CIDR6 -> NetUtil.isSingBoxCidr(value, ipv6 = true)
            com.wisp.core.model.RuleTypes.DOMAIN_KEYWORD -> '/' !in value && !value.any(Char::isWhitespace)
            else -> NetUtil.isValidHost(value) && !NetUtil.isIp(value)
        }
        if (!okValue) {
            invalid += trimmed
            return@forEach
        }
        while ("r_override_$nextId" in existingIds) nextId++
        rules += com.wisp.core.model.Rule(id = "r_override_${nextId++}", type = type, value = value, target = target)
    }
    return rules to invalid
}

class DesktopPolicyStore(private val paths: DesktopPaths, private val onLocalEdit: () -> Unit = {}) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow(DesktopPolicyState())
    val state: StateFlow<DesktopPolicyState> = _state.asStateFlow()

    fun current(): DesktopPolicyState = _state.value

    suspend fun initialize() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val loaded = readStored<DesktopPolicyState>(paths.policyFile) ?: DesktopPolicyState()
            _state.value = loaded
        }
    }

    // Serialize the policy and account commits with local edits; never publish an uncommitted policy.
    suspend fun replaceState(
        expected: DesktopPolicyState,
        next: DesktopPolicyState,
        commit: suspend () -> Boolean = { true },
    ): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (_state.value != expected) return@withLock false
            if (next == expected) return@withLock commit()
            if (!persistLocked(next)) return@withLock false
            var committed = false
            try {
                committed = commit()
                if (committed) _state.value = next
                committed
            } finally {
                if (!committed) persistLocked(expected)
            }
        }
    }

    private fun persistLocked(next: DesktopPolicyState): Boolean = runCatching {
        writeTextAtomic(paths.policyFile, WispJson.json.encodeToString(DesktopPolicyState.serializer(), next))
    }.isSuccess

    suspend fun update(transform: (DesktopPolicyState) -> DesktopPolicyState): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val next = transform(_state.value)
            val ok = persistLocked(next)
            if (ok && next != _state.value) {
                _state.value = next
                onLocalEdit()
            }
            ok
        }
    }
}

@Serializable
private data class PersistedDesktopAccount(
    val deviceId: String = "",
    val customServerUrl: String? = null,
    val session: DesktopAccountSession? = null,
    val lastSyncPayload: SyncPayload? = null,
)

class DesktopAccountStore(private val paths: DesktopPaths) {
    private val metaFile = File(paths.accountDir, "account.json")
    private val tokenFile = File(paths.accountDir, "session.tok")
    private val refreshFile = File(paths.accountDir, "refresh.tok")
    private val mutex = Mutex()
    private var passwordWritePending = false

    private val _state = MutableStateFlow(DesktopAccountState())
    val state: StateFlow<DesktopAccountState> = _state.asStateFlow()

    fun current(): DesktopAccountState = _state.value

    suspend fun initialize() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val loaded = readStored<PersistedDesktopAccount>(metaFile)
            val devId = loaded?.deviceId?.takeIf { it.isNotBlank() }
                ?: "win_${UUID.randomUUID().toString().replace("-", "").take(16)}"
            val normUrl = DesktopHttp.normalizeServerUrl(loaded?.customServerUrl)
            val persisted = (loaded ?: PersistedDesktopAccount(deviceId = devId)).copy(
                deviceId = devId,
                customServerUrl = normUrl,
            )
            if (loaded == null || loaded.deviceId != devId || loaded.customServerUrl != normUrl) {
                if (!persistLocked(persisted)) throw IOException("无法保存账号设置。")
            }
            _state.value = DesktopAccountState(
                deviceId = persisted.deviceId,
                customServerUrl = persisted.customServerUrl,
                session = persisted.session,
                lastSyncPayload = persisted.lastSyncPayload.takeIf { persisted.session != null },
                syncStatus = if ((persisted.session?.lastSyncedAtMs ?: 0L) > 0L) DesktopSyncStatus.SYNCED else DesktopSyncStatus.IDLE,
                sessionEpoch = _state.value.sessionEpoch + 1,
            )
        }
    }

    suspend fun setCustomServerUrl(raw: String?): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            val nextUrl = if (raw.isNullOrBlank()) null else DesktopHttp.normalizeServerUrl(raw) ?: return@withLock false
            if (cur.customServerUrl == nextUrl) return@withLock true
            if (cur.session != null) return@withLock false
            persistStateLocked(cur.copy(customServerUrl = nextUrl, sessionEpoch = cur.sessionEpoch + 1))
        }
    }

    suspend fun readAuthToken(expected: DesktopAccountState = current()): String? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!expected.isSignedIn || _state.value.sessionEpoch != expected.sessionEpoch) return@withLock null
            runCatching {
                if (tokenFile.isFile) tokenFile.readText(Charsets.UTF_8).trim().takeIf { it.isNotEmpty() } else null
            }.getOrNull()
        }
    }

    suspend fun readRefreshToken(expected: DesktopAccountState = current()): String? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!expected.isSignedIn || _state.value.sessionEpoch != expected.sessionEpoch) return@withLock null
            runCatching {
                if (refreshFile.isFile) refreshFile.readText(Charsets.UTF_8).trim().takeIf { it.isNotEmpty() } else null
            }.getOrNull()
        }
    }

    suspend fun saveSession(
        session: DesktopAccountSession,
        authToken: String,
        refreshToken: String? = null,
        expected: DesktopAccountState = current(),
    ): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            if (cur.sessionEpoch != expected.sessionEpoch) return@withLock false
            if (session.accountId.isBlank() || authToken.isBlank()) return@withLock false
            val (prevTok, prevRef) = snapshotTokens() ?: return@withLock false
            val cleanRef = refreshToken?.trim()?.takeIf { it.isNotEmpty() }
            val tokOk = runCatching {
                paths.accountDir.mkdirs()
                writeTextAtomic(tokenFile, authToken.trim())
                if (cleanRef != null) writeTextAtomic(refreshFile, cleanRef)
                else if (refreshFile.exists()) check(refreshFile.delete())
            }.isSuccess
            if (!tokOk) {
                rollbackTokens(prevTok, prevRef)
                return@withLock false
            }
            val next = cur.copy(
                sessionEpoch = cur.sessionEpoch + 1,
                session = session,
                lastSyncPayload = cur.lastSyncPayload.takeIf { cur.session?.accountId == session.accountId },
                syncStatus = if (session.lastSyncedAtMs > 0L) DesktopSyncStatus.SYNCED else DesktopSyncStatus.IDLE,
                lastError = null,
            )
            if (persistStateLocked(next)) return@withLock true
            rollbackTokens(prevTok, prevRef)
            false
        }
    }

    suspend fun updateTokens(
        authToken: String,
        refreshToken: String? = null,
        expectedAccountId: String? = null,
        expected: DesktopAccountState = current(),
    ): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            if (cur.sessionEpoch != expected.sessionEpoch) return@withLock false
            val sess = cur.session ?: return@withLock false
            if (expectedAccountId != null && sess.accountId != expectedAccountId) return@withLock false
            if (authToken.isBlank()) return@withLock false
            val (prevTok, prevRef) = snapshotTokens() ?: return@withLock false
            val cleanRef = refreshToken?.trim()?.takeIf { it.isNotEmpty() }
            val ok = runCatching {
                paths.accountDir.mkdirs()
                writeTextAtomic(tokenFile, authToken.trim())
                if (cleanRef != null) writeTextAtomic(refreshFile, cleanRef)
            }.isSuccess
            if (!ok) rollbackTokens(prevTok, prevRef)
            ok
        }
    }

    suspend fun updateProfile(
        username: String?,
        email: String?,
        avatarUrl: String?,
        expected: DesktopAccountState = current(),
        role: String? = null,
        hasPassword: Boolean? = null,
        oauthProviders: List<String>? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            if (cur.sessionEpoch != expected.sessionEpoch) return@withLock false
            val sess = cur.session ?: return@withLock false
            val updated = sess.copy(
                username = username ?: sess.username,
                email = email ?: sess.email,
                // Omission from older servers preserves the photo; an explicit empty value clears it.
                avatarUrl = (avatarUrl ?: sess.avatarUrl)?.takeIf { it.isNotBlank() },
                role = role ?: sess.role,
                // A profile read started before initial password setup may finish after it.
                hasPassword = if (expected.session?.hasPassword != sess.hasPassword) sess.hasPassword
                    else hasPassword ?: sess.hasPassword,
                oauthProviders = oauthProviders ?: sess.oauthProviders,
            )
            if (updated == sess && !passwordWritePending) return@withLock true
            persistStateLocked(cur.copy(session = updated))
        }
    }

    suspend fun markPasswordSet(expected: DesktopAccountState = current()): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            if (cur.sessionEpoch != expected.sessionEpoch) return@withLock false
            val sess = cur.session ?: return@withLock false
            if (sess.hasPassword && !passwordWritePending) return@withLock true
            // The server has already committed. Never offer initial setup again in this
            // session, even if the metadata write fails (the next read will reconcile it).
            val next = cur.copy(session = sess.copy(hasPassword = true))
            if (persistStateLocked(next)) return@withLock true
            passwordWritePending = true
            _state.value = next
            false
        }
    }

    suspend fun updateDevices(devices: List<DesktopDeviceSession>, expected: DesktopAccountState = current()): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val cur = _state.value
                if (cur.sessionEpoch != expected.sessionEpoch) return@withLock false
                val sess = cur.session ?: return@withLock false
                persistStateLocked(cur.copy(session = sess.copy(devices = devices)))
            }
        }

    suspend fun updateVaultEnabled(enabled: Boolean, expected: DesktopAccountState = current()): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val cur = _state.value
                if (cur.sessionEpoch != expected.sessionEpoch) return@withLock false
                val sess = cur.session ?: return@withLock false
                persistStateLocked(cur.copy(session = sess.copy(vaultEnabled = enabled)))
            }
        }

    internal suspend fun setSyncStatus(
        expected: DesktopAccountState,
        status: DesktopSyncStatus,
        error: String? = null,
    ): Boolean = mutex.withLock {
        val cur = _state.value
        if (cur.sessionEpoch != expected.sessionEpoch || cur.session?.accountId != expected.session?.accountId) return@withLock false
        _state.value = cur.copy(syncStatus = status, lastError = error)
        true
    }

    suspend fun recordSyncComplete(
        revision: Long,
        syncedAtMs: Long,
        payload: SyncPayload,
        expected: DesktopAccountState = current(),
        importPending: Boolean = false,
    ): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            if (cur.sessionEpoch != expected.sessionEpoch) return@withLock false
            val sess = cur.session ?: return@withLock false
            val next = cur.copy(
                session = sess.copy(lastSyncedAtMs = syncedAtMs, lastSyncRevision = revision),
                lastSyncPayload = payload,
                syncStatus = if (importPending) DesktopSyncStatus.SYNCING else DesktopSyncStatus.SYNCED,
                lastError = null,
            )
            persistStateLocked(next)
        }
    }

    suspend fun signOut(expected: DesktopAccountState? = null): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            if (expected != null && cur.sessionEpoch != expected.sessionEpoch) return@withLock false
            val (prevTok, prevRef) = snapshotTokens() ?: return@withLock false
            val tokDel = runCatching { !tokenFile.exists() || tokenFile.delete() }.getOrDefault(false)
            val refDel = runCatching { !refreshFile.exists() || refreshFile.delete() }.getOrDefault(false)
            val saved = tokDel && refDel && persistStateLocked(
                cur.copy(
                    sessionEpoch = cur.sessionEpoch + 1,
                    session = null,
                    lastSyncPayload = null,
                    syncStatus = DesktopSyncStatus.IDLE,
                    lastError = null,
                ),
            )
            if (!saved) rollbackTokens(prevTok, prevRef)
            saved
        }
    }

    private fun snapshotTokens(): Pair<String?, String?>? = runCatching {
        fun read(file: File) = if (Files.notExists(file.toPath())) null else file.readText()
        read(tokenFile) to read(refreshFile)
    }.getOrNull()

    private fun rollbackTokens(prevTok: String?, prevRef: String?) {
        runCatching { if (prevTok == null) tokenFile.delete() else writeTextAtomic(tokenFile, prevTok) }
        runCatching { if (prevRef == null) refreshFile.delete() else writeTextAtomic(refreshFile, prevRef) }
    }

    private fun persistStateLocked(state: DesktopAccountState): Boolean {
        val fileObj = PersistedDesktopAccount(
            deviceId = state.deviceId,
            customServerUrl = state.customServerUrl,
            session = state.session,
            lastSyncPayload = state.lastSyncPayload,
        )
        val ok = persistLocked(fileObj)
        if (ok) {
            passwordWritePending = false
            _state.value = state
        }
        return ok
    }

    private fun persistLocked(fileObj: PersistedDesktopAccount): Boolean = runCatching {
        paths.accountDir.mkdirs()
        writeTextAtomic(metaFile, WispJson.json.encodeToString(PersistedDesktopAccount.serializer(), fileObj))
    }.isSuccess
}
