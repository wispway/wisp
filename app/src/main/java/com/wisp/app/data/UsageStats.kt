package com.wisp.app.data

import com.wisp.core.model.WispJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

@Serializable
data class UsageAmount(val up: Long = 0, val down: Long = 0) {
    val isEmpty: Boolean get() = up == 0L && down == 0L
}

@Serializable
data class LastSessionSummary(
    val profileName: String = "",
    val startedAtMs: Long = 0L,
    val endedAtMs: Long = 0L,
    val durationMs: Long = 0L,
    val upBytes: Long = 0L,
    val downBytes: Long = 0L,
    val peakConnections: Int = 0,
) {
    val totalBytes: Long get() = (upBytes + downBytes).coerceAtLeast(0L)
    val isValid: Boolean get() = endedAtMs > 0L && durationMs > 0L
}

/**
 * Local traffic summary kept on disk (PRD §3.5 D): only today, this week (Monday start),
 * this month totals and aggregate last-session summary. No per-app, per-node or domain history.
 */
@Serializable
data class UsageData(
    val dayKey: String = "",
    val day: UsageAmount = UsageAmount(),
    val weekKey: String = "",
    val week: UsageAmount = UsageAmount(),
    val monthKey: String = "",
    val month: UsageAmount = UsageAmount(),
    val lastSession: LastSessionSummary? = null,
) {
    val isEmpty: Boolean get() = day.isEmpty && week.isEmpty && month.isEmpty && lastSession == null
}

object UsagePeriods {
    fun keys(nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Triple<String, String, String> {
        val date = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val day = date.toString()
        val monday = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val week = monday.toString()
        val month = YearMonth.from(date).toString()
        return Triple(day, week, month)
    }

    /** Drops buckets whose day/week/month has passed so the next view or increment starts from zero. */
    fun normalize(data: UsageData, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): UsageData {
        val (day, week, month) = keys(nowMs, zone)
        return UsageData(
            dayKey = day,
            day = if (data.dayKey == day) data.day else UsageAmount(),
            weekKey = week,
            week = if (data.weekKey == week) data.week else UsageAmount(),
            monthKey = month,
            month = if (data.monthKey == month) data.month else UsageAmount(),
            lastSession = data.lastSession,
        )
    }

    fun add(
        data: UsageData,
        deltaUp: Long,
        deltaDown: Long,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): UsageData {
        val up = deltaUp.coerceAtLeast(0)
        val down = deltaDown.coerceAtLeast(0)
        val base = normalize(data, nowMs, zone)
        if (up == 0L && down == 0L) return base
        fun UsageAmount.plus() = UsageAmount(this.up + up, this.down + down)
        return base.copy(day = base.day.plus(), week = base.week.plus(), month = base.month.plus())
    }

    fun clear(nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): UsageData {
        val (day, week, month) = keys(nowMs, zone)
        return UsageData(dayKey = day, weekKey = week, monthKey = month)
    }
}

/**
 * Converts kernel session byte counters into deltas without double counting:
 * first sample sets a baseline, repeated samples add nothing, counter rollback rebases that
 * direction and a new session starts fresh. Rates are never used to guess totals.
 */
class UsageTracker {
    private var baseUp: Long? = null
    private var baseDown: Long? = null
    var sessionUp = 0L
        private set
    var sessionDown = 0L
        private set
    var peakConnections = 0
        private set

    fun observeConnections(count: Int) {
        peakConnections = maxOf(peakConnections, count)
    }

    fun endSession() {
        rebase()
        sessionUp = 0L
        sessionDown = 0L
        peakConnections = 0
    }

    /** A runtime reload restarts kernel counters, not the user's VPN session. */
    fun rebase() {
        baseUp = null
        baseDown = null
    }

    fun observe(
        available: Boolean,
        totalUp: Long,
        totalDown: Long,
        nowMs: Long,
        record: (Long, Long, Long) -> Unit,
    ): Boolean {
        if (!available) return false
        val up = totalUp.coerceAtLeast(0)
        val down = totalDown.coerceAtLeast(0)
        val bu = baseUp
        val bd = baseDown
        if (bu == null || bd == null) {
            baseUp = up
            baseDown = down
            return false
        }
        val du = if (up >= bu) up - bu else 0L
        val dd = if (down >= bd) down - bd else 0L
        baseUp = up
        baseDown = down
        if (du == 0L && dd == 0L) return false
        sessionUp += du
        sessionDown += dd
        record(du, dd, nowMs)
        return true
    }
}

/**
 * Persistent local usage totals. Memory updates happen on each verified delta; disk writes are
 * coalesced by [flush] (periodically while connected and once on disconnect).
 */
class UsageStore(
    private val filesDir: File,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    private val file = File(filesDir, "usage/usage.json")
    private val lock = Any()
    private val writer = Mutex()
    private val _state = MutableStateFlow(UsageData())
    val state: StateFlow<UsageData> = _state.asStateFlow()

    private var dirty = false
    private var sequence = 0L
    private var initialized = false

    suspend fun initialize() {
        withContext(Dispatchers.IO) {
            val loaded = runCatching {
                if (file.exists()) WispJson.json.decodeFromString(UsageData.serializer(), file.readText(Charsets.UTF_8))
                else UsageData()
            }.getOrElse { UsageData() }
            val normalized = UsagePeriods.normalize(loaded, System.currentTimeMillis(), zone)
            synchronized(lock) {
                _state.value = normalized
                initialized = true
                dirty = normalized != loaded || !file.exists()
            }
            if (dirty) flush()
        }
    }

    fun record(deltaUp: Long, deltaDown: Long, nowMs: Long = System.currentTimeMillis()): UsageData {
        synchronized(lock) {
            val next = UsagePeriods.add(_state.value, deltaUp, deltaDown, nowMs, zone)
            if (next != _state.value) {
                _state.value = next
                dirty = true
                sequence++
            }
            return next
        }
    }

    fun recordLastSession(summary: LastSessionSummary) {
        if (!summary.isValid) return
        synchronized(lock) {
            _state.value = _state.value.copy(lastSession = summary)
            dirty = true
            sequence++
        }
    }

    /** Current buckets normalized to [nowMs] without touching the persisted totals. */
    fun snapshot(nowMs: Long = System.currentTimeMillis()): UsageData =
        UsagePeriods.normalize(_state.value, nowMs, zone)

    fun isDirty(): Boolean = synchronized(lock) { dirty }

    suspend fun clear(nowMs: Long = System.currentTimeMillis()): UsageData {
        clearInMemory(nowMs)
        flush()
        return synchronized(lock) { _state.value }
    }

    internal fun clearInMemory(nowMs: Long) {
        synchronized(lock) {
            val cleared = UsagePeriods.clear(nowMs, zone)
            _state.value = cleared
            dirty = true
            sequence++
        }
    }

    // Periodic flush, disconnect and clear must never race on the same temporary file.
    suspend fun flush() = withContext(Dispatchers.IO) { writer.withLock { writeSnapshot() } }

    private fun writeSnapshot() {
        val snap: UsageData
        val seq: Long
        synchronized(lock) {
            if (!dirty) return
            snap = _state.value
            seq = sequence
        }
        val ok = runCatching {
            writeTextAtomic(file, WispJson.json.encodeToString(UsageData.serializer(), snap))
        }.isSuccess
        if (ok) {
            synchronized(lock) {
                if (sequence == seq) dirty = false
            }
        }
    }
}
