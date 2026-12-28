package com.wisp.app

import com.wisp.app.corebridge.CoreGroup
import com.wisp.app.data.AppSettings
import com.wisp.app.data.PolicyState
import com.wisp.app.data.ServiceProbeRoute
import com.wisp.app.data.resolveServiceProbe
import com.wisp.app.service.RunController.ActiveRoutingContext
import com.wisp.core.model.Group
import com.wisp.core.model.Node
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.CustomGroupResolver
import com.wisp.core.policy.PolicyEngine
import com.wisp.core.policy.SERVICE_FOLLOW
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import com.wisp.app.data.LogStore
import com.wisp.app.data.NodeDiagnosticsEngine
import com.wisp.app.data.NodePrefsStore
import com.wisp.app.data.NodeProbe
import com.wisp.app.data.NodeTestStore
import com.wisp.app.data.PolicyDataUpdateResult
import com.wisp.app.data.PolicyDataUpdater
import com.wisp.app.data.PolicyStore
import com.wisp.app.data.PrepareOutcome
import com.wisp.app.data.ProbeEndpoint
import com.wisp.app.data.ProbeHttpResponse
import com.wisp.app.data.ProbeOutcome
import com.wisp.app.data.ProbeTransport
import com.wisp.app.data.ProfileRepository
import com.wisp.app.data.ProfileStore
import com.wisp.app.data.ResourceService
import com.wisp.app.data.RuntimeSlot
import com.wisp.app.data.SelectionResult
import com.wisp.app.data.SettingsPort
import com.wisp.app.data.WispHttp
import com.wisp.app.service.policy.CustomRoutingCoordinator
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.GroupType
import com.wisp.core.policy.BundledPolicyData
import com.wisp.core.policy.BundledServiceCatalog
import com.wisp.core.policy.CustomGroupDef
import com.wisp.core.policy.CustomGroupStrategy
import com.wisp.core.policy.CustomNodeFilter
import com.wisp.core.policy.CustomNodeRef
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.Scheme
import com.wisp.core.policy.ServicePolicy
import com.wisp.core.policy.ServiceProbeStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import kotlin.concurrent.thread

class V1100CustomGroupsServicesAndDiagnosticsTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun config(id: String): WispConfig {
        val nodes = listOf("one", "two").map {
            Node(id = it, name = it, type = "trojan", server = "$id-$it.example.org", port = 443)
        }
        return WispConfig(id = id, name = id, nodes = nodes, defaultProxy = "default",
            groups = listOf(Group("default", "default", GroupType.SELECT, nodes.map { it.id })))
    }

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

    @Test
    fun policyStore_persistsCustomGroupsAndServicePoliciesAndCleansOnDelete() = runBlocking {
        val dir = temp.newFolder("policy-v1100")
        val store = PolicyStore(dir)
        store.initialize()

        val cg = CustomGroupDef(
            id = "cg_us_ai",
            name = "AI 专线",
            strategy = CustomGroupStrategy.SMART,
            order = 0,
            filter = CustomNodeFilter(sourceProfileIds = listOf("p1", "p2"), regions = listOf("美国")),
            manualMembers = listOf(CustomNodeRef("p2", "n_us", "h1", "美国 01")),
        )
        assertTrue(store.upsertCustomGroup(cg))
        assertTrue(
            store.upsertServicePolicy(
                ServicePolicy(
                    serviceId = "chatgpt",
                    target = PolicyTargets.group("cg_us_ai"),
                    customAddDomains = listOf("extra.openai.test"),
                    pinnedOnHome = true,
                ),
            ),
        )

        // Reload from disk and verify exact persistence
        val reloaded = PolicyStore(dir)
        reloaded.initialize()
        assertEquals(1, reloaded.customGroups().size)
        assertEquals("AI 专线", reloaded.customGroups().single().name)
        assertEquals(PolicyTargets.group("cg_us_ai"), reloaded.servicePolicies()["chatgpt"]?.target)
        assertTrue(reloaded.servicePolicies()["chatgpt"]?.pinnedOnHome == true)

        // Clearing profile p2 prunes p2 from custom group filters & manual members
        assertTrue(reloaded.clearProfile("p2"))
        val afterPrune = reloaded.customGroups().single()
        assertEquals(listOf("p1"), afterPrune.filter.sourceProfileIds)
        assertTrue(afterPrune.manualMembers.isEmpty())
        assertTrue(reloaded.clearProfile("p1"))
        assertFalse(reloaded.customGroups().single().dynamicEnabled)

        // Deleting custom group safely resets referencing ServicePolicy to SERVICE_FOLLOW
        assertTrue(reloaded.deleteCustomGroup("cg_us_ai"))
        assertTrue(reloaded.customGroups().isEmpty())
        assertEquals(com.wisp.core.policy.SERVICE_FOLLOW, reloaded.servicePolicies()["chatgpt"]?.target)
    }

    @Test
    fun nodeTestStore_mergesSnapshotsPrunesStaleAndMigratesNodeIds() = runBlocking {
        val dir = temp.newFolder("node-tests")
        var now = 1_000_000L
        val store = NodeTestStore(dir, clock = { now })
        store.initialize()

        store.mergeUpdate("p1", "n_old") {
            it.copy(avgLatencyMs = 68, jitterMs = 5, exitIp = "1.2.3.4", exitAsn = "AS13335")
        }
        // Second update preserves earlier exitIp while adding downloadMbps
        store.mergeUpdate("p1", "n_old") { it.copy(downloadMbps = 72.5) }
        val snap = store.snapshot("p1", "n_old")
        assertNotNull(snap)
        assertEquals(68, snap!!.avgLatencyMs)
        assertEquals("1.2.3.4", snap.exitIp)
        assertEquals(72.5, snap.downloadMbps!!, 0.01)

        // Migrate node ID after subscription rename
        assertTrue(store.migrateNodeIds("p1", mapOf("n_old" to "n_new")))
        assertNull(store.snapshot("p1", "n_old"))
        assertEquals(68, store.snapshot("p1", "n_new")?.avgLatencyMs)

        // Stale > 7 days pruned on next load
        now += 8L * 24 * 60 * 60 * 1000
        val freshStore = NodeTestStore(dir, clock = { now })
        freshStore.initialize()
        assertNull(freshStore.snapshot("p1", "n_new"))
    }

    @Test
    fun profileRepository_compilesCrossSubCustomGroupAndServicePolicyEndToEnd() = runBlocking {
        val root = temp.newFolder("repo-v1100")
        val http = WispHttp()
        val store = ProfileStore(root)
        val settings = MemorySettings()
        val nodePrefs = NodePrefsStore(root).also { it.initialize() }
        val policyStore = PolicyStore(root).also { it.initialize() }
        val testStore = NodeTestStore(root).also { it.initialize() }
        val repo = ProfileRepository(
            store = store,
            resources = ResourceService(store, http),
            http = http,
            settingsStore = settings,
            policyStore = policyStore,
            nodePrefs = nodePrefs,
            kernelCheck = {},
            nodeTestStore = testStore,
        )
        repo.initialize()

        val p1 = repo.prepareNew(
            text = """
                ss://YWVzLTI1Ni1nY206cHc1@hk1.example.com:443#香港%2001
                ss://YWVzLTI1Ni1nY206cHcy@jp1.example.com:443#日本%2001
            """.trimIndent(),
            requestedName = "订阅一",
            sourceUrl = null,
        ) as PrepareOutcome.Ready
        repo.promote(p1.prepared, SelectionResult(emptyMap(), emptyList(), false))

        val p2 = repo.prepareNew(
            text = """
                ss://YWVzLTI1Ni1nY206cHcz@us1.example.com:443#美国%2001
                ss://YWVzLTI1Ni1nY206cHc0@us2.example.com:443#美国%2002
            """.trimIndent(),
            requestedName = "订阅二",
            sourceUrl = null,
        ) as PrepareOutcome.Ready
        repo.promote(p2.prepared, SelectionResult(emptyMap(), emptyList(), false))

        val hostId = p1.prepared.profileId
        val sub2Id = p2.prepared.profileId
        repo.setCurrent(repo.loadProfile(hostId)!!, expectedCurrentId = repo.index.value.currentId)

        // Seed NodeTestStore so 美国 02 scores higher (ChatGPT REACHABLE) than 美国 01 (RESTRICTED)
        val us1Id = p2.prepared.config.nodes.first { it.name.contains("01") }.id
        val us2Id = p2.prepared.config.nodes.first { it.name.contains("02") }.id
        testStore.mergeUpdate(sub2Id, us1Id) {
            it.copy(avgLatencyMs = 80, serviceResults = mapOf("chatgpt" to ServiceProbeStatus.RESTRICTED))
        }
        testStore.mergeUpdate(sub2Id, us2Id) {
            it.copy(avgLatencyMs = 110, downloadMbps = 90.0, serviceResults = mapOf("chatgpt" to ServiceProbeStatus.REACHABLE))
        }

        val cg = CustomGroupDef(
            id = "cg_us_ai",
            name = "AI 专线",
            strategy = CustomGroupStrategy.SMART,
            filter = CustomNodeFilter(regions = listOf("美国")),
            probeServiceId = "chatgpt",
        )
        assertTrue(policyStore.upsertCustomGroup(cg))
        assertTrue(policyStore.upsertServicePolicy(ServicePolicy("chatgpt", PolicyTargets.group("cg_us_ai"))))

        val current = repo.loadProfile(hostId)!!
        val compiled = repo.compileRuntime(
            config = current.config,
            manifest = current.manifest,
            mode = ProxyMode.RULE,
            settings = EffectiveSettings(),
            selections = emptyMap(),
            slot = RuntimeSlot.FIRST,
            scheme = Scheme.SMART,
        )
        assertEquals(1, compiled.customGroups.groups.size)
        val resolvedUs = compiled.customGroups.byId("cg_us_ai")!!
        assertEquals(2, resolvedUs.members.size)
        assertEquals(us2Id, resolvedUs.members.first().sourceNodeId)

        val rootJson = Json.parseToJsonElement(compiled.configJson).jsonObject
        val outbounds = rootJson["outbounds"]!!.jsonArray.map { it.jsonObject }
        val cgOut = outbounds.firstOrNull { it["tag"]?.jsonPrimitive?.content == "cg_us_ai" }
        assertNotNull(cgOut)
        assertEquals(resolvedUs.recommendedTag, cgOut!!["default"]?.jsonPrimitive?.content)
        val ruleSetTags = rootJson["route"]!!.jsonObject["rule_set"]!!.jsonArray
            .map { it.jsonObject["tag"]!!.jsonPrimitive.content }
        assertTrue("service-chatgpt" in ruleSetTags)
    }

    @Test
    fun customRoutingCoordinator_rollsBackOnReloadFailureAndGuardsUrlTestSelection() = runBlocking {
        val dir = temp.newFolder("coord-v1100")
        val policyStore = PolicyStore(dir).also { it.initialize() }
        val selectedCalls = mutableListOf<Pair<String, String>>()
        val logs = LogStore()
        var reloadResult = false
        var reloadCount = 0

        val gate = Mutex()
        val cfg = config("sub_a")
        fun active(id: String) = CustomGroupResolver.resolve(cfg.id, cfg, policyStore.customGroups(), mapOf(cfg.id to cfg)).byId(id)
        var confirm = true
        var throws = false
        var concurrentEdit = false
        val coord = CustomRoutingCoordinator(
            policyStore = policyStore,
            selectConfirmed = { g, m ->
                if (throws) error("bridge unavailable")
                selectedCalls += g to m
                confirm
            },
            logStore = logs,
            gate = gate,
            isConnected = { true },
            reloadLocked = { candidate, commit ->
                assertTrue(gate.isLocked)
                reloadCount++
                if (concurrentEdit) policyStore.setAdEnabled(true)
                if (reloadResult) commit()
                if (!reloadResult) assertTrue(candidate != policyStore.current())
                reloadResult
            },
            activeGroup = ::active,
            currentSelection = { "one" },
        )

        // Failed live reload MUST roll back custom group save cleanly
        val cg = CustomGroupDef(id = "cg_smart", name = "智能组", strategy = CustomGroupStrategy.SMART)
        assertFalse(coord.saveCustomGroup(cg))
        assertTrue(policyStore.customGroups().isEmpty())

        // Succeed reload -> saved
        reloadResult = true
        assertTrue(coord.saveCustomGroup(cg))
        assertEquals(1, policyStore.customGroups().size)

        // Select member on SELECT group calls bridge
        assertTrue(coord.selectCustomGroupMember(active("cg_smart")!!, "two"))
        assertEquals(listOf("cg_smart" to "two"), selectedCalls)
        assertNull(policyStore.customGroups().single().selectedNode)

        // URL_TEST group rejects manual selectOutbound call
        assertTrue(coord.saveCustomGroup(CustomGroupDef(id = "cg_lat", name = "延迟组", strategy = CustomGroupStrategy.LATENCY)))
        assertFalse(coord.selectCustomGroupMember(active("cg_lat")!!, "one"))
        assertEquals(1, selectedCalls.size)

        // onSourceProfileChanged reloads only for matching source profile
        val prevReloads = reloadCount
        assertTrue(
            coord.saveCustomGroup(
                CustomGroupDef(
                    id = "cg_only_a",
                    name = "仅 A",
                    strategy = CustomGroupStrategy.MANUAL,
                    filter = CustomNodeFilter(sourceProfileIds = listOf("sub_a")),
                ),
            ),
        )
        assertTrue(coord.deleteCustomGroup("cg_smart"))
        assertTrue(coord.deleteCustomGroup("cg_lat"))
        val countBefore = reloadCount
        withTimeout(2_000) { gate.withLock { coord.onSourceProfileChangedLocked("sub_other") } }
        assertEquals(countBefore, reloadCount)
        withTimeout(2_000) { gate.withLock { coord.onSourceProfileChangedLocked("sub_a") } }
        assertEquals(countBefore + 1, reloadCount)
        assertTrue(reloadCount > prevReloads)

        val manual = active("cg_only_a")!!
        confirm = false
        assertFalse(coord.selectCustomGroupMember(manual, "two"))
        assertNull(policyStore.customGroups().single().selectedNode)
        throws = true
        assertFalse(coord.selectCustomGroupMember(manual, "two"))
        assertNull(policyStore.customGroups().single().selectedNode)
        confirm = true
        throws = false
        assertTrue(coord.selectCustomGroupMember(manual.copy(), "two"))
        assertEquals("two", policyStore.customGroups().single().selectedNode?.sourceNodeId)
        concurrentEdit = true
        assertFalse(coord.saveServicePolicy(cfg.id, ServicePolicy("github", Targets.DIRECT)))
        assertTrue(policyStore.current().adSettings.enabled)
        assertTrue(policyStore.current().servicePolicies.isEmpty())
        assertEquals("two", policyStore.customGroups().single().selectedNode?.sourceNodeId)
    }

    @Test
    fun legacyLocalServicesMigrateOnlyOnceAndNeverBecomeGlobal() = runBlocking {
        val dir = temp.newFolder()
        val store = PolicyStore(dir).also { it.initialize() }
        val legacy = PolicyState(servicePolicies = mapOf(
            "github" to ServicePolicy("github", PolicyTargets.node("one")),
            "youtube" to ServicePolicy("youtube", PolicyTargets.PROXY),
        ))
        assertTrue(store.replaceState(store.current(), legacy))
        store.scopeLegacyServices("A")
        val reopened = PolicyStore(dir).also { it.initialize() }
        reopened.scopeLegacyServices("B")
        assertEquals(PolicyTargets.node("one"), reopened.current().servicePoliciesFor("A")["github"]?.target)
        assertEquals(setOf("youtube"), reopened.current().servicePoliciesFor("B").keys)
    }

    @Test
    fun localServiceOverridesSurviveRenameWithoutAliasingAnotherSubscription() = runBlocking {
        val dir = temp.newFolder()
        val store = PolicyStore(dir).also { it.initialize() }
        assertTrue(store.upsertServicePolicy(ServicePolicy("github", Targets.DIRECT)))
        assertTrue(store.upsertServicePolicy(ServicePolicy("github", PolicyTargets.node("one")), "A"))
        assertTrue(store.upsertServicePolicy(ServicePolicy("youtube", PolicyTargets.group("default")), "A"))
        assertTrue(store.migrateNodeIds("A", mapOf("one" to "new")))
        val reloaded = PolicyStore(dir).also { it.initialize() }
        val state = reloaded.current()
        assertEquals(PolicyTargets.node("new"), state.servicePoliciesFor("A")["github"]?.target)
        assertEquals(Targets.DIRECT, state.activeServicePolicies("B").single().target)
        assertTrue(reloaded.resetServicePolicy("github", "A"))
        assertEquals(Targets.DIRECT, reloaded.current().servicePoliciesFor("A")["github"]?.target)
        assertTrue(reloaded.clearProfile("A"))
        assertTrue(reloaded.current().profileServices.isEmpty())
    }

    @Test
    fun serviceProbeFollowsAppliedRulesAndRequiresLivePicksAcrossNestedGroups() {
        val cfg = config("A")
        val other = config("B")
        val inner = CustomGroupDef("cg_inner", "inner", filter = CustomNodeFilter(sourceProfileIds = listOf("B")))
        val outer = CustomGroupDef("cg_outer", "outer", dynamicEnabled = false, nestedGroupIds = listOf(inner.id))
        val groups = CustomGroupResolver.resolve(cfg.id, cfg, listOf(inner, outer), mapOf("A" to cfg, "B" to other))
        val member = groups.byId(inner.id)!!.members.single { it.sourceNodeId == "two" }
        fun pick(id: String, tag: String) = CoreGroup(id, GroupType.SELECT, true, tag, false, emptyList())
        val def = BundledServiceCatalog.data.byId("github")!!
        val target = PolicyTargets.group(outer.id)
        val ctx = ActiveRoutingContext(1L, cfg.id, cfg.name, cfg, ProxyMode.RULE, Scheme.SMART,
            null, emptyMap(), emptyMap(), listOf(pick(outer.id, inner.id), pick(inner.id, member.outboundTag)),
            EffectiveSettings(), PolicyEngine.build(CustomGroupResolver.injectOutbounds(cfg, groups), Scheme.SMART,
                servicePolicies = listOf(ServicePolicy(def.id, target))), customGroups = groups)
        val state = PolicyState()
        val actual = resolveServiceProbe(ctx, state, def, SERVICE_FOLLOW) as ServiceProbeRoute.Node
        assertEquals("B", actual.profileId)
        assertEquals("two", actual.nodeId)
        assertEquals(member.outboundTag, actual.tag)
        assertTrue(resolveServiceProbe(ctx.copy(kernelGroups = emptyList()), state, def, target) is ServiceProbeRoute.Skip)
        assertTrue(resolveServiceProbe(ctx, state, def, Targets.REJECT) is ServiceProbeRoute.Skip)
        assertEquals(ServiceProbeRoute.Direct, resolveServiceProbe(ctx, state, def, Targets.DIRECT))
        assertTrue(resolveServiceProbe(ctx, state, def, PolicyTargets.PROXY) is ServiceProbeRoute.Skip)
    }

    @Test
    fun testingAnotherServiceDoesNotRenewOldLatencyThroughputOrService() = runBlocking {
        val dir = temp.newFolder()
        var now = 100L
        val store = NodeTestStore(dir) { now }
        store.mergeUpdate("p", "n") { it.copy(avgLatencyMs = 45, downloadMbps = 2.0, udpSupported = true,
            serviceResults = mapOf("a" to ServiceProbeStatus.REACHABLE, "b" to ServiceProbeStatus.REACHABLE)) }
        now += NodeTestStore.RETENTION_MS - 1
        store.mergeUpdate("p", "n", setOf("b")) { it }
        now += 2
        val snap = store.snapshot("p", "n")!!
        assertEquals(setOf("b"), snap.serviceResults.keys)
        assertNull(snap.avgLatencyMs)
        assertNull(snap.downloadMbps)
        assertNull(snap.udpSupported)
        val restarted = NodeTestStore(dir) { now }.also { it.initialize() }
        assertEquals(snap, restarted.snapshot("p", "n"))
    }

    @Test
    fun policyDataUpdater_hotUpdatesOptionalServicesJsonWithSha256AndResetsCleanly() = runBlocking {
        val dir = temp.newFolder("updater-v1100")
        val domesticDomains = (1..120).joinToString("\n") { "suffix:cn$it.example.cn" } + "\n"
        val domesticIps = (1..120).joinToString("\n") { "114.114.${it / 256}.${it % 256}/32" } + "\n"
        val adDomains = (1..120).joinToString("\n") { "suffix:ad$it.example.com" } + "\n"
        val servicesJson = """
            {
              "version": "2026.12.26-ota",
              "services": [
                {"id":"chatgpt","name":"ChatGPT","category":"AI 服务","domainSuffixes":["openai.com","chatgpt.com"],"probeUrl":"https://chatgpt.com"},
                {"id":"claude","name":"Claude","category":"AI 服务","domainSuffixes":["claude.ai"],"probeUrl":"https://claude.ai"},
                {"id":"perplexity","name":"Perplexity","category":"AI 服务","domainSuffixes":["perplexity.ai"],"probeUrl":"https://www.perplexity.ai"},
                {"id":"youtube","name":"YouTube","category":"影音娱乐","domainSuffixes":["youtube.com"],"probeUrl":"https://www.youtube.com"},
                {"id":"github","name":"GitHub","category":"开发与办公","domainSuffixes":["github.com"],"probeUrl":"https://github.com"}
              ]
            }
        """.trimIndent()

        var baseUrl = ""
        var minServices = 6
        val server = startStaticHttpServer { path ->
            when (path) {
                "/manifest.json" -> """
                    {
                      "version": "2026.12.26-ota",
                      "files": [
                        {"name": "domestic_domains.txt", "url": "$baseUrl/domestic_domains.txt", "sha256": "${sha256Hex(domesticDomains)}", "minEntries": 100},
                        {"name": "domestic_ips.txt", "url": "$baseUrl/domestic_ips.txt", "sha256": "${sha256Hex(domesticIps)}", "minEntries": 100},
                        {"name": "ad_domains.txt", "url": "$baseUrl/ad_domains.txt", "sha256": "${sha256Hex(adDomains)}", "minEntries": 100},
                        {"name": "services.json", "url": "$baseUrl/services.json", "sha256": "${sha256Hex(servicesJson)}", "minEntries": $minServices}
                      ]
                    }
                """.trimIndent()
                "/domestic_domains.txt" -> domesticDomains
                "/domestic_ips.txt" -> domesticIps
                "/ad_domains.txt" -> adDomains
                "/services.json" -> servicesJson
                else -> null
            }
        }
        try {
            baseUrl = "http://127.0.0.1:${server.localPort}"
            val updater = PolicyDataUpdater(
                filesDir = dir,
                manifestUrls = listOf("$baseUrl/manifest.json"),
                onDataApplied = { true },
            )
            updater.initialize()
            assertTrue(updater.checkAndUpdate() is PolicyDataUpdateResult.Error)
            assertFalse(BundledPolicyData.isOverridden)
            assertFalse(dir.resolve("policy_data/meta.json").exists())
            assertEquals(18, BundledServiceCatalog.data.services.size)
            minServices = 5
            val res = updater.checkAndUpdate()
            assertTrue("Expected Updated result, got: $res", res is PolicyDataUpdateResult.Updated)
            assertEquals(5, BundledServiceCatalog.data.services.size)
            assertNotNull(BundledServiceCatalog.data.byId("perplexity"))
            assertEquals(5, updater.state.value.servicesCount)

            BundledServiceCatalog.clearOverride()
            updater.initialize()
            assertEquals(5, BundledServiceCatalog.data.services.size)
            dir.resolve("policy_data").walkTopDown().single { it.name == "services.json" }.writeText("{}")
            updater.initialize()
            assertFalse(BundledPolicyData.isOverridden)
            assertEquals(18, BundledServiceCatalog.data.services.size)
            updater.resetToBundled()
            assertEquals(18, BundledServiceCatalog.data.services.size)
            assertNull(BundledServiceCatalog.data.byId("perplexity"))
            assertEquals(18, updater.state.value.servicesCount)
        } finally {
            BundledServiceCatalog.clearOverride()
            BundledPolicyData.clearOverride()
            runCatching { server.close() }
        }
    }

    @Test
    fun downloadDeadlineIncludesWaitingForTheProbeSlotAndAllRetries() = runBlocking {
        var calls = 0
        val transport = object : ProbeTransport {
            override suspend fun <T> withNode(nodeId: String, block: suspend (ProbeEndpoint) -> T): T {
                calls++
                kotlinx.coroutines.awaitCancellation()
            }
        }
        val store = NodeTestStore(temp.newFolder())
        val engine = NodeDiagnosticsEngine(NodeProbe(transport), transport, store)
        val result = withTimeout(2_000L) {
            engine.runDownloadSpeedTest("A", "one", "one", maxDurationMs = 100L,
                urls = listOf("https://a.example.org", "https://b.example.org"))
        }
        assertNull(result)
        assertEquals(1, calls)
        assertNull(store.snapshot("A", "one"))
    }

    @Test
    fun nodeDiagnosticsEngine_pureMathClassificationParsingAndLoopbackSpeedAndUdpProbes() = runBlocking {
        // 1. Burst stats
        val statsOk = NodeDiagnosticsEngine.computeBurstStats(listOf(100, 120, 110), 3)
        assertEquals(110, statsOk.avgMs)
        assertEquals(100, statsOk.minMs)
        assertEquals(120, statsOk.maxMs)
        assertEquals(7, statsOk.jitterMs)
        assertEquals(0, statsOk.lossPercent)

        val statsPartial = NodeDiagnosticsEngine.computeBurstStats(listOf(80, 100), 3)
        assertEquals(90, statsPartial.avgMs)
        assertEquals(33, statsPartial.lossPercent)

        val statsDead = NodeDiagnosticsEngine.computeBurstStats(emptyList(), 3)
        assertNull(statsDead.avgMs)
        assertEquals(100, statsDead.lossPercent)

        // 2. Service outcome classification
        assertEquals(
            ServiceProbeStatus.REACHABLE,
            NodeDiagnosticsEngine.classifyServiceOutcome(ProbeOutcome.Ok(ProbeHttpResponse(200, emptyMap(), "<html>ok</html>", 50L))),
        )
        assertEquals(
            ServiceProbeStatus.RESTRICTED,
            NodeDiagnosticsEngine.classifyServiceOutcome(ProbeOutcome.Ok(ProbeHttpResponse(403, emptyMap(), "Forbidden", 50L))),
        )
        assertEquals(
            ServiceProbeStatus.RESTRICTED,
            NodeDiagnosticsEngine.classifyServiceOutcome(
                ProbeOutcome.Ok(ProbeHttpResponse(200, emptyMap(), "Sorry, ChatGPT is not available in your country", 50L)),
            ),
        )
        assertEquals(
            ServiceProbeStatus.RESTRICTED,
            NodeDiagnosticsEngine.classifyServiceOutcome(
                ProbeOutcome.Ok(ProbeHttpResponse(200, mapOf("cf-mitigated" to "challenge"), "challenge", 50L)),
            ),
        )
        assertEquals(
            ServiceProbeStatus.UNREACHABLE,
            NodeDiagnosticsEngine.classifyServiceOutcome(ProbeOutcome.Failed("超时")),
        )

        // 3. Exit details JSON parsing
        val store = NodeTestStore(temp.newFolder("diag-store")).also { it.initialize() }
        val dummyTransport = object : ProbeTransport {
            override suspend fun <T> withNode(nodeId: String, block: suspend (ProbeEndpoint) -> T): T =
                error("not used")
        }
        val dummyEngine = NodeDiagnosticsEngine(NodeProbe(dummyTransport), dummyTransport, store)
        val parsed = dummyEngine.parseExitDetailsJson(
            """
            {
              "success": true,
              "ip": "203.0.113.42",
              "country_code": "JP",
              "country": "Japan",
              "city": "Tokyo",
              "connection": {"asn": 13335, "isp": "Cloudflare, Inc."}
            }
            """.trimIndent(),
        )
        assertNotNull(parsed)
        assertEquals("203.0.113.42", parsed!!.ip)
        assertEquals("Japan Tokyo", parsed.region)
        assertEquals("AS13335", parsed.asn)
        assertEquals("Cloudflare, Inc.", parsed.isp)

        // 4. Real loopback SOCKS5 download speed test (bounded at 256 KB) + real SOCKS5 UDP ASSOCIATE DNS test
        val httpPayloadServer = startPayloadHttpServer(totalBytes = 1024 * 1024)
        val udpDnsServer = startMockUdpDnsServer()
        val socks5Server = startMockSocks5Server(user = "u_wisp", pass = "p_wisp")
        try {
            val endpoint = ProbeEndpoint(socks5Server.localPort, "u_wisp", "p_wisp")
            val transport = object : ProbeTransport {
                override suspend fun <T> withNode(nodeId: String, block: suspend (ProbeEndpoint) -> T): T =
                    block(endpoint)
            }
            val engine = NodeDiagnosticsEngine(NodeProbe(transport), transport, store)

            val mbps = engine.runDownloadSpeedTest(
                profileId = "p1",
                nodeId = "n1",
                outboundTag = "n1",
                maxBytes = 256 * 1024L,
                maxDurationMs = 4_000L,
                urls = listOf("http://127.0.0.1:${httpPayloadServer.localPort}/test.bin"),
            )
            assertNotNull("Expected positive loopback download speed", mbps)
            assertTrue(mbps!! > 0.0)
            assertEquals(mbps, store.snapshot("p1", "n1")?.downloadMbps!!, 0.001)

            // The short first body leaves <32 KiB for the second attempt, not a fresh cap.
            startPayloadHttpServer(20 * 1024).use { short ->
                assertNull(engine.runDownloadSpeedTest("p1", "n1", "n1", maxBytes = 48 * 1024L,
                    urls = listOf("http://127.0.0.1:${short.localPort}/short", "http://127.0.0.1:${httpPayloadServer.localPort}/long")))
                assertEquals(mbps, store.snapshot("p1", "n1")?.downloadMbps!!, 0.001)
            }
            val udpOk = engine.runUdpRelayProbe(
                profileId = "p1",
                nodeId = "n1",
                outboundTag = "n1",
                timeoutMs = 3_000L,
                dnsTargetIpv4 = byteArrayOf(127, 0, 0, 1),
                dnsTargetPort = udpDnsServer.localPort,
            )
            assertTrue("Expected real RFC 1928 SOCKS5 UDP ASSOCIATE DNS check to succeed", udpOk)
            assertEquals(true, store.snapshot("p1", "n1")?.udpSupported)
        } finally {
            runCatching { socks5Server.close() }
            runCatching { httpPayloadServer.close() }
            runCatching { udpDnsServer.close() }
        }
    }

    private fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun startStaticHttpServer(resolver: (String) -> String?): ServerSocket {
        val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true, name = "v1100-static-http") {
            while (!ss.isClosed) {
                val sock = runCatching { ss.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { s ->
                        val br = s.getInputStream().bufferedReader()
                        val reqLine = br.readLine() ?: return@use
                        val path = reqLine.split(' ').getOrNull(1) ?: "/"
                        while (true) {
                            val line = br.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val body = resolver(path)
                        val out = s.getOutputStream()
                        if (body != null) {
                            val bytes = body.toByteArray(Charsets.UTF_8)
                            out.write("HTTP/1.1 200 OK\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            out.write(bytes)
                        } else {
                            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        }
                        out.flush()
                    }
                }
            }
        }
        return ss
    }

    private fun startPayloadHttpServer(totalBytes: Int): ServerSocket {
        val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val chunk = ByteArray(16 * 1024) { 0x41 }
        thread(isDaemon = true, name = "v1100-payload-http") {
            while (!ss.isClosed) {
                val sock = runCatching { ss.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { s ->
                        val br = s.getInputStream().bufferedReader()
                        br.readLine() ?: return@use
                        while (true) {
                            val line = br.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val out = s.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Length: $totalBytes\r\nConnection: close\r\n\r\n".toByteArray())
                        var sent = 0
                        while (sent < totalBytes) {
                            val n = minOf(chunk.size, totalBytes - sent)
                            runCatching { out.write(chunk, 0, n) }.onFailure { return@use }
                            sent += n
                        }
                        runCatching { out.flush() }
                    }
                }
            }
        }
        return ss
    }

    private fun startMockUdpDnsServer(): DatagramSocket {
        val ds = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true, name = "v1100-mock-dns") {
            val buf = ByteArray(512)
            while (!ds.isClosed) {
                val pkt = DatagramPacket(buf, buf.size)
                val ok = runCatching { ds.receive(pkt) }.isSuccess
                if (!ok) break
                if (pkt.length >= 12) {
                    val reply = ByteArray(pkt.length)
                    System.arraycopy(pkt.data, 0, reply, 0, pkt.length)
                    reply[2] = (reply[2].toInt() or 0x80).toByte() // QR = 1 (response)
                    ds.send(DatagramPacket(reply, reply.size, pkt.address, pkt.port))
                }
            }
        }
        return ds
    }

    /** Minimal RFC 1928 + RFC 1929 SOCKS5 server supporting TCP CONNECT and UDP ASSOCIATE for loopback tests. */
    private fun startMockSocks5Server(user: String, pass: String): ServerSocket {
        val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true, name = "v1100-mock-socks5") {
            while (!ss.isClosed) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    client.use { cSock ->
                        val inp = BufferedInputStream(cSock.getInputStream())
                        val out = cSock.getOutputStream()
                        val ver = inp.read()
                        val nMethods = inp.read()
                        if (ver != 5 || nMethods <= 0) return@use
                        repeat(nMethods) { inp.read() }
                        out.write(byteArrayOf(5, 2)) // username/password auth
                        out.flush()

                        // RFC 1929 auth
                        val authVer = inp.read()
                        val uLen = inp.read()
                        val uBytes = ByteArray(uLen).also { readFull(inp, it) }
                        val pLen = inp.read()
                        val pBytes = ByteArray(pLen).also { readFull(inp, it) }
                        if (authVer != 1 || String(uBytes) != user || String(pBytes) != pass) {
                            out.write(byteArrayOf(1, 1))
                            out.flush()
                            return@use
                        }
                        out.write(byteArrayOf(1, 0))
                        out.flush()

                        // Request
                        val rHead = ByteArray(4).also { readFull(inp, it) }
                        val cmd = rHead[1].toInt() and 0xFF
                        val atyp = rHead[3].toInt() and 0xFF
                        val dstHost = when (atyp) {
                            1 -> InetAddress.getByAddress(ByteArray(4).also { readFull(inp, it) }).hostAddress!!
                            3 -> {
                                val l = inp.read()
                                String(ByteArray(l).also { readFull(inp, it) })
                            }
                            else -> return@use
                        }
                        val portB = ByteArray(2).also { readFull(inp, it) }
                        val dstPort = ((portB[0].toInt() and 0xFF) shl 8) or (portB[1].toInt() and 0xFF)

                        if (cmd == 1) {
                            val remote = Socket(dstHost, dstPort)
                            remote.use { rSock ->
                                out.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 0))
                                out.flush()
                                val t1 = thread(isDaemon = true) { pipe(inp, rSock.getOutputStream()) }
                                pipe(rSock.getInputStream(), out)
                                t1.join(1000)
                            }
                        } else if (cmd == 3) {
                            val relay = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
                            relay.soTimeout = 3000
                            val rPort = relay.localPort
                            out.write(
                                byteArrayOf(
                                    5, 0, 0, 1, 127, 0, 0, 1,
                                    ((rPort ushr 8) and 0xFF).toByte(),
                                    (rPort and 0xFF).toByte(),
                                ),
                            )
                            out.flush()
                            relay.use { ds ->
                                val buf = ByteArray(1024)
                                val pkt = DatagramPacket(buf, buf.size)
                                runCatching { ds.receive(pkt) }.onSuccess {
                                    if (pkt.length > 10 && buf[3].toInt() == 1) {
                                        val targetIp = InetAddress.getByAddress(buf.copyOfRange(4, 8))
                                        val targetPort = ((buf[8].toInt() and 0xFF) shl 8) or (buf[9].toInt() and 0xFF)
                                        val payload = buf.copyOfRange(10, pkt.length)
                                        DatagramSocket().use { fwd ->
                                            fwd.soTimeout = 2000
                                            fwd.send(DatagramPacket(payload, payload.size, targetIp, targetPort))
                                            val rBuf = ByteArray(512)
                                            val rPkt = DatagramPacket(rBuf, rBuf.size)
                                            fwd.receive(rPkt)
                                            val wrapped = ByteArrayOutputStream().apply {
                                                write(buf.copyOfRange(0, 10))
                                                write(rPkt.data, 0, rPkt.length)
                                            }.toByteArray()
                                            ds.send(DatagramPacket(wrapped, wrapped.size, pkt.address, pkt.port))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return ss
    }

    private fun readFull(inp: InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val r = inp.read(buf, off, buf.size - off)
            if (r < 0) throw java.io.EOFException()
            off += r
        }
    }

    private fun pipe(inp: InputStream, out: OutputStream) {
        val buf = ByteArray(8192)
        runCatching {
            while (true) {
                val r = inp.read(buf)
                if (r < 0) break
                out.write(buf, 0, r)
                out.flush()
            }
        }
    }
}
