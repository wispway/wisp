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
import java.net.URI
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
    val avatarUrl: String? = null,
    val role: String = "user",
    val createdAtMs: Long = 0L,
    val syncEnabled: Boolean = true,
    val vaultEnabled: Boolean = false,
    val lastSyncedAtMs: Long = 0L,
    val lastSyncRevision: Long = 0L,
    val devices: List<WispDeviceSession> = emptyList(),
    val hasPassword: Boolean = true,
    val oauthProviders: List<String> = emptyList(),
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
    internal val sessionEpoch: Long = 0L,
) {
    val isSignedIn: Boolean get() = session != null && session.accountId.isNotBlank()
}

/**
 * Local-first Wisp Account session & sync metadata store.
 * - Unregistered users keep 100% of local proxy, routing, profile, and scene features.
 * - Signing out clears ONLY cloud session & tokens; local profiles, rules, and scenes are never deleted.
 * - Access and refresh tokens are stored in dedicated private files separate from sync payloads and exports.
 */
class WispAccountStore(filesDir: File) {
    private val dir = File(filesDir, "account")
    private val metaFile = File(dir, "account.json")
    private val tokenFile = File(dir, "session.tok")
    private val refreshTokenFile = File(dir, "refresh.tok")
    private val mutex = Mutex()
    private var passwordWritePending = false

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
            val normalizedUrl = normalizeBaseUrl(loaded?.customServerUrl)
            val persisted = (loaded ?: PersistedAccountFile(deviceId = deviceId)).copy(
                deviceId = deviceId,
                customServerUrl = normalizedUrl,
            )
            if (loaded == null || loaded.deviceId != deviceId || loaded.customServerUrl != normalizedUrl) {
                persistLocked(persisted)
            }
            _state.value = WispAccountState(
                sessionEpoch = _state.value.sessionEpoch + 1,
                deviceId = persisted.deviceId,
                customServerUrl = persisted.customServerUrl,
                session = persisted.session,
                lastSyncPayload = persisted.lastSyncPayload.takeIf { persisted.session != null },
                syncStatus = if ((persisted.session?.lastSyncedAtMs ?: 0L) > 0L) SyncUiStatus.SYNCED else SyncUiStatus.IDLE,
            )
        }
    }

    suspend fun setCustomServerUrl(raw: String?): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            val nextUrl = if (raw.isNullOrBlank()) {
                null
            } else {
                normalizeBaseUrl(raw) ?: return@withLock false
            }
            if (cur.customServerUrl == nextUrl) return@withLock true
            if (cur.session != null) return@withLock false
            persistStateLocked(cur.copy(customServerUrl = nextUrl, sessionEpoch = cur.sessionEpoch + 1))
        }
    }

    suspend fun readAuthToken(expected: WispAccountState = current()): String? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!expected.isSignedIn || _state.value.sessionEpoch != expected.sessionEpoch) return@withLock null
            runCatching {
                if (tokenFile.isFile) tokenFile.readText(Charsets.UTF_8).trim().takeIf { it.isNotEmpty() } else null
            }.getOrNull()
        }
    }

    suspend fun readRefreshToken(expected: WispAccountState = current()): String? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!expected.isSignedIn || _state.value.sessionEpoch != expected.sessionEpoch) return@withLock null
            runCatching {
                if (refreshTokenFile.isFile) refreshTokenFile.readText(Charsets.UTF_8).trim().takeIf { it.isNotEmpty() } else null
            }.getOrNull()
        }
    }

    suspend fun saveSession(
        session: WispAccountSession,
        authToken: String,
        refreshToken: String? = null,
        expected: WispAccountState = current(),
    ): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            if (cur.sessionEpoch != expected.sessionEpoch) return@withLock false
            if (session.accountId.isBlank() || authToken.isBlank()) return@withLock false
            val previousToken = if (tokenFile.isFile) runCatching { tokenFile.readText() }.getOrNull() else null
            val previousRefresh = if (refreshTokenFile.isFile) runCatching { refreshTokenFile.readText() }.getOrNull() else null
            val cleanRefresh = refreshToken?.trim()?.takeIf { it.isNotEmpty() }

            val tokensOk = runCatching {
                dir.mkdirs()
                writeTextAtomic(tokenFile, authToken.trim())
                if (cleanRefresh != null) {
                    writeTextAtomic(refreshTokenFile, cleanRefresh)
                } else if (refreshTokenFile.exists()) {
                    check(refreshTokenFile.delete())
                }
            }.isSuccess
            if (!tokensOk) {
                rollbackTokens(previousToken, previousRefresh)
                return@withLock false
            }

            val next = cur.copy(
                sessionEpoch = cur.sessionEpoch + 1,
                session = session,
                lastSyncPayload = cur.lastSyncPayload.takeIf { cur.session?.accountId == session.accountId },
                syncStatus = if (session.lastSyncedAtMs > 0L) SyncUiStatus.SYNCED else SyncUiStatus.IDLE,
                lastError = null,
            )
            if (persistStateLocked(next)) return@withLock true
            rollbackTokens(previousToken, previousRefresh)
            false
        }
    }

    suspend fun updateTokens(
        authToken: String,
        refreshToken: String? = null,
        expectedAccountId: String? = null,
        expected: WispAccountState = current(),
    ): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            if (cur.sessionEpoch != expected.sessionEpoch) return@withLock false
            val sess = cur.session ?: return@withLock false
            if (expectedAccountId != null && sess.accountId != expectedAccountId) return@withLock false
            if (authToken.isBlank()) return@withLock false
            val previousToken = if (tokenFile.isFile) runCatching { tokenFile.readText() }.getOrNull() else null
            val previousRefresh = if (refreshTokenFile.isFile) runCatching { refreshTokenFile.readText() }.getOrNull() else null
            val cleanRefresh = refreshToken?.trim()?.takeIf { it.isNotEmpty() }
            val ok = runCatching {
                dir.mkdirs()
                writeTextAtomic(tokenFile, authToken.trim())
                if (cleanRefresh != null) {
                    writeTextAtomic(refreshTokenFile, cleanRefresh)
                }
            }.isSuccess
            if (!ok) {
                rollbackTokens(previousToken, previousRefresh)
            }
            ok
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

    suspend fun updateProfile(
        username: String?,
        email: String?,
        avatarUrl: String?,
        expected: WispAccountState = current(),
        role: String? = null,
        hasPassword: Boolean? = null,
        oauthProviders: List<String>? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            val sess = cur.session ?: return@withLock false
            if (cur.sessionEpoch != expected.sessionEpoch) return@withLock false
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

    suspend fun markPasswordSet(expected: WispAccountState = current()): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            val sess = cur.session ?: return@withLock false
            if (cur.sessionEpoch != expected.sessionEpoch) return@withLock false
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

    suspend fun updateDevices(devices: List<WispDeviceSession>, expected: WispAccountState = current()): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            val sess = cur.session ?: return@withLock false
            if (cur.sessionEpoch != expected.sessionEpoch) return@withLock false
            persistStateLocked(cur.copy(session = sess.copy(devices = devices)))
        }
    }

    internal suspend fun setSyncStatus(expected: WispAccountState, status: SyncUiStatus, error: String? = null): Boolean = mutex.withLock {
        val current = _state.value
        if (!current.isSignedIn || current.sessionEpoch != expected.sessionEpoch) return@withLock false
        _state.value = current.copy(syncStatus = status, lastError = error)
        true
    }

    suspend fun recordSyncComplete(
        revision: Long,
        syncedAtMs: Long,
        payload: SyncPayload,
        expectedAccountId: String? = null,
        expected: WispAccountState = current(),
        importPending: Boolean = false,
        applyLocal: suspend (commit: () -> Boolean) -> Boolean = { it() },
    ): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cur = _state.value
            if (cur.sessionEpoch != expected.sessionEpoch) return@withLock false
            val sess = cur.session ?: return@withLock false
            if (expectedAccountId != null && sess.accountId != expectedAccountId) return@withLock false
            val next = cur.copy(
                session = sess.copy(lastSyncedAtMs = syncedAtMs, lastSyncRevision = revision),
                lastSyncPayload = payload,
                syncStatus = if (importPending) SyncUiStatus.SYNCING else SyncUiStatus.SYNCED,
                lastError = null,
            )
            applyLocal { persistStateLocked(next) }
        }
    }

    /** Clears cloud session & tokens while preserving 100% of local profiles, rules, scenes, and server URL. */
    suspend fun signOut(expected: WispAccountState = current()): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (_state.value.sessionEpoch != expected.sessionEpoch) return@withLock false
            val tokDeleted = runCatching { !tokenFile.exists() || tokenFile.delete() }.getOrDefault(false)
            val refDeleted = runCatching { !refreshTokenFile.exists() || refreshTokenFile.delete() }.getOrDefault(false)
            if (!tokDeleted || !refDeleted) return@withLock false
            val cur = _state.value
            val next = cur.copy(
                sessionEpoch = cur.sessionEpoch + 1,
                session = null,
                lastSyncPayload = null,
                syncStatus = SyncUiStatus.IDLE,
                lastError = null,
            )
            persistStateLocked(next)
        }
    }

    private fun rollbackTokens(previousToken: String?, previousRefresh: String?) {
        runCatching {
            if (previousToken == null) tokenFile.delete() else writeTextAtomic(tokenFile, previousToken)
        }
        runCatching {
            if (previousRefresh == null) refreshTokenFile.delete() else writeTextAtomic(refreshTokenFile, previousRefresh)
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
        if (ok) {
            passwordWritePending = false
            _state.value = state
        }
        return ok
    }

    private fun persistLocked(fileObj: PersistedAccountFile): Boolean = runCatching {
        dir.mkdirs()
        writeTextAtomic(metaFile, WispJson.json.encodeToString(PersistedAccountFile.serializer(), fileObj))
    }.isSuccess

    companion object {
        fun normalizeBaseUrl(raw: String?): String? {
            val trimmed = raw?.trim()?.trimEnd('/') ?: return null
            if (trimmed.isEmpty()) return null
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            if (uri.host.isNullOrBlank() || uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
                uri.port !in -1..65535 || uri.port == 0) return null
            if (!uri.scheme.equals("https", true) && !(uri.scheme.equals("http", true) && WispHttp.isLoopbackUrl(trimmed))) return null
            return trimmed
        }
    }
}
