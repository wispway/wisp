package com.wisp.app.data

import com.wisp.app.corebridge.CoreConnection
import com.wisp.app.service.ConnectionUi
import com.wisp.app.service.toUi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-memory connections snapshot for the current running session only (never persisted to disk).
 * - [connections]: active connections capped to 200 rows (PRD FR-13).
 * - [allActive]: full active snapshot used for accurate per-app aggregation before display capping.
 * - [recentClosed]: bounded RAM-only window of recently ended connections in this session so
 *   short-lived mobile requests remain inspectable and verifiable after policy edits.
 * - [generation]: monotonic counter incremented on in-session soft policy reloads so post-change
 *   connections are separated from pre-change connections without wall-clock skew.
 */
class ConnectionStore(
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val _connections = MutableStateFlow<List<ConnectionUi>>(emptyList())
    val connections: StateFlow<List<ConnectionUi>> = _connections.asStateFlow()

    private val _allActive = MutableStateFlow<List<ConnectionUi>>(emptyList())
    val allActive: StateFlow<List<ConnectionUi>> = _allActive.asStateFlow()

    private val _recentClosed = MutableStateFlow<List<ConnectionUi>>(emptyList())
    val recentClosed: StateFlow<List<ConnectionUi>> = _recentClosed.asStateFlow()

    private val _total = MutableStateFlow(0)
    val total: StateFlow<Int> = _total.asStateFlow()

    private var _generation = 0
    val generation: Int get() = synchronized(lock) { _generation }

    fun update(list: List<CoreConnection>, nowMs: Long = clock()) {
        synchronized(lock) {
            val gen = _generation
            val prevActiveById = _allActive.value.associateBy { it.id }
            val activeRaw = mutableListOf<ConnectionUi>()
            val incomingClosed = LinkedHashMap<String, ConnectionUi>()
            for (item in list) {
                val base = item.toUi()
                val preservedGen = prevActiveById[base.id]?.sessionGeneration ?: gen
                val ui = base.copy(sessionGeneration = preservedGen)
                if (ui.closedAtMs <= 0L) {
                    activeRaw += ui
                } else if (nowMs - ui.closedAtMs <= RECENT_WINDOW_MS) {
                    incomingClosed[ui.id] = ui
                }
            }
            val activeSorted = activeRaw.sortedByDescending { it.createdAtMs }
            val activeIds = activeSorted.mapTo(HashSet(activeSorted.size)) { it.id }

            val mergedClosed = LinkedHashMap<String, ConnectionUi>()
            for (prev in _allActive.value) {
                if (prev.id !in activeIds && prev.id !in incomingClosed) {
                    mergedClosed[prev.id] = prev.copy(closedAtMs = nowMs)
                }
            }
            for ((id, item) in incomingClosed) {
                if (id !in activeIds) mergedClosed[id] = item
            }
            for (existing in _recentClosed.value) {
                if (existing.id !in activeIds && existing.id !in mergedClosed &&
                    nowMs - existing.closedAtMs <= RECENT_WINDOW_MS
                ) {
                    mergedClosed[existing.id] = existing
                }
            }

            val closedSorted = mergedClosed.values
                .filter { it.closedAtMs > 0L && nowMs - it.closedAtMs <= RECENT_WINDOW_MS }
                .sortedWith(compareByDescending<ConnectionUi> { it.closedAtMs }.thenByDescending { it.createdAtMs })
                .take(MAX_RECENT_CLOSED)

            _total.value = activeSorted.size
            _allActive.value = activeSorted
            _connections.value = activeSorted.take(MAX_DISPLAY_ACTIVE)
            _recentClosed.value = closedSorted
        }
    }

    /**
     * Used during an in-session soft policy reload: existing active connections keep their old
     * generation and move to the recent closed window, while [generation] advances for newly
     * observed connections from the reloaded kernel instance.
     */
    fun demoteActiveForSoftReload(nowMs: Long = clock()): Int = synchronized(lock) {
        val merged = LinkedHashMap<String, ConnectionUi>()
        for (conn in _allActive.value) {
            merged[conn.id] = conn.copy(closedAtMs = nowMs)
        }
        for (existing in _recentClosed.value) {
            if (existing.id !in merged && nowMs - existing.closedAtMs <= RECENT_WINDOW_MS) {
                merged[existing.id] = existing
            }
        }
        val closedSorted = merged.values
            .sortedWith(compareByDescending<ConnectionUi> { it.closedAtMs }.thenByDescending { it.createdAtMs })
            .take(MAX_RECENT_CLOSED)
        _generation++
        _total.value = 0
        _allActive.value = emptyList()
        _connections.value = emptyList()
        _recentClosed.value = closedSorted
        _generation
    }

    fun clear() {
        synchronized(lock) {
            _generation = 0
            _total.value = 0
            _allActive.value = emptyList()
            _connections.value = emptyList()
            _recentClosed.value = emptyList()
        }
    }

    companion object {
        const val MAX_DISPLAY_ACTIVE = 200
        const val MAX_RECENT_CLOSED = 200
        const val RECENT_WINDOW_MS = 180_000L
    }
}
