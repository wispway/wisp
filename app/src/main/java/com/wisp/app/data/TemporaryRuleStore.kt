package com.wisp.app.data

import com.wisp.core.model.WispJson
import com.wisp.core.policy.TemporaryException
import com.wisp.core.policy.TemporaryRules
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
data class TemporaryRuleFile(val items: List<TemporaryException> = emptyList())

/**
 * Persistent storage for temporary exceptions (PRD §3.6 C, CONTRACT §11 C).
 * - Session-scoped items carry [sessionToken]; a fresh process starts with no token, so old
 *   session items are dropped on [initialize] and on manual VPN session teardown.
 * - Timed items use absolute [TemporaryException.expiresAtMs]; reload/restart never extends them.
 * Store mutations only update [_items] after atomic disk write succeeds.
 */
class TemporaryRuleStore(
    filesDir: File,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val file = File(File(filesDir, "temporary"), "temporary_rules.json")
    private val mutex = Mutex()
    private val _items = MutableStateFlow<List<TemporaryException>>(emptyList())
    val items: StateFlow<List<TemporaryException>> = _items.asStateFlow()

    @Volatile private var sessionToken: String = ""
    @Volatile var initialized: Boolean = false
        private set

    fun currentSessionToken(): String = sessionToken

    /** Non-suspend immediate invalidation on manual disconnect/revoke/timeout. */
    fun invalidateSessionNow(): String {
        val ended = sessionToken
        sessionToken = ""
        return ended
    }

    fun beginVpnSession(token: String) {
        sessionToken = token
    }

    fun activeFor(profileId: String, nowMs: Long = clock()): List<TemporaryException> =
        TemporaryRules.activeFor(_items.value, profileId, sessionToken, nowMs)

    suspend fun initialize() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val loaded = runCatching {
                if (file.isFile) WispJson.json.decodeFromString(TemporaryRuleFile.serializer(), file.readText()).items
                else emptyList()
            }.getOrDefault(emptyList())
            val now = clock()
            // A new process has no live VPN session token yet: session-scoped leftovers cannot carry over.
            val kept = loaded.filter { !it.isExpired(now) && it.expiresAtMs != null }
            if (kept != loaded) writeLocked(kept)
            else _items.value = loaded
            initialized = true
        }
    }

    /** Called after manual disconnect / revoke / service loss: drops session-scoped items, keeps timed ones. */
    suspend fun endSessionCleanup(ended: String = invalidateSessionNow()) = withContext(Dispatchers.IO) {
        mutex.withLock {
            // Cleanup may run after the next session has already started.
            val kept = _items.value.filterNot { it.expiresAtMs == null && it.sessionId == ended }
            if (kept != _items.value) writeLocked(kept)
        }
    }

    suspend fun upsert(item: TemporaryException): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = _items.value
            val next = current.filterNot {
                it.id == item.id ||
                    (it.profileId == item.profileId && it.type == item.type && it.value == item.value && it.port == item.port)
            } + item
            writeLocked(next)
        }
    }

    suspend fun remove(id: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock { writeLocked(_items.value.filterNot { it.id == id }) }
    }

    suspend fun removeMany(ids: Collection<String>): Boolean = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext true
        mutex.withLock {
            val set = ids.toSet()
            writeLocked(_items.value.filterNot { it.id in set })
        }
    }

    suspend fun pruneExpired(nowMs: Long = clock()): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val next = _items.value.filterNot { it.isExpired(nowMs) }
            if (next == _items.value) true else writeLocked(next)
        }
    }

    suspend fun restoreProfile(profileId: String, snapshot: List<TemporaryException>): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val restored = snapshot.filter { it.profileId == profileId && (it.expiresAtMs != null || it.sessionId == sessionToken) }
            val others = _items.value.filterNot { it.profileId == profileId }
            writeLocked(others + restored)
        }
    }

    suspend fun clearForProfile(profileId: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock { writeLocked(_items.value.filterNot { it.profileId == profileId }) }
    }

    private fun writeLocked(next: List<TemporaryException>): Boolean {
        val ok = runCatching {
            writeTextAtomic(file, WispJson.json.encodeToString(TemporaryRuleFile(next)))
        }.isSuccess
        if (ok) _items.value = next
        return ok
    }
}
