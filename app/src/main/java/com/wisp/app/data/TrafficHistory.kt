package com.wisp.app.data

/**
 * Most recent 60 one-second samples of upload and download speed for the current session.
 * Keeps one ring shared by both directions so they always use the same scale and time axis.
 * A null sample is "no measurement for that second" and is never drawn as zero (PRD §3.3).
 */
class TrafficHistory(val capacity: Int = 60) {
    private val down = ArrayDeque<Long?>()
    private val up = ArrayDeque<Long?>()

    fun reset() {
        down.clear()
        up.clear()
    }

    /**
     * Appends one second. Pass null when there is no trustworthy measurement for that second
     * (missing reading, reconnect gap, stale baseline); the gap is preserved as a null slot.
     */
    fun push(upBytesPerSec: Long?, downBytesPerSec: Long?) {
        down.addLast(downBytesPerSec?.coerceAtLeast(0))
        up.addLast(upBytesPerSec?.coerceAtLeast(0))
        while (down.size > capacity) down.removeFirst()
        while (up.size > capacity) up.removeFirst()
    }

    /** Oldest to newest; length up to [capacity]. */
    fun downSeries(): List<Long?> = down.toList()

    fun upSeries(): List<Long?> = up.toList()

    /** Latest measured rate per direction, or null when there is no measurement yet. */
    fun latest(): Pair<Long?, Long?>? {
        if (down.isEmpty()) return null
        val d = down.lastOrNull { it != null }
        val u = up.lastOrNull { it != null }
        if (d == null && u == null) return null
        return (u ?: 0L) to (d ?: 0L)
    }

    /** Shared maximum for both directions so bars stay comparable. */
    fun maxBytesPerSec(): Long {
        var m = 0L
        for (v in down) if (v != null && v > m) m = v
        for (v in up) if (v != null && v > m) m = v
        return m
    }

    companion object {
        /** "12.3 KB/s"-style formatting for the live readouts; never called with a missing reading. */
        fun formatRate(bytesPerSec: Long): Pair<String, String> {
            val b = bytesPerSec.coerceAtLeast(0)
            return when {
                b >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.2f", b / (1024.0 * 1024.0)) to "MB/s"
                b >= 1024L -> String.format(java.util.Locale.US, "%.1f", b / 1024.0) to "KB/s"
                else -> b.toString() to "B/s"
            }
        }
    }
}
