package com.wisp.app.data

import com.wisp.core.model.Reserved
import com.wisp.core.model.Targets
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
import java.time.ZoneId

enum class UsagePeriod(val label: String) {
    DAY("今日"),
    WEEK("本周"),
    MONTH("本月"),
}

/**
 * Local aggregate per-app traffic totals (v1.3.0): ONLY proxy/direct up/down byte sums.
 * Never persists domains, IPs, ports, or timestamps.
 */
@Serializable
data class AppTrafficTotals(
    val proxyUp: Long = 0L,
    val proxyDown: Long = 0L,
    val directUp: Long = 0L,
    val directDown: Long = 0L,
) {
    val totalUp: Long get() = (proxyUp + directUp).coerceAtLeast(0L)
    val totalDown: Long get() = (proxyDown + directDown).coerceAtLeast(0L)
    val proxyTotal: Long get() = (proxyUp + proxyDown).coerceAtLeast(0L)
    val directTotal: Long get() = (directUp + directDown).coerceAtLeast(0L)
    val total: Long get() = (proxyTotal + directTotal).coerceAtLeast(0L)
    val isEmpty: Boolean get() = total <= 0L

    operator fun plus(other: AppTrafficTotals): AppTrafficTotals = AppTrafficTotals(
        proxyUp = (proxyUp + other.proxyUp).coerceAtLeast(0L),
        proxyDown = (proxyDown + other.proxyDown).coerceAtLeast(0L),
        directUp = (directUp + other.directUp).coerceAtLeast(0L),
        directDown = (directDown + other.directDown).coerceAtLeast(0L),
    )
}

@Serializable
data class AppUsageData(
    val dayKey: String = "",
    val day: Map<String, AppTrafficTotals> = emptyMap(),
    val weekKey: String = "",
    val week: Map<String, AppTrafficTotals> = emptyMap(),
    val monthKey: String = "",
    val month: Map<String, AppTrafficTotals> = emptyMap(),
) {
    fun bucket(period: UsagePeriod): Map<String, AppTrafficTotals> = when (period) {
        UsagePeriod.DAY -> day
        UsagePeriod.WEEK -> week
        UsagePeriod.MONTH -> month
    }
}

/** Lightweight sample extracted from live kernel connections (zero host/domain allocation). */
data class AppFlowSample(
    val key: String,
    val packageName: String?,
    val isDirect: Boolean,
    val isReject: Boolean,
    val upload: Long,
    val download: Long,
    val closed: Boolean,
)

object AppUsagePeriods {
    fun normalize(data: AppUsageData, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): AppUsageData {
        val (day, week, month) = UsagePeriods.keys(nowMs, zone)
        return AppUsageData(
            dayKey = day,
            day = if (data.dayKey == day) data.day else emptyMap(),
            weekKey = week,
            week = if (data.weekKey == week) data.week else emptyMap(),
            monthKey = month,
            month = if (data.monthKey == month) data.month else emptyMap(),
        )
    }

    fun addBatch(
        data: AppUsageData,
        deltas: Map<String, AppTrafficTotals>,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): AppUsageData {
        val base = normalize(data, nowMs, zone)
        val nonEmpty = deltas.filter { it.key.isNotBlank() && !it.value.isEmpty }
        if (nonEmpty.isEmpty()) return base
        fun merge(target: Map<String, AppTrafficTotals>): Map<String, AppTrafficTotals> {
            val out = LinkedHashMap(target)
            for ((pkg, delta) in nonEmpty) {
                val prev = out[pkg]
                out[pkg] = if (prev == null) delta else prev + delta
            }
            return out
        }
        return base.copy(
            day = merge(base.day),
            week = merge(base.week),
            month = merge(base.month),
        )
    }

    fun clear(nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): AppUsageData {
        val (day, week, month) = UsagePeriods.keys(nowMs, zone)
        return AppUsageData(dayKey = day, weekKey = week, monthKey = month)
    }
}

/**
 * Pure JVM stateful delta tracker converting cumulative per-connection byte counters into
 * non-overlapping per-app deltas.
 * - Multi-package / shared UID or empty package flows return packageName == null and are NOT
 *   attributed to any guessed app; they transparently appear in the unattributed bucket.
 * - Keyed by "${id}@${createdAtMs}" so reused IDs never lose or double-count deltas.
 */
class AppUsageTracker(private val maxTrackedConnections: Int = 4096) {
    private data class Cursor(var up: Long, var down: Long, var lastTick: Long)

    private val lock = Any()
    private val seen = LinkedHashMap<String, Cursor>()
    private var tick = 0L

    fun resetSession() {
        synchronized(lock) {
            seen.clear()
            tick = 0L
        }
    }

    fun observe(samples: List<AppFlowSample>): Map<String, AppTrafficTotals> {
        if (samples.isEmpty()) return emptyMap()
        synchronized(lock) {
            tick++
            val deltas = LinkedHashMap<String, AppTrafficTotals>()
            val activeKeys = HashSet<String>(samples.size)
            for (s in samples) {
                if (s.key.isEmpty()) continue
                val up = s.upload.coerceAtLeast(0L)
                val down = s.download.coerceAtLeast(0L)
                val prev = seen[s.key]
                val du = if (prev == null) up else if (up >= prev.up) up - prev.up else 0L
                val dd = if (prev == null) down else if (down >= prev.down) down - prev.down else 0L
                if (s.closed) {
                    seen.remove(s.key)
                } else {
                    activeKeys += s.key
                    if (prev == null) {
                        seen[s.key] = Cursor(up, down, tick)
                    } else {
                        prev.up = up
                        prev.down = down
                        prev.lastTick = tick
                    }
                }
                if (s.isReject || (du == 0L && dd == 0L)) continue
                val pkg = s.packageName?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                val add = if (s.isDirect) {
                    AppTrafficTotals(directUp = du, directDown = dd)
                } else {
                    AppTrafficTotals(proxyUp = du, proxyDown = dd)
                }
                val cur = deltas[pkg]
                deltas[pkg] = if (cur == null) add else cur + add
            }
            // Drop stale connections that disappeared from kernel snapshot without a closed marker.
            if (seen.size > activeKeys.size + 64) {
                val it = seen.entries.iterator()
                while (it.hasNext()) {
                    val e = it.next()
                    if (tick - e.value.lastTick > 3L) it.remove()
                }
            }
            while (seen.size > maxTrackedConnections) {
                val oldest = seen.entries.firstOrNull() ?: break
                seen.remove(oldest.key)
            }
            return deltas
        }
    }

    companion object {
        fun isDirectOutbound(outbound: String): Boolean {
            val tag = outbound.trim()
            return tag == Reserved.DIRECT_OUTBOUND || tag.equals(Targets.DIRECT, ignoreCase = true)
        }

        fun isRejectOutbound(outbound: String): Boolean {
            val tag = outbound.trim()
            return tag.equals(Targets.REJECT, ignoreCase = true) || tag.equals("block", ignoreCase = true)
        }
    }
}

data class AppUsageRowUi(
    val packageName: String,
    val totals: AppTrafficTotals,
    val shareOfTotal: Float,
)

data class PeriodAppUsageReport(
    val period: UsagePeriod,
    val deviceUp: Long,
    val deviceDown: Long,
    val attributedProxyBytes: Long,
    val attributedDirectBytes: Long,
    val attributedUp: Long,
    val attributedDown: Long,
    val unattributedUp: Long,
    val unattributedDown: Long,
    val rows: List<AppUsageRowUi>,
) {
    val deviceTotal: Long get() = (deviceUp + deviceDown).coerceAtLeast(0L)
    val attributedTotal: Long get() = (attributedProxyBytes + attributedDirectBytes).coerceAtLeast(0L)
    val unattributedTotal: Long get() = (unattributedUp + unattributedDown).coerceAtLeast(0L)
    val displayTotal: Long get() = maxOf(deviceTotal, attributedTotal)
    val isEmpty: Boolean get() = displayTotal <= 0L && rows.isEmpty()
}

/**
 * Combines kernel-verified total device usage with accurately attributed per-app traffic.
 * Any surplus device traffic (system processes, shared UIDs, screen-off intervals, Android < 10)
 * is honestly reported as unattributed rather than guessed or scaled.
 */
fun buildPeriodAppUsageReport(
    period: UsagePeriod,
    device: UsageAmount,
    perApp: Map<String, AppTrafficTotals>,
): PeriodAppUsageReport {
    var attrProxy = 0L
    var attrDirect = 0L
    var attrUp = 0L
    var attrDown = 0L
    val sorted = perApp.entries
        .filter { !it.value.isEmpty }
        .sortedByDescending { it.value.total }
    for ((_, t) in sorted) {
        attrProxy += t.proxyTotal
        attrDirect += t.directTotal
        attrUp += t.totalUp
        attrDown += t.totalDown
    }
    val devUp = device.up.coerceAtLeast(0L)
    val devDown = device.down.coerceAtLeast(0L)
    val unattrUp = (devUp - attrUp).coerceAtLeast(0L)
    val unattrDown = (devDown - attrDown).coerceAtLeast(0L)
    val denom = maxOf(devUp + devDown, attrUp + attrDown).coerceAtLeast(1L)
    val rows = sorted.map { (pkg, t) ->
        AppUsageRowUi(
            packageName = pkg,
            totals = t,
            shareOfTotal = (t.total.toFloat() / denom.toFloat()).coerceIn(0f, 1f),
        )
    }
    return PeriodAppUsageReport(
        period = period,
        deviceUp = devUp,
        deviceDown = devDown,
        attributedProxyBytes = attrProxy,
        attributedDirectBytes = attrDirect,
        attributedUp = attrUp,
        attributedDown = attrDown,
        unattributedUp = unattrUp,
        unattributedDown = unattrDown,
        rows = rows,
    )
}

/** Persistent per-app local aggregate totals (no domains/IPs/history). */
class AppUsageStore(
    private val filesDir: File,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    private val file = File(filesDir, "usage/app_usage.json")
    private val lock = Any()
    private val writer = Mutex()
    private val _state = MutableStateFlow(AppUsageData())
    val state: StateFlow<AppUsageData> = _state.asStateFlow()

    private var dirty = false
    private var sequence = 0L

    suspend fun initialize() {
        withContext(Dispatchers.IO) {
            val loaded = runCatching {
                if (file.exists()) WispJson.json.decodeFromString(AppUsageData.serializer(), file.readText(Charsets.UTF_8))
                else AppUsageData()
            }.getOrElse { AppUsageData() }
            val normalized = AppUsagePeriods.normalize(loaded, System.currentTimeMillis(), zone)
            synchronized(lock) {
                _state.value = normalized
                dirty = normalized != loaded || !file.exists()
            }
            if (dirty) flush()
        }
    }

    fun recordBatch(deltas: Map<String, AppTrafficTotals>, nowMs: Long = System.currentTimeMillis()): AppUsageData {
        if (deltas.isEmpty()) return synchronized(lock) { _state.value }
        synchronized(lock) {
            val next = AppUsagePeriods.addBatch(_state.value, deltas, nowMs, zone)
            if (next != _state.value) {
                _state.value = next
                dirty = true
                sequence++
            }
            return next
        }
    }

    fun snapshot(nowMs: Long = System.currentTimeMillis()): AppUsageData =
        AppUsagePeriods.normalize(_state.value, nowMs, zone)

    fun isDirty(): Boolean = synchronized(lock) { dirty }

    suspend fun clear(nowMs: Long = System.currentTimeMillis()): AppUsageData {
        synchronized(lock) {
            val cleared = AppUsagePeriods.clear(nowMs, zone)
            _state.value = cleared
            dirty = true
            sequence++
        }
        flush()
        return synchronized(lock) { _state.value }
    }

    suspend fun flush() = withContext(Dispatchers.IO) { writer.withLock { writeSnapshot() } }

    private fun writeSnapshot() {
        val snap: AppUsageData
        val seq: Long
        synchronized(lock) {
            if (!dirty) return
            snap = _state.value
            seq = sequence
        }
        val ok = runCatching {
            writeTextAtomic(file, WispJson.json.encodeToString(AppUsageData.serializer(), snap))
        }.isSuccess
        if (ok) {
            synchronized(lock) {
                if (sequence == seq) dirty = false
            }
        }
    }
}
