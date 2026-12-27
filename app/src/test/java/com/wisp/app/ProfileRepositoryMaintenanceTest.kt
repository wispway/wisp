package com.wisp.app

import com.wisp.app.data.AppSettings
import com.wisp.app.data.GroupStrategy
import com.wisp.app.service.MemberPick
import com.wisp.app.service.persist
import com.wisp.app.data.NodePref
import com.wisp.app.data.NodePrefsStore
import com.wisp.app.data.PrepareOutcome
import com.wisp.app.data.ProfileRepository
import com.wisp.app.data.ProfileStore
import com.wisp.app.data.ResourceService
import com.wisp.app.data.SelectionResult
import com.wisp.app.data.SettingsPort
import com.wisp.app.data.SettingsResolver
import com.wisp.app.data.SubscriptionUserinfo
import com.wisp.app.data.WispHttp
import com.wisp.app.data.ResolvedScenePlan
import com.wisp.app.service.RunState
import com.wisp.app.service.network.SessionRouting
import com.wisp.app.service.network.withRouting
import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Codes
import com.wisp.core.model.RuleTypes
import com.wisp.core.policy.CustomRuleSet
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.Scheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger

class ProfileRepositoryMaintenanceTest {
    @get:Rule val dir = TemporaryFolder()

    private class FakeSettings : SettingsPort {
        private val _flow = MutableStateFlow(AppSettings())
        override val flow: Flow<AppSettings> = _flow
        override suspend fun current(): AppSettings = _flow.value
        override suspend fun replaceSelections(profileId: String, selections: Map<String, String>) {
            val s = _flow.value
            _flow.value = s.copy(savedSelections = s.savedSelections + (profileId to selections))
        }
        override suspend fun clearSelections(profileId: String) {
            val s = _flow.value
            _flow.value = s.copy(savedSelections = s.savedSelections - profileId)
        }
    }

    /** Minimal loopback HTTP server using plain sockets (the android test classpath has no jdk.httpserver). */
    private class SubServer : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        @Volatile var body: String = ""
        @Volatile var header: String? = null
        @Volatile var interval: Int? = null
        val requests = AtomicInteger()
        @Volatile private var running = true

        init {
            Thread {
                while (running) {
                    val client = try {
                        socket.accept()
                    } catch (_: Throwable) {
                        break
                    }
                    try {
                        client.use { s ->
                            s.soTimeout = 5_000
                            val input = s.getInputStream()
                            val out = s.getOutputStream()
                            val head = StringBuilder()
                            val chunk = ByteArray(2048)
                            while (!head.contains("\r\n\r\n")) {
                                val n = input.read(chunk)
                                if (n <= 0) break
                                head.append(String(chunk, 0, n, Charsets.ISO_8859_1))
                            }
                            requests.incrementAndGet()
                            val bytes = body.toByteArray(Charsets.UTF_8)
                            val responseHead = buildString {
                                append("HTTP/1.1 200 OK\r\n")
                                append("Content-Type: text/plain; charset=utf-8\r\n")
                                append("Content-Length: ${bytes.size}\r\n")
                                append("Connection: close\r\n")
                                header?.let { append("Subscription-Userinfo: $it\r\n") }
                                interval?.let { append("Profile-Update-Interval: $it\r\n") }
                                append("\r\n")
                            }
                            out.write(responseHead.toByteArray(Charsets.ISO_8859_1))
                            out.write(bytes)
                            out.flush()
                        }
                    } catch (_: Throwable) {
                        // client disconnected / timed out; keep serving
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
        }

        val url: String get() = "http://127.0.0.1:${socket.localPort}/sub"
        override fun close() {
            running = false
            runCatching { socket.close() }
        }
    }

    private class Env(val root: File) {
        val store = ProfileStore(root)
        val http = WispHttp()
        val resources = ResourceService(store) { null } // No external rule downloads in loopback tests.
        val settings = FakeSettings()
        val policy = com.wisp.app.data.PolicyStore(root)
        val nodePrefs = NodePrefsStore(root)
        var rejectKernel = false
        val repo = ProfileRepository(
            store = store,
            resources = resources,
            http = http,
            settingsStore = settings,
            policyStore = policy,
            nodePrefs = nodePrefs,
            kernelCheck = { check(!rejectKernel) { "test rejection" } },
        )
        suspend fun init(): Env {
            policy.initialize()
            nodePrefs.initialize()
            repo.initialize()
            return this
        }
    }

    private fun yaml(
        nodeA: String = "香港 01",
        nodeB: String = "日本 01",
        rule: String = "DOMAIN-SUFFIX,old.example.com,DIRECT",
        reverse: Boolean = false,
    ): String {
        val a = """
  - name: $nodeA
    type: vless
    server: a.example.com
    port: 443
    uuid: 11111111-2222-3333-4444-555555555555
    tls: true
    servername: a.example.com
    network: ws
    ws-opts:
      path: /a
"""
        val b = """
  - name: $nodeB
    type: vless
    server: b.example.com
    port: 443
    uuid: 11111111-2222-3333-4444-555555555555
    tls: true
    servername: b.example.com
    network: ws
    ws-opts:
      path: /b
"""
        val proxies = if (reverse) b + a else a + b
        return "proxies:\n$proxies\nrules:\n  - $rule\n"
    }

    private fun userinfo(upload: Long, total: Long, expire: Long): SubscriptionUserinfo =
        SubscriptionUserinfo(upload = upload, download = 0L, total = total, expireEpochSec = expire)

    private fun infoHeader(upload: Long, total: Long, expire: Long) =
        "upload=$upload; download=0; total=$total; expire=$expire"

    private fun noSelection(config: com.wisp.core.model.WispConfig): SelectionResult =
        SettingsResolver.cleanSelections(config, emptyMap())

    private fun revisionsOf(root: File, profileId: String): Set<String> {
        val dirs = File(root, "profiles/$profileId").listFiles()?.filter { it.isDirectory }?.map { it.name }?.toSet() ?: emptySet()
        return dirs
    }

    @Test fun vaultRestorePreservesProfileReferencesAndDoesNotDuplicateOnReexport() = runBlocking {
        val env = Env(dir.root).init()
        val entry = com.wisp.core.sync.VaultProfileEntry("p_123456abcdef", "同名", rawContent = yaml(), updatedAtMs = 1234L)
        val entries = listOf(entry, entry.copy(id = "other-device-id"))
        for (item in entries) {
            val result = env.repo.prepareNew(yaml(), item.name, null, vaultEntry = item) as PrepareOutcome.Ready
            env.repo.promote(result.prepared, noSelection(result.prepared.config))
        }
        val restored = Env(dir.root).init().repo
        assertEquals(entry.id, restored.index.value.currentId)
        val exported = restored.exportVaultPayload()
        assertEquals(entries.map { it.id }.toSet(), exported.profiles.map { it.id }.toSet())
        assertEquals(1234L, exported.updatedAtMs)
        for (item in entries) {
            assertTrue(restored.prepareNew(yaml(), item.name, null, vaultEntry = item) is PrepareOutcome.Failed)
        }
        assertEquals(2, restored.index.value.profiles.size)
    }

    @Test fun unchangedRulesOnlyPendingRestartAndApply() = runBlocking {
        val sub = SubServer()
        try {
            val root = dir.root
            val env = Env(root).init()
            val expire = System.currentTimeMillis() / 1000L + 20L * 86_400L
            val info1 = userinfo(100L, 10_000L, expire)
            sub.body = yaml()
            sub.header = infoHeader(100L, 10_000L, expire)

            // ---- initial import
            val first = env.repo.prepareNew(sub.body, "我的订阅", sub.url, info1, true)
            assertTrue("initial import should be ready: $first", first is PrepareOutcome.Ready)
            val prepared1 = (first as PrepareOutcome.Ready).prepared
            val id = prepared1.profileId
            assertTrue(prepared1.changes.isEmpty) // first import has no previous revision to diff
            env.repo.promote(prepared1, noSelection(prepared1.config))
            val rev1 = env.repo.index.value.profiles.single().revision
            assertEquals(prepared1.revision, rev1)
            assertNull(env.repo.index.value.profiles.single().lastChanges)
            assertNotNull(env.repo.currentConfig.value)
            val nodeIds = env.repo.currentConfig.value!!.nodes.associate { it.name to it.id }
            assertTrue(nodeIds.keys.containsAll(listOf("香港 01", "日本 01")))

            // ---- same content, new quota metadata: Unchanged refreshes quota/time only
            val info2 = userinfo(200L, 10_000L, expire)
            sub.header = infoHeader(200L, 10_000L, expire)
            val unchanged = env.repo.prepareUpdate(id, null)
            assertTrue("same content should be unchanged: $unchanged", unchanged is PrepareOutcome.Unchanged)
            unchanged as PrepareOutcome.Unchanged
            assertFalse(unchanged.clearsPending)
            assertFalse(unchanged.pendingKept)
            assertEquals(1, sub.requests.get())
            env.repo.markUnchanged(unchanged)
            val afterUnchanged = env.repo.index.value.profiles.single()
            assertEquals(rev1, afterUnchanged.revision)
            assertEquals(info2, afterUnchanged.userinfo)
            assertNotNull(afterUnchanged.lastSuccessAt)
            assertNull(afterUnchanged.lastChanges)
            assertEquals(setOf(rev1), revisionsOf(root, id))

            // ---- rules-only change is a real change; promote prunes the old revision
            sub.body = yaml(rule = "DOMAIN-SUFFIX,new.example.com,DIRECT")
            val info3 = userinfo(300L, 10_000L, expire)
            sub.header = infoHeader(300L, 10_000L, expire)
            val rulesOut = env.repo.prepareUpdate(id, null)
            assertTrue("rule change should be ready: $rulesOut", rulesOut is PrepareOutcome.Ready)
            val prepared2 = (rulesOut as PrepareOutcome.Ready).prepared
            assertEquals(1, prepared2.changes.rulesAdded)
            assertEquals(1, prepared2.changes.rulesRemoved)
            assertEquals(0, prepared2.changes.nodesAdded + prepared2.changes.nodesRemoved + prepared2.changes.nodesChanged)
            assertEquals(rev1, prepared2.baseRevision)
            env.repo.promote(prepared2, noSelection(prepared2.config))
            val rev2 = env.repo.index.value.profiles.single().revision
            assertNotEquals(rev1, rev2)
            val summary2 = env.repo.index.value.profiles.single()
            assertEquals(prepared2.changes, summary2.lastChanges)
            assertEquals(info3, summary2.userinfo)
            assertTrue(env.repo.currentConfig.value!!.rules.any { it.value == "new.example.com" })
            assertEquals(setOf(rev2), revisionsOf(root, id))

            // ---- background update into pending (running revision untouched)
            val info4 = userinfo(400L, 10_000L, expire)
            sub.header = infoHeader(400L, 10_000L, expire)
            sub.body = yaml(rule = "DOMAIN-SUFFIX,pending.example.com,DIRECT")
            val pendingOut = env.repo.prepareUpdate(id, null)
            assertTrue(pendingOut is PrepareOutcome.Ready)
            val prepared3 = (pendingOut as PrepareOutcome.Ready).prepared
            assertEquals(rev2, prepared3.baseRevision)
            assertTrue("pending stage should succeed", env.repo.stagePending(prepared3))
            val staged = env.repo.index.value.profiles.single()
            assertEquals(rev2, staged.revision)
            assertEquals(prepared3.revision, staged.pendingUpdate?.revision)
            assertEquals(prepared3.changes, staged.pendingUpdate?.changes)
            assertEquals(info4, staged.userinfo)
            assertEquals(setOf(rev2, prepared3.revision), revisionsOf(root, id))
            // Post-update cleanup must keep the staged pending revision, not treat it as abandoned.
            env.repo.discardIfUncommitted(prepared3)
            assertEquals(setOf(rev2, prepared3.revision), revisionsOf(root, id))
            assertEquals(prepared3.revision, env.repo.index.value.profiles.single().pendingUpdate?.revision)
            // Running/current config still uses the old rule.
            assertTrue(env.repo.currentConfig.value!!.rules.any { it.value == "new.example.com" })
            assertEquals("new.example.com", env.store.readConfig(id, rev2)!!.rules.first { it.type == "DOMAIN_SUFFIX" }.value)
            // Base revision mismatch refuses to overwrite a moved current revision.
            assertFalse(env.repo.stagePending(prepared3.copy(baseRevision = "stale-rev")))
            assertEquals(prepared3.revision, env.repo.index.value.profiles.single().pendingUpdate?.revision)

            // ---- newer pending replaces the single old pending and cleans its revision
            sub.body = yaml(rule = "DOMAIN-SUFFIX,pending2.example.com,DIRECT")
            val newerOut = env.repo.prepareUpdate(id, null)
            assertTrue(newerOut is PrepareOutcome.Ready)
            val prepared4 = (newerOut as PrepareOutcome.Ready).prepared
            assertEquals(rev2, prepared4.baseRevision)
            assertTrue(prepared4.changes.rulesAdded >= 1)
            assertTrue(env.repo.stagePending(prepared4))
            val staged2 = env.repo.index.value.profiles.single()
            assertEquals(prepared4.revision, staged2.pendingUpdate?.revision)
            assertEquals(setOf(rev2, prepared4.revision), revisionsOf(root, id))
            // Dirty reading helper: only the newest pending is available.
            assertEquals(prepared4.revision, env.repo.loadPending(id)?.pending?.revision)
            assertEquals("pending2.example.com", env.repo.loadPending(id)?.config?.rules?.first { it.type == "DOMAIN_SUFFIX" }?.value)

            // ---- source reverts to current content: pending is cleared, revision untouched
            sub.body = yaml(rule = "DOMAIN-SUFFIX,new.example.com,DIRECT")
            sub.header = infoHeader(500L, 10_000L, expire)
            val revert = env.repo.prepareUpdate(id, null)
            assertTrue("revert to current should be unchanged: $revert", revert is PrepareOutcome.Unchanged)
            revert as PrepareOutcome.Unchanged
            assertTrue(revert.clearsPending)
            env.repo.markUnchanged(revert)
            val cleared = env.repo.index.value.profiles.single()
            assertNull(cleared.pendingUpdate)
            assertEquals(rev2, cleared.revision)
            assertEquals(userinfo(500L, 10_000L, expire), cleared.userinfo)
            assertEquals(setOf(rev2), revisionsOf(root, id))

            // ---- source equals pending: pending is kept, metadata refreshed
            sub.body = yaml(rule = "DOMAIN-SUFFIX,pending2.example.com,DIRECT")
            val stageAgainOut = env.repo.prepareUpdate(id, null)
            assertTrue(stageAgainOut is PrepareOutcome.Ready)
            val prepared5 = (stageAgainOut as PrepareOutcome.Ready).prepared
            assertTrue(env.repo.stagePending(prepared5))
            sub.header = infoHeader(600L, 10_000L, expire)
            val kept = env.repo.prepareUpdate(id, null)
            assertTrue("same as pending should be unchanged: $kept", kept is PrepareOutcome.Unchanged)
            kept as PrepareOutcome.Unchanged
            assertTrue(kept.pendingKept)
            assertFalse(kept.clearsPending)
            env.repo.markUnchanged(kept)
            val stillPending = env.repo.index.value.profiles.single()
            assertEquals(prepared5.revision, stillPending.pendingUpdate?.revision)
            assertEquals(userinfo(600L, 10_000L, expire), stillPending.userinfo)
            assertEquals(rev2, stillPending.revision)

            // ---- promote pending applies atomically and prunes old revision
            assertFalse(env.repo.promotePending(id, "wrong-revision"))
            assertTrue(env.repo.promotePending(id, prepared5.revision))
            val applied = env.repo.index.value.profiles.single()
            assertEquals(prepared5.revision, applied.revision)
            assertNull(applied.pendingUpdate)
            assertEquals(prepared5.changes, applied.lastChanges)
            assertEquals(setOf(prepared5.revision), revisionsOf(root, id))
            assertTrue(env.repo.currentConfig.value!!.rules.any { it.value == "pending2.example.com" })
            assertNull(env.repo.loadPending(id))

            // ---- pending survives a process restart (new repository on same files)
            sub.body = yaml(rule = "DOMAIN-SUFFIX,restart.example.com,DIRECT")
            val restartOut = env.repo.prepareUpdate(id, null)
            assertTrue(restartOut is PrepareOutcome.Ready)
            val prepared6 = (restartOut as PrepareOutcome.Ready).prepared
            assertTrue(env.repo.stagePending(prepared6))

            val restarted = Env(root).init()
            val afterRestart = restarted.repo.index.value.profiles.single()
            assertEquals(prepared5.revision, afterRestart.revision)
            assertEquals(prepared6.revision, afterRestart.pendingUpdate?.revision)
            assertEquals("restart.example.com", restarted.repo.loadPending(id)?.config?.rules?.first { it.type == "DOMAIN_SUFFIX" }?.value)
            // Running config is still the applied revision.
            assertTrue(restarted.repo.currentConfig.value!!.rules.any { it.value == "pending2.example.com" })

            // ---- interrupted cleanup (missing pending revision) is repaired on init
            File(root, "profiles/$id/${prepared6.revision}").deleteRecursively()
            val repaired = Env(root).init()
            val afterRepair = repaired.repo.index.value.profiles.single()
            assertNull(afterRepair.pendingUpdate)
            assertEquals(prepared5.revision, afterRepair.revision)
        } finally {
            sub.close()
        }
    }

    @Test fun pendingReferencesBothRevisionsAndFailureKeepsLastGood() = runBlocking {
        val sub = SubServer()
        try {
            val root = dir.root
            val env = Env(root).init()
            sub.body = yaml()
            val first = env.repo.prepareNew(sub.body, "订阅", sub.url, null, false) as PrepareOutcome.Ready
            val id = first.prepared.profileId
            env.repo.promote(first.prepared, noSelection(first.prepared.config))
            val rev1 = env.repo.index.value.profiles.single().revision

            // Network failure: old revision, index and last success stay untouched.
            val before = env.repo.index.value.profiles.single()
            sub.close()
            val failOut = env.repo.prepareUpdate(id, null)
            assertTrue("network failure should be Failed: $failOut", failOut is PrepareOutcome.Failed)
            assertEquals(before, env.repo.index.value.profiles.single())
            assertEquals(rev1, env.repo.index.value.profiles.single().revision)
            assertNotNull(env.repo.loadCurrent())
        } finally {
            runCatching { sub.close() }
        }
    }

    @Test fun nodePrefsSurviveSubscriptionUpdatesAndDeleteClearsLocalData() = runBlocking {
        val sub = SubServer()
        try {
            val root = dir.root
            val env = Env(root).init()
            sub.body = yaml()
            val first = env.repo.prepareNew(sub.body, "订阅", sub.url, null, false) as PrepareOutcome.Ready
            val id = first.prepared.profileId
            env.repo.promote(first.prepared, noSelection(first.prepared.config))
            val nodes = env.repo.currentConfig.value!!.nodes
            val hkId = nodes.first { it.name == "香港 01" }.id
            val jpId = nodes.first { it.name == "日本 01" }.id

            // Alias/notes are keyed by node id, so they survive reorder + rename in the source.
            assertTrue(env.nodePrefs.setPref(id, hkId, NodePref(alias = "我的香港", favorite = true, pinned = true)))
            env.repo.refreshEffective()
            assertEquals("我的香港", env.repo.currentConfig.value!!.nodes.first { it.id == hkId }.name)

            // Save selections to verify deletion clears per-profile device data.
            env.settings.replaceSelections(id, mapOf("g_default" to jpId))

            sub.body = yaml(nodeA = "香港 重新命名", nodeB = "日本 重新命名", reverse = true, rule = "DOMAIN-SUFFIX,renamed.example.com,DIRECT")
            val upd = env.repo.prepareUpdate(id, null)
            assertTrue(upd is PrepareOutcome.Ready)
            val prepared = (upd as PrepareOutcome.Ready).prepared
            assertEquals(prepared.config.nodes.first { it.id == hkId }.name, "香港 重新命名")
            assertTrue("aliases must not leak into update diff config", prepared.changes.items.none { it.label.contains("我的香港") })
            env.repo.promote(prepared, noSelection(prepared.config))
            // Effective config still shows alias; raw stored revision keeps the subscription name.
            assertEquals("我的香港", env.repo.currentConfig.value!!.nodes.first { it.id == hkId }.name)
            val raw = env.store.readConfig(id, env.repo.index.value.profiles.single().revision)!!
            assertEquals("香港 重新命名", raw.nodes.first { it.id == hkId }.name)
            // Local order/nodes follow the new source order; prefs remain attached to ids.
            assertTrue(env.nodePrefs.pref(id, hkId).favorite)
            assertTrue(env.nodePrefs.pref(id, hkId).pinned)

            // Changing only node prefs later still refreshes effective config without a new revision.
            val revAfter = env.repo.index.value.profiles.single().revision
            env.nodePrefs.setPref(id, hkId, NodePref(alias = "新别名"))
            env.repo.refreshEffective()
            assertEquals("新别名", env.repo.currentConfig.value!!.nodes.first { it.id == hkId }.name)
            assertEquals(revAfter, env.repo.index.value.profiles.single().revision)

            // Deleting the profile clears node prefs and selections, not unrelated profiles/data.
            env.nodePrefs.setPref("other-profile", "n1", NodePref(alias = "保留"))
            env.repo.deleteProfile(id)
            assertTrue(env.repo.index.value.profiles.isEmpty())
            assertNull(env.nodePrefs.state.value.profiles[id])
            assertEquals("保留", env.nodePrefs.pref("other-profile", "n1").alias)
            assertNull(env.settings.current().savedSelections[id])
        } finally {
            sub.close()
        }
    }

    @Test fun updateFromReplacementTextIsImmediateAndRecordsChanges() = runBlocking {
        val sub = SubServer()
        try {
            val env = Env(dir.root).init()
            sub.body = yaml()
            val first = env.repo.prepareNew(sub.body, "本地", null, null, false) as PrepareOutcome.Ready
            val id = first.prepared.profileId
            env.repo.promote(first.prepared, noSelection(first.prepared.config))
            val replacement = yaml(rule = "IP-CIDR,10.0.0.0/8,DIRECT,no-resolve")
            val out = env.repo.prepareUpdate(id, replacement)
            assertTrue(out is PrepareOutcome.Ready)
            val prepared = (out as PrepareOutcome.Ready).prepared
            assertTrue(prepared.changes.rulesAdded >= 1)
            assertEquals(0, sub.requests.get()) // replacement text never hits the network
            env.repo.promote(prepared, noSelection(prepared.config))
            val summary = env.repo.index.value.profiles.single()
            assertEquals(prepared.changes, summary.lastChanges)
            assertTrue(env.repo.currentConfig.value!!.rules.any { it.type == "IP_CIDR" })
        } finally {
            sub.close()
        }
    }

    @Test fun manualRefreshCommitsTheSameContentThatAutoRefreshHadStaged() = runBlocking {
        SubServer().use { sub ->
            val env = Env(dir.root).init()
            val repo = env.repo
            val first = (repo.prepareNew(yaml(), "订阅", sub.url) as PrepareOutcome.Ready).prepared
            val id = first.profileId
            repo.promote(first, noSelection(first.config))
            sub.body = yaml(rule = "DOMAIN-SUFFIX,auto.example.com,DIRECT")
            val stage = (repo.prepareUpdate(id, null) as PrepareOutcome.Ready).prepared
            assertTrue(repo.stagePending(stage))
            assertTrue((repo.prepareUpdate(id, null) as PrepareOutcome.Unchanged).pendingKept)
            val manual = (repo.prepareUpdate(id, null, applyIfPending = true) as PrepareOutcome.Ready).prepared
            repo.promote(manual, noSelection(manual.config))
            assertNull(repo.index.value.profiles.single().pendingUpdate)
            assertEquals(setOf(manual.revision), revisionsOf(dir.root, id))
            assertTrue(repo.currentConfig.value!!.rules.any { it.value == "auto.example.com" })
        }
    }

    @Test fun confirmationSurvivesRestartAndRepeatedManualRefresh() = runBlocking {
        SubServer().use { sub ->
            val repo = Env(dir.root).init().repo
            val first = (repo.prepareNew(yaml(), "订阅", sub.url) as PrepareOutcome.Ready).prepared
            val id = first.profileId
            repo.promote(first, noSelection(first.config))
            sub.interval = 12
            sub.body = yaml().replace("a.example.com", "new.example.com")
            val pending = (repo.prepareUpdate(id, null) as PrepareOutcome.Ready).prepared
            assertTrue(repo.stagePending(pending, requiresConfirmation = true))
            repo.discardIfUncommitted(pending)
            val restarted = Env(dir.root).init().repo
            assertTrue(restarted.loadPending(id)!!.pending.requiresConfirmation)
            assertEquals(12, restarted.loadProfile(id)!!.summary.suggestedIntervalHours)
            assertTrue((restarted.prepareUpdate(id, null, applyIfPending = true) as PrepareOutcome.Unchanged).pendingKept)
            assertFalse(restarted.promotePending(id, pending.revision))
            assertFalse(restarted.promotePending(id, "stale", confirmed = true))
            assertFalse(restarted.clearPending(id, "stale"))
            assertEquals(first.revision, restarted.loadProfile(id)!!.summary.revision)
            assertTrue(restarted.promotePending(id, pending.revision, confirmed = true))
            assertEquals(pending.revision, restarted.loadProfile(id)!!.summary.revision)
        }
    }

    @Test fun freshStatusOverridesStaleNumbersAndLocalErrorsStayActionable() = runBlocking {
        SubServer().use { sub ->
            val repo = Env(dir.root).init().repo
            val first = (repo.prepareNew(yaml(), "订阅", sub.url, userinfo(50, 50, 1), true) as PrepareOutcome.Ready).prepared
            repo.promote(first, noSelection(first.config))
            val id = first.profileId
            sub.header = infoHeader(1, 100, 4_102_444_800L)
            suspend fun reason(body: String): com.wisp.core.model.Diagnostic {
                sub.body = body
                return (repo.prepareUpdate(id, null) as PrepareOutcome.Failed).errors.first()
            }
            assertEquals(Codes.E_SUB_HTML, reason("<html><body>not config</body></html>").code)
            assertEquals(Codes.E_SUB_004, reason("").code)
            val route = reason("""{"outbounds":[{"tag":"P","type":"socks","server":"gw.demo.test","server_port":1080}],"route":{"rules":[{"domain":"shop.demo.test","source_ip_cidr":"10.0.0.0/8","outbound":"P"}]}}""")
            assertTrue(route.message, route.message.contains("source_ip_cidr"))
            repo.updateProfileOptions(id, excludeKeywords = listOf("01"))
            assertEquals(Codes.E_SUB_FILTERED, reason(yaml()).code)
            assertEquals(first.revision, repo.loadProfile(id)!!.summary.revision)
        }
    }

    @Test fun kernelRejectionCarriesNewMetadataWithoutAdvancingRevision() = runBlocking {
        SubServer().use { sub ->
            val env = Env(dir.root).init()
            val repo = env.repo
            val first = (repo.prepareNew(yaml(), "订阅", sub.url, headerAnnounce = "old") as PrepareOutcome.Ready).prepared
            repo.promote(first, noSelection(first.config))
            val id = first.profileId
            env.rejectKernel = true
            sub.header = infoHeader(22, 100, 4_102_444_800L)
            sub.body = yaml(rule = "DOMAIN-SUFFIX,kernel.example.com,DIRECT")
            val failed = repo.prepareUpdate(id, null) as PrepareOutcome.Failed
            assertEquals(Codes.E_CORE_002, failed.errors.first().code)
            assertEquals(id, failed.profileId)
            assertTrue(failed.refreshUserinfo)
            assertTrue(failed.updatedNotices!!.isEmpty())
            repo.updateMetadataOnFailure(id, failed.updatedUserinfo, failed.refreshUserinfo, failed.updatedNotices, failed.webPageUrl)
            val saved = repo.loadProfile(id)!!.summary
            assertEquals(first.revision, saved.revision)
            assertEquals(22L, saved.userinfo?.usedBytes)
            assertTrue(saved.notices.isEmpty())
        }
    }

    @Test fun pendingPreservesNameAndSchemeAndLatePromotionCannotUndoIt() = runBlocking {
        SubServer().use { sub ->
            val repo = Env(dir.root).init().repo
            val first = (repo.prepareNew(yaml(), "订阅", sub.url) as PrepareOutcome.Ready).prepared
            val id = first.profileId
            repo.promote(first, noSelection(first.config))
            sub.body = yaml(rule = "DOMAIN-SUFFIX,pending.example.com,DIRECT")
            val pending = (repo.prepareUpdate(id, null) as PrepareOutcome.Ready).prepared
            assertTrue(repo.stagePending(pending))
            val stale = (repo.prepareUpdate(id, null, applyIfPending = true) as PrepareOutcome.Ready).prepared
            sub.body = yaml()
            val oldResult = repo.prepareUpdate(id, null) as PrepareOutcome.Unchanged
            assertTrue(repo.renameProfile(id, "我的配置"))
            assertTrue(repo.setScheme(id, "smart"))
            assertEquals("我的配置", repo.loadPending(id)!!.config.name)
            assertTrue(repo.promotePending(id, pending.revision))
            assertTrue(runCatching { repo.promote(stale, noSelection(stale.config)) }.isFailure)
            assertTrue(runCatching { repo.markUnchanged(oldResult) }.isFailure)
            assertEquals("我的配置", repo.loadCurrent()!!.config.name)
            assertEquals("smart", repo.loadCurrent()!!.summary.scheme)
            assertEquals(pending.revision, repo.loadCurrent()!!.summary.revision)
        }
    }

    @Test fun onlyNodesWithoutAnyValidRulesDefaultToSmart() = runBlocking {
        val repo = Env(dir.root).init().repo
        suspend fun scheme(text: String): String? =
            (repo.prepareNew(text, "导入", null) as PrepareOutcome.Ready).prepared.scheme
        assertEquals(Scheme.SMART, scheme(yaml().substringBefore("rules:")))
        assertEquals(Scheme.ORIGINAL, scheme(yaml())) // valid domain rule, no explicit MATCH
        assertEquals(Scheme.ORIGINAL, scheme(yaml(rule = "MATCH,DIRECT")))
    }

    @Test fun lanOverrideSurvivesPolicyReloadAndRestoresTheUnmodifiedDefault() = runBlocking {
        val repo = Env(dir.root).init().repo
        val first = (repo.prepareNew(yaml(), "测试", null) as PrepareOutcome.Ready).prepared
        repo.promote(first, noSelection(first.config))
        val profile = requireNotNull(repo.loadCurrent())
        val plan = ResolvedScenePlan(null, null, Scheme.SMART, ProxyMode.RULE)
        val normal = SessionRouting(emptyMap(), plan, "cellular")
        for (override in listOf(true, false)) {
            val base = EffectiveSettings(allowLan = !override, mixedPort = 8070)
            val home = normal.copy(plan = plan.copy(sceneId = "s1", sceneName = "家庭", allowLan = override))
            val state = RunState().withRouting(home, base)
            assertEquals(override, state.appliedEffective?.allowLan)
            assertEquals(override, state.activeSceneLanOverride)
            val edited = home.compile(repo, profile.config, profile.manifest, base,
                policy = ProfilePolicy(), temporaryRules = emptyList(), globalPolicy = ProfilePolicy())
            assertEquals(override, edited.configJson.contains(Compiler.MIXED_TAG))
            assertEquals(!override, normal.compile(repo, profile.config, profile.manifest, base).configJson.contains(Compiler.MIXED_TAG))
            val restored = state.withRouting(normal, base)
            assertNull(restored.activeSceneLanOverride)
            assertEquals(base, restored.appliedEffective)
        }
    }

    @Test fun firstCandidateCompileUsesRemappedBindingsWithoutChangingLastGoodRevision() = runBlocking {
        val env = Env(dir.root).init()
        val first = (env.repo.prepareNew(yaml(), "测试", null) as PrepareOutcome.Ready).prepared
        env.repo.promote(first, noSelection(first.config))
        val profileId = first.profileId
        val old = first.config.nodes.first().id
        val new = "n_renamed"
        val candidate = first.config.copy(
            nodes = first.config.nodes.map { if (it.id == old) it.copy(id = new, name = "新名称") else it },
            groups = first.config.groups.map { group -> group.copy(members = group.members.map { if (it == old) new else it }) },
        )
        val original = PolicyTargets.node(old)
        env.policy.upsertPersonalRule(profileId, PersonalRule("r1", RuleTypes.DOMAIN, "work.test", original))
        env.policy.setAppPolicy(profileId, "com.example.chat", original)
        val set = CustomRuleSet("one", "One", "https://example.org/test", target = original, profileId = profileId)
        val before = env.policy.current()
        assertTrue(env.policy.replaceState(before, before.copy(customRuleSets = listOf(set, set.copy(id = "two", profileId = "other")))))
        assertTrue(env.nodePrefs.setPref(profileId, old, NodePref(alias = "我的节点", favorite = true)))
        val saved = env.policy.current()
        val remap = SettingsResolver.reconcileNodeIdMap(first.config, candidate)
        val route = SessionRouting(emptyMap(), ResolvedScenePlan(null, null, Scheme.SMART, ProxyMode.RULE), "wifi")
        val compiled = route.compile(env.repo, candidate, first.manifest, EffectiveSettings(), remappedNodeIds = remap)
        val entries = requireNotNull(compiled.appliedPolicy).entries
        assertEquals(new, entries.single { it.ruleId == "r1" }.target.tag)
        assertTrue(entries.any { it.target.tag == new && it.source.contains("com.example.chat") })
        assertEquals("我的节点", compiled.appliedConfig.nodes.first { it.id == new }.name)
        assertEquals(saved, env.policy.current())
        assertTrue(env.nodePrefs.pref(profileId, old).favorite)
        assertEquals(first.revision, env.repo.loadProfile(profileId)!!.summary.revision)
        assertTrue(env.policy.migrateNodeIds(profileId, remap))
        val committed = env.policy.current()
        assertEquals(saved.remapNodeIds(profileId, remap), committed)
        assertEquals(PolicyTargets.node(new), committed.customRuleSets.first().target)
        assertEquals(original, committed.customRuleSets.last().target)
    }

    @Test fun switchingSchemeCompilesACandidateWithoutReplacingSavedRules() = runBlocking {
        val repo = Env(dir.root).init().repo
        val first = (repo.prepareNew(yaml(), "测试", null) as PrepareOutcome.Ready).prepared
        repo.promote(first, noSelection(first.config))
        val profile = requireNotNull(repo.loadCurrent())
        suspend fun plan(scheme: String? = null) = repo.compileRuntime(
            profile.config, profile.manifest, com.wisp.core.compile.ProxyMode.RULE,
            com.wisp.core.compile.EffectiveSettings(), emptyMap(), scheme = scheme,
        ).appliedPolicy!!.scheme
        assertEquals(Scheme.ORIGINAL, plan())
        assertEquals(Scheme.SMART, plan(Scheme.SMART))
        assertEquals(Scheme.ORIGINAL, plan())
        assertTrue(repo.setScheme(profile.config.id, Scheme.SMART))
        assertEquals(Scheme.SMART, plan())
        assertEquals(Scheme.SMART, Env(dir.root).init().repo.loadCurrent()!!.summary.scheme)
    }

    @Test fun failedProfileCommitRestoresTargetSelectionAndManagedStrategy() = runBlocking {
        val env = Env(dir.root).init()
        val repo = env.repo
        suspend fun add(name: String) {
            val prepared = (repo.prepareNew(yaml(), name, null) as PrepareOutcome.Ready).prepared
            repo.promote(prepared, noSelection(prepared.config))
        }
        add("甲")
        add("乙")
        val from = requireNotNull(repo.index.value.currentId)
        val id = repo.index.value.profiles.single { it.id != from }.id
        val candidate = requireNotNull(repo.loadProfile(id))
        val group = candidate.config.defaultProxy
        val nodes = candidate.config.nodes
        val old = mapOf(group to nodes.first().id, "another" to "keep")
        env.settings.replaceSelections(id, old)
        val managed = GroupStrategy(GroupStrategy.MODE_FALLBACK, nodes.map { it.id })
        var strategy = managed
        val pick = MemberPick(id, group, nodes.last().id, null, fromProfileId = from)
        suspend fun commit(revision: String) = pick.persist(env.settings, strategy, { strategy = it }) {
            repo.setCurrent(candidate.copy(summary = candidate.summary.copy(revision = revision)), from)
        }
        assertTrue(runCatching { commit("different-revision") }.isFailure)
        assertEquals(from, repo.index.value.currentId)
        assertEquals(from, env.store.readIndex().currentId)
        assertEquals(old, env.settings.current().savedSelections[id])
        assertEquals(managed, strategy)
        assertTrue(runCatching { repo.setCurrent(candidate, "wrong-source") }.isFailure)
        commit(candidate.summary.revision)
        assertEquals(id, repo.currentConfig.value?.id)
        assertEquals(id, env.store.readIndex().currentId)
        assertEquals(old + (group to nodes.last().id), env.settings.current().savedSelections[id])
        assertEquals(GroupStrategy.manual(), strategy)
    }

    @Test fun editedNodeIsNotSelectableAsAppliedUntilTheRuntimeIsRecompiled() = runBlocking {
        val env = Env(dir.root).init()
        val repo = env.repo
        val first = (repo.prepareNew(yaml(), "本地", null) as PrepareOutcome.Ready).prepared
        repo.promote(first, noSelection(first.config))
        val original = requireNotNull(repo.loadCurrent())
        val id = original.config.id
        val nodeId = original.config.nodes.first().id
        suspend fun compile() = repo.compileRuntime(
            original.config, original.manifest, com.wisp.core.compile.ProxyMode.RULE,
            com.wisp.core.compile.EffectiveSettings(), emptyMap(),
        )
        val before = compile()
        env.nodePrefs.setPref(id, nodeId, NodePref(edit = com.wisp.app.data.LocalNodeEdit(port = 8443)))
        val fresh = requireNotNull(repo.loadCurrent()).config
        val pick = MemberPick(id, fresh.defaultProxy, nodeId, com.wisp.app.data.nodeParamHash(fresh.nodes.first()))
        assertNull(pick.invalidReason(fresh, id))
        assertNotNull(pick.invalidReason(before.appliedConfig, id))
        assertNull(pick.invalidReason(compile().appliedConfig, id))
    }
}
