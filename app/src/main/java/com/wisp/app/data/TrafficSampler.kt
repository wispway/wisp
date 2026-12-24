package com.wisp.app.data

import com.wisp.app.corebridge.CoreStatus

/** Immutable view of the current session's last 60 one-second rate samples. */
data class TrafficSnapshot(
    val up: List<Long?> = emptyList(),
    val down: List<Long?> = emptyList(),
    val latestUp: Long? = null,
    val latestDown: Long? = null,
) {
    val hasMeasurement: Boolean get() = latestUp != null || latestDown != null
}

/**
 * Turns kernel status messages into one-second samples for the current session (ARCH §4).
 *
 * Rates are computed from session byte totals and actual elapsed time. When the kernel only
 * provides per-interval rates (totals stay zero), those measured rates are used instead. A missing,
 * stale or reset reading appends a null sample so the chart keeps the gap instead of drawing zero.
 */
class TrafficSampler(private val history: TrafficHistory = TrafficHistory()) {
    private var baselineAtMs: Long = -1L
    private var baselineUp: Long = 0L
    private var baselineDown: Long = 0L

    fun reset() {
        history.reset()
        baselineAtMs = -1L
        baselineUp = 0L
        baselineDown = 0L
    }

    fun snapshot(): TrafficSnapshot {
        val latest = history.latest()
        return TrafficSnapshot(
            up = history.upSeries(),
            down = history.downSeries(),
            latestUp = latest?.first,
            latestDown = latest?.second,
        )
    }

    /**
     * Called once per second while connected. [statusAtMs] is the arrival time of [status].
     * Returns the updated snapshot; callers publish it to the UI.
     */
    fun tick(nowMs: Long, status: CoreStatus?, statusAtMs: Long?): TrafficSnapshot {
        val usable = status != null && status.trafficAvailable && statusAtMs != null &&
            nowMs >= statusAtMs && nowMs - statusAtMs <= STALE_MS
        if (!usable) {
            baselineAtMs = -1L
            history.push(null, null)
            return snapshot()
        }
        val sampleAt = statusAtMs!!
        if (sampleAt == baselineAtMs) {
            // The UI timer can fire twice between kernel callbacks. Keep the real baseline.
            history.push(null, null)
            return snapshot()
        }
        val s = status!!
        val up = s.uplinkTotal
        val down = s.downlinkTotal
        if (baselineAtMs < 0L) {
            baselineAtMs = sampleAt
            baselineUp = up
            baselineDown = down
            history.push(null, null)
            return snapshot()
        }
        val dt = sampleAt - baselineAtMs
        val du = up - baselineUp
        val dd = down - baselineDown
        if (dt <= 0L || du < 0L || dd < 0L) {
            // Counters restarted: drop the old baseline and leave this second empty.
            baselineAtMs = sampleAt
            baselineUp = up
            baselineDown = down
            history.push(null, null)
            return snapshot()
        }
        val rateUp: Long
        val rateDown: Long
        if (du == 0L && dd == 0L && (s.uplink > 0L || s.downlink > 0L)) {
            rateUp = s.uplink.coerceAtLeast(0L)
            rateDown = s.downlink.coerceAtLeast(0L)
        } else {
            rateUp = (du * 1000.0 / dt).toLong().coerceAtLeast(0L)
            rateDown = (dd * 1000.0 / dt).toLong().coerceAtLeast(0L)
        }
        baselineAtMs = sampleAt
        baselineUp = up
        baselineDown = down
        history.push(rateUp, rateDown)
        return snapshot()
    }

    companion object {
        /** A status older than this is treated as missing; the gap is not filled with fake data. */
        const val STALE_MS = 2_500L
    }
}
