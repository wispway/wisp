package com.wisp.app

import com.wisp.app.data.UsageAmount
import com.wisp.app.data.UsageData
import com.wisp.app.data.UsagePeriods
import com.wisp.app.data.UsageStore
import com.wisp.app.data.UsageTracker
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime

class UsageStatsTest {
    private val zone = ZoneId.of("Asia/Shanghai")

    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int): Long =
        ZonedDateTime.of(y, m, d, h, min, 0, 0, zone).toInstant().toEpochMilli()

    @Test
    fun periodsUseLocalDayMondayWeekAndMonth() {
        val (day, week, month) = UsagePeriods.keys(at(2026, 12, 24, 10, 0), zone)
        assertEquals("2026-12-24", day)
        assertEquals("2026-12-21", week) // Thursday → Monday
        assertEquals("2026-12", month)

        val sunday = UsagePeriods.keys(at(2026, 12, 27, 23, 59), zone)
        assertEquals("2026-12-27", sunday.first)
        assertEquals("2026-12-21", sunday.second) // Sunday still belongs to the Monday-started week
        val monday = UsagePeriods.keys(at(2026, 12, 28, 0, 0), zone)
        assertEquals("2026-12-28", monday.second)
    }

    @Test
    fun addAccumulatesIntoAllCurrentBuckets() {
        val now = at(2026, 12, 24, 10, 0)
        val a = UsagePeriods.add(UsageData(), 100, 200, now, zone)
        assertEquals(100, a.day.up); assertEquals(200, a.day.down)
        assertEquals(100, a.week.up); assertEquals(200, a.week.down)
        assertEquals(100, a.month.up); assertEquals(200, a.month.down)
        val b = UsagePeriods.add(a, 50, 25, now, zone)
        assertEquals(150, b.day.up); assertEquals(225, b.day.down)
        assertEquals(150, b.week.up); assertEquals(225, b.month.down)
    }

    @Test
    fun addClampsNegativeDeltasAndIgnoresZero() {
        val now = at(2026, 12, 24, 10, 0)
        val a = UsagePeriods.add(UsageData(), -5, -9, now, zone)
        assertTrue(a.isEmpty)
        assertEquals("2026-12-24", a.dayKey)
    }

    @Test
    fun crossingMidnightResetsDayKeepsWeekAndMonth() {
        val before = at(2026, 12, 24, 23, 59)
        val after = at(2026, 12, 25, 0, 1)
        val a = UsagePeriods.add(UsageData(), 1000, 2000, before, zone)
        val b = UsagePeriods.add(a, 300, 400, after, zone)
        assertEquals(300, b.day.up); assertEquals(400, b.day.down)
        assertEquals(1300, b.week.up); assertEquals(2400, b.week.down)
        assertEquals(1300, b.month.up); assertEquals(2400, b.month.down)
        assertEquals("2026-12-25", b.dayKey)
    }

    @Test
    fun crossingWeekResetsWeekKeepsMonth() {
        val sunday = at(2026, 12, 27, 23, 50)
        val monday = at(2026, 12, 28, 0, 10)
        val a = UsagePeriods.add(UsageData(), 500, 600, sunday, zone)
        val b = UsagePeriods.add(a, 7, 8, monday, zone)
        assertEquals(7, b.day.up)
        assertEquals(7, b.week.up); assertEquals(8, b.week.down)
        assertEquals(507, b.month.up); assertEquals(608, b.month.down)
        assertEquals("2026-12-28", b.weekKey)
    }

    @Test
    fun crossingMonthResetsMonth() {
        val dec = at(2026, 12, 31, 23, 55)
        val jan = at(2027, 1, 1, 0, 5)
        val a = UsagePeriods.add(UsageData(), 900, 1000, dec, zone)
        val b = UsagePeriods.add(a, 11, 22, jan, zone)
        assertEquals(11, b.day.up); assertEquals(22, b.day.down)
        // Dec 31 2026 is Thursday, Jan 1 2027 is Friday: same Monday-started week.
        assertEquals(911, b.week.up); assertEquals(1022, b.week.down)
        assertEquals("2027-01", b.monthKey)
    }

    @Test
    fun normalizeDropsExpiredBuckets() {
        val old = UsageData(
            dayKey = "2026-12-23", day = UsageAmount(1, 1),
            weekKey = "2026-12-21", week = UsageAmount(2, 2),
            monthKey = "2026-11", month = UsageAmount(3, 3),
        )
        val n = UsagePeriods.normalize(old, at(2026, 12, 24, 10, 0), zone)
        assertEquals(0, n.day.up)
        assertEquals(2, n.week.up) // same week
        assertEquals(0, n.month.up) // old month dropped
        assertEquals("2026-12", n.monthKey)
    }

    @Test
    fun trackerUsesBaselineDeltasAndNeverDoubleCounts() {
        val recorded = mutableListOf<Triple<Long, Long, Long>>()
        val tracker = UsageTracker()
        assertFalse(tracker.observe(true, 1000, 2000, 1L) { u, d, t -> recorded += Triple(u, d, t) })
        // Repeated sample adds nothing.
        assertFalse(tracker.observe(true, 1000, 2000, 2L) { u, d, t -> recorded += Triple(u, d, t) })
        // Same totals delivered twice (kernel asked twice) add only once.
        assertTrue(tracker.observe(true, 1200, 2600, 3L) { u, d, t -> recorded += Triple(u, d, t) })
        assertFalse(tracker.observe(true, 1200, 2600, 4L) { u, d, t -> recorded += Triple(u, d, t) })
        assertEquals(listOf(Triple(200L, 600L, 3L)), recorded)
        // Unavailable readings are ignored and do not move the baseline.
        assertFalse(tracker.observe(false, 0, 0, 5L) { u, d, t -> recorded += Triple(u, d, t) })
        assertTrue(tracker.observe(true, 1250, 2700, 6L) { u, d, t -> recorded += Triple(u, d, t) })
        assertEquals(Triple(50L, 100L, 6L), recorded.last())
    }

    @Test
    fun trackerRollbackRebasesWithoutNegativeDelta() {
        val recorded = mutableListOf<Triple<Long, Long, Long>>()
        val tracker = UsageTracker()
        assertFalse(tracker.observe(true, 5000, 8000, 1L) { u, d, t -> recorded += Triple(u, d, t) })
        // Counters restarted (reload/reconnect): no record, new baseline.
        assertFalse(tracker.observe(true, 10, 20, 2L) { u, d, t -> recorded += Triple(u, d, t) })
        assertTrue(tracker.observe(true, 40, 70, 3L) { u, d, t -> recorded += Triple(u, d, t) })
        assertEquals(listOf(Triple(30L, 50L, 3L)), recorded)
    }

    @Test
    fun trackerEndSessionResetsBaseline() {
        val recorded = mutableListOf<Triple<Long, Long, Long>>()
        val tracker = UsageTracker()
        tracker.observe(true, 100, 200, 1L) { u, d, t -> recorded += Triple(u, d, t) }
        tracker.observe(true, 150, 260, 2L) { u, d, t -> recorded += Triple(u, d, t) }
        tracker.endSession()
        // New session starts with a fresh baseline even if totals happen to be larger.
        assertFalse(tracker.observe(true, 900, 1200, 3L) { u, d, t -> recorded += Triple(u, d, t) })
        assertEquals(1, recorded.size)
    }

    @Test
    fun storePersistsFlushesAndContinuesAfterRestart() = runBlocking {
        val dir = Files.createTempDirectory("wisp-usage").toFile()
        try {
            val now = System.currentTimeMillis()
            val store = UsageStore(dir, zone)
            store.initialize()
            store.record(1000, 2000, now)
            assertTrue(store.isDirty())
            assertEquals(1000, store.state.value.day.up)
            store.flush()
            assertFalse(store.isDirty())
            val file = File(dir, "usage/usage.json")
            assertTrue(file.exists())
            assertEquals(1000, WispJsonChecks.readUp(file))

            // Restart: totals load from disk and keep accumulating.
            val reopened = UsageStore(dir, zone)
            reopened.initialize()
            assertEquals(1000, reopened.state.value.day.up)
            assertEquals(2000, reopened.state.value.day.down)
            assertFalse(reopened.isDirty())
            reopened.record(500, 600, now + 1_000)
            reopened.flush()
            assertTrue(File(dir, "usage/usage.json").readText().contains("\"up\": 1500"))
            val third = UsageStore(dir, zone)
            third.initialize()
            assertEquals(1500, third.state.value.week.up)
            assertEquals(2600, third.state.value.month.down)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun storeClearResetsTotalsAndPersists() = runBlocking {
        val dir = Files.createTempDirectory("wisp-usage-clear").toFile()
        try {
            val now = System.currentTimeMillis()
            val store = UsageStore(dir, zone)
            store.initialize()
            store.record(400, 800, now)
            store.flush()
            val cleared = store.clear(now)
            assertTrue(cleared.isEmpty)
            assertTrue(store.state.value.isEmpty)
            assertFalse(store.isDirty())
            val reopened = UsageStore(dir, zone)
            reopened.initialize()
            assertTrue(reopened.state.value.isEmpty)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun storeCorruptFileFallsBackAndRepairs() = runBlocking {
        val dir = Files.createTempDirectory("wisp-usage-bad").toFile()
        try {
            val file = File(dir, "usage/usage.json")
            file.parentFile?.mkdirs()
            file.writeText("{not json")
            val store = UsageStore(dir, zone)
            store.initialize()
            assertTrue(store.state.value.isEmpty)
            assertTrue(file.readText().contains("dayKey"))
            assertFalse(store.isDirty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun snapshotDoesNotPersistRolledBuckets() = runBlocking {
        val dir = Files.createTempDirectory("wisp-usage-snap").toFile()
        try {
            val now = System.currentTimeMillis()
            val store = UsageStore(dir, zone)
            store.initialize()
            store.record(10, 20, now)
            store.flush()
            assertFalse(store.isDirty())
            // A snapshot for a much later time shows empty buckets without writing disk.
            val future = now + 40L * 24 * 3600 * 1000
            val snap = store.snapshot(future)
            assertTrue(snap.isEmpty)
            assertFalse(store.isDirty())
        } finally {
            dir.deleteRecursively()
        }
    }

    private object WispJsonChecks {
        fun readUp(file: File): Long {
            val text = file.readText()
            return Regex("\"up\":\\s*(\\d+)").find(text)?.groupValues?.get(1)?.toLong() ?: -1L
        }
    }

    @Test fun competingFlushesCannotBringBackClearedTotals() = runBlocking {
        val root = Files.createTempDirectory("usage-writers").toFile()
        try {
            val store = UsageStore(root, zone)
            store.initialize()
            repeat(8) {
                store.record(90, 80)
                coroutineScope {
                    repeat(8) { launch { store.flush() } }
                    launch { store.clear() }
                }
                assertFalse(store.isDirty())
                val reopened = UsageStore(root, zone)
                reopened.initialize()
                assertTrue(reopened.snapshot().isEmpty)
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
