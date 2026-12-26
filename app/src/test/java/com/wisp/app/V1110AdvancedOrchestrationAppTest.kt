package com.wisp.app

import com.wisp.app.corebridge.CoreGroup
import com.wisp.app.data.AppSettings
import com.wisp.app.data.LogStore
import com.wisp.app.data.NodePrefsStore
import com.wisp.app.data.NodeProbeClient
import com.wisp.app.data.NodeTestStore
import com.wisp.app.data.PolicyState
import com.wisp.app.data.PolicyStore
import com.wisp.app.data.PrepareOutcome
import com.wisp.app.data.ProfileRepository
import com.wisp.app.data.ProfileStore
import com.wisp.app.data.ResourceService
import com.wisp.app.data.RuntimeSlot
import com.wisp.app.data.SelectionResult
import com.wisp.app.data.ServiceProbeRoute
import com.wisp.app.data.SettingsPort
import com.wisp.app.data.WispHttp
import com.wisp.app.data.resolveServiceProbe
import com.wisp.app.feature.connections.recordedChainTopology
import com.wisp.app.feature.connections.recordedExit
import com.wisp.app.service.ConnectionUi
import com.wisp.app.service.RunController.ActiveRoutingContext
import com.wisp.app.service.policy.CustomRoutingCoordinator
import com.wisp.app.service.policy.PolicyTransactionCoordinator
import com.wisp.app.service.policy.repairAll
import com.wisp.app.service.selection.GroupSelectionCoordinator
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.AttachedMissingPolicy
import com.wisp.core.policy.AttachedNodeResolution
import com.wisp.core.policy.AttachedNodeResolver
import com.wisp.core.policy.BundledServiceCatalog
import com.wisp.core.policy.ChainHop
import com.wisp.core.policy.ChainHopKind
import com.wisp.core.policy.CustomGroupDef
import com.wisp.core.policy.CustomGroupResolver
import com.wisp.core.policy.CustomGroupStrategy
import com.wisp.core.policy.CustomNodeFilter
import com.wisp.core.policy.CustomNodeRef
import com.wisp.core.policy.LogicalMode
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyEngine
import com.wisp.core.policy.PolicyImportDecisions
import com.wisp.core.policy.PolicyImportMode
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.PolicyTransfer
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.ProxyChainDef
import com.wisp.core.policy.ProxyChainResolver
import com.wisp.core.policy.RuleConditionGroup
import com.wisp.core.policy.RulePredicate
import com.wisp.core.policy.RulePredicateKind
import com.wisp.core.policy.SERVICE_FOLLOW
import com.wisp.core.policy.Scheme
import com.wisp.core.policy.ServicePolicy
import com.wisp.core.policy.SmartPreference
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class V1110AdvancedOrchestrationAppTest {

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

    @Test
    fun policyStore_persistsRemapsAndCleansProxyChainsAcrossProfiles() = runBlocking {
        val dir = temp.newFolder("store-v1110")
        val store = PolicyStore(dir).also { it.initialize() }
        val chain = ProxyChainDef(
            id = "pc_hk_us",
            name = "港美专线",
            front = ChainHop(ChainHopKind.CUSTOM_GROUP, groupId = "cg_hk", cachedLabel = "香港优选"),
            exit = ChainHop(ChainHopKind.NODE, node = CustomNodeRef("sub_b", "us_old", "hash1", "美国原生")),
        )
        assertTrue(store.upsertCustomGroup(CustomGroupDef("cg_hk", "香港优选")))
        assertTrue(store.upsertCustomGroup(CustomGroupDef("cg_ai", "AI 专用", chainIds = listOf("pc_hk_us"))))
        assertTrue(store.upsertProxyChain(chain))
        assertTrue(store.upsertServicePolicy(ServicePolicy("chatgpt", chain.policyTarget)))

        // Node rename remap updates chain hop sourceNodeId cleanly
        assertTrue(store.migrateNodeIds("sub_b", mapOf("us_old" to "us_new")))
        val reloaded = PolicyStore(dir).also { it.initialize() }
        assertEquals("us_new", reloaded.proxyChains().single().exit.node!!.sourceNodeId)

        // Deleting chain cleans custom group chainIds and resets referencing service policy
        assertTrue(reloaded.deleteProxyChain("pc_hk_us"))
        assertTrue(reloaded.proxyChains().isEmpty())
        assertTrue(reloaded.customGroups().first { it.id == "cg_ai" }.chainIds.isEmpty())
        assertEquals(SERVICE_FOLLOW, reloaded.servicePolicies()["chatgpt"]?.target)
    }

    @Test
    fun repositoryAndCoordinator_compileTwoHopChainCompositeRuleAndRollbackOnFailure() = runBlocking {
        val root = temp.newFolder("repo-v1110")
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
            text = "ss://YWVzLTI1Ni1nY206cHc1@hk1.example.com:443#香港%2001\nss://YWVzLTI1Ni1nY206cHcy@hk2.example.com:443#香港%2002",
            requestedName = "中转订阅",
            sourceUrl = null,
        ) as PrepareOutcome.Ready
        repo.promote(p1.prepared, SelectionResult(emptyMap(), emptyList(), false))

        val p2 = repo.prepareNew(
            text = "socks5://alice:pw@us-res.example.com:1080#美国原生",
            requestedName = "落地节点",
            sourceUrl = null,
        ) as PrepareOutcome.Ready
        repo.promote(p2.prepared, SelectionResult(emptyMap(), emptyList(), false))

        val hostId = p1.prepared.profileId
        val sub2Id = p2.prepared.profileId
        val usNode = p2.prepared.config.nodes.single()
        repo.setCurrent(repo.loadProfile(hostId)!!, expectedCurrentId = repo.index.value.currentId)

        val hkGroup = CustomGroupDef("cg_hk", "香港优选", strategy = CustomGroupStrategy.LATENCY, filter = CustomNodeFilter(regions = listOf("香港")))
        val chain = ProxyChainDef(
            id = "pc_hk_us",
            name = "港美专线",
            front = ChainHop(ChainHopKind.CUSTOM_GROUP, groupId = "cg_hk", cachedLabel = "香港优选"),
            exit = ChainHop(
                ChainHopKind.NODE,
                node = CustomNodeRef(sub2Id, usNode.id, AttachedNodeResolver.nodeParamHash(usNode), usNode.name, "落地节点"),
                cachedLabel = usNode.name,
            ),
            onMissing = AttachedMissingPolicy.REJECT,
        )
        val aiGroup = CustomGroupDef("cg_ai", "AI 专用", strategy = CustomGroupStrategy.SMART, smartPreference = SmartPreference.RELIABILITY, dynamicEnabled = false, chainIds = listOf("pc_hk_us"))
        val compRule = PersonalRule(
            id = "r_comp",
            type = RuleTypes.COMPOSITE,
            value = "Chrome 且 github.com",
            target = chain.policyTarget,
            name = "Chrome GitHub",
            composite = RuleConditionGroup(
                mode = LogicalMode.AND,
                predicates = listOf(
                    RulePredicate(RulePredicateKind.PACKAGE_NAME, "com.android.chrome"),
                    RulePredicate(RulePredicateKind.DOMAIN_SUFFIX, "github.com"),
                    RulePredicate(RulePredicateKind.PORT, "443"),
                ),
            ),
        )
        assertTrue(policyStore.upsertCustomGroup(hkGroup))
        assertTrue(policyStore.upsertCustomGroup(aiGroup))
        assertTrue(policyStore.upsertProxyChain(chain))
        assertTrue(policyStore.upsertServicePolicy(ServicePolicy("chatgpt", PolicyTargets.group("cg_ai"))))
        assertTrue(
            policyStore.replaceState(
                policyStore.current(),
                policyStore.current().copy(global = ProfilePolicy(personalRules = listOf(compRule))),
            ),
        )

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
        assertEquals(1, compiled.proxyChains.chains.size)
        assertTrue(compiled.proxyChains.byId("pc_hk_us")!!.available)
        assertEquals(listOf("pc_hk_us"), compiled.customGroups.byId("cg_ai")!!.chainMemberIds)

        val rootJson = Json.parseToJsonElement(compiled.configJson).jsonObject
        val outbounds = rootJson["outbounds"]!!.jsonArray.map { it.jsonObject }
        val chainOut = outbounds.firstOrNull { it["tag"]?.jsonPrimitive?.content == "pc_hk_us" }
        assertNotNull(chainOut)
        assertEquals("cg_hk", chainOut!!["detour"]?.jsonPrimitive?.content)
        val rules = rootJson["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        val logical = rules.firstOrNull { it["type"]?.jsonPrimitive?.content == "logical" }
        assertNotNull(logical)
        assertEquals("pc_hk_us", logical!!["outbound"]?.jsonPrimitive?.content)

        // CustomRoutingCoordinator: rollback on reload failure & source change detection for chains
        val gate = Mutex()
        var reloadOk = false
        var reloads = 0
        val coord = CustomRoutingCoordinator(
            policyStore = policyStore,
            selectConfirmed = { _, _ -> true },
            logStore = LogStore(),
            gate = gate,
            isConnected = { true },
            reloadLocked = { _, commit ->
                reloads++
                if (reloadOk) commit()
                reloadOk
            },
            activeGroup = { compiled.customGroups.byId(it) },
            currentSelection = { null },
            activeChain = { compiled.proxyChains.byId(it) },
        )
        val extraChain = chain.copy(id = "pc_fail", name = "失败链")
        assertFalse(coord.saveProxyChain(extraChain))
        assertEquals(1, policyStore.proxyChains().size)

        reloadOk = true
        val before = reloads
        gate.withLock { coord.onSourceProfileChangedLocked(sub2Id) }
        assertEquals(before + 1, reloads)
    }

    @Test
    fun policyTransactionCoordinator_v3ImportRestoresOrchestrationAndV2ImportPreservesExistingGroups() = runBlocking {
        val dir = temp.newFolder("tx-v1110")
        val policyStore = PolicyStore(dir).also { it.initialize() }
        val usNode = Node("us1", "美国原生", NodeTypes.TROJAN, "us.test", 443, NodeParams(password = "pw"))
        val cfg = WispConfig(
            id = "p1", name = "主力", nodes = listOf(usNode),
            groups = listOf(Group("g_def", "默认", GroupType.SELECT, listOf("us1"))),
            defaultProxy = "g_def",
        )
        val tx = PolicyTransactionCoordinator(
            policyStore = policyStore,
            owner = this,
            host = object : PolicyTransactionCoordinator.Host {
                override fun activeContext(): PolicyTransactionCoordinator.ActiveContext? = null
                override fun canAssignApp(packageName: String) = true
                override fun isCurrent(profileId: String) = profileId == "p1"
                override suspend fun loadConfig(profileId: String) = if (profileId == "p1") cfg else null
                override suspend fun applyCandidate(epoch: Long, profileId: String, affectedPackages: Set<String>, candidateState: PolicyState, commit: suspend () -> Unit): Int? {
                    commit(); return 1
                }
                override fun log(message: String, isWarning: Boolean) = Unit
            },
        )

        // 1. V3 backup with custom group + proxy chain + service policy + composite rule
        val cg = CustomGroupDef("cg_hk", "香港优选", smartPreference = SmartPreference.LOW_LATENCY)
        val ch = ProxyChainDef(
            id = "pc_one", name = "双跳",
            front = ChainHop(ChainHopKind.CUSTOM_GROUP, groupId = "cg_hk"),
            exit = ChainHop(ChainHopKind.NODE, node = CustomNodeRef("p1", "us1", AttachedNodeResolver.nodeParamHash(usNode), "美国原生")),
        )
        val comp = PersonalRule(
            "r1", RuleTypes.COMPOSITE, "GitHub 443", ch.policyTarget, name = "GitHub 443",
            composite = RuleConditionGroup(
                mode = LogicalMode.AND,
                predicates = listOf(
                    RulePredicate(RulePredicateKind.DOMAIN_SUFFIX, "github.com"),
                    RulePredicate(RulePredicateKind.PORT, "443"),
                ),
            ),
        )
        val backupV3 = PolicyTransfer.exportBackup(
            globalPolicy = ProfilePolicy(personalRules = listOf(comp)),
            adSettings = AdSettings(),
            customGroups = listOf(cg),
            servicePolicies = mapOf("chatgpt" to ServicePolicy("chatgpt", ch.policyTarget)),
            proxyChains = listOf(ch),
            allSourceConfigs = listOf(cfg),
        )
        val plan3 = PolicyTransfer.planImport(
            backup = backupV3,
            currentGlobal = policyStore.current().global,
            currentProfile = null,
            currentAdSettings = policyStore.current().adSettings,
            targetConfig = cfg,
            installedPackages = emptySet(),
            appRoutingSupported = true,
            mode = PolicyImportMode.MERGE,
            currentCustomGroups = policyStore.current().customGroups,
            currentServicePolicies = policyStore.current().servicePolicies,
            currentProxyChains = policyStore.current().proxyChains,
            allLocalConfigs = mapOf("p1" to cfg),
        )
        val out3 = tx.importPolicy(plan3, PolicyImportDecisions(), policyStore.current(), cfg)
        assertTrue(out3.message.orEmpty(), out3.ok)
        assertEquals(1, policyStore.customGroups().size)
        assertEquals(1, policyStore.proxyChains().size)
        assertEquals(ch.policyTarget, policyStore.servicePolicies()["chatgpt"]?.target)
        assertTrue(policyStore.current().global.personalRules.single().isComposite)

        // 2. Importing an older v2 backup (without customGroups/proxyChains/servicePolicies) MUST NOT wipe v3 data!
        val v2Backup = PolicyTransfer.parse(
            """{"format":"wisp-policy","version":2,"globalRules":[{"type":"DOMAIN","value":"example.com","target":"DIRECT","enabled":true}]}""",
        ) as com.wisp.core.policy.PolicyParseResult.Ok
        val plan2 = PolicyTransfer.planImport(
            backup = v2Backup.backup,
            currentGlobal = policyStore.current().global,
            currentProfile = null,
            currentAdSettings = policyStore.current().adSettings,
            targetConfig = cfg,
            installedPackages = emptySet(),
            appRoutingSupported = true,
            mode = PolicyImportMode.MERGE,
            currentCustomGroups = policyStore.current().customGroups,
            currentServicePolicies = policyStore.current().servicePolicies,
            currentProxyChains = policyStore.current().proxyChains,
            allLocalConfigs = mapOf("p1" to cfg),
        )
        val out2 = tx.importPolicy(plan2, PolicyImportDecisions(), policyStore.current(), cfg)
        assertTrue(out2.ok)
        assertEquals(1, policyStore.customGroups().size)
        assertEquals(1, policyStore.proxyChains().size)
        assertEquals(ch.policyTarget, policyStore.servicePolicies()["chatgpt"]?.target)
        assertEquals(2, policyStore.current().global.personalRules.size)
    }

    @Test
    fun serviceProbeRoute_resolvesChainTargetThroughCustomGroupToChainOutboundTag() {
        val hk = Node("hk1", "香港 01", NodeTypes.TROJAN, "hk.test", 443, NodeParams(password = "p1"))
        val us = Node("us1", "美国原生", NodeTypes.SOCKS, "us.test", 1080)
        val cfg = WispConfig(
            id = "p1", name = "主力", nodes = listOf(hk, us),
            groups = listOf(Group("g_def", "默认", GroupType.SELECT, listOf("hk1"))),
            defaultProxy = "g_def",
        )
        val hkGroup = CustomGroupDef("cg_hk", "香港", filter = CustomNodeFilter(regions = listOf("香港")))
        val chain = ProxyChainDef(
            "pc_hk_us", "港美专线",
            front = ChainHop(ChainHopKind.CUSTOM_GROUP, groupId = "cg_hk"),
            exit = ChainHop(ChainHopKind.NODE, node = CustomNodeRef("p1", "us1", AttachedNodeResolver.nodeParamHash(us), us.name)),
        )
        val aiGroup = CustomGroupDef("cg_ai", "AI 专线", strategy = CustomGroupStrategy.MANUAL, dynamicEnabled = false, chainIds = listOf("pc_hk_us"))
        val rawGroups = CustomGroupResolver.resolve("p1", cfg, listOf(hkGroup, aiGroup), mapOf("p1" to cfg))
        val chains = ProxyChainResolver.resolve("p1", cfg, listOf(chain), rawGroups, mapOf("p1" to cfg))
        val groups = CustomGroupResolver.attachChains(rawGroups, chains, cfg.defaultProxy)
        val def = BundledServiceCatalog.data.byId("chatgpt")!!
        val full = ProxyChainResolver.injectOutbounds(CustomGroupResolver.injectOutbounds(cfg, groups), chains)
        val ctx = ActiveRoutingContext(
            epoch = 1L, profileId = "p1", profileName = "主力", config = cfg,
            mode = ProxyMode.RULE, scheme = Scheme.SMART, sceneName = null,
            sceneAppOverrides = emptyMap(), selections = emptyMap(),
            kernelGroups = listOf(CoreGroup("cg_ai", GroupType.SELECT, true, "pc_hk_us", false, emptyList())),
            effectiveSettings = EffectiveSettings(),
            appliedPolicy = PolicyEngine.build(
                full, Scheme.SMART,
                servicePolicies = listOf(ServicePolicy(def.id, PolicyTargets.group("cg_ai"))),
                proxyChains = chains,
            ),
            customGroups = groups,
            proxyChains = chains,
        )
        val route = resolveServiceProbe(ctx, PolicyState(), def, SERVICE_FOLLOW) as ServiceProbeRoute.Node
        assertEquals("pc_hk_us", route.tag)
        assertEquals("us1", route.nodeId)
        assertTrue(route.label.contains("港美专线"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun groupSelectionCoordinator_skipsChainExitProbeWhenFrontGroupIsAllDown() = runTest {
        val hk1 = Node("hk1", "香港 1", NodeTypes.TROJAN, "hk1.test", 443, NodeParams(password = "p1"))
        val hk2 = Node("hk2", "香港 2", NodeTypes.TROJAN, "hk2.test", 443, NodeParams(password = "p2"))
        val us1 = Node("us1", "美国 1", NodeTypes.TROJAN, "us1.test", 443, NodeParams(password = "p3"))
        val us2 = Node("us2", "美国 2", NodeTypes.TROJAN, "us2.test", 443, NodeParams(password = "p4"))
        val cfg = WispConfig(
            id = "p1", name = "主力", nodes = listOf(hk1, hk2, us1, us2),
            groups = listOf(Group("g_def", "默认", GroupType.SELECT, listOf("hk1"))),
            defaultProxy = "g_def",
        )
        val hkG = CustomGroupDef("cg_hk", "香港", strategy = CustomGroupStrategy.FALLBACK, filter = CustomNodeFilter(regions = listOf("香港")))
        val usG = CustomGroupDef("cg_us", "美国", strategy = CustomGroupStrategy.FALLBACK, filter = CustomNodeFilter(regions = listOf("美国")))
        val chain = ProxyChainDef(
            "pc_dual", "双组链",
            front = ChainHop(ChainHopKind.CUSTOM_GROUP, groupId = "cg_hk"),
            exit = ChainHop(ChainHopKind.CUSTOM_GROUP, groupId = "cg_us"),
        )
        val rawGroups = CustomGroupResolver.resolve("p1", cfg, listOf(hkG, usG), mapOf("p1" to cfg))
        val chains = ProxyChainResolver.resolve("p1", cfg, listOf(chain), rawGroups, mapOf("p1" to cfg))
        val probedTags = mutableListOf<String>()
        val probe = object : NodeProbeClient {
            override suspend fun testNode(nodeId: String, targets: List<com.wisp.app.data.TestTarget>, timeoutMs: Long): Int? {
                probedTags += nodeId
                return null // Front HK nodes all fail!
            }
        }
        val session = GroupSelectionCoordinator.GroupSession(
            epoch = 1L, profileId = "p1", mode = ProxyMode.RULE, config = cfg,
            kernelGroups = listOf(
                CoreGroup("cg_hk", GroupType.SELECT, true, "hk1", false, emptyList()),
                CoreGroup("pc_dual", GroupType.SELECT, true, chains.byId("pc_dual")!!.exitNodes.first().outboundTag, false, emptyList()),
            ),
            selections = emptyMap(),
            customGroups = rawGroups,
            proxyChains = chains,
        )
        val coord = GroupSelectionCoordinator(
            scope = backgroundScope,
            strategyProvider = { emptyMap() },
            probe = probe,
            host = object : GroupSelectionCoordinator.Host {
                override fun activeSession() = session
                override suspend fun applyRuntimeSelection(epoch: Long, groupId: String, nodeId: String) = true
                override fun recordEvent(message: String, isWarning: Boolean) = Unit
            },
            clock = { testScheduler.currentTime },
            roundIntervalMs = 10_000L,
            backgroundRoundIntervalMs = 10_000L,
            allDownBackoffMs = 10_000L,
        )
        coord.start()
        coord.notifySessionChanged()
        // Round 1 + Round 2 mark cg_hk allDown
        advanceTimeBy(1_000L)
        advanceTimeBy(11_000L)
        assertTrue(coord.uiStates.value["cg_hk"]?.allDown == true)
        val exitTags = chains.byId("pc_dual")!!.exitNodes.map { it.outboundTag }.toSet()
        probedTags.clear()
        // Round 3: since cg_hk is allDown, pc_dual's exit members MUST NOT be probed!
        advanceTimeBy(11_000L)
        assertTrue("Chain exit members should be skipped while front group is allDown", probedTags.none { it in exitTags })
        coord.stop()
    }

    @Test
    fun policyAuditRepairAll_preservesHealthyCustomGroupAndProxyChainRules() {
        val us = Node("us1", "美国原生", NodeTypes.TROJAN, "us.test", 443, NodeParams(password = "p1"))
        val cfg = WispConfig(
            id = "p1", name = "主力", nodes = listOf(us),
            groups = listOf(Group("g_def", "默认", GroupType.SELECT, listOf("us1"))),
            defaultProxy = "g_def",
        )
        val hkGroup = CustomGroupDef("cg_hk", "香港优选")
        val chain = ProxyChainDef(
            id = "pc_hk_us",
            name = "港美专线",
            front = ChainHop(ChainHopKind.CUSTOM_GROUP, groupId = "cg_hk"),
            exit = ChainHop(ChainHopKind.NODE, node = CustomNodeRef("p1", "us1", AttachedNodeResolver.nodeParamHash(us), us.name)),
        )
        val state = PolicyState(
            global = ProfilePolicy(
                personalRules = listOf(
                    PersonalRule("r_chain", RuleTypes.DOMAIN_SUFFIX, "openai.com", chain.policyTarget),
                    PersonalRule("r_group", RuleTypes.DOMAIN_SUFFIX, "github.com", PolicyTargets.group("cg_hk")),
                    PersonalRule("r_broken_chain", RuleTypes.DOMAIN_SUFFIX, "broken.example", PolicyTargets.chain("pc_deleted")),
                ),
            ),
            customGroups = listOf(hkGroup),
            proxyChains = listOf(chain),
        )
        val initial = com.wisp.core.policy.PolicyAuditor.audit(
            cfg, state.policyFor("p1"), state.global, AttachedNodeResolution(), state.customGroups, state.proxyChains,
        )
        assertEquals(1, initial.size)
        assertEquals("r_broken_chain", initial.single().ruleId)

        val repaired = state.repairAll(cfg, initial, AttachedNodeResolution())
        val byId = repaired.global.personalRules.associateBy { it.id }
        assertEquals(chain.policyTarget, byId["r_chain"]?.target)
        assertEquals(PolicyTargets.group("cg_hk"), byId["r_group"]?.target)
        assertEquals(PolicyTargets.PROXY, byId["r_broken_chain"]?.target)
    }

    @Test
    fun connectionTopologyUsesRecordedExitEvenWhenOnlyOutboundIsPresent() {
        val relay = Node("hk", "香港", NodeTypes.TROJAN, "hk.test", 443, NodeParams(password = "a"))
        val us = Node("us", "美国 1", NodeTypes.SOCKS, "us.test", 1080)
        val us2 = us.copy(id = "us2", name = "美国 2", server = "us2.test")
        val cfg = WispConfig(id = "p", name = "Test", nodes = listOf(relay, us, us2),
            groups = listOf(Group("front", "中转", GroupType.SELECT, listOf("hk"))), defaultProxy = "front")
        val sources = mapOf(cfg.id to cfg)
        val group = CustomGroupDef("cg_us", "美国", filter = CustomNodeFilter(regions = listOf("美国")))
        val groups = CustomGroupResolver.resolve(cfg.id, cfg, listOf(group), sources)
        val dual = ProxyChainDef("pc_dual", "双组", ChainHop(ChainHopKind.PROFILE_GROUP, groupId = "front", profileId = cfg.id),
            ChainHop(ChainHopKind.CUSTOM_GROUP, groupId = group.id))
        val single = dual.copy(id = "pc_single", exit = ChainHop(ChainHopKind.NODE,
            node = CustomNodeRef(cfg.id, us.id, AttachedNodeResolver.nodeParamHash(us), us.name)))
        val chains = ProxyChainResolver.resolve(cfg.id, cfg, listOf(dual, single), groups, sources)
        val full = ProxyChainResolver.injectOutbounds(cfg, chains)
        val event = ConnectionUi("id", "test", "tcp", "tls", "", single.id, emptyList(), 0, 0, 0)
        val partial = recordedChainTopology(full, event, chains)!!
        assertEquals(us.name, partial.leafNodeName)
        assertFalse(partial.isLive) // No record of the relay selector's pick.
        val tag = chains.byId(dual.id)!!.exitNodes.single { it.sourceNodeId == us2.id }.outboundTag
        val old = event.copy(outbound = dual.id, chain = listOf("front", relay.id, tag))
        assertEquals(tag, recordedExit(full, old).nodeId)
        assertEquals(tag, recordedChainTopology(full, old, chains)!!.leafNodeId)
        assertTrue(recordedChainTopology(full, old, chains)!!.isLive)
        assertEquals(tag, recordedChainTopology(full, event.copy(outbound = tag), chains)!!.leafNodeId)
        assertEquals(null, recordedChainTopology(full, event.copy(outbound = dual.id), chains))
    }

    @Test
    fun restorePreviewDetectsOrchestrationOnlyChangesAndCountsReplacedItems() {
        val group = CustomGroupDef("cg_test", "Test")
        val backup = PolicyTransfer.exportBackup(ProfilePolicy(), AdSettings(), customGroups = listOf(group))
        val original = PolicyState()
        val plan = PolicyTransfer.planImport(backup, ProfilePolicy(), null, AdSettings(), null, emptySet(), true, PolicyImportMode.MERGE)
        val applied = PolicyTransfer.applyPlan(plan, ProfilePolicy(), null, AdSettings(), PolicyImportDecisions()) { "id" }
        val restored = original.withImport(applied, null)
        assertEquals(original.copy(customGroups = listOf(group)), restored)
        val clear = PolicyTransfer.planImport(backup.copy(customGroups = emptyList()), ProfilePolicy(), null, AdSettings(),
            null, emptySet(), true, PolicyImportMode.REPLACE, currentCustomGroups = restored.customGroups)
        val removal = PolicyTransfer.applyPlan(clear, ProfilePolicy(), null, AdSettings(), PolicyImportDecisions(),
            restored.customGroups, emptyMap(), emptyList()) { "id" }
        assertEquals(1, removal.summary.removedItems)
        assertEquals(original, restored.withImport(removal, null))
    }

    @Test
    fun deletingCustomGroupDisablesDependentProxyChains() {
        val cg = CustomGroupDef("cg_front", "Front")
        val chain = ProxyChainDef(
            id = "pc_dep",
            name = "Dep",
            front = ChainHop(ChainHopKind.CUSTOM_GROUP, groupId = cg.id),
            exit = ChainHop(ChainHopKind.NODE, CustomNodeRef("p_a", "n_1")),
        )
        val state = PolicyState(customGroups = listOf(cg), proxyChains = listOf(chain))
        val after = state.withoutGroup(cg.id)
        assertTrue(after.customGroups.isEmpty())
        assertEquals(1, after.proxyChains.size)
        assertFalse(after.proxyChains.single().enabled)
    }
}
