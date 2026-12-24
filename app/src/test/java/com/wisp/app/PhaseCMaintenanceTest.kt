package com.wisp.app

import com.wisp.app.data.AutoUpdatePrefs
import com.wisp.app.data.LocalNodeEdit
import com.wisp.app.data.MaintenanceStore
import com.wisp.app.data.NodePref
import com.wisp.app.data.NodePrefsStore
import com.wisp.app.data.ReminderPolicy
import com.wisp.app.data.ReminderState
import com.wisp.app.data.ReminderTrigger
import com.wisp.app.data.SubscriptionUserinfo
import com.wisp.app.data.applyNodePref
import com.wisp.app.data.withNodePrefs
import com.wisp.app.ui.changeItemText
import com.wisp.app.ui.changeSummaryText
import com.wisp.core.model.ChangeItem
import com.wisp.core.model.ChangeSummary
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.Reality
import com.wisp.core.model.TlsConfig
import com.wisp.core.model.Transport
import com.wisp.core.model.WispConfig
import com.wisp.app.service.AutoUpdateScheduler
import com.wisp.app.service.savePlan
import com.wisp.app.service.UpdateJobs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Calendar

class PhaseCMaintenanceTest {
    @get:Rule val dir = TemporaryFolder()

    // ------------------------------------------------------------------ ReminderPolicy

    private val now = 1_760_000_000_000L

    private fun info(
        usedBytes: Long? = null,
        total: Long? = null,
        expireInDays: Long? = null,
    ): SubscriptionUserinfo = SubscriptionUserinfo(
        upload = usedBytes?.let { it / 2 },
        download = usedBytes?.let { it - it / 2 },
        total = total,
        expireEpochSec = expireInDays?.let { now / 1000L + it * 86_400L },
    )

    @Test fun expiryReminderTriggersOnceWithinThreeDaysAndRepeatsAfterRecovery() {
        val prefs = AutoUpdatePrefs(expiryReminder = true)
        val within = info(expireInDays = 2)
        val (state1, triggers1) = ReminderPolicy.evaluate(now, within, prefs, ReminderState())
        assertEquals(1, triggers1.size)
        assertTrue(triggers1.single() is ReminderTrigger.Expiry)
        assertTrue(triggers1.single().message.contains("2 天内到期"))
        assertEquals(within.expireEpochSec, state1.expiryCycle)

        val (state2, triggers2) = ReminderPolicy.evaluate(now + 1000L, within, prefs, state1)
        assertTrue(triggers2.isEmpty())
        assertEquals(state1, state2)

        val far = info(expireInDays = 30)
        val (recovered, triggers3) = ReminderPolicy.evaluate(now, far, prefs, state2)
        assertTrue(triggers3.isEmpty())
        assertNull(recovered.expiryCycle)

        val (again, triggers4) = ReminderPolicy.evaluate(now, within, prefs, recovered)
        assertEquals(1, triggers4.size)
        assertEquals(within.expireEpochSec, again.expiryCycle)

        // A new expiry date is a new cycle even while still inside the lead window.
        val renewed = info(expireInDays = 5)
        val (afterRenew, triggers5) = ReminderPolicy.evaluate(now, renewed, prefs, state1)
        assertTrue(triggers5.isEmpty())
        assertNull(afterRenew.expiryCycle)
    }

    @Test fun expiredAlreadyUsesExpiredWordingAndTriggersOnlyOncePerDate() {
        val prefs = AutoUpdatePrefs(expiryReminder = true)
        val expired = info(expireInDays = -1)
        val (state, triggers) = ReminderPolicy.evaluate(now, expired, prefs, ReminderState())
        assertEquals(1, triggers.size)
        assertEquals("订阅已到期", triggers.single().message)
        assertEquals(0, ReminderPolicy.evaluate(now, expired, prefs, state).second.size)
    }

    @Test fun lowQuotaTriggersAtOrBelowTenPercentAndResetsOnNewCycle() {
        val prefs = AutoUpdatePrefs(lowQuotaReminder = true)
        val low = info(usedBytes = 910L, total = 1000L, expireInDays = 30)
        val (state, triggers) = ReminderPolicy.evaluate(now, low, prefs, ReminderState())
        assertEquals(1, triggers.size)
        assertTrue(triggers.single() is ReminderTrigger.LowQuota)
        assertEquals("订阅剩余流量不超过 10%", triggers.single().message)
        assertEquals(0, ReminderPolicy.evaluate(now, low, prefs, state).second.size)

        val above = info(usedBytes = 800L, total = 1000L, expireInDays = 30)
        val (recovered, triggersRecovered) = ReminderPolicy.evaluate(now, above, prefs, state)
        assertTrue(triggersRecovered.isEmpty())
        assertNull(recovered.lowQuotaCycle)

        // Exactly 10% remaining counts as low.
        val boundary = info(usedBytes = 900L, total = 1000L, expireInDays = 30)
        val (boundaryState, boundaryTriggers) = ReminderPolicy.evaluate(now, boundary, prefs, ReminderState())
        assertEquals(1, boundaryTriggers.size)
        assertNotNull(boundaryState.lowQuotaCycle)

        // Quota reset (new total or new expiry) is a fresh cycle.
        val newTotal = info(usedBytes = 100L, total = 5000L, expireInDays = 30) // 2% used, not low
        val (afterReset, resetTriggers) = ReminderPolicy.evaluate(now, newTotal, prefs, boundaryState)
        assertTrue(resetTriggers.isEmpty())
        assertNull(afterReset.lowQuotaCycle)
    }

    @Test fun exhaustedQuotaUsesExhaustedWording() {
        val prefs = AutoUpdatePrefs(lowQuotaReminder = true)
        val oops = SubscriptionUserinfo(upload = 600L, download = 500L, total = 1000L, expireEpochSec = null)
        val (_, triggers) = ReminderPolicy.evaluate(now, oops, prefs, ReminderState())
        assertEquals(1, triggers.size)
        assertEquals("订阅流量已用尽", triggers.single().message)
    }

    @Test fun disabledReminderFlagsAndMissingFieldsNeverTrigger() {
        val within = info(expireInDays = 1)
        assertTrue(ReminderPolicy.evaluate(now, within, AutoUpdatePrefs(expiryReminder = false), ReminderState()).second.isEmpty())

        val low = info(usedBytes = 999L, total = 1000L, expireInDays = 30)
        assertTrue(ReminderPolicy.evaluate(now, low, AutoUpdatePrefs(lowQuotaReminder = false), ReminderState()).second.isEmpty())

        // Missing total / invalid expiry means no reliable threshold.
        val noTotal = SubscriptionUserinfo(upload = 1, download = 1, total = null, expireEpochSec = null)
        assertTrue(ReminderPolicy.evaluate(now, noTotal, AutoUpdatePrefs(), ReminderState()).second.isEmpty())
        assertTrue(ReminderPolicy.evaluate(now, null, AutoUpdatePrefs(), ReminderState()).second.isEmpty())

        // Disabling clears previous dedup state so re-enabling can evaluate fresh.
        val (state, _) = ReminderPolicy.evaluate(now, low, AutoUpdatePrefs(lowQuotaReminder = true), ReminderState())
        assertNotNull(state.lowQuotaCycle)
        val (cleared, _) = ReminderPolicy.evaluate(now, low, AutoUpdatePrefs(lowQuotaReminder = false), state)
        assertNull(cleared.lowQuotaCycle)
    }

    // ------------------------------------------------------------------ MaintenanceStore

    @Test fun maintenanceStoreNormalizesIntervalsAllocatesUniqueJobIdsAndBumpsGeneration() = runBlocking {
        val store = MaintenanceStore(dir.root)
        store.initialize()
        assertEquals(AutoUpdatePrefs(), store.get("p1"))
        assertEquals(0L, store.generation("p1"))

        val first = store.setAutoUpdate("p1", AutoUpdatePrefs(enabled = true, intervalHours = 7, wifiOnly = false))
        assertNotNull(first)
        assertEquals(12, first!!.intervalHours)
        assertEquals(8100, first.jobId)
        assertEquals(1L, store.generation("p1"))
        assertEquals("p1", store.profileForJob(8100))

        val second = store.setAutoUpdate("p2", AutoUpdatePrefs(enabled = true, intervalHours = 6))!!
        assertEquals(8101, second.jobId)
        assertEquals("p2", store.profileForJob(8101))

        // Updating the same profile keeps its job id, bumps generation and replaces preferences.
        val updated = store.setAutoUpdate("p1", first.copy(intervalHours = 24, enabled = false))!!
        assertEquals(8100, updated.jobId)
        assertEquals(24, updated.intervalHours)
        assertEquals(2L, store.generation("p1"))
        assertNull(store.profileForJob(8100)) // disabled plans are not runnable

        // Normalization maps unsupported intervals to 12.
        assertEquals(12, AutoUpdatePrefs.normalizeHours(1))
        assertTrue(AutoUpdatePrefs.INTERVALS.containsAll(listOf(6, 12, 24)))
    }

    @Test fun maintenanceStorePersistsPrefsRemindersAndRemovesProfiles() = runBlocking {
        val store = MaintenanceStore(dir.root)
        store.initialize()
        val saved = store.setAutoUpdate("p1", AutoUpdatePrefs(enabled = true, intervalHours = 6, wifiOnly = true))!!
        store.setReminderState("p1", ReminderState(expiryCycle = 123L, lowQuotaCycle = "123|1000"))
        assertTrue(store.setAutoUpdate("p2", AutoUpdatePrefs(enabled = true)) != null)
        store.setAutoUpdate("p2", store.get("p2").copy(enabled = false))

        val reloaded = MaintenanceStore(dir.root)
        reloaded.initialize()
        assertEquals(saved, reloaded.get("p1"))
        assertEquals(ReminderState(123L, "123|1000"), reloaded.reminder("p1"))
        assertFalse(reloaded.get("p2").enabled)
        assertEquals("p1", reloaded.profileForJob(saved.jobId))

        // Empty reminder state removes the entry instead of storing an empty object.
        reloaded.setReminderState("p1", ReminderState())
        assertNull(reloaded.state.value.reminders["p1"])

        reloaded.removeProfile("p1")
        assertEquals(AutoUpdatePrefs(), reloaded.get("p1"))
        assertEquals(ReminderState(), reloaded.reminder("p1"))
        assertEquals(0L, reloaded.generation("p1"))
        assertNull(reloaded.profileForJob(saved.jobId))

        // p2 survives removal of p1.
        assertNotNull(reloaded.state.value.auto["p2"])
    }

    @Test fun maintenanceStoreCorruptFileFallsBackAndRepairs() = runBlocking {
        val file = dir.root.resolve("maintenance/maintenance.json").apply {
            requireNotNull(parentFile).mkdirs()
            writeText("{broken")
        }
        val store = MaintenanceStore(dir.root)
        store.initialize()
        assertTrue(store.state.value.auto.isEmpty())
        val saved = store.setAutoUpdate("p1", AutoUpdatePrefs(enabled = true))
        assertNotNull(saved)
        val repaired = MaintenanceStore(dir.root)
        repaired.initialize()
        assertTrue(repaired.get("p1").enabled)
        assertTrue(file.readText().contains("enabled"))
    }

    // ------------------------------------------------------------------ NodePrefsStore & applyNodePref

    private fun vlessNode(name: String = "香港 01"): Node = Node(
        id = "n_hash_1",
        name = name,
        type = "vless",
        server = "old.example.com",
        port = 443,
        params = NodeParams(uuid = "old-uuid", flow = "xtls-rprx-vision"),
        tls = TlsConfig(enabled = true, sni = "old-sni.example.com", reality = Reality(publicKey = "old-pbk", shortId = "ab")),
        transport = Transport(type = "ws", path = "/old", host = "old-host.example.com"),
    )

    @Test fun nodePrefsStoreSanitizesPersistsAndClearsProfiles() = runBlocking {
        val store = NodePrefsStore(dir.root)
        store.initialize()
        assertTrue(store.setPref("p1", "n1", NodePref(alias = "  我的节点  ", favorite = true, pinned = true)))
        assertEquals(NodePref(alias = "我的节点", favorite = true, pinned = true), store.pref("p1", "n1"))
        assertEquals(NodePref(), store.pref("p1", "missing"))

        // Blank alias and empty edit normalize away; empty pref removes the entry.
        assertTrue(store.setPref("p1", "n2", NodePref(alias = "   ", edit = LocalNodeEdit())))
        assertFalse(store.state.value.profiles["p1"]?.containsKey("n2") == true)

        assertTrue(store.setPref("p1", "n2", NodePref(edit = LocalNodeEdit(server = " 1.2.3.4 "))))
        assertEquals("1.2.3.4", store.pref("p1", "n2").edit?.server)

        val reloaded = NodePrefsStore(dir.root)
        reloaded.initialize()
        assertEquals("我的节点", reloaded.pref("p1", "n1").alias)
        assertTrue(reloaded.pref("p1", "n1").favorite)
        assertEquals("1.2.3.4", reloaded.pref("p1", "n2").edit?.server)

        assertTrue(reloaded.clearProfile("p1"))
        assertTrue(reloaded.state.value.profiles.isEmpty())
        assertFalse(reloaded.state.value.profiles.containsKey("p1"))
    }

    @Test fun applyNodePrefOverridesOnlySupportedFieldsAndKeepsOriginalNode() {
        val node = vlessNode("原名称")
        val edit = LocalNodeEdit(
            server = " new.example.com ",
            port = 8443,
            uuid = " new-uuid ",
            password = "ignored-for-vless",
            method = "aes",
            sni = " new-sni.example.com ",
            realityPublicKey = " new-pbk ",
            realityShortId = " cd ",
            wsPath = " /new ",
            wsHost = " new-host.example.com ",
        )
        val applied = applyNodePref(node, NodePref(alias = "  别名节点 ", edit = edit))
        assertEquals("别名节点", applied.name)
        assertEquals("new.example.com", applied.server)
        assertEquals(8443, applied.port)
        assertEquals("new-uuid", applied.params.uuid)
        assertNull(applied.params.password) // not present on source -> never invented
        assertNull(applied.params.method)
        assertEquals("xtls-rprx-vision", applied.params.flow) // untouched
        assertEquals("new-sni.example.com", applied.tls?.sni)
        assertEquals("new-pbk", applied.tls?.reality?.publicKey)
        assertEquals("cd", applied.tls?.reality?.shortId)
        assertEquals("/new", applied.transport?.path)
        assertEquals("new-host.example.com", applied.transport?.host)
        // Original node and config stay untouched.
        assertEquals("原名称", node.name)
        assertEquals("old.example.com", node.server)
        assertEquals("old-uuid", node.params.uuid)
        assertEquals("old-sni.example.com", node.tls?.sni)
        assertEquals("/old", node.transport?.path)
    }

    @Test fun applyNodePrefIgnoresFieldsTheNodeCannotCarryAndInvalidPorts() {
        val plain = Node(id = "n_plain", name = "Plain", type = "trojan", server = "a.example", port = 443, params = NodeParams(password = "pw"))
        val applied = applyNodePref(
            plain,
            NodePref(edit = LocalNodeEdit(port = 99999, server = "   ", uuid = "x", sni = "sni", wsPath = "/x")),
        )
        assertEquals("a.example", applied.server)
        assertEquals(443, applied.port)
        assertNull(applied.params.uuid)
        assertNull(applied.tls)
        assertNull(applied.transport)

        val withPort = applyNodePref(plain, NodePref(edit = LocalNodeEdit(port = 8443, password = "newpw")))
        assertEquals(8443, withPort.port)
        assertEquals("newpw", withPort.params.password)
    }

    @Test fun withNodePrefsAppliesAliasByNodeIdAcrossReorderAndRename() {
        val n1 = Node(id = "n1", name = "旧名一", type = "vless", server = "a.example", port = 443)
        val n2 = Node(id = "n2", name = "旧名二", type = "vless", server = "b.example", port = 443)
        val config = WispConfig(id = "p1", name = "配置", nodes = listOf(n1, n2))
        val prefs = mapOf("n1" to NodePref(alias = "别名一", favorite = true), "n2" to NodePref(alias = "别名二"))
        val effective = config.withNodePrefs(prefs)
        assertEquals(listOf("别名一", "别名二"), effective.nodes.map { it.name })
        // Stored raw config unchanged.
        assertEquals(listOf("旧名一", "旧名二"), config.nodes.map { it.name })

        val reorderedRenamed = config.copy(nodes = listOf(n2.copy(name = "订阅改名二"), n1.copy(name = "订阅改名一")))
        val effective2 = reorderedRenamed.withNodePrefs(prefs)
        assertEquals("别名二", effective2.nodes[0].name)
        assertEquals("别名一", effective2.nodes[1].name)
        assertTrue(config.withNodePrefs(emptyMap()) == config)
    }

    @Test fun changeSummaryAndItemTextsAreShortAndCredentialFree() {
        val summary = ChangeSummary(
            nodesAdded = 1,
            nodesChanged = 2,
            rulesRemoved = 3,
            ruleSetsAdded = 1,
        )
        val text = changeSummaryText(summary)
        assertTrue(text.contains("节点 新增 1、修改 2"))
        assertTrue(text.contains("规则 删除 3"))
        assertTrue(text.contains("规则集 新增 1"))
        assertFalse(text.contains("策略组"))
        assertEquals("内容无变化", changeSummaryText(ChangeSummary()))
        assertEquals("新增节点 · 香港 01（vless）", changeItemText(ChangeItem("node", "added", "香港 01（vless）")))
        assertEquals("修改规则 · DOMAIN example.com", changeItemText(ChangeItem("rule", "changed", "DOMAIN example.com")))
        assertEquals("删除规则集 · 广告", changeItemText(ChangeItem("rule_set", "removed", "广告")))
    }

    @Test fun timeHelpersStayStableAcrossMidnight() {
        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.JANUARY, 10, 23, 59, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val t = cal.timeInMillis
        val next = t + 2 * 60_000L
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }
        val iso = fmt.format(java.util.Date(t))
        // relativeTime is presentation-only; ensure it parses and does not throw across dates.
        val label = com.wisp.app.ui.relativeTime(iso, next)
        assertTrue(label.isNotBlank())
    }

    @Test fun missingHeadersAreNotQuotaRecovery() {
        val low = info(900, 1000, 2)
        val prefs = AutoUpdatePrefs()
        val (state, first) = ReminderPolicy.evaluate(now, low, prefs, ReminderState())
        assertEquals(2, first.size)
        val (gap, missing) = ReminderPolicy.evaluate(now, null, prefs, state)
        assertTrue(missing.isEmpty())
        assertEquals(state, gap)
        assertTrue(ReminderPolicy.evaluate(now, low.copy(expireEpochSec = null), prefs, gap).second.isEmpty())
        assertTrue(ReminderPolicy.evaluate(now, low, prefs, gap).second.isEmpty())
    }

    @Test fun stoppingOneJobWhileStartingUpDoesNotCancelAnotherOrFinishStoppedJobs() = runBlocking {
        val jobs = UpdateJobs()
        val ready = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        for (id in 1..2) {
            jobs.start(this, id, { events += "finish:$id" }) { ready.await(); events += "run:$id" }
        }
        yield()
        assertTrue(events.isEmpty())
        jobs.stop(1)
        jobs.start(this, 1, { events += "new" }) { ready.await() }
        ready.complete(Unit)
        yield()
        assertEquals(listOf("finish:2", "new", "run:2"), events.sorted())
        assertTrue(events.indexOf("run:2") < events.indexOf("finish:2"))
    }

    @Test fun rejectedPeriodicJobRestoresPreviousPlanOnDiskAndInScheduler() = runBlocking {
        val store = MaintenanceStore(dir.root)
        val requests = mutableListOf<AutoUpdatePrefs>()
        val scheduler = object : AutoUpdateScheduler {
            override fun schedule(profileId: String, prefs: AutoUpdatePrefs) {
                requests += prefs
                check(prefs.intervalHours != 24)
            }
            override fun cancel(jobId: Int) = Unit
        }
        val first = scheduler.savePlan(store, "p1") { it.copy(enabled = true, intervalHours = 6) }!!
        val rejected = scheduler.savePlan(store, "p1") { it.copy(intervalHours = 24) }
        assertNull(rejected)
        assertEquals(listOf(first, first.copy(intervalHours = 24), first), requests)
        assertEquals(first, MaintenanceStore(dir.root).apply { initialize() }.get("p1"))
    }
}
