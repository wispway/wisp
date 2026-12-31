package com.wisp.app

import com.wisp.app.data.NetworkSceneStore
import com.wisp.app.data.PolicyStore
import com.wisp.app.data.WispAccountSession
import com.wisp.app.data.WispAccountStore
import com.wisp.app.service.cloud.CloudResult
import com.wisp.app.service.cloud.WispCloudConfig
import com.wisp.app.service.cloud.WispCloudService
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispJson
import com.wisp.core.policy.CustomRuleSet
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.sync.SyncPayload
import com.wisp.core.sync.SyncRecord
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

class V230CloudAlignmentTest {

    @Test fun rollbackClearsSyncedDefinitionsButPreservesLocalOnlyRules() = runBlocking {
        val dir = Files.createTempDirectory("wisp-rollback").toFile()
        try {
            val policies = PolicyStore(dir)
            val scenes = NetworkSceneStore(dir)
            val local = CustomRuleSet("local", "LAN", "http://example.test/local.srs")
            val scoped = local.copy(id = "profile", profileId = "p_1")
            val global = local.copy(id = "cloud", url = "https://example.test/rules.srs")
            val initial = policies.current()
            assertTrue(policies.replaceState(initial, initial.copy(
                customRuleSets = listOf(local, scoped, global), dnsMappings = mapOf("corp.test" to "1.1.1.1"),
            )))
            val deletion = SyncPayload(customRuleSets = listOf(SyncRecord("cloud", 2, deleted = true)))
            assertTrue(WispCloudService.applyMergedPayload(deletion, policies, scenes))
            assertEquals(listOf(local, scoped), policies.current().customRuleSets)
            assertTrue(policies.current().dnsMappings.isNotEmpty())
            val state = policies.current()
            assertTrue(policies.replaceState(state, state.copy(customRuleSets = state.customRuleSets + global)))
            assertTrue(WispCloudService.applyMergedPayload(SyncPayload(), policies, scenes, rollback = true))
            assertEquals(listOf(local, scoped), policies.current().customRuleSets)
            assertTrue(policies.current().dnsMappings.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun concurrentAtomicWritersPublishWholeFilesAndCleanUpOnFailure() {
        val dir = Files.createTempDirectory("wisp-atomic").toFile()
        try {
            val file = dir.resolve("data")
            val values = List(8) { it.toString().repeat(65536) }
            val tasks = values.map { value -> java.util.concurrent.CompletableFuture.runAsync {
                com.wisp.app.data.writeTextAtomic(file, value)
            } }
            tasks.forEach { it.join() }
            assertTrue(file.readText() in values)
            val blocked = dir.resolve("blocked").apply { mkdir(); resolve("keep").writeText("keep") }
            assertTrue(runCatching { com.wisp.app.data.writeTextAtomic(blocked, "test") }.isFailure)
            assertFalse(dir.resolve("blocked.tmp").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun cloudApplyAndRollbackDoNotScheduleAnotherSyncButLocalEditsDo() = runBlocking {
        val dir = Files.createTempDirectory("wisp-policy-auto").toFile()
        try {
            var edits = 0
            val policies = PolicyStore(dir) { edits++ }
            val scenes = NetworkSceneStore(dir)
            val remote = SyncPayload(androidAppPolicies = listOf(SyncRecord("app", 1, value = Targets.DIRECT)))
            val before = policies.current()
            val failure = runCatching {
                WispCloudService.applyMergedPayload(remote, policies, scenes) { error("checkpoint") }
            }
            assertEquals("checkpoint", failure.exceptionOrNull()?.message)
            assertEquals(before, policies.current())
            assertFalse(WispCloudService.applyMergedPayload(remote, policies, scenes, commit = { false }))
            assertEquals(before, policies.current())
            assertTrue(WispCloudService.applyMergedPayload(remote, policies, scenes))
            assertEquals(0, edits)
            val state = policies.current()
            assertTrue(policies.replaceState(state, state.copy(global = state.global.copy(appPolicies = emptyMap()))))
            assertEquals(1, edits)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Serializable
    private data class WireEnvelope(
        val payload: SyncPayload = SyncPayload(),
        val expectedRevision: Long? = null,
    )

    @Test
    fun customServerUrl_persistsValidatesAndSurvivesSignOut() = runBlocking {
        val dir = Files.createTempDirectory("wisp-v230-url").toFile()
        try {
            val store = WispAccountStore(dir).apply { initialize() }
            assertNull(store.current().customServerUrl)

            // Reject insecure remote HTTP or malformed URLs
            assertFalse(store.setCustomServerUrl("http://sync.example.com"))
            assertFalse(store.setCustomServerUrl("https://user:pass@sync.example.com"))
            assertNull(store.current().customServerUrl)

            // Accept HTTPS & loopback HTTP
            assertTrue(store.setCustomServerUrl("https://sync.example.com/"))
            assertEquals("https://sync.example.com", store.current().customServerUrl)

            // Reload from disk preserves customServerUrl
            val reloaded = WispAccountStore(dir).apply { initialize() }
            assertEquals("https://sync.example.com", reloaded.current().customServerUrl)

            // Signing out preserves customServerUrl while removing both access & refresh tokens
            assertTrue(
                reloaded.saveSession(
                    WispAccountSession(accountId = "usr_1", username = "alice"),
                    authToken = "acc_1",
                    refreshToken = "ref_1",
                ),
            )
            assertEquals("acc_1", reloaded.readAuthToken())
            assertEquals("ref_1", reloaded.readRefreshToken())

            assertTrue(reloaded.signOut())
            assertNull(reloaded.readAuthToken())
            assertNull(reloaded.readRefreshToken())
            assertEquals("https://sync.example.com", reloaded.current().customServerUrl)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun authRefreshRotation_conflictRemerge_andSnapshotRollback() = runBlocking {
        val dir = Files.createTempDirectory("wisp-v230-sync").toFile()
        val seenInviteCodes = CopyOnWriteArrayList<String>()
        val putAttempts = AtomicInteger(0)
        val refreshCount = AtomicInteger(0)
        val receivedExpectedRevs = CopyOnWriteArrayList<Long?>()

        val initialRule = PersonalRule("win-r2", RuleTypes.DOMAIN_SUFFIX, "old.example", PolicyTargets.PROXY)
        val initialRemote = SyncPayload(revision = 2L, updatedAtMs = 1000L,
            globalRules = listOf(SyncRecord("win-r2", 1000L, "win-pc", value = initialRule)))
        val newerRemoteRule = PersonalRule("win-r2", RuleTypes.DOMAIN_SUFFIX, "claude.ai", PolicyTargets.PROXY)
        val conflictRemote = SyncPayload(
            revision = 3L,
            updatedAtMs = 2000L,
            globalRules = listOf(SyncRecord("win-r2", 2000L, "win-pc", false, newerRemoteRule)),
        )
        val rollbackRule = PersonalRule("old-r1", RuleTypes.DOMAIN_SUFFIX, "archive.org", Targets.DIRECT)
        val rollbackPayload = SyncPayload(
            revision = 5L,
            updatedAtMs = 4000L,
            globalRules = listOf(SyncRecord("old-r1", 4000L, "win-pc", false, rollbackRule)),
        )

        val server = LoopbackServer { method, path, headers, body ->
            when {
                method == "POST" && path == "/v1/auth/register" -> {
                    if (body.contains("WISP-ABCD-EFGH")) seenInviteCodes += "WISP-ABCD-EFGH"
                    201 to """
                        {
                          "accountId": "usr_alice",
                          "username": "alice",
                          "email": "alice@example.com",
                          "role": "user",
                          "token": "access_expired",
                          "refreshToken": "refresh_v1",
                          "createdAtMs": 1000
                        }
                    """.trimIndent()
                }
                method == "POST" && path == "/v1/auth/refresh" -> {
                    assertTrue(body.contains("refresh_v1"))
                    refreshCount.incrementAndGet()
                    200 to """
                        {
                          "accountId": "usr_alice",
                          "username": "alice",
                          "email": "alice@example.com",
                          "role": "user",
                          "token": "access_fresh",
                          "refreshToken": "refresh_v2"
                        }
                    """.trimIndent()
                }
                method == "POST" && path == "/v1/auth/change-password" -> {
                    if (headers["authorization"] != "Bearer access_fresh") return@LoopbackServer 401 to """{"message":"expired"}"""
                    200 to """{"ok":true}"""
                }
                method == "GET" && path == "/v1/sync/state" -> {
                    if (headers["authorization"] != "Bearer access_fresh") return@LoopbackServer 401 to """{"message":"expired"}"""
                    200 to """{"payload":${WispJson.compact.encodeToString(SyncPayload.serializer(), initialRemote)}}"""
                }
                method == "PUT" && path == "/v1/sync/state" -> {
                    if (headers["authorization"] != "Bearer access_fresh") return@LoopbackServer 401 to """{"message":"expired"}"""
                    val decoded = WispJson.json.decodeFromString(WireEnvelope.serializer(), body)
                    receivedExpectedRevs += decoded.expectedRevision
                    val attempt = putAttempts.incrementAndGet()
                    if (attempt == 1) {
                        409 to """{"message":"conflict","state":{"payload":${WispJson.compact.encodeToString(SyncPayload.serializer(), conflictRemote)}}}"""
                    } else {
                        200 to """{"revision":4,"updatedAtMs":3000}"""
                    }
                }
                method == "GET" && path.startsWith("/v1/sync/snapshots") -> {
                    if (headers["authorization"] != "Bearer access_fresh") return@LoopbackServer 401 to """{"message":"expired"}"""
                    200 to """{"snapshots":[{"id":1,"revision":1,"schemaVersion":2,"deviceId":"win-pc","createdAtMs":1000,"hasVault":false}]}"""
                }
                method == "POST" && path == "/v1/sync/snapshots/1/rollback" -> {
                    if (headers["authorization"] != "Bearer access_fresh") return@LoopbackServer 401 to """{"message":"expired"}"""
                    200 to """{"revision":5,"updatedAtMs":4000,"state":{"payload":${WispJson.compact.encodeToString(SyncPayload.serializer(), rollbackPayload)}}}"""
                }
                else -> 404 to """{"message":"not found"}"""
            }
        }
        try {
            val acc = WispAccountStore(dir).apply { initialize() }
            val pol = PolicyStore(dir).apply { initialize() }
            val scn = NetworkSceneStore(dir).apply { initialize() }
            assertTrue(acc.setCustomServerUrl(server.baseUrl))

            var reapplyCalls = 0
            val svc = WispCloudService(
                accountStore = acc,
                policyStore = pol,
                sceneStore = scn,
                config = WispCloudConfig(officialBaseUrl = null),
                onLocalPolicySynced = { reapplyCalls++ },
                clock = { 3000L },
                deviceNameProvider = { "Pixel 9" },
            )
            assertTrue(svc.isServiceConfigured)

            // 1. Register using email + password + inviteCode (blank username allowed)
            val reg = svc.register("", "Password123!", "alice@example.com", "wisp-abcd-efgh")
            assertTrue("Expected register success, got $reg", reg is CloudResult.Success)
            assertEquals(listOf("WISP-ABCD-EFGH"), seenInviteCodes.toList())
            assertEquals("access_expired", acc.readAuthToken())
            assertEquals("refresh_v1", acc.readRefreshToken())

            // 2. Sync triggers 401 -> transparent refresh rotation -> PUT gets 409 -> re-merge & retry succeeds!
            val localRule = PersonalRule("and-r1", RuleTypes.DOMAIN_SUFFIX, "github.com", PolicyTargets.PROXY)
            pol.replaceState(pol.current(), pol.current().copy(global = pol.current().global.copy(personalRules = listOf(localRule))))

            val syncRes = svc.syncNow()
            assertTrue("Expected sync success after refresh + 409 re-merge, got $syncRes", syncRes is CloudResult.Success)
            assertEquals(1, refreshCount.get())
            assertEquals("access_fresh", acc.readAuthToken())
            assertEquals("refresh_v2", acc.readRefreshToken())
            assertEquals(listOf(2L, 3L), receivedExpectedRevs.toList())
            assertEquals(4L, (syncRes as CloudResult.Success).data.revision)
            assertEquals(setOf("and-r1", "win-r2"), pol.current().global.personalRules.map { it.id }.toSet())

            assertEquals(newerRemoteRule, pol.current().global.personalRules.single { it.id == "win-r2" })
            assertEquals(1, reapplyCalls)

            // 3. Change password succeeds using rotated fresh token
            assertTrue(svc.changePassword("Password123!", "NewStrongPass456!") is CloudResult.Success)

            // 4. List snapshots and rollback restores historical rule locally
            val snaps = svc.listSyncSnapshots()
            assertTrue(snaps is CloudResult.Success && snaps.data.size == 1 && snaps.data.first().revision == 1L)
            val rb = svc.rollbackSyncSnapshot(1L)
            assertTrue("Expected rollback success, got $rb", rb is CloudResult.Success)
            assertEquals(5L, (rb as CloudResult.Success).data.revision)
            assertEquals(listOf("old-r1"), pol.current().global.personalRules.map { it.id })
            assertTrue(reapplyCalls >= 2)
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun rejectedPushOrFailedMetadataWriteDoesNotApplyRemoteChanges() = runBlocking {
        val dir = Files.createTempDirectory("wisp-rejected-sync").toFile()
        val remote = SyncPayload(revision = 1, androidAppPolicies = listOf(SyncRecord("app", 1, value = Targets.DIRECT)))
        val accept = AtomicBoolean(false)
        val server = LoopbackServer { method, _, _, _ ->
            if (method == "GET") 200 to """{"payload":${WispJson.compact.encodeToString(SyncPayload.serializer(), remote)}}"""
            else if (accept.get()) 200 to """{"revision":2}""" else 503 to "{}"
        }
        try {
            val acc = WispAccountStore(dir).apply { initialize() }
            val policies = PolicyStore(dir).apply { initialize() }
            val original = policies.current()
            assertTrue(acc.setCustomServerUrl(server.baseUrl))
            assertTrue(acc.saveSession(WispAccountSession(accountId = "a"), "access"))
            val service = WispCloudService(acc, policies, NetworkSceneStore(dir))
            assertTrue(service.syncNow() is CloudResult.Error)
            assertEquals(original, policies.current())
            assertNull(acc.current().lastSyncPayload)
            accept.set(true)
            assertTrue(dir.resolve("account/account.json.tmp").mkdir())
            assertTrue(service.syncNow() is CloudResult.Error)
            assertEquals(original, policies.current())
            assertNull(acc.current().lastSyncPayload)
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun oldRequestsCannotRetryOrCommitAfterSessionReplacement() = runBlocking {
        val dir = Files.createTempDirectory("wisp-session-switch").toFile()
        val acc = WispAccountStore(dir).apply { initialize() }
        val policies = PolicyStore(dir).apply { initialize() }
        val original = policies.current()
        val remote = SyncPayload(revision = 7, androidAppPolicies = listOf(SyncRecord("app", 1, value = Targets.DIRECT)))
        val requests = AtomicInteger()
        val server = LoopbackServer { _, path, _, _ ->
            requests.incrementAndGet()
            if (path.endsWith("/devices")) {
                runBlocking { acc.saveSession(WispAccountSession(accountId = "b"), "second") }
                401 to "{}"
            } else {
                runBlocking { acc.saveSession(WispAccountSession(accountId = "b"), "third") }
                200 to """{"revision":7,"state":{"payload":${WispJson.compact.encodeToString(SyncPayload.serializer(), remote)}}}"""
            }
        }
        try {
            assertTrue(acc.setCustomServerUrl(server.baseUrl))
            assertTrue(acc.saveSession(WispAccountSession(accountId = "a"), "first"))
            val service = WispCloudService(acc, policies, NetworkSceneStore(dir))
            assertTrue(service.refreshDevices() is CloudResult.Error)
            assertEquals(1, requests.get())
            assertTrue(service.rollbackSyncSnapshot(1) is CloudResult.Error)
            assertEquals(original, policies.current())
            assertNull(acc.current().lastSyncPayload)
            assertFalse(acc.setCustomServerUrl("https://other.example"))
            assertEquals(server.baseUrl, acc.current().customServerUrl)
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun conflictingVaultUpdatesAreNotAutomaticallyOverwritten() = runBlocking {
        val dir = Files.createTempDirectory("wisp-vault-conflict").toFile()
        val writes = AtomicInteger()
        val server = LoopbackServer { method, _, _, _ ->
            if (method == "GET") 200 to """{"payload":{"revision":1}}""" else {
                writes.incrementAndGet()
                409 to """{"state":{"payload":{"revision":2},"vault":{"saltB64":"AA==","ivB64":"AA==","ciphertextB64":"AA=="}}}"""
            }
        }
        try {
            val acc = WispAccountStore(dir).apply { initialize() }
            assertTrue(acc.setCustomServerUrl(server.baseUrl))
            assertTrue(acc.saveSession(WispAccountSession(accountId = "a", vaultEnabled = true), "access"))
            val service = WispCloudService(acc, PolicyStore(dir), NetworkSceneStore(dir), vaultExportProvider = { "{}" })
            assertTrue(service.syncNow("test-passphrase") is CloudResult.Error)
            assertEquals(1, writes.get())
            assertNull(acc.current().lastSyncPayload)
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

        private val worker = thread(isDaemon = true, name = "v230-http-test") {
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
                            val requestParts = lines.first().split(" ")
                            val method = requestParts.getOrNull(0) ?: "GET"
                            val path = requestParts.getOrNull(1) ?: "/"
                            val headers = LinkedHashMap<String, String>()
                            for (i in 1 until lines.size) {
                                val sep = lines[i].indexOf(':')
                                if (sep > 0) headers[lines[i].substring(0, sep).trim().lowercase()] = lines[i].substring(sep + 1).trim()
                            }
                            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                            val bodyBuf = ByteArray(contentLength)
                            var off = 0
                            while (off < contentLength) {
                                val r = input.read(bodyBuf, off, contentLength - off)
                                if (r < 0) break
                                off += r
                            }
                            val (code, respBody) = handler(method, path, headers, String(bodyBuf, 0, off, Charsets.UTF_8))
                            val respBytes = respBody.toByteArray(Charsets.UTF_8)
                            val out = s.getOutputStream()
                            val statusText = if (code in 200..299) "OK" else "Error"
                            out.write(
                                ("HTTP/1.1 $code $statusText\r\n" +
                                    "Content-Type: application/json; charset=utf-8\r\n" +
                                    "Content-Length: ${respBytes.size}\r\n" +
                                    "Connection: close\r\n\r\n").toByteArray(Charsets.UTF_8),
                            )
                            out.write(respBytes)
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
