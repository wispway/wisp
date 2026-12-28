package com.wisp.desktop

import com.sun.net.httpserver.HttpServer
import com.wisp.core.model.NodeTypes
import com.wisp.core.policy.CustomRuleSet
import com.wisp.core.policy.PolicyTargets
import com.wisp.desktop.cloud.DesktopCloudService
import com.wisp.desktop.data.DesktopPaths
import com.wisp.desktop.data.DesktopPolicyState
import com.wisp.desktop.data.DesktopPolicyStore
import com.wisp.desktop.runtime.DesktopRuleSetManager
import com.wisp.desktop.runtime.WindowsPrivilege
import com.wisp.desktop.runtime.WindowsTunServiceClient
import com.wisp.desktop.ui.screens.buildLanProxyShareUri
import com.wisp.desktop.ui.screens.buildSingleNodeShareLink
import com.wisp.desktop.ui.screens.classifyLogLevel
import com.wisp.desktop.ui.screens.isSupportedProfileDropFile
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress

class DesktopV290FeaturesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun singleNodeBuilderGeneratesValidEncodedLinks() {
        val vless = buildSingleNodeShareLink(
            protocol = NodeTypes.VLESS,
            name = "Tokyo",
            server = "jp.example.com",
            port = 443,
            credential = "11111111-2222-3333-4444-555555555555",
            sni = "cdn.example.com",
        )
        assertNotNull(vless)
        assertTrue(vless!!.startsWith("vless://"))

        val ss = buildSingleNodeShareLink(
            protocol = NodeTypes.SHADOWSOCKS,
            name = "HK SS",
            server = "hk.example.com",
            port = 8388,
            credential = "secret-pass",
            method = "aes-256-gcm",
        )
        assertNotNull(ss)
        assertTrue(ss!!.startsWith("ss://"))

        assertNull(buildSingleNodeShareLink(NodeTypes.VLESS, "Bad", "", 443, "uuid"))
        assertNull(buildSingleNodeShareLink(NodeTypes.VLESS, "Bad", "a.com", 70000, "uuid"))
    }

    @Test fun dragDropFileFilterAcceptsOnlySupportedSizedFiles() {
        val yaml = File(tmp.root, "sub.yaml").apply { writeText("proxies: []") }
        val exe = File(tmp.root, "evil.exe").apply { writeText("MZ") }
        val empty = File(tmp.root, "empty.json").apply { writeText("") }
        assertTrue(isSupportedProfileDropFile(yaml))
        assertFalse(isSupportedProfileDropFile(exe))
        assertFalse(isSupportedProfileDropFile(empty))
    }

    @Test fun diagnosticsHelpersClassifyLogsAndBuildLanShareUri() {
        assertEquals("ERROR", classifyLogLevel("ERROR[0001] dial failed"))
        assertEquals("WARN", classifyLogLevel("WARN inbound reset"))
        assertEquals("DEBUG", classifyLogLevel("DEBUG dns query"))
        assertEquals("INFO", classifyLogLevel("INFO started"))
        assertEquals("http://192.168.1.25:7890", buildLanProxyShareUri("192.168.1.25", 7890))
    }

    @Test fun tunPrivilegeAllowsUnprivilegedSessionWhenTunServiceIsReady() {
        assertFalse(WindowsPrivilege.canSetTun(enable = true, elevated = false, tunServiceReady = false))
        assertTrue(WindowsPrivilege.canSetTun(enable = true, elevated = false, tunServiceReady = true))
        assertTrue(WindowsPrivilege.canSetTun(enable = false, elevated = false, tunServiceReady = false))
    }

    @Test fun tunServiceClientAuthenticatesAndControlsCoreOverLoopback() = runBlocking {
        val expectedToken = "0123456789abcdef0123456789abcdef"
        var started = false
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/status") { ex ->
            if (ex.requestHeaders.getFirst("X-Wisp-Service-Token") != expectedToken) {
                ex.sendResponseHeaders(401, -1)
                return@createContext
            }
            val body = """{"running":$started,"pid":${if (started) 1234 else 0},"clashApiAddr":"127.0.0.1:19090","version":"2.9.0"}"""
            ex.sendResponseHeaders(200, body.toByteArray().size.toLong())
            ex.responseBody.use { it.write(body.toByteArray()) }
        }
        server.createContext("/start") { ex ->
            if (ex.requestHeaders.getFirst("X-Wisp-Service-Token") != expectedToken) {
                ex.sendResponseHeaders(401, -1)
                return@createContext
            }
            started = true
            val body = """{"running":true,"pid":1234,"clashApiAddr":"127.0.0.1:19090","version":"2.9.0"}"""
            ex.sendResponseHeaders(200, body.toByteArray().size.toLong())
            ex.responseBody.use { it.write(body.toByteArray()) }
        }
        server.createContext("/stop") { ex ->
            started = false
            val body = """{"ok":true}"""
            ex.sendResponseHeaders(200, body.toByteArray().size.toLong())
            ex.responseBody.use { it.write(body.toByteArray()) }
        }
        server.start()
        try {
            val tokenFile = File(tmp.root, "auth.token").apply { writeText(expectedToken) }
            val client = WindowsTunServiceClient(
                paths = DesktopPaths(tmp.root),
                baseUrl = "http://127.0.0.1:${server.address.port}",
                tokenFile = tokenFile,
            )
            assertTrue(client.isReady())
            val res = client.startCore("{}", emptyMap(), "127.0.0.1:19090")
            assertTrue(res.isSuccess)
            assertTrue(client.status()!!.running)
            assertTrue(client.stopCore())
            assertFalse(client.status()!!.running)
        } finally {
            server.stop(0)
        }
    }

    @Test fun ruleSetManagerCachesAndBuildsResourceSnapshotAndCloudSyncRoundTrips() = runBlocking {
        val paths = DesktopPaths(tmp.newFolder("rs-test"))
        val policyStore = DesktopPolicyStore(paths).apply { initialize() }
        val rs = CustomRuleSet(
            id = "rs_openai",
            name = "OpenAI",
            url = "https://raw.githubusercontent.com/example/rules/main/openai.txt",
            format = "text",
            behavior = "domain",
            target = PolicyTargets.PROXY,
        )
        policyStore.update {
            it.copy(
                customRuleSets = listOf(rs),
                dnsMappings = mapOf("corp.local" to "10.0.0.53"),
            )
        }
        val mockClient = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("openai.com\nchatgpt.com\n".toResponseBody("text/plain".toMediaType()))
                .build()
        }).build()

        val manager = DesktopRuleSetManager(
            paths = paths,
            policyStore = policyStore,
            systemProxyProvider = { null },
            baseClient = mockClient,
        )
        val refreshed = manager.refresh(rs.id).getOrThrow()
        assertTrue(refreshed.hasCache)
        assertEquals(2, refreshed.entryCount)

        val snap = manager.buildResourceSnapshot("session", policyStore.current().customRuleSets)
        assertTrue(snap.customRuleSetContents.containsKey("rs_openai"))

        // Verify cloud sync payload round-trip for customRuleSets & dnsMappings
        val payload = DesktopCloudService.buildLocalPayload(policyStore.current(), null, "win_1", 1000L)
        assertEquals(1, payload.customRuleSets.size)
        assertEquals(1, payload.dnsMappings.size)

        val targetStore = DesktopPolicyStore(DesktopPaths(tmp.newFolder("rs-target"))).apply { initialize() }
        assertTrue(DesktopCloudService.applyMergedPayload(payload, targetStore, DesktopPolicyState()))
        assertEquals(1, targetStore.current().customRuleSets.size)
        assertEquals("10.0.0.53", targetStore.current().dnsMappings["corp.local"])
    }
}
