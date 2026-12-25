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
    private var lastSnapshotAtMs: Long? = null
    val generation: Int get() = synchronized(lock) { _generation }
    private val _window = MutableStateFlow(0L)
    val window: StateFlow<Long> = _window.asStateFlow()

    // libbox replays closed rows on successive snapshots. A reused ID with a new start is a new flow.
    private val ConnectionUi.key get() = id to createdAtMs

    /** A frozen list or confirmation dialog may outlive a connection, even if its id is reused. */
    fun liveIdsFor(targets: Collection<ConnectionUi>): List<String> {
        val live = allActive.value.associateBy { it.id }
        return targets.asSequence().filter { it.isActive && it.id.isNotBlank() && live[it.id]?.key == it.key }
            .map { it.id }.distinct().toList()
    }

    fun update(list: List<CoreConnection>, nowMs: Long = clock()) = synchronized(lock) {
        val previous = _allActive.value.associateBy { it.key }
        val recent = _recentClosed.value.associateByTo(LinkedHashMap()) { it.key }
        val active = ArrayList<ConnectionUi>()
        val seen = HashSet<Pair<String, Long>>()
        for (item in list) {
            val key = item.id to item.createdAtMs
            val prior = previous[key] ?: recent[key]
            val row = item.toUi().copy(sessionGeneration = prior?.sessionGeneration ?: _generation)
            if (row.isActive) {
                active += row
                seen += key
                recent.remove(key)
            } else {
                recent[key] = row
            }
        }
        // After a long gap (e.g. returning from the background) an absent row is not a recent close.
        // Explicit kernel close times above remain authoritative regardless of the gap.
        if (lastSnapshotAtMs?.let { nowMs - it <= RECENT_WINDOW_MS } == true) {
            for ((key, old) in previous) {
                if (key !in seen && key !in recent) recent[key] = old.copy(closedAtMs = nowMs)
            }
        }
        lastSnapshotAtMs = nowMs
        active.sortByDescending { it.createdAtMs }
        _total.value = active.size
        _allActive.value = active
        _connections.value = active.take(MAX_DISPLAY_ACTIVE)
        _recentClosed.value = recent.values.asSequence()
            .filter { nowMs - it.closedAtMs <= RECENT_WINDOW_MS }
            .sortedWith(compareByDescending<ConnectionUi> { it.closedAtMs }.thenByDescending { it.createdAtMs }.thenBy { it.id })
            .take(MAX_RECENT_CLOSED).toList()
    }

    /** A quiet tunnel may have status ticks but no connection events for several minutes. */
    fun expireRecent(nowMs: Long = clock()) = synchronized(lock) {
        val recent = _recentClosed.value
        if (recent.isNotEmpty() && nowMs - recent.last().closedAtMs > RECENT_WINDOW_MS) {
            _recentClosed.value = recent.takeWhile { nowMs - it.closedAtMs <= RECENT_WINDOW_MS }
        }
    }

    fun demoteActiveForSoftReload(nowMs: Long = clock()): Int = synchronized(lock) {
        update(emptyList(), nowMs)
        ++_generation
    }

    fun clear() {
        synchronized(lock) {
            _generation = 0
            lastSnapshotAtMs = null
            _total.value = 0
            _allActive.value = emptyList()
            _connections.value = emptyList()
            _recentClosed.value = emptyList()
            _window.value++
        }
    }

    companion object {
        const val MAX_DISPLAY_ACTIVE = 200
        const val MAX_RECENT_CLOSED = 200
        const val RECENT_WINDOW_MS = com.wisp.app.corebridge.RECENT_CONNECTION_WINDOW_MS
    }
}
