package com.wisp.app.data

import com.wisp.core.model.WispJson
import com.wisp.core.sync.SyncPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

@Serializable
data class WispDeviceSession(
    val deviceId: String = "",
    val name: String = "",
    val platform: String = "android",
    val lastSeenAtMs: Long = 0L,
    val current: Boolean = false,
)

@Serializable
data class WispAccountSession(
    val accountId: String = "",
    val username: String = "",
    val email: String? = null,
    val createdAtMs: Long = 0L,
    val syncEnabled: Boolean = true,
    val vaultEnabled: Boolean = false,
    val lastSyncedAtMs: Long = 0L,
    val lastSyncRevision: Long = 0L,
    val devices: List<WispDeviceSession> = emptyList(),
)

enum class SyncUiStatus { IDLE, SYNCING, SYNCED, ERROR }

@Serializable
private data class PersistedAccountFile(
    val deviceId: String = "",
    val customServerUrl: String? = null,
    val session: WispAccountSession? = null,
    val lastSyncPayload: SyncPayload? = null,
)

data class WispAccountState(
    val deviceId: String = "",
    val customServerUrl: String? = null,
    val session: WispAccountSession? = null,
    val lastSyncPayload: SyncPayload? = null,
    val syncStatus: SyncUiStatus = SyncUiStatus.IDLE,
    val lastError: String? = null,
) {
    val isSignedIn: Boolean get() = session != null && session.accountId.isNotBlank()
}

/**
 * Local-first Wisp Account session & sync metadata store (v1.8.0).
 * - Unregistered users keep 100% of local proxy, routing, profile, and scene features.
 * - Signing out clears ONLY cloud session & token; local profiles, rules, and scenes are never deleted.
 * - Auth tokens are stored in a dedicated private file separate from sync payloads and exports.
 */
class WispAccountStore(filesDir: File) {
    private val dir = File(filesDir, "account")
    private val metaFile = File(dir, "account.json")
    private val tokenFile = File(dir, "session.tok")
    private val mutex = Mutex()

    private val _state = MutableStateFlow(WispAccountState())
    val state: StateFlow<WispAccountState> = _state.asStateFlow()

    fun current(): WispAccountState = _state.value

    suspend fun initialize() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val loaded = runCatching {
                if (metaFile.isFile) {
                    WispJson.json.decodeFromString(PersistedAccountFile.serializer(), metaFile.readText(Charsets.UTF_8))
                } else null
            }.getOrNull()
            val deviceId = loaded?.deviceId?.takeIf { it.isNotBlank() }
                ?: "and_${UUID.randomUUID().toString().replace("-", "").take(16)}"
            val persisted = (loaded ?: PersistedAccountFile(deviceId = deviceId)).copy(deviceId = deviceId)
            if (loaded == null || loaded.deviceId != deviceId) {
                persistLocked(persisted)
            }
            _state.value = WispAccountState(
                deviceId = persisted.deviceId,
                customServerUrl = persisted.customServerUrl,
                session = persisted.session,
                lastSyncPayload = persisted.lastSyncPayload,
                syncStatus = if (persisted.session?.lastSyncedAtMs ?: 0L > 0L) SyncUiStatus.SYNCED else SyncUiStatus.IDLE,
            )
        }
    }

    suspend fun readAuthToken(): String? = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                if (tokenFile.isFile) tokenFile.readText(Charsets.UTF_8).trim().takeIf { it.isNotEmpty() } else null
            }.getOrNull()
        }
    }

    suspend fun saveSession(session: WispAccountSession, authToken: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            val tokenOk = runCatching {
                dir.mkdirs()
                writeTextAtomic(tokenFile, authToken.trim())
            }.isSuccess
            if (!tokenOk) return@withLock false
            val next = cur.copy(
                session = session,
                syncStatus = if (session.lastSyncedAtMs > 0L) SyncUiStatus.SYNCED else SyncUiStatus.IDLE,
                lastError = null,
            )
            persistStateLocked(next)
        }
    }

    suspend fun setCustomServerUrl(rawUrl: String?): Boolean = withContext(Dispatchers.IO) {
        val normalized = normalizeServerUrl(rawUrl)
        if (rawUrl != null && rawUrl.trim().isNotEmpty() && normalized == null) return@withContext false
        mutex.withLock {
            val next = _state.value.copy(customServerUrl = normalized, lastError = null)
            persistStateLocked(next)
        }
    }

    suspend fun updateSyncPreferences(
        syncEnabled: Boolean? = null,
        vaultEnabled: Boolean? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            val sess = cur.session ?: return@withLock false
            val nextSess = sess.copy(
                syncEnabled = syncEnabled ?: sess.syncEnabled,
                vaultEnabled = vaultEnabled ?: sess.vaultEnabled,
            )
            persistStateLocked(cur.copy(session = nextSess))
        }
    }

    suspend fun updateDevices(devices: List<WispDeviceSession>): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            val sess = cur.session ?: return@withLock false
            persistStateLocked(cur.copy(session = sess.copy(devices = devices)))
        }
    }

    fun setSyncing() {
        _state.value = _state.value.copy(syncStatus = SyncUiStatus.SYNCING, lastError = null)
    }

    fun setSyncError(message: String) {
        _state.value = _state.value.copy(syncStatus = SyncUiStatus.ERROR, lastError = message)
    }

    suspend fun recordSyncComplete(
        revision: Long,
        syncedAtMs: Long,
        payload: SyncPayload,
    ): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            val sess = cur.session ?: return@withLock false
            val next = cur.copy(
                session = sess.copy(lastSyncedAtMs = syncedAtMs, lastSyncRevision = revision),
                lastSyncPayload = payload,
                syncStatus = SyncUiStatus.SYNCED,
                lastError = null,
            )
            persistStateLocked(next)
        }
    }

    /** Clears cloud session & token while preserving 100% of local profiles, rules, and scenes. */
    suspend fun signOut(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching { if (tokenFile.exists()) tokenFile.delete() }
            val cur = _state.value
            val next = cur.copy(
                session = null,
                syncStatus = SyncUiStatus.IDLE,
                lastError = null,
            )
            persistStateLocked(next)
        }
    }

    private fun persistStateLocked(state: WispAccountState): Boolean {
        val fileObj = PersistedAccountFile(
            deviceId = state.deviceId,
            customServerUrl = state.customServerUrl,
            session = state.session,
            lastSyncPayload = state.lastSyncPayload,
        )
        val ok = persistLocked(fileObj)
        if (ok) _state.value = state
        return ok
    }

    private fun persistLocked(fileObj: PersistedAccountFile): Boolean = runCatching {
        dir.mkdirs()
        writeTextAtomic(metaFile, WispJson.json.encodeToString(PersistedAccountFile.serializer(), fileObj))
    }.isSuccess

    companion object {
        /**
         * Accepts HTTPS URLs for production servers and localhost/127.0.0.1 HTTP for local self-hosted dev/tests.
         * Strips trailing slashes for deterministic REST path concatenation.
         */
        fun normalizeServerUrl(raw: String?): String? {
            val trimmed = raw?.trim()?.trimEnd('/') ?: return null
            if (trimmed.isEmpty()) return null
            val lower = trimmed.lowercase()
            val validScheme = lower.startsWith("https://") ||
                lower.startsWith("http://127.0.0.1") ||
                lower.startsWith("http://localhost") ||
                lower.startsWith("http://10.0.2.2")
            if (!validScheme) return null
            val hostPart = trimmed.substringAfter("://").substringBefore('/')
            if (hostPart.isBlank() || hostPart.contains('@') || hostPart.contains(' ')) return null
            return trimmed
        }
    }
}
