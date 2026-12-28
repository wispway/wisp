package com.wisp.desktop

import com.wisp.core.model.Group
import com.wisp.core.model.Node
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.model.WispJson
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.ChainHop
import com.wisp.core.policy.ChainHopKind
import com.wisp.core.policy.CustomGroupDef
import com.wisp.core.policy.ProxyChainDef
import com.wisp.core.policy.ProxyChainResolver
import com.wisp.core.policy.ServicePolicy
import com.wisp.core.policy.CustomGroupResolution
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.ProxyChainResolution
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.sync.SyncPayload
import com.wisp.core.sync.SyncRecord
import com.wisp.core.sync.SyncSceneRecord
import com.wisp.desktop.cloud.DesktopCloudResult
import com.wisp.desktop.cloud.DesktopCloudConfig
import com.wisp.desktop.cloud.DesktopCloudService
import com.wisp.desktop.data.DesktopAccountSession
import com.wisp.desktop.data.DesktopAccountStore
import com.wisp.desktop.data.DesktopPaths
import com.wisp.desktop.data.DesktopPolicyState
import com.wisp.desktop.data.DesktopProfileMeta
import com.wisp.desktop.data.DesktopPolicyStore
import com.wisp.desktop.data.DesktopProfileStore
import com.wisp.desktop.runtime.ClashApiClient
import com.wisp.desktop.runtime.sessionOutboundResolver
import com.wisp.desktop.ui.dialogs.importBatch
import com.wisp.desktop.ui.dialogs.parseBatchSubscriptions
import com.wisp.desktop.ui.screens.chainHop
import com.wisp.desktop.ui.screens.matchesQuery
import com.wisp.desktop.ui.theme.DesktopFormat
import kotlinx.coroutines.async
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
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class DesktopCoreAndSyncTest {

    @Serializable
    private data class WirePush(
        val payload: SyncPayload = SyncPayload(),
        val expectedRevision: Long? = null,
    )

    @Test fun profileRefreshValidatesIdentityAndDistinguishesMissingAndEmptyPhotos() = runBlocking {
        val dir = Files.createTempDirectory("wisp-profile").toFile()
        val photo = "https://avatars.githubusercontent.com/u/42"
        val responses = ArrayDeque(listOf(
            """{"accountId":"b","username":"wrong"}""",
            """{"accountId":"a","username":"alice","avatarUrl":"$photo","role":"admin"}""",
            """{"accountId":"a"}""",
            """{"accountId":"a","avatarUrl":"","role":"user"}""",
        ))
        val server = LoopbackServer { _, path, _, _ ->
            if (path == "/v1/account/me") 200 to responses.removeFirst() else 404 to "{}"
        }
        try {
            val acc = DesktopAccountStore(DesktopPaths(dir)).apply { initialize() }
            assertTrue(acc.setCustomServerUrl(server.baseUrl))
            val session = DesktopAccountSession(accountId = "a", vaultEnabled = true)
            assertTrue(acc.saveSession(session, "test"))
            val initial = acc.current()
            val service = DesktopCloudService(acc, DesktopPolicyStore(DesktopPaths(dir)))
            assertTrue(service.refreshProfile() is DesktopCloudResult.Error)
            assertEquals(session, acc.current().session)
            repeat(2) {
                assertTrue(service.refreshProfile() is DesktopCloudResult.Success)
                assertEquals(session.copy(username = "alice", avatarUrl = photo, role = "admin"), acc.current().session)
            }
            assertTrue(service.refreshProfile() is DesktopCloudResult.Success)
            assertEquals(session.copy(username = "alice"), DesktopAccountStore(DesktopPaths(dir)).apply { initialize() }.current().session)
            assertTrue(acc.saveSession(session, "next"))
            assertFalse(acc.updateProfile("stale", null, photo, initial))
            assertEquals(session, acc.current().session)
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun formatHelpers_cleanDuplicateRegionPrefixAndFormatRates() {
        assertEquals("东京 01 · Reality", DesktopFormat.cleanNodeName("JP 东京 01 · Reality", "JP"))
        assertEquals("东京 01", DesktopFormat.cleanNodeName("🇯🇵 JP - 东京 01", "JP"))
        assertEquals("2.00 GB", DesktopFormat.bytes(2L * 1024L * 1024L * 1024L))
        assertEquals("01:01:05", DesktopFormat.duration(3_665_000L))
    }

    @Test fun singBoxConnectionsKeepRawRoutingAndSearchSessionLabels() = runBlocking {
        val labels = sessionOutboundResolver(
            WispConfig(groups = listOf(Group("g_default", "Original", members = listOf("pc_exit")))),
            CustomGroupResolution(),
            ProxyChainResolution(
                detouredExitNodes = listOf(Node("pcx:1", "JP Tokyo")),
                exitGroups = listOf(Group("pc_exit", "Landing", members = listOf("pcx:1"))),
            ),
        )
        val response = """{"connections":[
            {"id":"1","metadata":{"processPath":"C:\\Programs\\app.exe","destinationPort":"443"},
             "chains":["pcx:1","pc_exit","g_default"],"rule":"process_name=app.exe => route(g_default)","rulePayload":""},
            {"id":"2","metadata":{"process":"browser.exe","processPath":"/bin/other"},"chains":["direct","g_default"]},
            {"id":"3","metadata":{"process":null,"processPath":"/bin/tool"},"chains":["block"]},
            {"id":"4","metadata":{},"chains":["direct"]}
        ]}"""
        LoopbackServer { _, _, _, _ -> 200 to response }.use { server ->
            val client = ClashApiClient(server.baseUrl.removePrefix("http://"), "test", labels)
            try {
                val items = checkNotNull(client.fetchConnections()).connections
                assertEquals(listOf("app.exe", "browser.exe", "tool", "未知进程"), items.map { it.process })
                val first = items.first()
                assertEquals("C:\\Programs\\app.exe", first.processPath)
                assertEquals("pcx:1", first.outbound)
                assertEquals(listOf("Tokyo", "Landing", "Original"), first.displayChains)
                assertEquals("process_name=app.exe", first.rulePayload)
                assertEquals("应用分流", DesktopFormat.formatRuleLabel(first.rule, first.rulePayload))
                assertTrue(first.matchesQuery("tokyo") && first.matchesQuery("Landing") && first.matchesQuery("应用"))
                assertTrue(items[1].isDirect && items[1].matchesQuery("直连"))
                assertTrue(items[2].isReject)
            } finally {
                client.close()
            }
        }
    }

    @Test fun singBoxRuleLabelsUseCompilerTagsNotSubstringGuesses() {
        assertEquals("国内直连", DesktopFormat.formatRuleLabel("rule_set=policy-domestic-ips => route(direct)"))
        assertEquals("AI 服务", DesktopFormat.formatRuleLabel("rule_set=service-chatgpt => route(g_default)"))
        assertEquals("规则集", DesktopFormat.formatRuleLabel("rule_set", "custom-download"))
        assertEquals("IP 规则", DesktopFormat.formatRuleLabel("ip_cidr=[127.0.0.0/8 10.0.0.0/8] => route(direct)"))
        assertEquals("port_range=100:200", DesktopFormat.formatRuleLabel("port_range=100:200 => route(n_123)"))
    }

    @Test
    fun cloudConfig_usesBuiltInDefaultAndReportsUnavailableWhenUnset() = runBlocking {
        val dir = Files.createTempDirectory("wisp-desk-cfg").toFile()
        try {
            val paths = DesktopPaths(dir)
            val acc = DesktopAccountStore(paths).apply { initialize() }
            val pol = DesktopPolicyStore(paths).apply { initialize() }

            val unsetSvc = DesktopCloudService(acc, pol, config = DesktopCloudConfig(officialBaseUrl = null))
            assertNull(unsetSvc.effectiveBaseUrl())
            val loginRes = unsetSvc.login("user@example.com", "StrongPass123!")
            assertTrue(loginRes is DesktopCloudResult.Error)
            assertEquals("云服务暂未开放", (loginRes as DesktopCloudResult.Error).message)

            val builtInSvc = DesktopCloudService(acc, pol, config = DesktopCloudConfig(officialBaseUrl = "https://sync.example.com/"))
            assertEquals("https://sync.example.com", builtInSvc.effectiveBaseUrl())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun builtInSessionKeepsItsEndpointAcrossRestartUntilSignOut() = runBlocking {
        val dir = Files.createTempDirectory("wisp-endpoint").toFile()
        val requests = CopyOnWriteArrayList<String>()
        val server = LoopbackServer { _, path, _, _ ->
            requests += path
            when (path) {
                "/v1/auth/login" -> 200 to """{"accountId":"a","username":"alice","token":"test"}"""
                "/v1/account/devices" -> 200 to """{"devices":[]}"""
                else -> 200 to "{}"
            }
        }
        try {
            val paths = DesktopPaths(dir)
            val pol = DesktopPolicyStore(paths).apply { initialize() }
            val acc = DesktopAccountStore(paths).apply { initialize() }
            val first = DesktopCloudService(acc, pol, DesktopCloudConfig(server.baseUrl + "/"))
            assertTrue(first.login("alice", "test") is DesktopCloudResult.Success)
            val restored = DesktopAccountStore(paths).apply { initialize() }
            val next = DesktopCloudService(restored, pol, DesktopCloudConfig("https://next.example"))
            assertEquals(server.baseUrl, next.effectiveBaseUrl())
            assertTrue(next.refreshDevices() is DesktopCloudResult.Success)
            assertTrue(next.logout())
            assertEquals(listOf("/v1/auth/login", "/v1/account/devices", "/v1/auth/logout"), requests)
            assertEquals("https://next.example", next.effectiveBaseUrl())

            // An older session without any recorded endpoint must not adopt a new default.
            assertTrue(restored.saveSession(DesktopAccountSession("a"), "test"))
            assertNull(next.effectiveBaseUrl())
            assertTrue(next.logout())
            assertTrue(restored.setCustomServerUrl(server.baseUrl))
            assertTrue(restored.saveSession(DesktopAccountSession("a"), "test"))
            assertEquals(server.baseUrl, next.effectiveBaseUrl())
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun desktopFonts_loadSafelyWithoutThrowing() {
        assertTrue(com.wisp.desktop.ui.theme.WispDesktopFonts.ui.toString().isNotEmpty())
        assertTrue(com.wisp.desktop.ui.theme.WispDesktopFonts.mono.toString().isNotEmpty())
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

    @Test
    fun failedSignOutKeepsThePreviousSessionConsistent() = runBlocking {
        val dir = Files.createTempDirectory("wisp-sign-out").toFile()
        try {
            val paths = DesktopPaths(dir)
            val acc = DesktopAccountStore(paths).apply { initialize() }
            assertTrue(acc.saveSession(DesktopAccountSession("test"), "auth", "refresh"))
            val before = acc.current()
            val meta = paths.accountDir.resolve("account.json")
            check(meta.delete() && meta.mkdir())
            meta.resolve("block").writeText("nonempty")
            assertFalse(acc.signOut(before))
            assertEquals(before, acc.current())
            assertEquals("auth", acc.readAuthToken(before))
            assertEquals("refresh", acc.readRefreshToken(before))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun invalidStoresAreNotResetToEmptySyncState() = runBlocking {
        val dir = Files.createTempDirectory("wisp-broken").toFile()
        try {
            val paths = DesktopPaths(dir)
            paths.policyFile.writeText("{")
            val account = paths.accountDir.resolve("account.json")
            account.parentFile.mkdirs()
            account.writeText("{")
            assertTrue(runCatching { DesktopPolicyStore(paths).initialize() }.exceptionOrNull() is java.io.IOException)
            assertTrue(runCatching { DesktopAccountStore(paths).initialize() }.exceptionOrNull() is java.io.IOException)
            assertEquals("{", account.readText())
            assertEquals("{", paths.policyFile.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun newPasswordSizeUsesServerUtf8ByteLimits() {
        assertTrue(DesktopCloudService.validNewPassword("汉字abc"))
        assertFalse(DesktopCloudService.validNewPassword("short"))
        assertTrue(DesktopCloudService.validNewPassword("a".repeat(128)))
        assertFalse(DesktopCloudService.validNewPassword("汉".repeat(43)))
    }

    @Test
    fun fetchAuthConfigReflectsServerInvitePolicyDynamically() = runBlocking {
        val dir = Files.createTempDirectory("wisp-auth-cfg").toFile()
        val response = AtomicReference("""{"requireInvite":true}""")
        val server = LoopbackServer { method, path, _, _ ->
            if (method == "GET" && path == "/v1/auth/config") {
                200 to response.get()
            } else {
                404 to "{}"
            }
        }
        try {
            val paths = DesktopPaths(dir)
            val acc = DesktopAccountStore(paths).apply { initialize() }
            val pol = DesktopPolicyStore(paths).apply { initialize() }
            assertTrue(acc.setCustomServerUrl(server.baseUrl))
            val svc = DesktopCloudService(acc, pol)
            assertEquals(true, svc.fetchAuthConfig()?.requireInvite)
            response.set("""{"requireInvite":false}""")
            assertEquals(false, svc.fetchAuthConfig()?.requireInvite)
            response.set("{}")
            assertNull(svc.fetchAuthConfig())
            val invalid = svc.register("test@example.com", "汉".repeat(43))
            assertEquals("密码长度需为 8 至 128 字节", (invalid as DesktopCloudResult.Error).message)
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test fun desktopChainFollowsUniqueRenameButNotReusedNodeId() {
        val profile = DesktopProfileMeta("p_1", "source")
        val original = Node("node", "name", server = "example.org")
        val ref = checkNotNull(chainHop(profile, original).node)
        val renamed = original.copy(id = "different", name = "renamed")
        val replacement = original.copy(server = "other.example.org")
        fun resolve(vararg nodes: Node) = ProxyChainResolver.resolveNodeRef(ref, mapOf(profile.id to WispConfig(nodes = nodes.toList())))
        assertEquals(renamed, resolve(replacement, renamed))
        assertNull(resolve(replacement))
        assertNull(resolve(renamed, renamed.copy(id = "ambiguous")))
    }

    @Test fun desktopRuleEditsPreserveSyncedServiceOptionsAndCleanDependentTargets() {
        val group = CustomGroupDef("cg_g", "g")
        val chain = ProxyChainDef("pc_c", "c", ChainHop(ChainHopKind.CUSTOM_GROUP, groupId = group.id), ChainHop())
        val other = CustomGroupDef("cg_other", "other", order = 1, nestedGroupIds = listOf(group.id),
            chainIds = listOf(chain.id), selectedMemberTag = chain.id)
        val service = ServicePolicy("s", group.policyTarget, customAddDomains = listOf("example.org"), pinnedOnHome = true)
        val state = DesktopPolicyState(customGroups = listOf(group, other), proxyChains = listOf(chain), servicePolicies = mapOf("s" to service))
        val deleted = state.withoutGroup(group.id)
        assertFalse(deleted.proxyChains.single().enabled)
        assertTrue(deleted.customGroups.single().nestedGroupIds.isEmpty())
        assertEquals(0, deleted.customGroups.single().order)
        assertFalse(deleted.servicePolicies.getValue("s").isActive)
        val updated = deleted.withServiceTarget("s", chain.policyTarget)
        assertEquals(service.copy(target = chain.policyTarget), updated.servicePolicies["s"])
        val cleared = updated.withoutChain(chain.id)
        assertNull(cleared.customGroups.single().selectedMemberTag)
        assertTrue(cleared.customGroups.single().chainIds.isEmpty())
        assertEquals(deleted.servicePolicies, cleared.servicePolicies)
    }

    @Test fun concurrentVaultRestoreKeepsIdsAcrossRestartAndDoesNotMergeSameNamedManuals() = runBlocking {
        val dir = Files.createTempDirectory("wisp-restore").toFile()
        try {
            val paths = DesktopPaths(dir)
            val store = DesktopProfileStore(paths).apply { initialize() }
            val entry = com.wisp.core.sync.VaultProfileEntry(
                id = "p_123456abcdef", name = "same", updatedAtMs = 500,
                rawContent = "socks://dXNlcjpwYXNz@198.51.100.22:1080#RemoteBox",
            )
            val entries = listOf(entry, entry.copy(id = "legacy"))
            val jobs = List(3) { async { store.importVaultEntries(entries) } }
            assertEquals(2, jobs.sumOf { it.await() })
            val reopened = DesktopProfileStore(paths).apply { initialize() }
            assertEquals(entry.id, reopened.current().activeProfileId)
            val exported = reopened.exportVaultPayload()
            assertEquals(entries.map { it.id }, exported.profiles.map { it.id })
            assertEquals(500L, exported.updatedAtMs)
            assertEquals(0, reopened.importVaultEntries(exported.profiles))
            assertEquals(2, reopened.current().profiles.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun syncNowWithVaultPassphraseDecryptsMergesImportsAndRejectsWrongPassphrase() = runBlocking {
        val dir = Files.createTempDirectory("wisp-vault-sync").toFile()
        val accountId = "usr_vault"
        val pass = "WispMasterKey#2026"
        val remoteVaultPayload = com.wisp.core.sync.VaultPayload(
            updatedAtMs = 2000L,
            profiles = listOf(
                com.wisp.core.sync.VaultProfileEntry(
                    id = "and_manual_1",
                    name = "手机导入自建节点",
                    rawContent = "socks://dXNlcjpwYXNz@198.51.100.22:1080#RemoteBox",
                    updatedAtMs = 2000L,
                ),
            ),
        )
        val remoteVaultBlob = com.wisp.core.sync.CloudVaultCrypto.encrypt(
            plaintext = WispJson.compact.encodeToString(com.wisp.core.sync.VaultPayload.serializer(), remoteVaultPayload),
            passphrase = pass,
            accountId = accountId,
            iterations = 20_000,
        )
        val uploadedVaults = CopyOnWriteArrayList<com.wisp.core.sync.EncryptedVaultBlob>()
        val server = LoopbackServer { method, path, _, body ->
            when {
                method == "GET" && path == "/v1/sync/state" -> {
                    val vJson = WispJson.compact.encodeToString(com.wisp.core.sync.EncryptedVaultBlob.serializer(), remoteVaultBlob)
                    200 to """{"payload":{"schemaVersion":2,"revision":2,"updatedAtMs":2000},"vault":$vJson}"""
                }
                method == "PUT" && path == "/v1/sync/state" -> {
                    val root = kotlinx.serialization.json.Json.parseToJsonElement(body) as kotlinx.serialization.json.JsonObject
                    root["vault"]?.let { vEl ->
                        uploadedVaults += WispJson.json.decodeFromJsonElement(com.wisp.core.sync.EncryptedVaultBlob.serializer(), vEl)
                    }
                    200 to """{"revision":3,"updatedAtMs":3000}"""
                }
                else -> 404 to "{}"
            }
        }
        try {
            val paths = DesktopPaths(dir)
            val acc = DesktopAccountStore(paths).apply { initialize() }
            val pol = DesktopPolicyStore(paths).apply { initialize() }
            val prof = DesktopProfileStore(paths).apply { initialize() }
            assertTrue(acc.setCustomServerUrl(server.baseUrl))
            assertTrue(acc.saveSession(DesktopAccountSession(accountId = accountId, serverUrl = server.baseUrl, username = "alice", vaultEnabled = true), "tok_ok", "ref_ok"))
            prof.importFromText("socks://dXNlcjpwYXNz@198.51.100.10:1080#WinNode", "桌面节点").getOrThrow()

            val svc = DesktopCloudService(
                accountStore = acc,
                policyStore = pol,
                vaultExportProvider = { prof.exportVaultPayload() },
                vaultImportHandler = { entries -> prof.importVaultEntries(entries) },
            )
            val stale = acc.current().copy(sessionEpoch = -1)
            assertTrue(svc.syncNow(pass, stale) is DesktopCloudResult.Error)
            assertTrue(acc.updateVaultEnabled(false))
            assertTrue(svc.syncNow(pass) is DesktopCloudResult.Error)
            assertTrue(acc.updateVaultEnabled(true))
            val broken = DesktopCloudService(acc, pol, vaultExportProvider = { error("read failure") })
            assertTrue(broken.syncNow(pass) is DesktopCloudResult.Error)
            // Wrong passphrase must abort without pushing/clobbering the server vault!
            val bad = svc.syncNow(vaultPassphrase = "wrong-pass")
            assertTrue(bad is DesktopCloudResult.Error)
            assertEquals(0, uploadedVaults.size)

            // Correct passphrase decrypts, merges, uploads fresh ciphertext, and imports remote profile locally
            val ok = svc.syncNow(vaultPassphrase = pass)
            assertTrue("Expected success, got $ok", ok is DesktopCloudResult.Success)
            val outcome = (ok as DesktopCloudResult.Success).data
            assertTrue(outcome.vaultSynced)
            assertEquals(1, outcome.vaultProfilesImported)
            assertEquals(1, uploadedVaults.size)
            assertTrue(prof.current().profiles.any { it.name == "手机导入自建节点" })
            assertTrue(prof.current().profiles.any { it.name == "桌面节点" })
            val interrupted = DesktopCloudService(acc, pol, vaultImportHandler = {
                assertEquals(com.wisp.desktop.data.DesktopSyncStatus.SYNCING, acc.current().syncStatus)
                acc.signOut()
                kotlinx.coroutines.awaitCancellation()
            })
            kotlinx.coroutines.withTimeout(5000) {
                assertTrue(interrupted.syncNow(pass) is DesktopCloudResult.Error)
            }
            assertFalse(acc.current().isSignedIn)
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun profileRefreshAndDeleteRequireIndexCommitAndCannotResurrectDeletedProfiles() = runBlocking {
        val dir = Files.createTempDirectory("wisp-index").toFile()
        try {
            val paths = DesktopPaths(dir)
            val store = DesktopProfileStore(paths)
            val link = "socks://dXNlcjpwYXNz@198.51.100.10:1080#Test"
            val first = store.importFromText(link, "One").getOrThrow()
            val second = store.importFromText(link, "Two").getOrThrow()
            store.importFromText(link, "Updated", existingId = first.meta.id).getOrThrow()
            assertEquals(second.meta.id, store.current().activeProfileId)
            val index = paths.profilesDir.resolve("index.json")
            val saved = index.readBytes()
            check(index.delete() && index.mkdir())
            index.resolve("block").writeText("nonempty")
            assertFalse(store.deleteProfile(second.meta.id))
            assertTrue(store.importFromText(link.replace(".10:", ".12:"), "Broken", existingId = second.meta.id).isFailure)
            index.deleteRecursively()
            index.writeBytes(saved)
            val reloaded = DesktopProfileStore(paths).apply { initialize() }
            assertEquals(second, reloaded.current().activeProfile)
            assertTrue(reloaded.deleteProfile(second.meta.id))
            assertTrue(reloaded.importFromText(link, "Late", existingId = second.meta.id).isFailure)
            assertEquals(first.meta.id, reloaded.current().activeProfileId)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun syncDoesNotResurrectForeignDataOrAcceptMissingRevision() = runBlocking {
        val dir = Files.createTempDirectory("wisp-sync-ack").toFile()
        val pushes = CopyOnWriteArrayList<WirePush>()
        val server = LoopbackServer { method, _, _, body ->
            if (method == "GET") 200 to """{"payload":{"revision":5}}""" else {
                pushes += WispJson.json.decodeFromString(WirePush.serializer(), body)
                200 to ""
            }
        }
        try {
            val paths = DesktopPaths(dir)
            val acc = DesktopAccountStore(paths).apply { initialize() }
            assertTrue(acc.setCustomServerUrl(server.baseUrl))
            assertTrue(acc.saveSession(DesktopAccountSession("a"), "test"))
            val previous = SyncPayload(
                revision = 4,
                androidAppPolicies = listOf(SyncRecord("android", 5, value = Targets.DIRECT)),
                scenes = listOf(SyncRecord("s", 5, value = SyncSceneRecord("s", "Home", trigger = "WIFI_SSID"))),
            )
            assertTrue(acc.recordSyncComplete(4, 1, previous))
            assertTrue(DesktopCloudService(acc, DesktopPolicyStore(paths)).syncNow() is DesktopCloudResult.Error)
            assertTrue(pushes.single().payload.androidAppPolicies.isEmpty())
            assertTrue(pushes.single().payload.scenes.isEmpty())
            assertEquals(previous, acc.current().lastSyncPayload)
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun failedPolicyCommitNeverPublishesAndRollbackRespectsConcurrentEdits() = runBlocking {
        val dir = Files.createTempDirectory("wisp-sync-rollback").toFile()
        val paths = DesktopPaths(dir)
        val policy = DesktopPolicyStore(paths)
        val before = policy.current()
        val enabled = AdSettings(enabled = true)
        val server = LoopbackServer { _, _, _, _ ->
            runBlocking { policy.update { it.copy(adSettings = enabled) } }
            200 to """{"revision":9,"state":{"payload":{"revision":9}}}"""
        }
        try {
            val remote = SyncPayload(adSettings = SyncRecord("ad_settings", 2, value = enabled))
            assertFalse(DesktopCloudService.applyMergedPayload(remote, policy) {
                assertEquals(before, policy.current())
                false
            })
            assertEquals(before, DesktopPolicyStore(paths).apply { initialize() }.current())
            val acc = DesktopAccountStore(paths).apply { initialize() }
            assertTrue(acc.setCustomServerUrl(server.baseUrl))
            assertTrue(acc.saveSession(DesktopAccountSession("a"), "test"))
            val svc = DesktopCloudService(acc, policy)
            assertTrue(svc.rollbackSnapshot(1) is DesktopCloudResult.Error)
            assertEquals(enabled, policy.current().adSettings)
            assertNull(acc.current().lastSyncPayload)
            assertTrue(svc.rollbackSnapshot(1) is DesktopCloudResult.Success)
            assertEquals(before, policy.current())
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test fun batchKeepsOldProfileUntilFinalSuccessAndPreservesFailuresForRetry() = runBlocking {
        val dir = Files.createTempDirectory("wisp-batch").toFile()
        val link = "socks://dXNlcjpwYXNz@node.example.com:1080#Test"
        val server = LoopbackServer { _, path, _, _ -> if (path == "/bad") 404 to "" else 200 to link }
        try {
            val store = DesktopProfileStore(DesktopPaths(dir))
            val original = store.importFromText(link, "original").getOrThrow()
            val url = server.baseUrl
            val rows = parseBatchSubscriptions("first | $url/1\n$url/bad\nlast | $url/2\nmissing |")
            val progress = mutableListOf<String>()
            val result = importBatch(store, rows) {
                progress += it
                assertEquals(original.meta.id, store.current().activeProfileId)
            }
            assertEquals(4, progress.size)
            assertTrue(result.activated)
            assertEquals(2, result.count)
            assertEquals(2L, result.nodes)
            assertEquals(listOf("$url/bad", "missing |"), result.failed)
            val reloaded = DesktopProfileStore(DesktopPaths(dir)).apply { initialize() }
            assertEquals("last", reloaded.current().activeProfile?.meta?.name)
            assertFalse(importBatch(reloaded, parseBatchSubscriptions("missing |")) {}.activated)
            assertEquals(store.current().activeProfileId, reloaded.current().activeProfileId)
            assertFalse(store.updateSelection(original.meta.id, "g_default", "n", original.meta))
            val beforeRefresh = checkNotNull(store.current().activeProfile).meta
            store.importFromText(link, "replacement", existingId = beforeRefresh.id).getOrThrow()
            assertFalse(store.updateSelection(beforeRefresh.id, "g_default", "n", beforeRefresh))
            assertTrue(store.current().activeProfile!!.meta.selections.isEmpty())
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
