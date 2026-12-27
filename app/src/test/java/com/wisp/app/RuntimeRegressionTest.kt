package com.wisp.app

import com.wisp.app.corebridge.CoreConnection
import com.wisp.app.corebridge.CoreGroupItem
import com.wisp.app.data.*
import com.wisp.app.ui.delayForNode
import com.wisp.core.util.Hashing
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger

class RuntimeRegressionTest {
    @get:Rule val dir = TemporaryFolder()

    @Test fun activeAndCandidateUseDistinctCacheAndRuleDirectories() {
        val slot = RuntimeSlot.FIRST
        assertEquals(slot, slot.alternate().alternate())
        assertEquals(3, setOf(slot.path, slot.alternate().path, RuntimeSlot.VERIFY.path).size)
    }

    @Test fun brokenIndexDoesNotDestroyExistingRevisions() {
        val store = ProfileStore(dir.root)
        val revision = store.revisionDir("p_example", "previous").apply { mkdirs() }
        val config = revision.resolve("config.json").apply { writeText("existing") }
        dir.root.resolve("profiles/index.json").writeText("{")
        assertThrows(IllegalArgumentException::class.java) { store.cleanupOnStartup() }
        assertEquals("existing", config.readText())
    }

    @Test fun sizeLimitRejectsOverflowWithoutReturningPartialData() {
        val bytes = ByteArray(32 * 1024)
        assertArrayEquals(bytes, readLimited(bytes.inputStream(), bytes.size))
        assertNull(readLimited(bytes.inputStream(), bytes.size - 1))
        val oversized = ByteArray(WispHttp.MAX_RESOURCE_BYTES + 1)
        assertTrue(CustomRuleSetService.validate("text", "domain", oversized) is CustomRuleSetService.ValidationResult.Invalid)
    }

    @Test fun compiledRuleBudgetIsSharedAcrossCachedSets() = runBlocking {
        val content = "example.test".toByteArray()
        val service = CustomRuleSetService(dir.root, { content })
        val sets = listOf("a", "b").map { id ->
            val rule = com.wisp.core.policy.CustomRuleSet(id, id, "https://example.test/$id", "text", "domain")
            (service.fetchAndCache(rule) as CustomRuleSetService.FetchOutcome.Updated).updated
        }
        assertEquals(2, service.readVerifiedBlobs(sets, content.size * 2).source.size)
        assertTrue(runCatching { service.readVerifiedBlobs(sets, content.size) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun failedOrMalformedResourceKeepsVerifiedCache() = runBlocking {
        val store = ProfileStore(dir.root)
        val need = com.wisp.core.model.ResourceNeed(com.wisp.core.model.ResourceKind.RULE_SET, "r", "https://example.test/r", format = "json")
        var content: String? = """{"version":1,"rules":[{"domain":["example.test"]}]}"""
        val resources = ResourceService(store) { content?.toByteArray() ?: throw java.io.IOException() }
        val cached = resources.resolve(listOf(need), emptyList()).entries.single()
        for (invalid in listOf(null, """{"rules":[]}""", """{"rules":[12]}""")) {
            content = invalid
            val result = resources.resolve(listOf(need), listOf(cached))
            assertEquals(cached, result.entries.single())
            assertEquals(com.wisp.core.model.Codes.W_IMPORT_RESOURCE_CACHED, result.warnings.single().code)
        }
    }

    @Test fun cacheCannotReuseDifferentBytes() = runBlocking {
        val store = ProfileStore(dir.root)
        val resources = ResourceService(store, WispHttp())
        val file = store.cacheDir().resolve("sample.bin").apply { writeText("first") }
        val entry = CachedResource("geoip", "cn", "test", cachePath = "rule_cache/sample.bin", sha256 = Hashing.sha256Hex(file.readBytes()))
        assertEquals(entry, resources.readEntries(listOf(entry)).single().first)
        file.writeText("other")
        assertTrue(resources.readEntries(listOf(entry)).isEmpty())
        assertNull(resources.resolve(listOf(com.wisp.core.model.ResourceNeed(
            com.wisp.core.model.ResourceKind.GEOIP, "cn", "test")), listOf(entry)).entries.firstOrNull())
    }

    @Test fun logExportRedactsExtendedProtocolsAndWireGuardFields() {
        val logs = LogStore()
        for (scheme in listOf("wg", "wireguard", "anytls", "socks", "socks5", "socks5h")) {
            logs.add(LogStore.LEVEL_INFO, "$scheme://sensitive@relay.test:1234")
        }
        logs.add(LogStore.LEVEL_INFO, """{"private_key":"sensitive", "preSharedKey":"sensitive", "auth_token":"sensitive"}""")
        assertFalse(logs.exportText().contains("sensitive"))
    }

    @Test fun redactStructuredValuesAndLongSecrets() {
        val raw = "\u001b[32mINFO\u001b[0m {\"password\":\"${"x".repeat(32000)} secret value\",\"short_id\":\"0012\"}" +
            " Authorization: Bearer bearerValue 11111111-2222-4333-8444-555555555555"
        val clean = Redactor.sanitize(raw)
        assertTrue(clean.startsWith("INFO"))
        for (s in listOf("0012", "secret value", "bearerValue", "11111111-2222", "xxxx")) assertFalse(clean.contains(s))
    }

    @Test fun batchUsesFullSnapshotButSkipsReusedClosedAndNewConnections() {
        val store = ConnectionStore()
        val rows = (1..210).map {
            CoreConnection("$it", "tun", "tun", "tcp", "", "", "host$it:443", "", "", "direct", "direct", emptyList(), 0, 0, it.toLong())
        }
        store.update(rows)
        val frozen = com.wisp.app.feature.connections.ActiveSelection(store.allActive.value)
        assertEquals(200, frozen.visible.size)
        assertEquals(210, store.liveIdsFor(frozen.matches).size)
        val filtered = com.wisp.app.feature.connections.filterConnections(
            frozen.matches, com.wisp.app.feature.connections.ConnectionFilterState(query = "host1:"), emptyMap(), { 2 }, { "直连" },
        )
        assertEquals(listOf("1"), store.liveIdsFor(filtered))
        store.update(rows.drop(2) + rows.first().copy(createdAtMs = 999) + rows.first().copy(id = "new"))
        assertTrue(store.recentClosed.value.any { it.id == "1" && it.createdAtMs == 1L })
        assertEquals(emptyList<String>(), store.liveIdsFor(filtered))
        assertEquals((210 downTo 3).map { "$it" }, store.liveIdsFor(frozen.matches))
    }

    @Test fun connectionsLimitOnlyAffectsDisplay() {
        val store = ConnectionStore()
        val all = (1..210).map {
            CoreConnection("$it", "tun", "tun", "tcp", "", "", "example:443", "", "", "direct", "direct", emptyList(), 0, 0, it.toLong())
        }
        store.update(all)
        assertEquals(210, store.total.value)
        assertEquals(200, store.connections.value.size)
        assertEquals("210", store.connections.value.first().id)
        store.update(all.dropLast(1))
        assertEquals("209", store.connections.value.first().id)
        store.clear()
        assertTrue(store.connections.value.isEmpty())
        assertEquals(0, store.total.value)
    }

    @Test fun timeoutDoesNotReuseOldMeasurement() = runBlocking {
        val item = CoreGroupItem("n", "vless", System.currentTimeMillis() / 1000, 24)
        val probe = object : NodeProbeClient {
            override suspend fun testNode(nodeId: String, targets: List<TestTarget>, timeoutMs: Long): Int? = null
        }
        val tester = SpeedTester(this, probe)
        tester.testNodes(listOf("n"))
        withTimeout(2500) { tester.results.first { it["n"] == SpeedState.Failed } }
        assertNull(delayForNode("n", listOf(item), emptyList(), tester.results.value["n"]))
    }

    @Test fun newMeasurementsAreBoundedAndSessionScoped() = runBlocking {
        val inflight = AtomicInteger()
        val peak = AtomicInteger()
        val calls = AtomicInteger()
        val ready = CompletableDeferred<Unit>()
        val probe = object : NodeProbeClient {
            override suspend fun testNode(nodeId: String, targets: List<TestTarget>, timeoutMs: Long): Int {
                calls.incrementAndGet()
                val count = inflight.incrementAndGet()
                peak.updateAndGet { maxOf(it, count) }
                if (count == 4) ready.complete(Unit)
                ready.await()
                inflight.decrementAndGet()
                return 30
            }
        }
        val tester = SpeedTester(this, probe)
        val ids = (1..9).map { "n$it" }
        tester.testNodes(ids + ids)
        withTimeout(3000) { tester.results.first { m -> ids.all { m[it] is SpeedState.Success } } }
        assertEquals(9, calls.get())
        assertEquals(4, peak.get())
        tester.beginSession()
        assertTrue(tester.results.value.isEmpty())
    }

    @Test fun endedSessionCannotClearTheNewTestForSameTag() = runBlocking {
        val firstStarted = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val probe = object : NodeProbeClient {
            override suspend fun testNode(nodeId: String, targets: List<TestTarget>, timeoutMs: Long): Int {
                if (calls.incrementAndGet() == 1) {
                    firstStarted.complete(Unit)
                    awaitCancellation()
                }
                second.complete(Unit)
                return 42
            }
        }
        val tester = SpeedTester(this, probe)
        withTimeout(3000) {
            tester.testNodes(listOf("n"))
            firstStarted.await()
            tester.beginSession()
            tester.testNodes(listOf("n"))
            second.await()
            val done = tester.results.first { it["n"] is SpeedState.Success }
            assertEquals(42, (done["n"] as SpeedState.Success).delayMs)
        }
        assertEquals(2, calls.get())
    }
}
