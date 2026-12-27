package com.wisp.desktop.data

import com.wisp.core.model.WispConfig
import com.wisp.core.model.WispJson
import com.wisp.core.parse.ImportContext
import com.wisp.core.parse.ProfileParser
import com.wisp.core.sync.SyncPayload
import kotlinx.coroutines.Dispatchers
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
import java.util.UUID
import java.util.concurrent.TimeUnit

class DesktopSettingsStore(private val paths: DesktopPaths) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow(DesktopSettings())
    val state: StateFlow<DesktopSettings> = _state.asStateFlow()

    fun current(): DesktopSettings = _state.value

    suspend fun initialize() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val loaded = runCatching {
                if (paths.settingsFile.isFile) {
                    WispJson.json.decodeFromString(DesktopSettings.serializer(), paths.settingsFile.readText(Charsets.UTF_8))
                } else null
            }.getOrNull() ?: DesktopSettings()
            _state.value = loaded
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

class DesktopProfileStore(private val paths: DesktopPaths) {
    private val mutex = Mutex()
    private val indexFile = File(paths.profilesDir, "index.json")
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .build()

    private val _state = MutableStateFlow(DesktopProfileState())
    val state: StateFlow<DesktopProfileState> = _state.asStateFlow()

    fun current(): DesktopProfileState = _state.value

    suspend fun initialize() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val idx = runCatching {
                if (indexFile.isFile) {
                    WispJson.json.decodeFromString(ProfileIndexFile.serializer(), indexFile.readText(Charsets.UTF_8))
                } else null
            }.getOrNull() ?: ProfileIndexFile()
            val activeId = idx.activeProfileId?.takeIf { id -> idx.profiles.any { it.id == id } }
                ?: idx.profiles.firstOrNull()?.id
            val loaded = activeId?.let { id ->
                val meta = idx.profiles.firstOrNull { it.id == id } ?: return@let null
                loadConfigLocked(id)?.let { LoadedDesktopProfile(meta, it) }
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
    ): Result<LoadedDesktopProfile> = withContext(Dispatchers.IO) {
        val id = existingId ?: "p_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val parsed = ProfileParser.parse(
            text = rawText,
            profileId = id,
            name = name.trim().ifBlank { "未命名配置" },
            updatedAt = java.time.Instant.now().toString(),
            sourceUrl = sourceUrl,
        )
        val config = parsed.config ?: return@withContext Result.failure(
            IllegalArgumentException(parsed.errors.firstOrNull()?.message ?: "无法解析该配置内容"),
        )
        if (config.nodes.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("配置中未包含可用节点"))
        }

        mutex.withLock {
            val cur = _state.value
            val existing = cur.profiles.firstOrNull { it.id == id }
            val meta = DesktopProfileMeta(
                id = id,
                name = name.trim().ifBlank { config.name.ifBlank { "未命名配置" } },
                sourceUrl = sourceUrl?.trim()?.takeIf { it.isNotEmpty() } ?: existing?.sourceUrl,
                updatedAtMs = System.currentTimeMillis(),
                nodeCount = config.nodes.size,
                selections = existing?.selections.orEmpty(),
            )
            paths.profilesDir.mkdirs()
            writeTextAtomic(configFile(id), WispJson.compact.encodeToString(WispConfig.serializer(), config))
            val nextList = cur.profiles.filterNot { it.id == id } + meta
            persistIndexLocked(ProfileIndexFile(activeProfileId = id, profiles = nextList))
            val loaded = LoadedDesktopProfile(meta, config)
            _state.value = DesktopProfileState(
                profiles = nextList,
                activeProfileId = id,
                activeProfile = loaded,
            )
            Result.success(loaded)
        }
    }

    suspend fun importFromUrl(url: String, name: String? = null, existingId: String? = null): Result<LoadedDesktopProfile> =
        withContext(Dispatchers.IO) {
            val cleanUrl = url.trim()
            if (!cleanUrl.startsWith("https://", ignoreCase = true) &&
                !(cleanUrl.startsWith("http://", ignoreCase = true) && DesktopHttp.isLoopbackUrl(cleanUrl))
            ) {
                return@withContext Result.failure(IllegalArgumentException("订阅地址需使用 HTTPS"))
            }
            val body = runCatching {
                val req = Request.Builder()
                    .url(cleanUrl)
                    .header("User-Agent", "Wisp-Desktop/2.3.0 clash-verge")
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("订阅拉取失败（HTTP ${resp.code}）")
                    val b = resp.body ?: error("订阅返回为空")
                    DesktopHttp.readLimitedText(b, 12L * 1024L * 1024L) ?: error("订阅文件过大（超过 12 MB）")
                }
            }.getOrElse { return@withContext Result.failure(it) }

            val derivedName = name?.trim()?.takeIf { it.isNotEmpty() }
                ?: runCatching { java.net.URI(cleanUrl).host?.removePrefix("www.") }.getOrNull()
                ?: "订阅配置"
            importFromText(body, derivedName, sourceUrl = cleanUrl, existingId = existingId)
        }

    suspend fun selectProfile(profileId: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            val meta = cur.profiles.firstOrNull { it.id == profileId } ?: return@withLock false
            val cfg = loadConfigLocked(profileId) ?: return@withLock false
            persistIndexLocked(ProfileIndexFile(activeProfileId = profileId, profiles = cur.profiles))
            _state.value = cur.copy(activeProfileId = profileId, activeProfile = LoadedDesktopProfile(meta, cfg))
            true
        }
    }

    suspend fun updateSelection(profileId: String, groupTag: String, targetTag: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            val idx = cur.profiles.indexOfFirst { it.id == profileId }
            if (idx < 0) return@withLock false
            val updated = cur.profiles[idx].let { m ->
                m.copy(selections = m.selections + (groupTag to targetTag))
            }
            val nextList = cur.profiles.toMutableList().apply { set(idx, updated) }
            persistIndexLocked(ProfileIndexFile(activeProfileId = cur.activeProfileId, profiles = nextList))
            val nextActive = cur.activeProfile?.takeIf { it.meta.id == profileId }?.copy(meta = updated) ?: cur.activeProfile
            _state.value = cur.copy(profiles = nextList, activeProfile = nextActive)
            true
        }
    }

    suspend fun deleteProfile(profileId: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            val nextList = cur.profiles.filterNot { it.id == profileId }
            configFile(profileId).delete()
            val nextActiveId = if (cur.activeProfileId == profileId) nextList.firstOrNull()?.id else cur.activeProfileId
            val nextActive = nextActiveId?.let { id ->
                nextList.firstOrNull { it.id == id }?.let { meta ->
                    loadConfigLocked(id)?.let { LoadedDesktopProfile(meta, it) }
                }
            }
            persistIndexLocked(ProfileIndexFile(activeProfileId = nextActiveId, profiles = nextList))
            _state.value = DesktopProfileState(nextList, nextActiveId, nextActive)
            true
        }
    }

    private fun configFile(id: String): File = File(paths.profilesDir, "$id.wisp.json")

    private fun loadConfigLocked(id: String): WispConfig? = runCatching {
        val f = configFile(id)
        if (f.isFile) WispJson.json.decodeFromString(WispConfig.serializer(), f.readText(Charsets.UTF_8)) else null
    }.getOrNull()

    private fun persistIndexLocked(index: ProfileIndexFile) {
        paths.profilesDir.mkdirs()
        writeTextAtomic(indexFile, WispJson.json.encodeToString(ProfileIndexFile.serializer(), index))
    }
}

class DesktopPolicyStore(private val paths: DesktopPaths) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow(DesktopPolicyState())
    val state: StateFlow<DesktopPolicyState> = _state.asStateFlow()

    fun current(): DesktopPolicyState = _state.value

    suspend fun initialize() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val loaded = runCatching {
                if (paths.policyFile.isFile) {
                    WispJson.json.decodeFromString(DesktopPolicyState.serializer(), paths.policyFile.readText(Charsets.UTF_8))
                } else null
            }.getOrNull() ?: DesktopPolicyState()
            _state.value = loaded
        }
    }

    suspend fun replaceState(expected: DesktopPolicyState, next: DesktopPolicyState): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (_state.value != expected) return@withLock false
            val ok = runCatching {
                writeTextAtomic(paths.policyFile, WispJson.json.encodeToString(DesktopPolicyState.serializer(), next))
            }.isSuccess
            if (ok) _state.value = next
            ok
        }
    }

    suspend fun update(transform: (DesktopPolicyState) -> DesktopPolicyState): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val next = transform(_state.value)
            val ok = runCatching {
                writeTextAtomic(paths.policyFile, WispJson.json.encodeToString(DesktopPolicyState.serializer(), next))
            }.isSuccess
            if (ok) _state.value = next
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

    private val _state = MutableStateFlow(DesktopAccountState())
    val state: StateFlow<DesktopAccountState> = _state.asStateFlow()

    fun current(): DesktopAccountState = _state.value

    suspend fun initialize() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val loaded = runCatching {
                if (metaFile.isFile) {
                    WispJson.json.decodeFromString(PersistedDesktopAccount.serializer(), metaFile.readText(Charsets.UTF_8))
                } else null
            }.getOrNull()
            val devId = loaded?.deviceId?.takeIf { it.isNotBlank() }
                ?: "win_${UUID.randomUUID().toString().replace("-", "").take(16)}"
            val normUrl = DesktopHttp.normalizeServerUrl(loaded?.customServerUrl)
            val persisted = (loaded ?: PersistedDesktopAccount(deviceId = devId)).copy(
                deviceId = devId,
                customServerUrl = normUrl,
            )
            if (loaded == null || loaded.deviceId != devId || loaded.customServerUrl != normUrl) {
                persistLocked(persisted)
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
            val prevTok = if (tokenFile.isFile) runCatching { tokenFile.readText() }.getOrNull() else null
            val prevRef = if (refreshFile.isFile) runCatching { refreshFile.readText() }.getOrNull() else null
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
            val prevTok = if (tokenFile.isFile) runCatching { tokenFile.readText() }.getOrNull() else null
            val prevRef = if (refreshFile.isFile) runCatching { refreshFile.readText() }.getOrNull() else null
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

    suspend fun updateDevices(devices: List<DesktopDeviceSession>, expected: DesktopAccountState = current()): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val cur = _state.value
                if (cur.sessionEpoch != expected.sessionEpoch) return@withLock false
                val sess = cur.session ?: return@withLock false
                persistStateLocked(cur.copy(session = sess.copy(devices = devices)))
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
    ): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            if (cur.sessionEpoch != expected.sessionEpoch) return@withLock false
            val sess = cur.session ?: return@withLock false
            val next = cur.copy(
                session = sess.copy(lastSyncedAtMs = syncedAtMs, lastSyncRevision = revision),
                lastSyncPayload = payload,
                syncStatus = DesktopSyncStatus.SYNCED,
                lastError = null,
            )
            persistStateLocked(next)
        }
    }

    suspend fun signOut(expected: DesktopAccountState? = null): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            if (expected != null && cur.sessionEpoch != expected.sessionEpoch) return@withLock false
            val tokDel = runCatching { !tokenFile.exists() || tokenFile.delete() }.getOrDefault(false)
            val refDel = runCatching { !refreshFile.exists() || refreshFile.delete() }.getOrDefault(false)
            if (!tokDel || !refDel) return@withLock false
            persistStateLocked(
                cur.copy(
                    sessionEpoch = cur.sessionEpoch + 1,
                    session = null,
                    lastSyncPayload = null,
                    syncStatus = DesktopSyncStatus.IDLE,
                    lastError = null,
                ),
            )
        }
    }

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
        if (ok) _state.value = state
        return ok
    }

    private fun persistLocked(fileObj: PersistedDesktopAccount): Boolean = runCatching {
        paths.accountDir.mkdirs()
        writeTextAtomic(metaFile, WispJson.json.encodeToString(PersistedDesktopAccount.serializer(), fileObj))
    }.isSuccess
}
