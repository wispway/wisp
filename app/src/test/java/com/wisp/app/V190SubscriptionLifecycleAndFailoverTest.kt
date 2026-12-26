package com.wisp.app

import com.wisp.app.corebridge.CoreGroup
import com.wisp.app.data.AppSettings
import com.wisp.app.data.CustomRuleSetService
import com.wisp.app.data.NodePrefsStore
import com.wisp.app.data.NodeQualitySummary
import com.wisp.app.data.NodeStability
import com.wisp.app.data.PolicyStore
import com.wisp.app.data.PrepareOutcome
import com.wisp.app.data.ProbeEndpoint
import com.wisp.app.data.ProbeTransport
import com.wisp.app.data.ProfileRepository
import com.wisp.app.data.ProfileStore
import com.wisp.app.data.ResourceService
import com.wisp.app.data.SelectionResult
import com.wisp.app.data.SettingsPort
import com.wisp.app.data.SubscriptionUserinfo
import com.wisp.app.data.WispHttp
import com.wisp.app.feature.profiles.ImportRecognizer
import com.wisp.app.feature.profiles.PreviewPlan
import com.wisp.app.service.ErrorCatalog
import com.wisp.app.service.UpdateUi
import com.wisp.app.service.health.NodeFailoverGuard
import com.wisp.app.service.health.PolicyDataAutoCheckPolicy
import com.wisp.core.model.Codes
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.CustomRuleSet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class V190SubscriptionLifecycleAndFailoverTest {

    @get:Rule
    val temp = TemporaryFolder()

    private class MemorySettings : SettingsPort {
        private val state = MutableStateFlow(AppSettings())
        override val flow: StateFlow<AppSettings> = state
        override suspend fun current(): AppSettings = state.value
        override suspend fun replaceSelections(profileId: String, selections: Map<String, String>) {
            state.value = state.value.copy(savedSelections = state.value.savedSelections + (profileId to selections))
        }
        override suspend fun clearSelections(profileId: String) {
            state.value = state.value.copy(savedSelections = state.value.savedSelections - profileId)
        }
    }

    private data class MockResponse(
        val code: Int = 200,
        val headers: Map<String, String> = emptyMap(),
        val body: String = "",
    )

    private fun startHttpServer(
        handler: (path: String, ua: String) -> MockResponse,
    ): ServerSocket {
        val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true, name = "v190-mock-http") {
            while (!ss.isClosed) {
                try {
                    val sock = ss.accept()
                    thread(isDaemon = true) {
                        sock.use { s ->
                            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                            val reqLine = reader.readLine() ?: return@thread
                            var ua = ""
                            var line: String?
                            while (reader.readLine().also { line = it } != null && line!!.isNotEmpty()) {
                                if (line!!.startsWith("User-Agent:", ignoreCase = true)) {
                                    ua = line!!.substringAfter(':').trim()
                                }
                            }
                            val path = reqLine.split(' ').getOrElse(1) { "/" }
                            val resp = handler(path, ua)
                            val bytes = resp.body.toByteArray(Charsets.UTF_8)
                            val sb = StringBuilder()
                            sb.append("HTTP/1.1 ${resp.code} OK\r\n")
                            sb.append("Content-Length: ${bytes.size}\r\n")
                            sb.append("Connection: close\r\n")
                            resp.headers.forEach { (k, v) -> sb.append("$k: $v\r\n") }
                            sb.append("\r\n")
                            s.getOutputStream().write(sb.toString().toByteArray(Charsets.UTF_8))
                            if (bytes.isNotEmpty()) s.getOutputStream().write(bytes)
                            s.getOutputStream().flush()
                        }
                    }
                } catch (_: Throwable) {
                    break
                }
            }
        }
        return ss
    }

    private fun newRepo(http: WispHttp): ProfileRepository {
        val dir = temp.newFolder()
        val store = ProfileStore(dir)
        val settings = MemorySettings()
        val policy = PolicyStore(dir)
        val nodePrefs = NodePrefsStore(dir)
        val resources = ResourceService(store, http)
        return ProfileRepository(store, resources, http, settings, policy, nodePrefs, kernelCheck = { })
    }

    @Test
    fun expiredAndCustomErrorSubscriptionRefreshPreservesNodesAndUpdatesMetadata() = runBlocking {
        val activeYaml = """
            proxies:
              - {name: "Notice: Renewal Info", type: ss, server: 0.0.0.0, port: 1, cipher: aes-256-gcm, password: "0"}
              - {name: "香港 01", type: ss, server: hk01.provider.net, port: 8388, cipher: aes-256-gcm, password: "secret-a"}
              - {name: "日本 02", type: ss, server: jp02.provider.net, port: 8388, cipher: aes-256-gcm, password: "secret-b"}
        """.trimIndent()
        val mode = AtomicReference("active")
        val seenUas = mutableListOf<String>()
        val titleB64 = Base64.getEncoder().encodeToString("Aero Cloud".toByteArray(Charsets.UTF_8))

        val server = startHttpServer { _, ua ->
            synchronized(seenUas) { seenUas += ua }
            when (mode.get()) {
                "active" -> MockResponse(
                    code = 200,
                    headers = mapOf(
                        "Subscription-Userinfo" to "upload=100; download=200; total=10000; expire=2000000000",
                        "Profile-Title" to "base64:$titleB64",
                        "Profile-Web-Page-Url" to "https://portal.provider.net",
                    ),
                    body = activeYaml,
                )
                "expired_empty" -> MockResponse(
                    code = 200,
                    headers = mapOf(
                        "Subscription-Userinfo" to "upload=100; download=200; total=10000; expire=1700000000",
                    ),
                    body = "",
                )
                "custom_json_error" -> MockResponse(
                    code = 200,
                    headers = mapOf("Content-Type" to "application/json"),
                    body = """{"status":"fail","message":"Plan suspended by provider"}""",
                )
                "html_wall" -> MockResponse(
                    code = 200,
                    headers = mapOf("Content-Type" to "text/html; charset=utf-8"),
                    body = "<!doctype html><html><head><title>Login</title></head><body>Please sign in</body></html>",
                )
                else -> MockResponse(code = 403, body = """{"error":"Token invalid"}""")
            }
        }
        try {
            val http = WispHttp()
            val repo = newRepo(http)
            repo.initialize()
            val url = "http://127.0.0.1:${server.localPort}/sub"

            // 1. Initial download negotiates full Clash/Mihomo UA and parses metadata headers
            val resp = http.fetchSubscriptionWithHeader(url)
            assertTrue(seenUas.last().contains("clash-verge", ignoreCase = true))
            assertEquals("Aero Cloud", resp.suggestedName)
            assertEquals("https://portal.provider.net", resp.webPageUrl)

            val ready = repo.prepareNew(
                text = resp.text,
                requestedName = resp.suggestedName,
                sourceUrl = url,
                userinfo = SubscriptionUserinfo.parse(resp.userinfoHeader),
                refreshUserinfo = true,
                contentType = resp.contentType,
                headerAnnounce = resp.announce,
                headerWebUrl = resp.webPageUrl,
            ) as PrepareOutcome.Ready
            repo.promote(ready.prepared, SelectionResult(emptyMap(), emptyList(), false))
            val pid = ready.prepared.profileId

            val initialSummary = repo.index.value.profiles.single { it.id == pid }
            assertEquals(2, initialSummary.nodes)
            assertEquals(listOf("Notice: Renewal Info"), initialSummary.notices.map { it.text })
            assertEquals("https://portal.provider.net", initialSummary.webPageUrl)
            assertFalse(initialSummary.userinfo!!.isExpired())

            // 2. Refresh after expiry: server returns expired userinfo + empty body
            mode.set("expired_empty")
            val expiredOutcome = repo.prepareUpdate(pid, null) as PrepareOutcome.Failed
            assertEquals(Codes.E_SUB_EXPIRED, expiredOutcome.errors.first().code)
            assertTrue(expiredOutcome.refreshUserinfo)
            assertTrue(expiredOutcome.updatedUserinfo!!.isExpired())
            repo.updateMetadataOnFailure(
                pid, expiredOutcome.updatedUserinfo, expiredOutcome.refreshUserinfo,
                expiredOutcome.updatedNotices, expiredOutcome.webPageUrl,
            )
            // Fresh expired userinfo is persisted and stale pre-expiry notice is cleared, while original 2 working nodes stay untouched!
            val afterExpiry = repo.index.value.profiles.single { it.id == pid }
            assertEquals(2, afterExpiry.nodes)
            assertTrue(afterExpiry.userinfo!!.isExpired())
            assertTrue(afterExpiry.notices.isEmpty())
            val uiErr = UpdateUi(pid, ok = false, error = ErrorCatalog.describe(expiredOutcome.errors.first().code, expiredOutcome.errors.first().message))
            assertEquals("订阅已到期，已保留原配置", uiErr.failureText)

            // 3. Custom JSON error message -> verbatim passthrough (never "无法解析配置")
            mode.set("custom_json_error")
            val jsonOutcome = repo.prepareUpdate(pid, null) as PrepareOutcome.Failed
            assertEquals(Codes.E_SUB_SERVER_MSG, jsonOutcome.errors.first().code)
            assertTrue(jsonOutcome.errors.first().message.contains("Plan suspended by provider"))

            // 4. HTML wall on already-expired subscription -> accurate error (never "无法解析配置")
            mode.set("html_wall")
            val htmlOutcome = repo.prepareUpdate(pid, null) as PrepareOutcome.Failed
            assertEquals(Codes.E_SUB_EXPIRED, htmlOutcome.errors.first().code)

            // 5. Switch per-profile UA mode to RAW and verify UA changes
            assertTrue(repo.updateProfileOptions(pid, userAgentMode = WispHttp.UA_MODE_RAW))
            mode.set("active")
            val rawRefresh = repo.prepareUpdate(pid, null)
            assertTrue(rawRefresh is PrepareOutcome.Unchanged || rawRefresh is PrepareOutcome.Ready)
            assertEquals("Wisp/${BuildConfig.VERSION_NAME}", seenUas.last())
        } finally {
            server.close()
        }
    }

    @Test
    fun wispHttpTunnelsRemoteSubscriptionThroughSocks5WhenVpnConnected() = runBlocking {
        // Real loopback HTTP target + real loopback authenticated SOCKS5 proxy intercepting remote domain
        val targetServer = startHttpServer { _, _ ->
            MockResponse(
                code = 200,
                headers = mapOf("Subscription-Userinfo" to "upload=0; download=0; total=5000; expire=2000000000"),
                body = "ss://YWVzLTI1Ni1nY206c2VjcmV0@hk01.provider.net:8388#HK-Via-Proxy",
            )
        }
        val socksConnectHost = AtomicReference<String?>(null)
        val socksServer = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val socksThread = thread(isDaemon = true, name = "v190-mock-socks5") {
            while (!socksServer.isClosed) {
                try {
                    val client = socksServer.accept()
                    thread(isDaemon = true) {
                        client.use { c ->
                            val input = c.getInputStream()
                            val out = c.getOutputStream()
                            // Greeting: 0x05 0x01 0x02
                            val g = ByteArray(3)
                            input.read(g)
                            out.write(byteArrayOf(5, 2))
                            out.flush()
                            // RFC 1929 auth
                            val ver = input.read()
                            val ulen = input.read()
                            val u = ByteArray(ulen).also { input.read(it) }
                            val plen = input.read()
                            val p = ByteArray(plen).also { input.read(it) }
                            val authOk = ver == 1 && String(u) == "n_active" && String(p) == "secret-tok"
                            out.write(byteArrayOf(1, if (authOk) 0 else 1))
                            out.flush()
                            if (!authOk) return@thread
                            // CONNECT request
                            val hdr = ByteArray(4).also { input.read(it) }
                            val atyp = hdr[3].toInt() and 0xFF
                            val host = if (atyp == 3) {
                                val len = input.read()
                                String(ByteArray(len).also { input.read(it) }, Charsets.UTF_8)
                            } else {
                                ByteArray(4).also { input.read(it) }.joinToString(".") { (it.toInt() and 0xFF).toString() }
                            }
                            ByteArray(2).also { input.read(it) } // requested port
                            socksConnectHost.set(host)
                            // Forward to local target HTTP server
                            val upstream = java.net.Socket("127.0.0.1", targetServer.localPort)
                            upstream.use { up ->
                                out.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 80))
                                out.flush()
                                val t1 = thread(isDaemon = true) {
                                    runCatching { input.copyTo(up.getOutputStream()) }
                                    runCatching { up.shutdownOutput() }
                                }
                                runCatching { up.getInputStream().copyTo(out) }
                                runCatching { c.shutdownOutput() }
                                t1.join(2_000)
                            }
                        }
                    }
                } catch (_: Throwable) {
                    break
                }
            }
        }
        try {
            val transport = object : ProbeTransport {
                override suspend fun <T> withNode(nodeId: String, block: suspend (ProbeEndpoint) -> T): T =
                    block(ProbeEndpoint(socksServer.localPort, nodeId, "secret-tok"))
            }
            val http = WispHttp()
            http.attachProxyTransport(transport) { "n_active" }
            val resp = http.fetchSubscriptionWithHeader("http://sub.blocked-example.test/link")
            assertEquals("sub.blocked-example.test", socksConnectHost.get())
            assertTrue(resp.text.contains("HK-Via-Proxy"))
        } finally {
            socksServer.close()
            targetServer.close()
            socksThread.join(1_000)
        }
    }

    @Test
    fun customRuleSetRejectsHtmlErrorPagesCleanly() = runBlocking {
        val dir = temp.newFolder()
        val svc = CustomRuleSetService(
            filesDir = dir,
            fetchBytes = { "<!DOCTYPE html><html><head><title>404</title></head><body>Not found</body></html>".toByteArray() },
        )
        val rs = CustomRuleSet(
            id = "crs_1",
            name = "Test",
            url = "https://rules.example.net/list.yaml",
            format = CustomRuleSetService.FORMAT_YAML,
            behavior = "domain",
            target = Targets.DIRECT,
        )
        val outcome = svc.fetchAndCache(rs) as CustomRuleSetService.FetchOutcome.Failed
        assertEquals("远程地址返回了网页内容", outcome.reason)
    }

    @Test
    fun nodeFailoverGuardSwitchesToBestResponsiveBackupEnforcesCooldownAndNeverPicksDirect() = runBlocking {
        var now = 10_000L
        val guard = NodeFailoverGuard(clock = { now }, cooldownMs = 90_000L, maxProbeCandidates = 3)
        val n1 = Node("n1", "香港 01", NodeTypes.SHADOWSOCKS, "hk1.net", 8388, NodeParams(method = "aes-256-gcm", password = "p"))
        val n2 = Node("n2", "美国 01", NodeTypes.SHADOWSOCKS, "us1.net", 8388, NodeParams(method = "aes-256-gcm", password = "p"))
        val n3 = Node("n3", "香港 02", NodeTypes.SHADOWSOCKS, "hk2.net", 8388, NodeParams(method = "aes-256-gcm", password = "p"))
        val g = Group("g_default", "节点选择", GroupType.SELECT, listOf(Targets.DIRECT, "n1", "n2", "n3"))
        val cfg = WispConfig(
            id = "p1", name = "Test", updatedAt = "2026-12-26T00:00:00Z",
            nodes = listOf(n1, n2, n3), groups = listOf(g), defaultProxy = "g_default",
        )

        val live = CoreGroup("g_default", "selector", selectable = true, selected = "n1", isExpand = true, items = emptyList())
        val candidateGroup = guard.findCandidateGroup(
            config = cfg,
            kernelGroups = listOf(live),
            selections = mapOf("g_default" to "n1"),
            failedNodeId = "n1",
        )
        assertNotNull(candidateGroup)
        assertFalse(Targets.DIRECT in candidateGroup!!.backupNodeIds)

        val summaries = mapOf(
            "n2" to NodeQualitySummary(5, 5, 1.0f, 180, 0, now, NodeStability.STABLE),
            "n3" to NodeQualitySummary(5, 5, 1.0f, 45, 0, now, NodeStability.STABLE),
        )
        val probedOrder = mutableListOf<String>()
        val decision = guard.evaluate(1L, candidateGroup, cfg, summaries) { id ->
            probedOrder += id
            if (id == "n3") 48 else 190
        }
        assertNotNull(decision)
        // Same-region healthy HK-02 should be probed first and chosen!
        assertEquals(listOf("n3"), probedOrder)
        assertEquals("n3", decision!!.targetNodeId)

        // A responsive backup, a rejected command or a missing acknowledgement must not start cooldown.
        assertFalse(guard.isInCooldown(1L))
        assertFalse(guard.confirmSwitch(1L, candidateGroup, decision, emptyList()))
        assertFalse(guard.confirmSwitch(1L, candidateGroup, decision, listOf(live)))
        assertNotNull(guard.evaluate(1L, candidateGroup, cfg, summaries) { 50 })
        now += 30_000L
        assertTrue(guard.confirmSwitch(1L, candidateGroup, decision, listOf(live.copy(selected = "n3"))))
        assertFalse(guard.isInCooldown(2L))

        // Measure 90 seconds from kernel confirmation, not from the probe.
        now += 89_999L
        assertNull(guard.evaluate(1L, candidateGroup, cfg, summaries) { error("probed during cooldown") })
        now++
        assertNotNull(guard.evaluate(1L, candidateGroup, cfg, summaries) { 50 })

        // Single-node profile -> no-op
        val soloCfg = cfg.copy(nodes = listOf(n1), groups = listOf(g.copy(members = listOf("n1"))))
        assertNull(guard.findCandidateGroup(soloCfg, emptyList(), mapOf("g_default" to "n1"), "n1"))
    }

    @Test
    fun weeklyWifiPolicyDataCheckGateAndSingBoxImportRecognizer() {
        val dayMs = 24L * 60 * 60 * 1000L
        assertFalse(PolicyDataAutoCheckPolicy.shouldCheck(10 * dayMs, 0L, onWifi = false))
        assertTrue(PolicyDataAutoCheckPolicy.shouldCheck(10 * dayMs, 0L, onWifi = true))
        assertFalse(PolicyDataAutoCheckPolicy.shouldCheck(10 * dayMs, 6 * dayMs, onWifi = true))
        assertTrue(PolicyDataAutoCheckPolicy.shouldCheck(10 * dayMs, 3 * dayMs, onWifi = true))

        val sbPlan = ImportRecognizer.plan(
            "剪贴板",
            """{"outbounds":[{"type":"socks","tag":"S1","server":"s.net","server_port":1080}]}""",
        )
        assertTrue(sbPlan is PreviewPlan.Content)
        assertEquals("sing-box 配置", sbPlan.typeTitle)

        val socksPlan = ImportRecognizer.plan("剪贴板", "socks5://u:p@s.net:1080#MySocks")
        assertTrue(socksPlan is PreviewPlan.Content)
        assertEquals("节点链接", socksPlan.typeTitle)
    }
}
