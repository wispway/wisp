package com.wisp.desktop

import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.Shadowsocks2022
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.parse.ProfileParser
import com.wisp.core.parse.ShareLinkEncoder
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.Scheme
import com.wisp.core.policy.TemporaryRules
import com.wisp.core.validate.Validator
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.wisp.desktop.data.DesktopPaths
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.runtime.DesktopEngineController
import com.wisp.desktop.runtime.DesktopRecoveryMonitor
import com.wisp.desktop.runtime.DesktopUnlockChecker
import com.wisp.desktop.runtime.UnlockStatus
import com.wisp.desktop.runtime.WindowsSystemProxy
import com.wisp.desktop.ui.screens.activityClockNeeded
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.util.Base64

class DesktopV210DailyCraftTest {
    private val key16 = Base64.getEncoder().encodeToString(ByteArray(16) { (it + 1).toByte() })
    private val key16User = Base64.getEncoder().encodeToString(ByteArray(16) { (it + 33).toByte() })
    private val key32 = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 7).toByte() })

    @Test
    fun shadowsocks2022ValidatesParsesAndEncodesSingleAndMultiUser() {
        assertTrue(Shadowsocks2022.isValidPassword("2022-blake3-aes-128-gcm", key16))
        assertTrue(Shadowsocks2022.isValidPassword("2022-blake3-aes-128-gcm", "$key16:$key16User"))
        assertTrue(Shadowsocks2022.isValidPassword("2022-blake3-aes-256-gcm", key32))
        assertTrue(Shadowsocks2022.isValidPassword("2022-blake3-chacha20-poly1305", key32))
        assertFalse(Shadowsocks2022.isValidPassword("2022-blake3-aes-256-gcm", key16))
        assertFalse(Shadowsocks2022.isValidPassword("2022-blake3-aes-128-gcm", "not-valid-base64"))
        assertFalse(Shadowsocks2022.isValidPassword("2022-blake3-unknown", key16))

        val link = "ss://2022-blake3-aes-128-gcm:$key16:$key16User@ss.example.com:8388#JP-2022"
        val parsed = ProfileParser.parse(link, "p_ss2022", "SS2022", "2026-12-30T00:00:00Z")
        assertTrue(parsed.errors.isEmpty())
        val node = parsed.config!!.nodes.single()
        assertEquals("2022-blake3-aes-128-gcm", node.params.method)
        assertEquals("$key16:$key16User", node.params.password)
        assertTrue(Validator.validate(parsed.config!!).isEmpty())

        // SIP022 share link round-trip preserves method & multi-user PSK
        val encoded = ShareLinkEncoder.encode(node)
        assertNotNull(encoded)
        assertTrue(encoded!!.startsWith("ss://2022-blake3-aes-128-gcm:"))
        val reparsed = ProfileParser.parse(encoded, "p_ss2022", "SS2022", "2026-12-30T00:00:00Z")
        assertTrue(reparsed.errors.isEmpty())
        assertEquals(node.params.password, reparsed.config!!.nodes.single().params.password)

        // Clash YAML import rejects malformed SS-2022 PSK cleanly
        val badClash = """
            proxies:
              - name: Bad2022
                type: ss
                server: ss.example.com
                port: 8388
                cipher: 2022-blake3-aes-256-gcm
                password: $key16
        """.trimIndent()
        val badParsed = ProfileParser.parse(badClash, "p_ss2022", "SS2022", "2026-12-30T00:00:00Z")
        assertNull(badParsed.config)
    }

    @Test
    fun systemProxyBypassMergesSafelyAndRejectsUnsafeTokens() {
        val defaultOnly = WindowsSystemProxy.buildBypassList("")
        assertEquals(WindowsSystemProxy.DEFAULT_BYPASS, defaultOnly)

        val merged = WindowsSystemProxy.buildBypassList("*.corp.local\nnas.home;100.64.*;bad\"inject;localhost;<local>")
        assertTrue(merged.contains("*.corp.local"))
        assertTrue(merged.contains("nas.home"))
        assertTrue(merged.contains("100.64.*"))
        assertFalse(merged.contains("bad\"inject"))
        assertTrue(merged.endsWith(";<local>"))
        assertEquals(1, merged.split(';').count { it.equals("localhost", ignoreCase = true) })
    }

    @Test
    fun bypassValidationRejectsPartialSavesAndRecoveryDetectsOverrideDrift() {
        val extra = "*.corp.local;my-host\n100.64.*"
        assertTrue(WindowsSystemProxy.isValidCustomBypass(extra))
        assertFalse(WindowsSystemProxy.isValidCustomBypass("$extra;bad\"entry"))
        assertFalse(WindowsSystemProxy.isValidCustomBypass("invalid\u0000host"))
        assertFalse(WindowsSystemProxy.isValidCustomBypass((1..5000).joinToString(";") { "host$it" }))
        val snapshot = com.wisp.desktop.runtime.SystemProxySnapshot(1, "127.0.0.1:7890", WindowsSystemProxy.buildBypassList(extra))
        assertTrue(WindowsSystemProxy.matches(snapshot, 7890, extra))
        assertFalse(WindowsSystemProxy.matches(snapshot.copy(proxyOverride = null), 7890, extra))
        assertFalse(WindowsSystemProxy.matches(snapshot, 7891, extra))
    }

    @Test
    fun windowsPowerListenerOwnsOneHiddenTopLevelWindowAndReleasesIt() {
        assumeTrue(WindowsSystemProxy.isWindows())
        val user = User32.INSTANCE
        val resumed = CountDownLatch(1)
        val monitor = DesktopRecoveryMonitor({ true }, { if (it == "power_resume") resumed.countDown() }, { "stable" })
        fun awaitWindow(present: Boolean) {
            val deadline = System.nanoTime() + 5_000_000_000L
            while ((user.FindWindow(monitor.powerWindowClass, null) != null) != present) {
                assertTrue("Timed out waiting for window present=$present", System.nanoTime() < deadline)
                Thread.sleep(10L)
            }
        }
        monitor.use {
            it.start()
            it.start()
            awaitWindow(true)
            val hwnd = requireNotNull(user.FindWindow(it.powerWindowClass, null))
            assertFalse(user.IsWindowVisible(hwnd))
            user.PostMessage(hwnd, 0x0218, WinDef.WPARAM(0x12), WinDef.LPARAM(0))
            assertTrue(resumed.await(5, TimeUnit.SECONDS))
        }
        monitor.close()
        awaitWindow(false)
    }

    @Test
    fun recoveryMonitorDebouncesAndIgnoresVirtualAdapters() {
        val events = mutableListOf<String>()
        val monitor = DesktopRecoveryMonitor(
            enabledProvider = { true },
            onRecover = { events += it },
            cooldownMs = 5000L,
        )
        assertTrue(monitor.triggerIfEligible("power_resume", nowNs = 10_000_000_000L))
        assertFalse(monitor.triggerIfEligible("network_change", nowNs = 12_000_000_000L))
        assertTrue(monitor.triggerIfEligible("network_change", nowNs = 16_000_000_000L))
        assertEquals(listOf("power_resume", "network_change"), events)

        assertTrue(DesktopRecoveryMonitor.isIgnoredAdapter("Wintun Userspace Tunnel"))
        assertTrue(DesktopRecoveryMonitor.isIgnoredAdapter("sing-box tun"))
        assertTrue(DesktopRecoveryMonitor.isIgnoredAdapter("vEthernet (WSL)"))
        assertFalse(DesktopRecoveryMonitor.isIgnoredAdapter("Intel(R) Wi-Fi 6E AX211"))
    }

    @Test
    fun unlockProbeConfigIsolatesTargetNodeAndParsesTraceLocation() {
        val node = Node(
            id = "n_jp",
            name = "JP-SS2022",
            type = NodeTypes.SHADOWSOCKS,
            server = "jp.example.com",
            port = 8388,
            params = NodeParams(method = "2022-blake3-aes-128-gcm", password = key16),
        )
        val jsonText = DesktopUnlockChecker.buildSingleNodeProbeConfig(
            node = node,
            listenPort = 18999,
            username = "u123",
            password = "secret",
            directDns = "223.5.5.5",
            ipv6Enabled = false,
            autoDetectInterface = false,
        )
        val root = Json.parseToJsonElement(jsonText).jsonObject
        val inbound = root["inbounds"]!!.jsonArray.single().jsonObject
        assertEquals("http", inbound["type"]?.jsonPrimitive?.content)
        assertEquals("127.0.0.1", inbound["listen"]?.jsonPrimitive?.content)
        assertEquals("18999", inbound["listen_port"]?.jsonPrimitive?.content)
        assertEquals("probe_out", root["route"]!!.jsonObject["final"]?.jsonPrimitive?.content)
        assertFalse(root["route"]!!.jsonObject.containsKey("auto_detect_interface"))

        assertEquals("JP", DesktopUnlockChecker.parseCloudflareTraceLoc("fl=123\nloc=JP\ncolo=NRT\n"))
        assertNull(DesktopUnlockChecker.parseCloudflareTraceLoc("loc=invalid"))
    }

    @Test
    fun temporaryDomainAndProcessRulesCompileWithDesktopProcessNames() {
        val now = 1_000_000L
        val cfg = WispConfig(
            id = "p1",
            name = "Demo",
            nodes = listOf(
                Node(
                    id = "n1",
                    name = "JP",
                    type = NodeTypes.SHADOWSOCKS,
                    server = "jp.example.com",
                    port = 8388,
                    params = NodeParams(method = "2022-blake3-aes-128-gcm", password = key16),
                ),
            ),
            groups = emptyList(),
            rules = emptyList(),
            defaultProxy = "n1",
        )
        val tmpDomain = requireNotNull(
            TemporaryRules.create("t1", "p1", "bank.example.com", Targets.DIRECT, now, now + 900_000L, "s1"),
        )
        val tmpProc = requireNotNull(
            TemporaryRules.createForApp("t2", "p1", "AyuGram.exe", PolicyTargets.PROXY, now, now + 3_600_000L, "s1"),
        )
        val compiled = Compiler.compile(
            config = cfg,
            mode = ProxyMode.RULE,
            settings = EffectiveSettings(enableTun = false, enableMixedInbound = true, useProcessNameForApps = true, ipv6Enabled = false),
            scheme = Scheme.SMART,
            temporaryRules = listOf(tmpDomain, tmpProc),
        )
        val rules = Json.parseToJsonElement(compiled.configJson).jsonObject["route"]!!.jsonObject["rules"]!!.jsonArray
        assertTrue(rules.any { it.jsonObject["domain"]?.toString()?.contains("bank.example.com") == true })
        assertTrue(rules.any { it.jsonObject["process_name"]?.toString()?.contains("AyuGram.exe") == true })
    }

    @Test
    fun ss2022ValidatesTheWireValueAndEscapesBase64AndEihSeparators() {
        val method = "2022-blake3-aes-128-gcm"
        val key = Base64.getEncoder().encodeToString(ByteArray(16) { if (it % 2 == 0) -5 else -1 })
        val node = Node(
            id = "n", name = "SS", type = NodeTypes.SHADOWSOCKS, server = "example.org", port = 8388,
            params = NodeParams(method = method, password = "$key:$key16"),
        )
        for (invalid in listOf(" $key", "$key\n", "$key:", "$key::$key", key.trimEnd('='))) {
            assertFalse(Shadowsocks2022.isValidPassword(method, invalid))
            assertNull(ShareLinkEncoder.encode(node.copy(params = node.params.copy(password = invalid))))
        }
        val link = requireNotNull(ShareLinkEncoder.encode(node))
        assertTrue(link.contains("%2B") && link.contains("%2F") && link.contains("%3A"))
        val parsed = ProfileParser.parse(link, "p_roundtrip", "test", "2026-01-01T00:00:00Z")
        assertTrue(parsed.errors.toString(), parsed.errors.isEmpty())
        assertEquals(node.params.password, parsed.config!!.nodes.single().params.password)
    }

    @Test
    fun isolatedProbeDoesNotDiscardRelayOrAcceptAmbiguousBasicAuth() {
        val node = Node(
            id = "node", name = "node", type = NodeTypes.SHADOWSOCKS, server = "example.org", port = 8388,
            params = NodeParams(method = "aes-256-gcm", password = "test"),
        )
        fun rejected(target: Node, username: String, password: String) = runCatching {
            DesktopUnlockChecker.buildSingleNodeProbeConfig(target, 12345, username, password, "223.5.5.5", false, false)
        }.exceptionOrNull() is IllegalArgumentException
        assertTrue(rejected(node.copy(detour = "relay"), "user", "pass"))
        assertTrue(rejected(node, "user:two", "pass"))
        assertTrue(rejected(node, "user", "pass\r\n"))
    }

    @Test
    fun youtubeProbeDoesNotTreatHttpErrorsAsUnlockedAndBoundsLargePages() {
        fun status(code: Int, body: String): UnlockStatus {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().code(code).protocol(Protocol.HTTP_1_1).message("test")
                    .request(chain.request()).body(body.toResponseBody()).build()
            }.build()
            return DesktopUnlockChecker.checkYouTube(client).status
        }
        assertEquals(UnlockStatus.FAILED, status(429, "Try later"))
        assertEquals(UnlockStatus.FAILED, status(403, "Forbidden"))
        assertEquals(UnlockStatus.UNLOCKED, status(200, "\"GL\":\"JP\"" + " ".repeat(300_000)))
    }

    @Test
    fun probeCleansConfigurationWhenLaunchFails() = runBlocking {
        lateinit var config: File
        val failure = runCatching {
            DesktopUnlockChecker.withProbeProcess("{}", { cfg ->
                config = cfg
                assertTrue(cfg.isFile)
                throw java.io.IOException("launch failed")
            }) { error("must not run") }
        }.exceptionOrNull()
        assertTrue(failure is java.io.IOException)
        assertFalse(config.parentFile.exists())
    }

    object ProbeChild {
        @JvmStatic fun main(args: Array<String>) = Thread.sleep(30_000L)
    }

    @Test
    fun cancellingProbeWaitsForChildExitBeforeReturning() = runBlocking {
        val started = CompletableDeferred<Process>()
        lateinit var config: File
        val job = launch {
            DesktopUnlockChecker.withProbeProcess("{}", { cfg ->
                config = cfg
                val java = File(System.getProperty("java.home"), if (WindowsSystemProxy.isWindows()) "bin/java.exe" else "bin/java")
                val cp = listOf(ProbeChild::class.java, Unit::class.java).joinToString(File.pathSeparator) {
                    File(it.protectionDomain.codeSource.location.toURI()).path
                }
                ProcessBuilder(java.absolutePath, "-cp", cp, ProbeChild::class.java.name)
                    .directory(cfg.parentFile).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            }) {
                started.complete(it)
                awaitCancellation()
            }
        }
        val process = started.await()
        assertTrue(process.isAlive)
        job.cancelAndJoin()
        assertFalse(process.isAlive)
        assertFalse(config.parentFile.exists())
    }

    @Test
    fun temporaryRuleTimersAndRevocationFollowActiveProfileWhileStopped() = runBlocking {
        val root = Files.createTempDirectory("wisp-rule-test").toFile()
        val graph = DesktopAppGraph(DesktopPaths(root))
        val owner = Job()
        val controller = DesktopEngineController(
            CoroutineScope(coroutineContext + owner), graph.settingsStore, graph.profileStore, graph.policyStore,
            WindowsSystemProxy(graph.paths, windows = false), graph.processManager,
        )
        try {
            val store = graph.profileStore
            store.initialize()
            store.importFromText("ss://aes-256-gcm:password@example.org:1234#one", "first")
            val first = requireNotNull(store.current().activeProfileId)
            assertTrue(controller.addTemporaryDomainRule("example.org", Targets.DIRECT, 15).await())
            val rule = controller.state.value.temporaryRules.single()
            assertTrue(owner.children.any { it.isActive })
            store.importFromText("ss://aes-256-gcm:password@example.org:1235#two", "second")
            assertTrue(store.current().activeProfileId != first)
            controller.reloadIfRunning()
            assertTrue(controller.state.value.temporaryRules.isEmpty())
            assertFalse(owner.children.any { it.isActive })
            assertFalse(controller.revokeTemporaryRule(rule.id).await())
            store.selectProfile(first)
            controller.reloadIfRunning()
            assertEquals(listOf(rule), controller.state.value.temporaryRules)
            controller.shutdown()
            assertFalse(owner.children.any { it.isActive })
        } finally {
            owner.cancel()
            graph.scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun activityClockTicksForHistoryAndLiveRowsButNotHiddenTabs() {
        for (tab in 0..1) {
            assertTrue(activityClockNeeded(tab, hasRows = true, hasTimedRules = false))
            assertTrue(activityClockNeeded(tab, hasRows = false, hasTimedRules = true))
            assertFalse(activityClockNeeded(tab, hasRows = false, hasTimedRules = false))
        }
        for (tab in 2..4) assertFalse(activityClockNeeded(tab, hasRows = true, hasTimedRules = true))
    }

    @Test
    fun unlockCheckerPendingReportAndStreamingUpdatesCoverAllServices() = runBlocking {
        val pending = DesktopUnlockChecker.pendingReport("n1")
        assertTrue(pending.inProgress)
        assertEquals(DesktopUnlockChecker.SERVICE_ORDER, pending.results.map { it.service })
        assertTrue(pending.results.all { it.status == UnlockStatus.PENDING })

        val snapshots = java.util.Collections.synchronizedList(mutableListOf<List<com.wisp.desktop.runtime.UnlockServiceResult>>())
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                val (code, body) = when {
                    url.contains("cdn-cgi/trace") -> 200 to "loc=JP\n"
                    url.contains("api.openai.com") -> 401 to "{}"
                    url.contains("claude.ai") -> 200 to "ok"
                    url.contains("netflix.com") -> 200 to "ok"
                    url.contains("disneyplus.com") -> 200 to "ok"
                    url.contains("youtube.com") -> 200 to "\"countryCode\":\"JP\""
                    else -> 200 to "ok"
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("OK")
                    .body(body.toResponseBody())
                    .build()
            }
            .build()

        var delivering = false
        val finalResults = DesktopUnlockChecker.runChecks(mockClient) { snap ->
            assertFalse("progress callbacks must not overlap", delivering)
            delivering = true
            // Simulate dispatch to the UI while other service checks finish.
            kotlinx.coroutines.yield()
            snapshots.add(snap)
            delivering = false
        }
        assertEquals(finalResults, snapshots.last())
        assertEquals(5, snapshots.size)
        val pendingCounts = snapshots.map { snap -> snap.count { it.status == UnlockStatus.PENDING } }
        assertEquals(listOf(4, 3, 2, 1, 0), pendingCounts)
        assertEquals(DesktopUnlockChecker.SERVICE_ORDER, finalResults.map { it.service })
        assertTrue(finalResults.none { it.status == UnlockStatus.PENDING })
        assertEquals(UnlockStatus.UNLOCKED, finalResults.first { it.service == "ChatGPT" }.status)
        assertEquals(UnlockStatus.UNLOCKED, finalResults.first { it.service == "YouTube" }.status)
    }
}
