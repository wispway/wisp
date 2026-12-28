package com.wisp.app

import com.wisp.app.data.AddressCheckState
import com.wisp.app.data.ConnectivityTester
import com.wisp.app.data.ProbeCatalog
import com.wisp.app.data.ProbeSessionControl
import com.wisp.app.data.ProfileSummary
import com.wisp.app.data.SpeedState
import com.wisp.app.data.TestTarget
import com.wisp.app.data.buildProbeCatalog
import com.wisp.app.data.nodeParamHash
import com.wisp.core.compile.ProbeCompiler
import com.wisp.core.compile.ProbeOutboundSpec
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.WispConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ConnectivityTesterTest {
    private class FakeSession : ProbeSessionControl {
        val configured = Collections.synchronizedList(mutableListOf<List<ProbeOutboundSpec>>())
        val resetCount = AtomicInteger(0)
        val releaseCount = AtomicInteger(0)
        var failConfigure = false

        override suspend fun configure(outbounds: List<ProbeOutboundSpec>, signature: String) {
            if (failConfigure) throw IllegalStateException("boom")
            configured += outbounds
        }

        override suspend fun reset() { resetCount.incrementAndGet() }
        override suspend fun release() { releaseCount.incrementAndGet() }
    }

    private class FakeProbe(
        val behavior: suspend (String) -> Int? = { 42 },
    ) : com.wisp.app.data.NodeProbeClient {
        val calls = Collections.synchronizedList(mutableListOf<String>())
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)

        override suspend fun testNode(nodeId: String, targets: List<TestTarget>, timeoutMs: Long): Int? {
            calls += nodeId
            val now = active.incrementAndGet()
            maxActive.updateAndGet { maxOf(it, now) }
            try {
                return behavior(nodeId)
            } finally {
                active.decrementAndGet()
            }
        }
    }

    private fun node(id: String, port: Int = 1000, name: String = "节点$id") = Node(
        id = id, name = name, type = NodeTypes.SHADOWSOCKS, server = "10.0.2.2", port = port,
        params = NodeParams(method = "aes-256-gcm", password = "pw-$port"),
    )

    private fun summary(id: String, name: String, url: String? = null, rev: String = "r1") = ProfileSummary(
        id = id, name = name, updatedAt = "2026-12-24T00:00:00Z",
        sourceKind = "share_links", sourceUrl = url, sourceHost = url?.let { "host-$id.example" },
        revision = rev, nodes = 0,
    )

    private fun catalogOf(vararg pairs: Pair<ProfileSummary, WispConfig>): ProbeCatalog =
        buildProbeCatalog(pairs.map { it.first }, pairs.associate { it.first.id to it.second }, 1_000L)

    private fun cfg(id: String, vararg nodes: Node) = WispConfig(id = id, name = id, nodes = nodes.toList())

    @Test
    fun catalogSeparatesSubscriptionsFromLocalAndIsolatesKeysByParamsNotNames() {
        val sub1 = summary("p1", "订阅1", "https://host-p1.example/sub?token=secretA")
        val sub2 = summary("p2", "订阅2", "https://host-p2.example/sub")
        val local = summary("p3", "本地文件", null)
        val sharedNameA = node("same-id", 1001, "同名节点")
        val sharedDiffExit = node("same-id", 1002, "同名节点")
        val dupA = node("dup", 1001, "副本").copy(server = sharedNameA.server, params = sharedNameA.params)
        val cat = catalogOf(
            sub1 to cfg("p1", sharedNameA, dupA),
            sub2 to cfg("p2", sharedDiffExit),
            local to cfg("p3", node("l1", 1003)),
        )
        assertEquals(4, cat.entries.size)
        assertEquals(2, cat.subscriptions.size)
        val e1 = cat.entries.first { it.key.profileId == "p1" && it.key.nodeId == "same-id" }
        val e2 = cat.entries.first { it.key.profileId == "p2" }
        val eDup = cat.entries.first { it.key.nodeId == "dup" }
        // Cross-profile same id/name but different exit -> different keys & different probe outbound.
        assertTrue(e1.key != e2.key)
        assertTrue(e1.outboundTag != e2.outboundTag)
        // Equivalent connection in another row shares outbound even with different node id/name.
        assertEquals(e1.outboundTag, eDup.outboundTag)
        assertEquals(3, cat.outboundsFor(cat.entryKeys).size)
    }

    @Test
    fun paramHashIgnoresRenameButChangesOnParameterEdit() {
        val a = node("n1", 1001, "旧名字")
        assertEquals(nodeParamHash(a), nodeParamHash(a.copy(name = "新别名", id = "n2")))
        assertTrue(nodeParamHash(a) != nodeParamHash(a.copy(port = 1002)))
        assertTrue(nodeParamHash(a) != nodeParamHash(a.copy(params = a.params.copy(password = "other"))))
    }

    @Test
    fun testAllSharesEquivalentProbesCountsPerSourceCapsConcurrencyAndChecksOnlySubscriptions() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val checkedUrls = Collections.synchronizedList(mutableListOf<String>())
        val cat = catalogOf(
            summary("p1", "订阅A", "http://10.0.2.2:8080/subA?token=aaa") to cfg("p1", node("a1", 1101), node("a2", 1102)),
            summary("p2", "订阅B", "http://10.0.2.2:8080/subB?token=bbb") to cfg("p2", node("b1", 1101).copy(server = "10.0.2.2", params = node("a1", 1101).params), node("b2", 1103)),
            summary("p3", "本地", null) to cfg("p3", node("l1", 1104), node("l2", 1101).copy(params = node("a1", 1101).params)),
        )
        val uniqueCount = cat.outboundsFor(cat.entryKeys).size
        assertTrue(uniqueCount < cat.entries.size)
        val probe = FakeProbe { delay(20); 77 }
        val session = FakeSession()
        val tester = ConnectivityTester(
            scope = backgroundScope,
            catalogProvider = { cat },
            probe = probe,
            session = session,
            addressChecker = { url -> checkedUrls += url; if ("subB" in url) "订阅服务器返回 HTTP 403" else null },
            ioDispatcher = dispatcher,
            maxConcurrency = 4,
        )
        assertTrue(tester.testAll())
        testScheduler.advanceTimeBy(10_000)
        testScheduler.runCurrent()

        val st = tester.ui.value
        assertFalse(st.running)
        assertEquals(cat.entries.size, st.summary.total)
        assertEquals(cat.entries.size, st.summary.ok)
        assertEquals(cat.entries.size, st.summary.completed)
        assertEquals(uniqueCount, probe.calls.size)
        assertEquals(uniqueCount, session.configured.single().size)
        assertTrue(probe.maxActive.get() <= 4)
        assertEquals(2, checkedUrls.size)
        // Local sources have no URL and never enter address results or address failure counts.
        assertEquals(2, st.addresses.size)
        assertEquals(AddressCheckState.Reachable, st.addresses["p1"])
        assertTrue(st.addresses["p2"] is AddressCheckState.Failed)
        assertFalse(st.addresses["p2"].toString().contains("token="))
        assertNull(st.addresses["p3"])
        // Every source keeps its own result entry even though equivalents shared one request.
        for (entry in cat.entries) assertTrue(st.results[entry.key] is SpeedState.Success)
    }

    @Test
    fun addressFailureStillTestsNodesAndDoesNotTriggerImport() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val cat = catalogOf(summary("p1", "失效源", "http://127.0.0.1:1/sub?token=xyz") to cfg("p1", node("n1", 1201)))
        val probe = FakeProbe { 55 }
        val tester = ConnectivityTester(
            scope = backgroundScope, catalogProvider = { cat }, probe = probe,
            session = FakeSession(),
            addressChecker = { throw java.io.IOException("failed to connect to http://127.0.0.1:1/sub?token=xyz") },
            ioDispatcher = dispatcher,
        )
        tester.testAll()
        testScheduler.advanceTimeBy(10_000)
        testScheduler.runCurrent()
        val st = tester.ui.value
        assertTrue(st.results.values.single() is SpeedState.Success)
        val addr = st.addresses["p1"] as AddressCheckState.Failed
        assertFalse(addr.reason.contains("token="))
        assertFalse(addr.reason.contains("http://"))
        assertEquals(1, st.summary.ok)
    }

    @Test
    fun cancelMarksCancelledAndBlocksLateNonCooperativeResults() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val gate = CompletableDeferred<Unit>()
        val cat = catalogOf(summary("p1", "A", "http://h.example/a") to cfg("p1", node("n1", 1301), node("n2", 1302)))
        val session = FakeSession()
        val probe = FakeProbe { withContext(NonCancellable) { gate.await() }; 99 }
        val tester = ConnectivityTester(
            scope = backgroundScope, catalogProvider = { cat }, probe = probe,
            session = session, addressChecker = { null }, ioDispatcher = dispatcher,
        )
        tester.testAll()
        testScheduler.advanceTimeBy(10_000)
        testScheduler.runCurrent()
        assertTrue(tester.ui.value.running)
        assertTrue(tester.ui.value.results.values.all { it is SpeedState.Testing })

        tester.cancel()
        assertFalse(tester.ui.value.running)
        assertTrue(tester.ui.value.results.values.all { it is SpeedState.Cancelled })

        gate.complete(Unit)
        testScheduler.advanceTimeBy(10_000)
        testScheduler.runCurrent()
        assertTrue(tester.ui.value.results.values.none { it is SpeedState.Success })
        assertTrue(tester.ui.value.results.values.all { it is SpeedState.Cancelled })
        assertTrue(session.releaseCount.get() >= 1)
    }

    @Test fun activeProgressCountsCrossProfileTargetsButNotCachedNodes() = runTest {
        val gate = CompletableDeferred<Unit>()
        val cat = catalogOf(
            summary("A", "A") to cfg("A", node("cached", 1401), node("shared", 1402)),
            summary("B", "B") to cfg("B", node("shared", 1403)),
        )
        val slow = cat.entries.single { it.key.profileId == "B" }.outboundTag
        val tester = ConnectivityTester(
            scope = backgroundScope, catalogProvider = { cat },
            probe = FakeProbe { tag -> if (tag == slow) gate.await(); 42 },
            session = FakeSession(), addressChecker = { null }, ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        assertTrue(tester.testNode("A", "cached"))
        testScheduler.runCurrent()
        assertTrue(tester.testTargets(setOf("A" to "shared", "B" to "shared")))
        testScheduler.runCurrent()
        assertEquals(2, tester.ui.value.runKeys.size)
        assertEquals(1, tester.ui.value.measuredInRun)
        tester.cancel()
        assertTrue(tester.ui.value.runKeys.isEmpty())
        gate.complete(Unit)
    }

    @Test
    fun retryFailedOnlyRetriesFailedEntriesAndKeepsSuccessValues() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val cat = catalogOf(summary("p1", "A") to cfg("p1", node("n1", 1401), node("n2", 1402)))
        var round = 1
        val tagByNode = cat.entries.associate { it.node.id to it.outboundTag }
        val probe2 = FakeProbe { tag ->
            val n = tagByNode.entries.first { it.value == tag }.key
            if (round == 1 && n == "n2") null else 120
        }

        val tester = ConnectivityTester(
            scope = backgroundScope, catalogProvider = { cat }, probe = probe2,
            session = FakeSession(), addressChecker = { null }, ioDispatcher = dispatcher,
        )
        tester.testAll()
        testScheduler.advanceTimeBy(10_000)
        testScheduler.runCurrent()
        val results1 = tester.ui.value.results
        val goodKey = cat.entries.first { it.node.id == "n1" }.key
        val badKey = cat.entries.first { it.node.id == "n2" }.key
        assertTrue(results1[goodKey] is SpeedState.Success)
        assertTrue(results1[badKey] is SpeedState.Failed)

        round = 2
        probe2.calls.clear()
        assertTrue(tester.retryFailed())
        testScheduler.advanceTimeBy(10_000)
        testScheduler.runCurrent()
        assertEquals(listOf(cat.entries.first { it.node.id == "n2" }.outboundTag), probe2.calls)
        assertEquals(results1[goodKey], tester.ui.value.results[goodKey])
        assertEquals(120, (tester.ui.value.results[badKey] as SpeedState.Success).delayMs)
    }

    @Test
    fun singleNodeReusesInFlightAndDuplicateTestAllIsIgnored() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val gate = CompletableDeferred<Unit>()
        val cat = catalogOf(summary("p1", "A") to cfg("p1", node("n1", 1501), node("n2", 1502)))
        val probe = FakeProbe { gate.await(); 50 }
        val session = FakeSession()
        val tester = ConnectivityTester(
            scope = backgroundScope, catalogProvider = { cat }, probe = probe,
            session = session, addressChecker = { null }, ioDispatcher = dispatcher,
        )
        assertTrue(tester.testNode("p1", "n1"))
        assertEquals("测试中", com.wisp.app.ui.connectivityRowDisplay(tester.ui.value).text)
        assertFalse(tester.testNode("p1", "n1"))
        assertFalse(tester.testAll())
        testScheduler.advanceTimeBy(10_000)
        testScheduler.runCurrent()
        assertEquals(1, probe.calls.size)
        assertEquals(1, session.configured.size)
        gate.complete(Unit)
        testScheduler.advanceTimeBy(10_000)
        testScheduler.runCurrent()
        assertEquals(50, (tester.ui.value.results.values.single { it is SpeedState.Success } as SpeedState.Success).delayMs)
        assertFalse(tester.ui.value.testingOne)
        val n2Key = cat.entries.first { it.node.id == "n2" }.key
        assertTrue(tester.ui.value.results[n2Key] is SpeedState.Untested || tester.ui.value.results[n2Key] == null)
    }

    @Test
    fun duplicateTestAllAndProfileTestAreIgnoredWhileBusy() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val gate = CompletableDeferred<Unit>()
        val cat = catalogOf(summary("p1", "A") to cfg("p1", node("n1", 1601), node("n2", 1602)))
        val probe = FakeProbe { gate.await(); 60 }
        val session = FakeSession()
        val tester = ConnectivityTester(
            scope = backgroundScope, catalogProvider = { cat }, probe = probe,
            session = session, addressChecker = { null }, ioDispatcher = dispatcher,
        )
        assertTrue(tester.testAll())
        assertFalse(tester.testAll())
        assertFalse(tester.testProfile("p1"))
        testScheduler.advanceTimeBy(10_000)
        testScheduler.runCurrent()
        assertEquals(2, probe.calls.size)
        assertEquals(1, session.configured.size)
        gate.complete(Unit)
        testScheduler.advanceTimeBy(10_000)
        testScheduler.runCurrent()
        assertEquals(2, tester.ui.value.summary.ok)
    }

    @Test
    fun deletionUpdateAndParamEditDuringRunBlockStaleWrites() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val gate = CompletableDeferred<Unit>()
        val mutableCatalog = mutableListOf<Pair<ProfileSummary, WispConfig>>(
            summary("p1", "A") to cfg("p1", node("keep", 1701), node("edited", 1702)),
            summary("p2", "B") to cfg("p2", node("removed", 1703)),
        )
        val probe = FakeProbe { withContext(NonCancellable) { gate.await() }; 88 }
        val tester = ConnectivityTester(
            scope = backgroundScope, catalogProvider = { catalogOf(*mutableCatalog.toTypedArray()) },
            probe = probe, session = FakeSession(), addressChecker = { null }, ioDispatcher = dispatcher,
        )
        tester.testAll()
        testScheduler.advanceTimeBy(10_000)
        testScheduler.runCurrent()
        assertTrue(tester.ui.value.running)

        val oldEditedKey = ProbeKeyLookup.find(tester.ui.value, "p1", "edited")!!
        // Update p1 node param and delete p2, keeping "keep" untouched.
        mutableCatalog[0] = summary("p1", "A") to cfg("p1", node("keep", 1701), node("edited", 1999))
        mutableCatalog.removeAt(1)
        tester.refreshCatalog()
        gate.complete(Unit)
        testScheduler.advanceTimeBy(10_000)
        testScheduler.runCurrent()

        val st = tester.ui.value
        assertNull(st.results[oldEditedKey]) // old param version result discarded, never mapped to new params
        val newEditedKey = ProbeKeyLookup.find(st, "p1", "edited")!!
        assertTrue(st.results[newEditedKey] !is SpeedState.Success)
        assertFalse(st.catalog.sources.any { it.profileId == "p2" })
    }

    @Test
    fun networkChangeCancelsInflightAndBlocksLateWrites() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val gate = CompletableDeferred<Unit>()
        val cat = catalogOf(summary("p1", "A") to cfg("p1", node("n1", 1801)))
        val probe = FakeProbe { withContext(NonCancellable) { gate.await() }; 88 }
        val tester = ConnectivityTester(
            scope = backgroundScope, catalogProvider = { cat }, probe = probe,
            session = FakeSession(), addressChecker = { null }, ioDispatcher = dispatcher,
        )
        tester.testAll()
        testScheduler.advanceTimeBy(10_000)
        testScheduler.runCurrent()
        tester.onNetworkChanged("wifi->cell")
        assertFalse(tester.ui.value.running)
        gate.complete(Unit)
        testScheduler.advanceTimeBy(10_000)
        testScheduler.runCurrent()
        assertTrue(tester.ui.value.results.values.none { it is SpeedState.Success })
    }

    @Test
    fun emptyCatalogFinishesCleanlyWithoutConfiguringProbe() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val empty = ProbeCatalog.EMPTY
        val session = FakeSession()
        val tester = ConnectivityTester(
            scope = backgroundScope, catalogProvider = { empty },
            probe = FakeProbe(), session = session, addressChecker = { error("should not run") },
            ioDispatcher = dispatcher,
        )
        assertTrue(tester.testAll())
        testScheduler.advanceTimeBy(10_000)
        testScheduler.runCurrent()
        assertFalse(tester.ui.value.running)
        assertEquals(0, tester.ui.value.summary.total)
        assertEquals(0, session.configured.size)
    }

    @Test
    fun runningFlagIsSynchronousFromReservationThroughCompletion() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val cat = catalogOf(summary("p1", "A") to cfg("p1", node("n1", 1901)))
        val tester = ConnectivityTester(
            scope = backgroundScope, catalogProvider = { cat },
            probe = FakeProbe { delay(50); 88 }, session = FakeSession(),
            addressChecker = { null }, ioDispatcher = dispatcher,
        )
        assertTrue(tester.testAll())
        // Before yielding to any coroutine, busy must already be observable and duplicates rejected.
        assertTrue(tester.ui.value.running)
        assertFalse(tester.testAll())
        testScheduler.advanceTimeBy(10_000)
        testScheduler.runCurrent()
        assertFalse(tester.ui.value.running)
        assertTrue(tester.ui.value.results.values.single() is SpeedState.Success)
    }

    @Test
    fun probeConfigureFailureFailsNodesWithoutCrashingAndReleasesSession() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val cat = catalogOf(summary("p1", "A") to cfg("p1", node("n1", 1901)))
        val session = FakeSession().apply { failConfigure = true }
        val probe = FakeProbe()
        val tester = ConnectivityTester(
            scope = backgroundScope, catalogProvider = { cat }, probe = probe,
            session = session, addressChecker = { null }, ioDispatcher = dispatcher,
        )
        tester.testAll()
        testScheduler.advanceTimeBy(10_000)
        testScheduler.runCurrent()
        val st = tester.ui.value
        assertFalse(st.running)
        assertTrue(st.results.values.single() is SpeedState.Failed)
        assertEquals(0, probe.calls.size)
        assertTrue(st.probeError != null)
        assertTrue(session.releaseCount.get() >= 1)
    }

    @Test
    fun tappingFinishedNodeCannotInterruptAllOrStrandAddressCheck() = runTest {
        val gate = CompletableDeferred<Unit>()
        val cat = catalogOf(summary("a", "A", "https://example.org/sub") to cfg("a", node("one"), node("two", 2000)))
        val tester = ConnectivityTester(
            backgroundScope, { cat }, FakeProbe { if (it == cat.entries.last().outboundTag) gate.await(); 50 },
            FakeSession(), { gate.await(); null }, ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        tester.testAll()
        testScheduler.runCurrent()
        assertEquals(1, tester.ui.value.summary.ok)
        assertFalse(tester.testNode("a", "one"))
        gate.complete(Unit)
        testScheduler.runCurrent()
        assertEquals(2, tester.ui.value.summary.ok)
        assertEquals(AddressCheckState.Reachable, tester.ui.value.addresses["a"])
    }

    @Test
    fun removedOrReplacedSourceCannotReceiveLateAddressResult() = runTest {
        val gate = CompletableDeferred<Unit>()
        val a = summary("a", "A", "https://example.org/old")
        val b = summary("b", "B", "https://example.org/b")
        val cfgA = cfg("a", node("n"))
        var cat = catalogOf(a to cfgA, b to cfg("b", node("n")))
        val tester = ConnectivityTester(
            backgroundScope, { cat }, FakeProbe(), FakeSession(), { gate.await(); null },
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        tester.testAll()
        testScheduler.runCurrent()
        assertEquals(2, tester.ui.value.addresses.size)
        cat = catalogOf(a.copy(sourceUrl = "https://example.org/new") to cfgA)
        tester.refreshCatalog()
        gate.complete(Unit)
        testScheduler.runCurrent()
        assertTrue(tester.ui.value.addresses.isEmpty())
        assertEquals(1, tester.ui.value.summary.ok)
    }

    @Test
    fun newNetworkInvalidatesFinishedChecksAndPartialResults() = runTest {
        val cat = catalogOf(summary("a", "A", "https://example.org/sub") to cfg("a", node("n")))
        val tester = ConnectivityTester(
            backgroundScope, { cat }, FakeProbe(), FakeSession(), { null },
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        tester.onNetworkChanged("wifi")
        tester.testAll()
        testScheduler.runCurrent()
        tester.onNetworkChanged("wifi")
        assertEquals(1, tester.ui.value.summary.ok)
        tester.onNetworkChanged("mobile")
        assertTrue(tester.ui.value.results.isEmpty())
        assertTrue(tester.ui.value.addresses.isEmpty())
        assertNull(tester.ui.value.lastFinishedAtMs)
    }

    @Test
    fun cancelledProbeReleasesExactlyOnceEvenIfItsResultArrivesLate() = runTest {
        val gate = CompletableDeferred<Unit>()
        val cat = catalogOf(summary("a", "A") to cfg("a", node("n")))
        val session = FakeSession()
        val tester = ConnectivityTester(
            backgroundScope, { cat }, FakeProbe { withContext(NonCancellable) { gate.await() }; 55 },
            session, { null }, ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        tester.testAll()
        testScheduler.runCurrent()
        tester.cancel()
        testScheduler.runCurrent()
        gate.complete(Unit)
        testScheduler.runCurrent()
        assertEquals(1, session.releaseCount.get())
    }

    @Test
    fun largeCatalogBatchesAfterDedupAndKeepsEverySourceRow() = runTest {
        val nodes = (1..205).map { node("n$it", 3000 + it) }
        val cat = catalogOf(
            summary("a", "A") to cfg("a", *nodes.toTypedArray()),
            summary("b", "B") to cfg("b", nodes.last().copy(name = "alias")),
        )
        val session = FakeSession()
        val probe = FakeProbe()
        val tester = ConnectivityTester(
            backgroundScope, { cat }, probe, session, { null }, ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        tester.testAll()
        testScheduler.runCurrent()
        assertTrue(session.configured.size > 1)
        assertEquals(205, probe.calls.size)
        assertEquals(206, tester.ui.value.summary.ok)
        assertEquals(1, session.releaseCount.get())
        assertTrue(tester.ui.value.stateFor("a", nodes.first().copy(name = "alias")) is SpeedState.Success)
        assertEquals(SpeedState.Untested, tester.ui.value.stateFor("a", nodes.first().copy(port = 9999)))
    }

    @Test
    fun anotherRunOwnsTheSessionWhenOldWorkFinallyReturns() = runTest {
        val old = CompletableDeferred<Unit>()
        val new = CompletableDeferred<Unit>()
        val cat = catalogOf(summary("a", "A") to cfg("a", node("n")))
        val session = FakeSession()
        val probe = FakeProbe {
            if (session.configured.size == 1) { withContext(NonCancellable) { old.await() }; 100 }
            else { new.await(); 50 }
        }
        val tester = ConnectivityTester(
            backgroundScope, { cat }, probe, session, { null }, ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        tester.testAll()
        testScheduler.runCurrent()
        tester.cancel()
        tester.testAll()
        testScheduler.runCurrent()
        val released = session.releaseCount.get()
        old.complete(Unit)
        testScheduler.runCurrent()
        assertEquals(released, session.releaseCount.get())
        assertTrue(tester.ui.value.running)
        new.complete(Unit)
        testScheduler.runCurrent()
        assertEquals(50, (tester.ui.value.results.values.single() as SpeedState.Success).delayMs)
        assertEquals(released + 1, session.releaseCount.get())
    }

    private object ProbeKeyLookup {
        fun find(st: com.wisp.app.data.ConnectivityUiState, profileId: String, nodeId: String) =
            st.catalog.entries.firstOrNull { it.key.profileId == profileId && it.key.nodeId == nodeId }?.key
    }

    @Test
    fun isolatedExitProbesKeepOnlyReachableRelaysAndScopeSameNamedGroupsByProfile() {
        fun source(id: String, port: Int) = summary(id, id) to cfg(
            id, node("n_relay", port), node("n_exit", 9000).copy(detour = "g_front"), node("n_unused", 7777),
        ).copy(groups = listOf(Group("g_front", "Front", GroupType.SELECT, listOf("n_unused", "n_relay"))))
        val sources = listOf(source("p1", 1200), source("p2", 1300))
        val catalog = buildProbeCatalog(
            sources.map { it.first }, sources.associate { it.first.id to it.second }, 1_000L,
            selections = sources.associate { it.first.id to mapOf("g_front" to "n_relay") },
        )
        val keys = catalog.entryKeys.filterTo(mutableSetOf()) { it.nodeId == "n_exit" }
        val specs = catalog.outboundsFor(keys)
        val config = ProbeCompiler.compile(specs, listOf(41001, 41002, 41003, 41004), "probe-test")
        val out = Json.parseToJsonElement(config).jsonObject.getValue("outbounds").jsonArray
            .map { it.jsonObject }.associateBy { it.getValue("tag").jsonPrimitive.content }
        assertEquals(2, specs.size)
        val ports = specs.map { spec ->
            val front = out.getValue(spec.tag).getValue("detour").jsonPrimitive.content
            val relay = out.getValue(front).getValue("outbounds").jsonArray.single().jsonPrimitive.content
            out.getValue(relay).getValue("server_port").jsonPrimitive.content
        }
        assertEquals(listOf("1200", "1300"), ports)
        assertFalse(out.values.any { it["server_port"]?.jsonPrimitive?.content == "7777" })
    }
}
