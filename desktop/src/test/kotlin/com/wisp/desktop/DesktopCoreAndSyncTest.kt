package com.wisp.desktop

import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispJson
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.sync.SyncPayload
import com.wisp.core.sync.SyncRecord
import com.wisp.core.sync.SyncSceneRecord
import com.wisp.desktop.cloud.DesktopCloudResult
import com.wisp.desktop.cloud.DesktopCloudService
import com.wisp.desktop.data.DesktopAccountSession
import com.wisp.desktop.data.DesktopAccountStore
import com.wisp.desktop.data.DesktopPaths
import com.wisp.desktop.data.DesktopPolicyStore
import com.wisp.desktop.data.DesktopProfileStore
import com.wisp.desktop.ui.theme.DesktopFormat
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class DesktopCoreAndSyncTest {

    @Serializable
    private data class WirePush(
        val payload: SyncPayload = SyncPayload(),
        val expectedRevision: Long? = null,
    )

    @Test
    fun formatHelpers_cleanDuplicateRegionPrefixAndFormatRates() {
        assertEquals("东京 01 · Reality", DesktopFormat.cleanNodeName("JP 东京 01 · Reality", "JP"))
        assertEquals("东京 01", DesktopFormat.cleanNodeName("🇯🇵 JP - 东京 01", "JP"))
        assertEquals("2.00 GB", DesktopFormat.bytes(2L * 1024L * 1024L * 1024L))
        assertEquals("01:01:05", DesktopFormat.duration(3_665_000L))
    }

    @Test
    fun singBoxCheck_validatesCompiledDesktopConfigWhenBinaryPresent() {
        val bin = listOf(java.io.File("bin/sing-box.exe"), java.io.File("desktop/bin/sing-box.exe")).firstOrNull { it.isFile }
            ?: return
        val dir = Files.createTempDirectory("wisp-singbox-check").toFile()
        try {
            val workRoot = java.io.File(dir, "work").apply { mkdirs() }
            val cfg = com.wisp.core.model.WispConfig(
                nodes = listOf(
                    com.wisp.core.model.Node(
                        id = "n1",
                        name = "JP Tokyo 01",
                        type = com.wisp.core.model.NodeTypes.SOCKS,
                        server = "198.51.100.10",
                        port = 1080,
                    ),
                ),
                defaultProxy = "n1",
            )
            val compiled = com.wisp.core.compile.Compiler.compile(
                config = cfg,
                mode = com.wisp.core.compile.ProxyMode.RULE,
                settings = com.wisp.core.compile.EffectiveSettings(
                    enableTun = false,
                    enableMixedInbound = true,
                    mixedPort = 7890,
                    clashApiAddress = "127.0.0.1:19091",
                    clashApiSecret = "check-secret",
                    useProcessNameForApps = true,
                ),
                resources = com.wisp.core.compile.ResourceSnapshot(workDirRel = "session"),
                globalPolicy = com.wisp.core.policy.ProfilePolicy(appPolicies = mapOf("steam.exe" to Targets.DIRECT)),
            )
            for ((rel, bytes) in compiled.ruleSetFiles) {
                java.io.File(workRoot, rel).apply { parentFile?.mkdirs(); writeBytes(bytes) }
            }
            val cfgFile = java.io.File(workRoot, "session/config.json").apply {
                parentFile?.mkdirs()
                writeText(compiled.configJson, Charsets.UTF_8)
            }
            val proc = ProcessBuilder(bin.absolutePath, "check", "-c", cfgFile.absolutePath, "-D", workRoot.absolutePath)
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().readText()
            assertEquals("sing-box check failed: $out", 0, proc.waitFor())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun profileStore_importsShareLinksAndPersistsSelections() = runBlocking {
        val dir = Files.createTempDirectory("wisp-desk-prof").toFile()
        try {
            val paths = DesktopPaths(dir)
            val store = DesktopProfileStore(paths).apply { initialize() }
            val links = """
                socks://dXNlcjpwYXNz@198.51.100.10:1080#JP%20Tokyo%2001
                socks://dXNlcjpwYXNz@198.51.100.11:1080#SG%20Singapore%2002
            """.trimIndent()
            val imported = store.importFromText(links, "测试节点")
            assertTrue("Expected import success, got $imported", imported.isSuccess)
            val loaded = imported.getOrThrow()
            assertEquals(2, loaded.meta.nodeCount)
            assertTrue(store.updateSelection(loaded.meta.id, "g_default", loaded.config.nodes.last().id))

            val reloaded = DesktopProfileStore(paths).apply { initialize() }
            assertEquals(loaded.meta.id, reloaded.current().activeProfileId)
            assertEquals(
                loaded.config.nodes.last().id,
                reloaded.current().activeProfile?.meta?.selections?.get("g_default"),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun accountStore_enforcesUrlSafetyAndSessionEpochIsolation() = runBlocking {
        val dir = Files.createTempDirectory("wisp-desk-acc").toFile()
        try {
            val store = DesktopAccountStore(DesktopPaths(dir)).apply { initialize() }
            assertFalse(store.setCustomServerUrl("http://remote.example.com"))
            assertTrue(store.setCustomServerUrl("https://sync.wisp.example/"))
            assertEquals("https://sync.wisp.example", store.current().customServerUrl)

            val snapBefore = store.current()
            assertTrue(store.saveSession(DesktopAccountSession("usr_1", "alice"), "tok_1", "ref_1", snapBefore))
            val snapSignedIn = store.current()
            assertEquals("tok_1", store.readAuthToken(snapSignedIn))
            assertEquals("ref_1", store.readRefreshToken(snapSignedIn))
            // Cannot change server URL while signed in
            assertFalse(store.setCustomServerUrl("https://other.example"))
            // Stale epoch cannot read tokens
            assertNull(store.readAuthToken(snapBefore))

            assertTrue(store.signOut(snapSignedIn))
            assertNull(store.readAuthToken(snapSignedIn))
            assertEquals("https://sync.wisp.example", store.current().customServerUrl)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun cloudSync_windowsPoliciesPreserveAndroidDataAndResolve409WithRefresh() = runBlocking {
        val dir = Files.createTempDirectory("wisp-desk-sync").toFile()
        val refreshCount = AtomicInteger(0)
        val putAttempts = AtomicInteger(0)
        val pushedEnvelopes = CopyOnWriteArrayList<WirePush>()

        val androidScene = SyncSceneRecord("sc1", "Home", trigger = "WIFI_SSID", ssid = "HomeWiFi")
        val initialRemote = SyncPayload(
            revision = 3L,
            updatedAtMs = 1000L,
            androidAppPolicies = listOf(SyncRecord("com.tencent.mm", 1000L, "and_1", false, Targets.DIRECT)),
            scenes = listOf(SyncRecord("sc1", 1000L, "and_1", false, androidScene)),
        )
        val conflictRule = PersonalRule("and-rule", RuleTypes.DOMAIN_SUFFIX, "claude.ai", PolicyTargets.PROXY)
        val conflictRemote = initialRemote.copy(
            revision = 4L,
            updatedAtMs = 2000L,
            globalRules = listOf(SyncRecord("and-rule", 2000L, "and_1", false, conflictRule)),
        )

        val server = LoopbackServer { method, path, headers, body ->
            when {
                method == "POST" && path == "/v1/auth/register" -> 201 to """
                    {"accountId":"usr_win","username":"alice","email":"alice@example.com","token":"expired_tok","refreshToken":"ref_1"}
                """.trimIndent()
                method == "POST" && path == "/v1/auth/refresh" -> {
                    refreshCount.incrementAndGet()
                    200 to """{"accountId":"usr_win","username":"alice","token":"fresh_tok","refreshToken":"ref_2"}"""
                }
                method == "GET" && path == "/v1/sync/state" -> {
                    if (headers["authorization"] != "Bearer fresh_tok") return@LoopbackServer 401 to """{"message":"expired"}"""
                    200 to """{"payload":${WispJson.compact.encodeToString(SyncPayload.serializer(), initialRemote)}}"""
                }
                method == "PUT" && path == "/v1/sync/state" -> {
                    if (headers["authorization"] != "Bearer fresh_tok") return@LoopbackServer 401 to """{"message":"expired"}"""
                    val env = WispJson.json.decodeFromString(WirePush.serializer(), body)
                    pushedEnvelopes += env
                    if (putAttempts.incrementAndGet() == 1) {
                        409 to """{"message":"conflict","state":{"payload":${WispJson.compact.encodeToString(SyncPayload.serializer(), conflictRemote)}}}"""
                    } else {
                        200 to """{"revision":5,"updatedAtMs":3000}"""
                    }
                }
                else -> 404 to "{}"
            }
        }
        try {
            val paths = DesktopPaths(dir)
            val acc = DesktopAccountStore(paths).apply { initialize() }
            val pol = DesktopPolicyStore(paths).apply { initialize() }
            assertTrue(acc.setCustomServerUrl(server.baseUrl))
            assertTrue(pol.update { it.copy(global = it.global.copy(appPolicies = mapOf("steam.exe" to Targets.DIRECT))) })

            val svc = DesktopCloudService(acc, pol, clock = { 3000L }, deviceNameProvider = { "Win11-Box" })
            val reg = svc.register("alice@example.com", "Password123!", "WISP-TEST-CODE")
            assertTrue(reg is DesktopCloudResult.Success)

            val sync = svc.syncNow()
            assertTrue("Expected sync success, got $sync", sync is DesktopCloudResult.Success)
            assertEquals(1, refreshCount.get())
            assertEquals(2, pushedEnvelopes.size)
            assertEquals(listOf<Long?>(3L, 4L), pushedEnvelopes.map { it.expectedRevision })

            // Verify merged Windows local state received remote rule AND kept Windows app policy
            assertEquals(listOf("and-rule"), pol.current().global.personalRules.map { it.id })
            assertEquals(mapOf("steam.exe" to Targets.DIRECT), pol.current().global.appPolicies)

            // Verify pushed payload preserved Android app policies & scenes untouched!
            val lastPush = pushedEnvelopes.last().payload
            assertEquals(listOf("com.tencent.mm"), lastPush.androidAppPolicies.map { it.id })
            assertEquals(listOf("sc1"), lastPush.scenes.map { it.id })
            assertEquals(listOf("steam.exe"), lastPush.windowsAppPolicies.map { it.id })
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    private class LoopbackServer(
        private val handler: (method: String, path: String, headers: Map<String, String>, body: String) -> Pair<Int, String>,
    ) : AutoCloseable {
        private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        val baseUrl: String = "http://127.0.0.1:${socket.localPort}"

        private val worker = thread(isDaemon = true) {
            while (running.get()) {
                val client = try {
                    socket.accept()
                } catch (_: SocketException) {
                    break
                } catch (_: Exception) {
                    break
                }
                thread(isDaemon = true) {
                    client.use { s ->
                        runCatching {
                            val input = BufferedInputStream(s.getInputStream())
                            val headerBytes = ByteArrayOutputStream()
                            var match = 0
                            while (true) {
                                val b = input.read()
                                if (b < 0) return@runCatching
                                headerBytes.write(b)
                                match = when {
                                    b == '\r'.code && (match == 0 || match == 2) -> match + 1
                                    b == '\n'.code && (match == 1 || match == 3) -> match + 1
                                    else -> 0
                                }
                                if (match == 4) break
                            }
                            val lines = headerBytes.toString(Charsets.UTF_8.name()).split("\r\n")
                            val first = lines.first().split(" ")
                            val headers = LinkedHashMap<String, String>()
                            for (i in 1 until lines.size) {
                                val sep = lines[i].indexOf(':')
                                if (sep > 0) headers[lines[i].substring(0, sep).trim().lowercase()] = lines[i].substring(sep + 1).trim()
                            }
                            val len = headers["content-length"]?.toIntOrNull() ?: 0
                            val buf = ByteArray(len)
                            var off = 0
                            while (off < len) {
                                val r = input.read(buf, off, len - off)
                                if (r < 0) break
                                off += r
                            }
                            val (code, respBody) = handler(first[0], first[1], headers, String(buf, 0, off, Charsets.UTF_8))
                            val bytes = respBody.toByteArray(Charsets.UTF_8)
                            val out = s.getOutputStream()
                            out.write(
                                ("HTTP/1.1 $code OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n")
                                    .toByteArray(Charsets.UTF_8),
                            )
                            out.write(bytes)
                            out.flush()
                        }
                    }
                }
            }
        }

        override fun close() {
            running.set(false)
            runCatching { socket.close() }
        }
    }
}
