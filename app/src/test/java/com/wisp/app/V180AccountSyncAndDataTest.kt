package com.wisp.app

import com.wisp.app.data.NetworkScene
import com.wisp.app.data.NetworkSceneStore
import com.wisp.app.data.PolicyDataManifest
import com.wisp.app.data.PolicyDataManifestFile
import com.wisp.app.data.PolicyDataUpdateResult
import com.wisp.app.data.PolicyDataUpdater
import com.wisp.app.data.PolicyStore
import com.wisp.app.data.SceneTrigger
import com.wisp.app.data.SyncUiStatus
import com.wisp.app.data.WispAccountSession
import com.wisp.app.data.WispAccountStore
import com.wisp.app.data.WispDeviceSession
import com.wisp.app.feature.account.writeAvatarAtomic
import com.wisp.app.service.cloud.CloudResult
import com.wisp.app.service.cloud.WispCloudConfig
import com.wisp.app.service.cloud.WispCloudService
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispJson
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.BundledPolicyData
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.sync.CloudVaultCrypto
import com.wisp.core.sync.EncryptedVaultBlob
import com.wisp.core.sync.SyncPayload
import com.wisp.core.sync.SyncRecord
import com.wisp.core.sync.SyncSceneRecord
import com.wisp.core.util.Hashing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class V180AccountSyncAndDataTest {

    @After
    fun resetPolicyData() {
        BundledPolicyData.clearOverride()
    }

    @Test fun avatarReplacementCleansTemporaryFilesOnSuccessAndFailure() {
        val dir = Files.createTempDirectory("wisp-avatar").toFile()
        try {
            val file = dir.resolve("photo.img")
            writeAvatarAtomic(file, byteArrayOf(1))
            writeAvatarAtomic(file, byteArrayOf(2, 3))
            assertTrue(file.readBytes().contentEquals(byteArrayOf(2, 3)))
            assertTrue(file.delete() && file.mkdir())
            file.resolve("keep").writeText("old")
            assertTrue(runCatching { writeAvatarAtomic(file, byteArrayOf(4)) }.isFailure)
            assertEquals("old", file.resolve("keep").readText())
            assertEquals(listOf(file), dir.listFiles()?.toList())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun initialPasswordSurvivesStaleProfileAndReportsMetadataFailure() = runBlocking {
        val dir = Files.createTempDirectory("wisp-password").toFile()
        val server = LoopbackHttpServer { _, path, _, _ ->
            if (path == "/v1/auth/change-password") 200 to """{"hasPassword":true}""" else 404 to "{}"
        }
        try {
            val store = WispAccountStore(dir).apply { initialize() }
            assertTrue(store.setCustomServerUrl(server.baseUrl))
            val session = WispAccountSession(accountId = "oauth", hasPassword = false, oauthProviders = listOf("google"))
            assertTrue(store.saveSession(session, "test"))
            val service = WispCloudService(store, PolicyStore(dir), NetworkSceneStore(dir))
            val before = store.current()
            assertTrue(service.changePassword("", "new-password") is CloudResult.Success)
            assertTrue(store.updateProfile(null, null, null, expected = before, hasPassword = false))
            assertEquals(session.copy(hasPassword = true), WispAccountStore(dir).apply { initialize() }.current().session)
            assertTrue(store.saveSession(session.copy(accountId = "other"), "next"))
            assertFalse(store.markPasswordSet(before))
            val meta = File(dir, "account/account.json")
            assertTrue(meta.delete() && meta.mkdir())
            assertTrue(service.changePassword("", "new-password") is CloudResult.Error)
            assertTrue(store.current().session!!.hasPassword)
            assertTrue(meta.delete())
            assertTrue(store.updateProfile(null, null, null, hasPassword = true))
            assertTrue(WispAccountStore(dir).apply { initialize() }.current().session!!.hasPassword)
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test fun profileRefreshValidatesIdentityAndDistinguishesMissingAndEmptyPhotos() = runBlocking {
        val dir = Files.createTempDirectory("wisp-profile").toFile()
        val photo = "https://avatars.githubusercontent.com/u/42"
        val responses = ArrayDeque(listOf(
            """{"accountId":"b","username":"wrong"}""",
            """{"accountId":"a","username":"alice","avatarUrl":"$photo","role":"admin"}""",
            """{"accountId":"a"}""",
            """{"accountId":"a","avatarUrl":"","role":"user"}""",
        ))
        val server = LoopbackHttpServer { _, path, _, _ ->
            if (path == "/v1/account/me") 200 to responses.removeFirst() else 404 to "{}"
        }
        try {
            val acc = WispAccountStore(dir).apply { initialize() }
            assertTrue(acc.setCustomServerUrl(server.baseUrl))
            val session = WispAccountSession(accountId = "a", vaultEnabled = true)
            assertTrue(acc.saveSession(session, "test"))
            val initial = acc.current()
            val service = WispCloudService(acc, PolicyStore(dir), NetworkSceneStore(dir))
            assertTrue(service.refreshProfile() is CloudResult.Error)
            assertEquals(session, acc.current().session)
            repeat(2) {
                assertTrue(service.refreshProfile() is CloudResult.Success)
                assertEquals(session.copy(username = "alice", avatarUrl = photo, role = "admin"), acc.current().session)
            }
            assertTrue(service.refreshProfile() is CloudResult.Success)
            assertEquals(session.copy(username = "alice"), WispAccountStore(dir).apply { initialize() }.current().session)
            assertTrue(acc.saveSession(session, "next"))
            assertFalse(acc.updateProfile("stale", null, photo, initial))
            assertEquals(session, acc.current().session)
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun accountStore_persistsDeviceId_andSignOutPreservesLocalPolicies() = runBlocking {
        val dir = Files.createTempDirectory("wisp-v180-acc").toFile()
        try {
            val policyStore = PolicyStore(dir).apply { initialize() }
            val sceneStore = NetworkSceneStore(dir).apply { initialize() }
            val rule = PersonalRule(id = "r1", type = RuleTypes.DOMAIN_SUFFIX, value = "example.com", target = Targets.DIRECT)
            assertTrue(policyStore.replaceState(policyStore.current(), policyStore.current().copy(global = policyStore.current().global.copy(personalRules = listOf(rule)))))
            assertTrue(sceneStore.upsert(NetworkScene(id = "sc1", name = "家里", trigger = SceneTrigger.WIFI_SSID, ssid = "HomeWiFi", scheme = "smart"), enableOnSave = true))

            val store1 = WispAccountStore(dir)
            store1.initialize()
            val devId = store1.current().deviceId
            assertTrue(devId.startsWith("and_"))
            assertFalse(store1.current().isSignedIn)

            assertNull(WispAccountStore.normalizeBaseUrl("http://remote.example.com"))
            assertNull(WispAccountStore.normalizeBaseUrl("http://localhost.example.test"))
            assertNull(WispAccountStore.normalizeBaseUrl("https://example.test?key=123"))
            assertNull(WispAccountStore.normalizeBaseUrl("https://user:pass@remote.example.com"))
            assertEquals("https://cloud.wisp.app", WispAccountStore.normalizeBaseUrl("https://cloud.wisp.app/"))
            assertEquals("http://127.0.0.1:8080", WispAccountStore.normalizeBaseUrl("http://127.0.0.1:8080/"))

            // Reload from disk preserves stable deviceId
            val store2 = WispAccountStore(dir)
            store2.initialize()
            assertEquals(devId, store2.current().deviceId)

            // Sign out clears only session + token, never local rules/scenes
            assertTrue(store2.saveSession(WispAccountSession(accountId = "acc-1", username = "alice"), "secret-tok"))
            assertEquals("secret-tok", store2.readAuthToken())
            assertTrue(store2.signOut())
            assertNull(store2.readAuthToken())
            assertFalse(store2.current().isSignedIn)
            assertEquals(1, policyStore.current().global.personalRules.size)
            assertEquals(1, sceneStore.current().scenes.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun syncHistoryBelongsOnlyToTheSignedInAccount() = runBlocking {
        val dir = Files.createTempDirectory("wisp-account-switch").toFile()
        try {
            val store = WispAccountStore(dir).apply { initialize() }
            val first = WispAccountSession(accountId = "a")
            assertTrue(store.saveSession(first, "a"))
            assertTrue(store.recordSyncComplete(1, 2, SyncPayload(revision = 1)))
            val blocked = dir.resolve("account/account.json.tmp")
            assertTrue(blocked.mkdir())
            assertFalse(store.saveSession(first.copy(accountId = "b"), "b"))
            assertEquals("a", store.readAuthToken())
            assertTrue(blocked.delete())
            assertTrue(store.saveSession(first.copy(accountId = "b"), "b"))
            assertNull(store.current().lastSyncPayload)
            assertTrue(store.recordSyncComplete(2, 3, SyncPayload(revision = 2)))
            assertTrue(store.signOut())
            assertNull(WispAccountStore(dir).apply { initialize() }.current().lastSyncPayload)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun remoteSceneCannotGrantLanOrOverrideLocalBindingsAndStaleWritesRollBack() = runBlocking {
        val dir = Files.createTempDirectory("wisp-cloud-scene").toFile()
        try {
            val policies = PolicyStore(dir).apply { initialize() }
            val scenes = NetworkSceneStore(dir).apply { initialize() }
            val initial = scenes.current()
            val scene = SyncSceneRecord("home", "home", trigger = "ANY_WIFI", allowLan = true,
                appOverrides = mapOf("pkg" to "NODE:remote", "other" to Targets.DIRECT))
            val payload = SyncPayload(scenes = listOf(SyncRecord("home", 4, value = scene)),
                adSettings = SyncRecord("ad_settings", 4, value = AdSettings(enabled = true)))
            assertTrue(scenes.upsert(NetworkScene(id = "home", name = "home", appOverrides = mapOf("pkg" to "NODE:local"))))
            assertFalse(WispCloudService.applyMergedPayload(payload, policies, scenes, curSceneState = initial))
            assertFalse(policies.current().adSettings.enabled)
            assertTrue(WispCloudService.applyMergedPayload(payload, policies, scenes))
            val saved = scenes.current().scenes.single()
            assertNull(saved.allowLan)
            assertFalse(scenes.current().enabled)
            assertEquals(mapOf("pkg" to "NODE:local", "other" to Targets.DIRECT), saved.appOverrides)
            val deleted = payload.copy(adSettings = SyncRecord("ad_settings", 5, deleted = true))
            assertTrue(WispCloudService.applyMergedPayload(deleted, policies, scenes))
            val next = WispCloudService.buildLocalPayload(policies.current(), scenes.current(), deleted, "phone", 6)
            assertEquals(deleted.adSettings, next.adSettings)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun invalidOrFuturePullNeverOverwritesCloudState() = runBlocking {
        val dir = Files.createTempDirectory("wisp-cloud-contract").toFile()
        val responses = ArrayDeque(listOf(
            "{", "{}", """{"payload":{"schemaVersion":3}}""", """{"payload":{"schemaVersion":0}}""",
            """{"payload":{"androidAppPolicies":[{"id":"app","updatedAtMs":5}]}}""",
            """{"payload":{"scenes":[{"id":"x","updatedAtMs":5,"value":{"id":"y","name":"home","trigger":"ANY_WIFI"}}]}}""",
        ))
        val writes = CopyOnWriteArrayList<String>()
        val server = LoopbackHttpServer { method, _, _, body ->
            if (method == "GET") 200 to responses.removeFirst() else {
                writes += body
                200 to "{}"
            }
        }
        try {
            val acc = WispAccountStore(dir).apply { initialize() }
            assertTrue(acc.saveSession(WispAccountSession(accountId = "a"), "test"))
            val svc = WispCloudService(acc, PolicyStore(dir), NetworkSceneStore(dir), WispCloudConfig(officialBaseUrl = server.baseUrl))
            repeat(responses.size) { assertTrue(svc.syncNow() is CloudResult.Error) }
            assertTrue(writes.isEmpty())
            assertNull(acc.current().lastSyncPayload)
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test fun publicAnnouncementsRespectServerSwitchAndActiveFlag() = runBlocking {
        val dir = Files.createTempDirectory("wisp-news").toFile()
        val calls = CopyOnWriteArrayList<String>()
        val server = LoopbackHttpServer { _, path, headers, _ ->
            calls += "$path:${headers["authorization"]}"
            200 to """{"announcements":[{"id":"ok","title":"News"},{"id":"old","title":"Old","active":false}]}"""
        }
        try {
            val account = WispAccountStore(dir).apply { initialize() }
            val service = WispCloudService(account, PolicyStore(dir), NetworkSceneStore(dir))
            assertEquals("https://wisp.papicure.de", service.effectiveBaseUrl())
            assertTrue(account.setCustomServerUrl(server.baseUrl))
            assertEquals("ok", service.fetchAnnouncements().single().id)
            assertTrue(account.setCustomServerUrl(null))
            assertTrue(service.fetchAnnouncements(server.baseUrl).isEmpty())
            assertEquals(listOf("/v1/announcements:null"), calls.toList())
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun cloudService_unconfiguredReturnsUnavailableCalmly() = runBlocking {
        val dir = Files.createTempDirectory("wisp-v180-unconf").toFile()
        try {
            val acc = WispAccountStore(dir).apply { initialize() }
            val pol = PolicyStore(dir).apply { initialize() }
            val scn = NetworkSceneStore(dir).apply { initialize() }
            val svc = WispCloudService(acc, pol, scn, WispCloudConfig(officialBaseUrl = null))
            assertFalse(svc.isServiceConfigured)

            val res = svc.login("alice", "password123")
            assertTrue(res is CloudResult.Unavailable)
            assertTrue((res as CloudResult.Unavailable).message.contains("筹备中"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Serializable
    private data class TestSyncEnvelope(
        val payload: SyncPayload = SyncPayload(),
        val vault: EncryptedVaultBlob? = null,
    )

    @Test fun unsupportedRemoteVaultIsNeverReplacedAndImportCancellationPropagates() = runBlocking {
        val dir = Files.createTempDirectory("wisp-vault-schema").toFile()
        val writes = CopyOnWriteArrayList<String>()
        val pass = "passphrase"
        val vault = java.util.concurrent.atomic.AtomicReference<EncryptedVaultBlob>()
        val server = LoopbackHttpServer { method, _, _, body ->
            if (method == "PUT") {
                writes += body
                200 to """{"revision":2}"""
            } else {
                200 to WispJson.compact.encodeToString(TestSyncEnvelope.serializer(), TestSyncEnvelope(vault = vault.get()))
            }
        }
        try {
            val acc = WispAccountStore(dir).apply { initialize() }
            val stale = acc.current()
            assertTrue(acc.saveSession(WispAccountSession(accountId = "a", vaultEnabled = true), "test"))
            val local = """{"profiles":[]}"""
            val svc = WispCloudService(acc, PolicyStore(dir), NetworkSceneStore(dir), WispCloudConfig(officialBaseUrl = server.baseUrl),
                vaultExportProvider = { local },
                vaultImportHandler = {
                    assertEquals(SyncUiStatus.SYNCING, acc.current().syncStatus)
                    throw CancellationException()
                })
            for (plain in listOf("[]", "{}", """{"schemaVersion":2,"profiles":[]}""")) {
                vault.set(CloudVaultCrypto.encrypt(plain, pass, "a", 20000))
                assertTrue(svc.syncNow(pass) is CloudResult.Error)
            }
            vault.set(CloudVaultCrypto.encrypt(local, pass, "a", 20000))
            assertTrue(svc.syncNow(pass, stale) is CloudResult.Error)
            assertTrue(svc.syncNow("      ") is CloudResult.Error)
            assertTrue(writes.isEmpty())
            assertTrue(runCatching { svc.syncNow(pass) }.exceptionOrNull() is CancellationException)
            assertEquals(1, writes.size)
            assertFalse(acc.current().syncStatus == SyncUiStatus.SYNCING)
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test fun androidAuthUsesServerByteLimitsAndKeepsExplicitUsername() = runBlocking {
        val dir = Files.createTempDirectory("wisp-auth-bytes").toFile()
        val requests = CopyOnWriteArrayList<String>()
        val server = LoopbackHttpServer { _, path, _, body ->
            requests += body
            when (path) {
                "/v1/auth/config" -> 200 to """{"requireInvite":true}"""
                else -> 200 to """{"accountId":"a","username":"alice","token":"test"}"""
            }
        }
        try {
            val acc = WispAccountStore(dir).apply { initialize() }
            val service = WispCloudService(acc, PolicyStore(dir), NetworkSceneStore(dir),
                WispCloudConfig(officialBaseUrl = server.baseUrl), deviceNameProvider = { "test" })
            assertTrue(service.register("中".repeat(11), "password", "u@example.com") is CloudResult.Error)
            assertTrue(service.register("alice", "中".repeat(43), "u@example.com") is CloudResult.Error)
            assertTrue(requests.isEmpty())
            assertEquals(true, service.fetchAuthConfig()?.requireInvite)
            assertTrue(service.register("中", "口令123", "u@example.com") is CloudResult.Success)
            assertTrue(service.changePassword("口令123", "口令456") is CloudResult.Success)
            assertTrue(service.login("中", "口令456") is CloudResult.Success)
            assertTrue(service.register("a@b", "password", "u@example.com") is CloudResult.Success)
            assertTrue(requests.last().contains("a@b"))
            assertEquals(5, requests.size)
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun cancelledVaultPreparationRestoresStatusAndSkipsPush() = runBlocking {
        val dir = Files.createTempDirectory("wisp-sync-cancel").toFile()
        val writes = CopyOnWriteArrayList<String>()
        val server = LoopbackHttpServer { method, _, _, body ->
            if (method == "PUT") writes += body
            200 to """{"payload":{}}"""
        }
        try {
            val acc = WispAccountStore(dir).apply { initialize() }
            assertTrue(acc.saveSession(WispAccountSession(accountId = "a", vaultEnabled = true), "test"))
            val svc = WispCloudService(acc, PolicyStore(dir), NetworkSceneStore(dir), WispCloudConfig(officialBaseUrl = server.baseUrl),
                vaultExportProvider = { throw CancellationException() })
            assertTrue(runCatching { svc.syncNow("passphrase") }.exceptionOrNull() is CancellationException)
            assertEquals(SyncUiStatus.IDLE, acc.current().syncStatus)
            assertTrue(writes.isEmpty())
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun windowsOnlyEditPreservesLocalRuleAndScenePriorityAndVault() = runBlocking {
        val dir = Files.createTempDirectory("wisp-sync-priority").toFile()
        val remote = SyncPayload(windowsAppPolicies = listOf(SyncRecord("desktop", 1, value = Targets.DIRECT)))
        val vault = EncryptedVaultBlob(saltB64 = "AA==", ivB64 = "AA==", ciphertextB64 = "AA==")
        val writes = CopyOnWriteArrayList<String>()
        val server = LoopbackHttpServer { method, _, _, body ->
            if (method == "GET") 200 to WispJson.compact.encodeToString(TestSyncEnvelope.serializer(), TestSyncEnvelope(remote, vault))
            else {
                writes += body
                200 to """{"revision":2}"""
            }
        }
        try {
            val acc = WispAccountStore(dir).apply { initialize() }
            assertTrue(acc.saveSession(WispAccountSession(accountId = "phone"), "test"))
            val policies = PolicyStore(dir).apply { initialize() }
            val scenes = NetworkSceneStore(dir).apply { initialize() }
            val ids = listOf("z", "a")
            val rules = ids.map { PersonalRule(it, RuleTypes.DOMAIN, "$it.test", Targets.DIRECT) }
            val state = policies.current()
            assertTrue(policies.replaceState(state, state.copy(global = state.global.copy(personalRules = rules))))
            ids.forEach { assertTrue(scenes.upsert(NetworkScene(id = it, name = it))) }
            val svc = WispCloudService(acc, policies, scenes, WispCloudConfig(officialBaseUrl = server.baseUrl))
            assertTrue(svc.syncNow() is CloudResult.Success)
            assertEquals(ids, scenes.current().scenes.map { it.id })
            assertEquals(rules, policies.current().global.personalRules)
            assertEquals(vault, WispJson.compact.decodeFromString(TestSyncEnvelope.serializer(), writes.single()).vault)
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun cloudService_fullAuthSyncMergeAndZeroKnowledgeVaultRoundTrip() = runBlocking {
        val dir = Files.createTempDirectory("wisp-v180-cloud").toFile()
        val remoteRule = PersonalRule(id = "win-rule", type = RuleTypes.DOMAIN_SUFFIX, value = "openai.com", target = PolicyTargets.PROXY)
        val remoteScene = SyncSceneRecord(id = "sc-office", name = "公司", trigger = SceneTrigger.WIFI_SSID.name, ssid = "CorpNet", scheme = "smart")
        val remotePayload = SyncPayload(
            revision = 4L,
            updatedAtMs = 2_000L,
            globalRules = listOf(SyncRecord("win-rule", 2_000L, "win-pc", false, remoteRule)),
            adSettings = SyncRecord("ad_settings", 2_000L, "win-pc", false, AdSettings(enabled = true, blockDomains = listOf("ads.test"))),
            windowsAppPolicies = listOf(SyncRecord("steam.exe", 2_000L, "win-pc", false, Targets.DIRECT)),
            scenes = listOf(SyncRecord("sc-office", 2_000L, "win-pc", false, remoteScene)),
        )
        val pushedBodies = CopyOnWriteArrayList<String>()
        val revokedIds = CopyOnWriteArrayList<String>()

        val server = LoopbackHttpServer { method, path, headers, body ->
            when {
                method == "POST" && path == "/v1/auth/register" -> 200 to """
                    {
                      "accountId": "acc-42",
                      "username": "wispuser",
                      "email": "u@example.com",
                      "token": "tok-xyz",
                      "createdAtMs": 1000,
                      "devices": [
                        {"deviceId": "win-pc", "name": "ThinkPad X1", "platform": "windows", "lastSeenAtMs": 1500}
                      ]
                    }
                """.trimIndent()
                method == "GET" && path == "/v1/sync/state" -> {
                    assertEquals("Bearer tok-xyz", headers["authorization"])
                    200 to WispJson.json.encodeToString(TestSyncEnvelope.serializer(), TestSyncEnvelope(payload = remotePayload))
                }
                method == "PUT" && path == "/v1/sync/state" -> {
                    assertEquals("Bearer tok-xyz", headers["authorization"])
                    pushedBodies += body
                    200 to """{"revision": 5, "updatedAtMs": 3000}"""
                }
                method == "DELETE" && path.startsWith("/v1/account/devices/") -> {
                    revokedIds += path.substringAfterLast('/')
                    200 to """{"ok": true}"""
                }
                method == "POST" && path == "/v1/auth/logout" -> 200 to """{"ok": true}"""
                else -> 404 to """{"error": "not found"}"""
            }
        }
        try {
            val acc = WispAccountStore(dir).apply { initialize() }
            val pol = PolicyStore(dir).apply { initialize() }
            val scn = NetworkSceneStore(dir).apply { initialize() }
            // Add local Android global rule AND a profile-specific rule that must stay untouched
            val localRule = PersonalRule(id = "and-rule", type = RuleTypes.DOMAIN_SUFFIX, value = "bilibili.com", target = Targets.DIRECT)
            val profileRule = PersonalRule(id = "prof-only", type = RuleTypes.DOMAIN_SUFFIX, value = "corp.internal", target = "NODE:n1")
            pol.replaceState(
                pol.current(),
                pol.current().copy(
                    global = pol.current().global.copy(personalRules = listOf(localRule)),
                    profiles = mapOf("p1" to com.wisp.core.policy.ProfilePolicy(personalRules = listOf(profileRule))),
                ),
            )

            var reapplyCalled = 0
            val secretSubText = """{"subscriptionUrl":"https://secret.example/sub?token=SUPER_SECRET_123"}"""
            val svc = WispCloudService(
                accountStore = acc,
                policyStore = pol,
                sceneStore = scn,
                config = WispCloudConfig(officialBaseUrl = server.baseUrl),
                vaultExportProvider = { secretSubText },
                onLocalPolicySynced = { reapplyCalled++ },
                clock = { 3_000L },
                deviceNameProvider = { "Pixel 9" },
            )
            assertTrue(svc.isServiceConfigured)

            val reg = svc.register("wispuser", "strongpass123", "u@example.com")
            assertTrue(reg is CloudResult.Success)
            assertTrue(acc.current().isSignedIn)
            assertTrue(acc.updateSyncPreferences(vaultEnabled = true))

            val syncRes = svc.syncNow(vaultPassphrase = "my-vault-pass")
            assertTrue("Expected sync success but got $syncRes", syncRes is CloudResult.Success)
            val outcome = (syncRes as CloudResult.Success).data
            assertEquals(5L, outcome.revision)
            assertTrue(outcome.remoteChangesApplied >= 3)
            assertTrue(outcome.vaultUploaded)
            assertEquals(1, reapplyCalled)
            assertEquals(SyncUiStatus.SYNCED, acc.current().syncStatus)

            // Verify merged local state has BOTH local + remote global rules, preserved profile-only rule, and synced scene
            val globalRuleIds = pol.current().global.personalRules.map { it.id }.toSet()
            assertEquals(setOf("and-rule", "win-rule"), globalRuleIds)
            assertEquals(listOf(profileRule), pol.current().policyFor("p1").personalRules)
            assertTrue(pol.current().adSettings.enabled)
            assertEquals(listOf("ads.test"), pol.current().adSettings.blockDomains)
            assertEquals(listOf("sc-office"), scn.current().scenes.map { it.id })

            // Verify zero-knowledge vault on the wire: NO plaintext secret, decrypts only with passphrase + accountId
            assertEquals(1, pushedBodies.size)
            val wireJson = pushedBodies.first()
            assertFalse("Plaintext subscription secret must never leave device unencrypted", wireJson.contains("SUPER_SECRET_123"))
            val pushedEnv = WispJson.json.decodeFromString(TestSyncEnvelope.serializer(), wireJson)
            assertNotNull(pushedEnv.vault)
            val decrypted = CloudVaultCrypto.decrypt(pushedEnv.vault!!, "my-vault-pass", "acc-42")
            assertEquals(secretSubText, decrypted)
            // Windows app policies preserved across Android sync round-trip!
            assertEquals(listOf("steam.exe"), pushedEnv.payload.windowsAppPolicies.map { it.id })

            // Revoke remote Windows device + logout preserves local synced data
            assertTrue(svc.revokeDevice("win-pc") is CloudResult.Success)
            assertEquals(listOf("win-pc"), revokedIds.toList())
            assertTrue(svc.logout())
            assertFalse(acc.current().isSignedIn)
            assertEquals(setOf("and-rule", "win-rule"), pol.current().global.personalRules.map { it.id }.toSet())
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun policyDataUpdater_verifiesSha256PersistsAndRejectsTampering() = runBlocking {
        val dir = Files.createTempDirectory("wisp-v180-pdata").toFile()
        val domText = (1..20).joinToString("\n") { "suffix:cn-site-$it.cn" }
        val ipText = (1..20).joinToString("\n") { "114.114.$it.0/24" }
        val adText = (1..20).joinToString("\n") { "suffix:ad-$it.example" }
        val domSha = Hashing.sha256Hex(domText.toByteArray(Charsets.UTF_8))
        val ipSha = Hashing.sha256Hex(ipText.toByteArray(Charsets.UTF_8))
        val adSha = Hashing.sha256Hex(adText.toByteArray(Charsets.UTF_8))

        var tamperAd = false
        lateinit var server: LoopbackHttpServer
        server = LoopbackHttpServer { _, path, _, _ ->
            when (path) {
                "/manifest.json" -> {
                    val m = PolicyDataManifest(
                        version = "2027-01-15",
                        files = listOf(
                            PolicyDataManifestFile(PolicyDataUpdater.FILE_DOMESTIC_DOMAINS, "${server.baseUrl}/dom.txt", domSha, minEntries = 10),
                            PolicyDataManifestFile(PolicyDataUpdater.FILE_DOMESTIC_IPS, "${server.baseUrl}/ips.txt", ipSha, minEntries = 10),
                            PolicyDataManifestFile(PolicyDataUpdater.FILE_AD_DOMAINS, "${server.baseUrl}/ads.txt", adSha, minEntries = 10),
                        ),
                    )
                    200 to WispJson.json.encodeToString(PolicyDataManifest.serializer(), m)
                }
                "/dom.txt" -> 200 to domText
                "/ips.txt" -> 200 to ipText
                "/ads.txt" -> 200 to if (tamperAd) "suffix:tampered.evil\n" else adText
                else -> 404 to "not found"
            }
        }
        try {
            var appliedCallbacks = 0
            var runtimeAccepts = false
            val updater = PolicyDataUpdater(
                filesDir = dir,
                manifestUrls = listOf("${server.baseUrl}/manifest.json"),
                onDataApplied = { appliedCallbacks++; runtimeAccepts },
            )
            updater.initialize()
            assertFalse(BundledPolicyData.isOverridden)

            // 1. Tampered file must be rejected without touching BundledPolicyData
            tamperAd = true
            val bad = updater.checkAndUpdate()
            assertTrue(bad is PolicyDataUpdateResult.Error)
            assertFalse(BundledPolicyData.isOverridden)
            assertEquals(BundledPolicyData.VERSION, BundledPolicyData.data.version)

            // Losing Wi-Fi before installation must not replace local data.
            tamperAd = false
            var allowedChecks = 0
            val interrupted = updater.checkAndUpdate { ++allowedChecks <= 3 }
            assertTrue(interrupted is PolicyDataUpdateResult.Error)
            assertFalse(updater.state.value.checking)
            assertFalse(BundledPolicyData.isOverridden)
            assertEquals(0, appliedCallbacks)

            // Persisted is not synonymous with active; a subsequent check retries the handoff.
            val savedOnly = updater.checkAndUpdate()
            assertTrue(savedOnly is PolicyDataUpdateResult.Error)
            assertTrue(updater.state.value.isError)
            assertTrue(updater.state.value.statusMessage!!.contains("当前连接未应用"))
            assertEquals(1, appliedCallbacks)
            runtimeAccepts = true
            assertTrue(updater.checkAndUpdate() is PolicyDataUpdateResult.UpToDate)
            assertEquals(2, appliedCallbacks)
            assertFalse(updater.state.value.isError)
            assertTrue(updater.resetToBundled())
            assertEquals(3, appliedCallbacks)

            // Valid update installs and reloads on the first try.
            val ok = updater.checkAndUpdate()
            assertTrue("Expected Updated but got $ok", ok is PolicyDataUpdateResult.Updated)
            assertEquals("2027-01-15", (ok as PolicyDataUpdateResult.Updated).version)
            assertTrue(BundledPolicyData.isOverridden)
            assertEquals("2027-01-15", BundledPolicyData.data.version)
            assertTrue(BundledPolicyData.data.domesticDomains.matches("sub.cn-site-5.cn"))
            assertEquals(4, appliedCallbacks)

            // 3. Re-checking immediately reports UpToDate
            val same = updater.checkAndUpdate()
            assertTrue(same is PolicyDataUpdateResult.UpToDate)

            // 4. Restarting PolicyDataUpdater reloads verified override from disk
            BundledPolicyData.clearOverride()
            assertFalse(BundledPolicyData.isOverridden)
            val restarted = PolicyDataUpdater(filesDir = dir, manifestUrls = listOf("${server.baseUrl}/manifest.json"))
            restarted.initialize()
            assertTrue(BundledPolicyData.isOverridden)
            assertEquals("2027-01-15", BundledPolicyData.data.version)

            // 5. Resetting restores bundled APK baseline cleanly
            assertTrue(restarted.resetToBundled())
            assertFalse(BundledPolicyData.isOverridden)
            assertEquals(BundledPolicyData.VERSION, BundledPolicyData.data.version)
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun uiCopyDiscipline_bansTrailingPeriodsAndRedundantAiPunctuation() {
        val featureDir = listOf(
            File("src/main/java/com/wisp/app/feature"),
            File("app/src/main/java/com/wisp/app/feature"),
        ).firstOrNull { it.isDirectory }
        assertNotNull("Could not locate feature UI directory", featureDir)

        val trailingPeriodInHint = Regex("""SheetHint\(\s*"[^"]*。"\s*[,)]""")
        val redundantDotToggle = Regex(""""[^"]*·\s*(开|关)[^"]*"""")
        val forbiddenPhrases = listOf("通用（全部配置）", "名称（可选）", "混合代理端口（HTTP + SOCKS5）")
        val violations = mutableListOf<String>()

        featureDir!!.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            file.readLines(Charsets.UTF_8).forEachIndexed { idx, line ->
                val lineNo = idx + 1
                if (trailingPeriodInHint.containsMatchIn(line)) {
                    violations += "${file.name}:$lineNo trailing period in SheetHint: ${line.trim()}"
                }
                if (redundantDotToggle.containsMatchIn(line)) {
                    violations += "${file.name}:$lineNo redundant middle-dot toggle: ${line.trim()}"
                }
                for (phrase in forbiddenPhrases) {
                    if (line.contains(phrase)) {
                        violations += "${file.name}:$lineNo redundant parenthetical label '$phrase': ${line.trim()}"
                    }
                }
            }
        }
        assertTrue("UI copy discipline violations:\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    /** Minimal dependency-free loopback HTTP/1.1 test server. */
    private class LoopbackHttpServer(
        private val handler: (method: String, path: String, headers: Map<String, String>, body: String) -> Pair<Int, String>,
    ) : AutoCloseable {
        private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        val baseUrl: String = "http://127.0.0.1:${socket.localPort}"

        private val worker = thread(isDaemon = true, name = "v180-http-test") {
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
                            var prev = 0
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
                                prev = b
                            }
                            val headerText = headerBytes.toString(Charsets.UTF_8.name())
                            val lines = headerText.split("\r\n")
                            val requestParts = lines.first().split(" ")
                            val method = requestParts.getOrNull(0) ?: "GET"
                            val path = requestParts.getOrNull(1) ?: "/"
                            val headers = LinkedHashMap<String, String>()
                            for (i in 1 until lines.size) {
                                val l = lines[i]
                                val sep = l.indexOf(':')
                                if (sep > 0) headers[l.substring(0, sep).trim().lowercase()] = l.substring(sep + 1).trim()
                            }
                            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                            val bodyBuf = ByteArray(contentLength)
                            var off = 0
                            while (off < contentLength) {
                                val r = input.read(bodyBuf, off, contentLength - off)
                                if (r < 0) break
                                off += r
                            }
                            val bodyStr = String(bodyBuf, 0, off, Charsets.UTF_8)
                            val (code, respBody) = handler(method, path, headers, bodyStr)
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
