package com.wisp.core

import com.wisp.core.compile.Compiler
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
import com.wisp.core.policy.AttachedNodeResolver
import com.wisp.core.policy.AuditIssueKind
import com.wisp.core.policy.BundledServiceCatalog
import com.wisp.core.policy.CustomGroupDef
import com.wisp.core.policy.CustomGroupResolver
import com.wisp.core.policy.CustomGroupStrategy
import com.wisp.core.policy.CustomNodeFilter
import com.wisp.core.policy.CustomNodeRef
import com.wisp.core.policy.NodePerformanceSnapshot
import com.wisp.core.policy.NodeRegion
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyAuditor
import com.wisp.core.policy.PolicyEngine
import com.wisp.core.policy.PolicyLayer
import com.wisp.core.policy.PolicyQuery
import com.wisp.core.policy.PolicyQueryInput
import com.wisp.core.policy.PolicyScope
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.Scheme
import com.wisp.core.policy.ServiceCatalogData
import com.wisp.core.policy.ServiceDefinition
import com.wisp.core.policy.ServicePolicy
import com.wisp.core.policy.ServiceProbeStatus
import com.wisp.core.policy.ServiceRuleResolver
import com.wisp.core.policy.SmartNodeScorer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class V1100CustomGroupsAndServicesTest {

    private fun node(
        id: String,
        name: String,
        server: String,
        type: String = NodeTypes.SHADOWSOCKS,
        port: Int = 443,
    ) = Node(
        id = id,
        name = name,
        type = type,
        server = server,
        port = port,
        params = when (type) {
            NodeTypes.VLESS -> NodeParams(uuid = "11111111-1111-1111-1111-111111111111")
            NodeTypes.TROJAN -> NodeParams(password = "trojan-$server")
            else -> NodeParams(method = "aes-256-gcm", password = "pw-$server")
        },
    )

    private fun multiSubFixtures(): Pair<WispConfig, Map<String, WispConfig>> {
        val subA = WispConfig(
            id = "sub_a",
            name = "订阅 A",
            nodes = listOf(
                node("a_hk1", "香港 01 IEPL", "hk1.a.example.com", NodeTypes.VLESS),
                node("a_jp1", "日本 01 东京", "jp1.a.example.com", NodeTypes.SHADOWSOCKS),
                node("a_jp2", "日本 02 高倍率", "jp2.a.example.com", NodeTypes.SHADOWSOCKS),
            ),
            groups = listOf(Group("g_default", "默认代理", GroupType.SELECT, listOf("a_hk1", "a_jp1", "a_jp2"))),
            defaultProxy = "g_default",
        )
        val subB = WispConfig(
            id = "sub_b",
            name = "订阅 B",
            nodes = listOf(
                node("b_hk1", "HK 02 BGP", "hk2.b.example.com", NodeTypes.TROJAN),
                node("b_us1", "美国 01 洛杉矶", "us1.b.example.com", NodeTypes.VLESS),
                node("b_sg1", "新加坡 01", "sg1.b.example.com", NodeTypes.SHADOWSOCKS),
            ),
            groups = listOf(Group("g_default", "默认代理", GroupType.SELECT, listOf("b_hk1", "b_us1", "b_sg1"))),
            defaultProxy = "g_default",
        )
        val subC = WispConfig(
            id = "sub_c",
            name = "高质量专线",
            nodes = listOf(
                node("c_us1", "美国 专线 AI", "us-ai.c.example.com", NodeTypes.VLESS),
                node("c_jp1", "日本 专线 01", "jp-pro.c.example.com", NodeTypes.VLESS),
            ),
            groups = listOf(Group("g_default", "默认代理", GroupType.SELECT, listOf("c_us1", "c_jp1"))),
            defaultProxy = "g_default",
        )
        return subA to mapOf("sub_a" to subA, "sub_b" to subB, "sub_c" to subC)
    }

    @Test
    fun manualSelectionUsesSourceIdentityWhenHostSwitchesAndNodeIsRenamed() {
        val (a, sources) = multiSubFixtures()
        val b = sources.getValue("sub_b")
        val def = CustomGroupDef("cg_fixed", "固定", strategy = CustomGroupStrategy.MANUAL)
        fun resolve(host: WispConfig, group: CustomGroupDef, all: Map<String, WispConfig> = sources) =
            CustomGroupResolver.resolve(host.id, host, listOf(group), all).groups.single()
        val member = resolve(a, def).members.single { it.sourceNodeId == "b_us1" }
        val fixed = def.copy(selectedNode = member.reference())
        assertEquals("b_us1", resolve(b, fixed).recommendedTag)
        assertEquals(member.outboundTag, resolve(a, fixed).recommendedTag)
        assertEquals("b_us1", resolve(b, def.copy(selectedMemberTag = member.outboundTag)).recommendedTag)
        val renamed = b.copy(nodes = b.nodes.map { if (it.id == "b_us1") it.copy(id = "new", name = "US") else it })
        assertEquals("new", resolve(renamed, fixed, sources + (b.id to renamed)).recommendedTag)
    }

    @Test
    fun nodeRegionClassifier_identifiesCanonicalRegionsCleanly() {
        assertEquals("香港", NodeRegion.classify("HK 01 IEPL"))
        assertEquals("日本", NodeRegion.classify("Tokyo 02"))
        assertEquals("新加坡", NodeRegion.classify("SG-BGP-01"))
        assertEquals("美国", NodeRegion.classify("Los Angeles 家宽"))
        assertEquals("台湾", NodeRegion.classify("台北 01"))
        assertEquals("英国", NodeRegion.classify("London UK"))
        assertEquals("德国", NodeRegion.classify("Frankfurt DE"))
        assertEquals("其他", NodeRegion.classify("Home Lab Server"))
    }

    @Test
    fun customGroupResolver_aggregatesAcrossSubscriptionsWithFiltersAndIsolatesOutbounds() {
        val (host, sources) = multiSubFixtures()
        val names = sources.mapValues { it.value.name }

        val hkAll = CustomGroupDef(
            id = "cg_hk_all",
            name = "香港优选",
            strategy = CustomGroupStrategy.LATENCY,
            filter = CustomNodeFilter(regions = listOf("香港")),
        )
        val usVless = CustomGroupDef(
            id = "cg_us_ai",
            name = "AI 专线",
            strategy = CustomGroupStrategy.SMART,
            filter = CustomNodeFilter(
                sourceProfileIds = listOf("sub_b", "sub_c"),
                regions = listOf("美国"),
                protocols = listOf(NodeTypes.VLESS),
            ),
            probeServiceId = "chatgpt",
        )
        val jpClean = CustomGroupDef(
            id = "cg_jp_clean",
            name = "日本影音",
            strategy = CustomGroupStrategy.FALLBACK,
            filter = CustomNodeFilter(
                regions = listOf("日本"),
                excludeKeywords = listOf("高倍率"),
                nameRegex = ".*01.*",
            ),
        )

        val perf = mapOf(
            "sub_b|b_us1" to NodePerformanceSnapshot(
                profileId = "sub_b", nodeId = "b_us1", avgLatencyMs = 95, jitterMs = 4, lossPercent = 0,
                serviceResults = mapOf("chatgpt" to ServiceProbeStatus.RESTRICTED),
            ),
            "sub_c|c_us1" to NodePerformanceSnapshot(
                profileId = "sub_c", nodeId = "c_us1", avgLatencyMs = 140, jitterMs = 6, lossPercent = 0,
                downloadMbps = 85.0,
                serviceResults = mapOf("chatgpt" to ServiceProbeStatus.REACHABLE),
            ),
        )

        val res = CustomGroupResolver.resolve(
            hostProfileId = host.id,
            hostConfig = host,
            customGroups = listOf(hkAll, usVless, jpClean),
            sourceConfigs = sources,
            sourceNames = names,
            perfByKey = perf,
        )

        // 1. HK group merges host sub_a (direct ID a_hk1) + sub_b (ephemeral cgn:* tag) and compiles as URL_TEST
        val gHk = res.byId("cg_hk_all")!!
        assertEquals(2, gHk.members.size)
        assertEquals(GroupType.URL_TEST, gHk.compiledGroup.type)
        assertTrue(gHk.members.any { it.sourceProfileId == "sub_a" && it.outboundTag == "a_hk1" })
        assertTrue(gHk.members.any { it.sourceProfileId == "sub_b" && it.outboundTag.startsWith("cgn:") })

        // 2. US AI group uses SmartNodeScorer: REACHABLE c_us1 (140ms) MUST beat RESTRICTED b_us1 (95ms)!
        val gUs = res.byId("cg_us_ai")!!
        assertEquals(2, gUs.members.size)
        assertEquals(GroupType.SELECT, gUs.compiledGroup.type)
        assertEquals("c_us1", gUs.members.first().sourceNodeId)
        assertEquals(gUs.members.first().outboundTag, gUs.recommendedTag)

        // 3. JP group excludes "高倍率" and keeps regex ".*01.*" from both sub_a and sub_c
        val gJp = res.byId("cg_jp_clean")!!
        assertEquals(listOf("a_jp1", "c_jp1"), gJp.members.map { it.sourceNodeId })

        // 4. Only matched foreign nodes are emitted as injectedNodes; unrelated sg1 is NOT copied!
        val extraServers = res.injectedNodes.map { it.server }.toSet()
        assertTrue("hk2.b.example.com" in extraServers)
        assertTrue("us1.b.example.com" in extraServers)
        assertTrue("us-ai.c.example.com" in extraServers)
        assertTrue("jp-pro.c.example.com" in extraServers)
        assertFalse("sg1.b.example.com" in extraServers)
        assertFalse("hk1.a.example.com" in extraServers) // host node is already in host config
    }

    @Test
    fun customGroupResolver_handlesNestedGroupsCyclesEmptyFallbackInvalidRegexAndParamHashRename() {
        val (host, sources) = multiSubFixtures()
        val origUs = sources.getValue("sub_b").nodes.first { it.id == "b_us1" }
        val hash = AttachedNodeResolver.nodeParamHash(origUs)

        // Rename node ID in sub_b while keeping server/port/params identical
        val updatedSubB = sources.getValue("sub_b").copy(
            nodes = sources.getValue("sub_b").nodes.map {
                if (it.id == "b_us1") it.copy(id = "b_us_renamed", name = "美国新名字") else it
            },
        )
        val updatedSources = sources + ("sub_b" to updatedSubB)

        val manualRenamed = CustomGroupDef(
            id = "cg_manual",
            name = "固定美国",
            strategy = CustomGroupStrategy.MANUAL,
            dynamicEnabled = false,
            manualMembers = listOf(CustomNodeRef("sub_b", "b_us1", hash, "美国 01 洛杉矶")),
        )
        val emptyBadRegex = CustomGroupDef(
            id = "cg_empty",
            name = "无匹配组",
            strategy = CustomGroupStrategy.LATENCY,
            filter = CustomNodeFilter(regions = listOf("韩国"), nameRegex = "[unclosed"),
        )
        val cycleA = CustomGroupDef(
            id = "cg_cycle_a",
            name = "循环 A",
            strategy = CustomGroupStrategy.MANUAL,
            dynamicEnabled = false,
            nestedGroupIds = listOf("cg_cycle_b", "cg_manual"),
        )
        val cycleB = CustomGroupDef(
            id = "cg_cycle_b",
            name = "循环 B",
            strategy = CustomGroupStrategy.MANUAL,
            dynamicEnabled = false,
            nestedGroupIds = listOf("cg_cycle_a"),
        )

        val res = CustomGroupResolver.resolve(
            hostProfileId = host.id,
            hostConfig = host,
            customGroups = listOf(manualRenamed, emptyBadRegex, cycleA, cycleB),
            sourceConfigs = updatedSources,
            sourceNames = updatedSources.mapValues { it.value.name },
        )

        // Manual ref follows rename via paramHash!
        val gManual = res.byId("cg_manual")!!
        assertEquals(1, gManual.members.size)
        assertEquals("b_us_renamed", gManual.members.single().sourceNodeId)

        // Empty group (with invalid regex handled safely) falls back to host defaultProxy, NEVER DIRECT!
        val gEmpty = res.byId("cg_empty")!!
        assertTrue(gEmpty.emptyFallback)
        assertEquals(listOf(host.defaultProxy), gEmpty.compiledGroup.members)
        assertEquals(GroupType.SELECT, gEmpty.compiledGroup.type)

        // Cycle protection: cg_cycle_a includes cg_cycle_b & cg_manual; cg_cycle_b rejects back-edge to cg_cycle_a
        val gA = res.byId("cg_cycle_a")!!
        val gB = res.byId("cg_cycle_b")!!
        assertTrue("cg_manual" in gA.nestedGroupIds)
        assertFalse("cg_cycle_a" in gB.nestedGroupIds)
        assertTrue(gB.emptyFallback)
    }

    @Test
    fun smartNodeScorer_prioritizesServiceReachabilityAndPenalizesLossAndJitter() {
        val reachable = NodePerformanceSnapshot(
            "p", "n1", avgLatencyMs = 150, jitterMs = 8, lossPercent = 0, downloadMbps = 60.0,
            serviceResults = mapOf("chatgpt" to ServiceProbeStatus.REACHABLE),
        )
        val restricted = NodePerformanceSnapshot(
            "p", "n2", avgLatencyMs = 40, jitterMs = 2, lossPercent = 0, downloadMbps = 200.0,
            serviceResults = mapOf("chatgpt" to ServiceProbeStatus.RESTRICTED),
        )
        val lossy = NodePerformanceSnapshot(
            "p", "n3", avgLatencyMs = 80, jitterMs = 45, lossPercent = 33,
            serviceResults = mapOf("chatgpt" to ServiceProbeStatus.REACHABLE),
        )
        val s1 = SmartNodeScorer.score(reachable, null, null, "chatgpt")
        val s2 = SmartNodeScorer.score(restricted, null, null, "chatgpt")
        val s3 = SmartNodeScorer.score(lossy, null, null, "chatgpt")
        assertTrue(s1 > s3, "Low-loss stable node ($s1) should outrank lossy/jittery node ($s3)")
        assertTrue(s3 > s2, "Reachable node ($s3) should outrank geo-restricted node ($s2) for required service")
    }

    @Test
    fun serviceCatalogAndCompiler_compileServiceRuleSetAndCustomGroupEndToEnd() {
        // 1. Bundled catalog has 18 curated services across 4 categories
        BundledServiceCatalog.clearOverride()
        val catalog = BundledServiceCatalog.data
        assertEquals(18, catalog.services.size)
        assertEquals(listOf("AI 服务", "影音娱乐", "社交通讯", "开发与办公"), catalog.categories())
        val chatgpt = catalog.byId("chatgpt")
        assertNotNull(chatgpt)
        assertTrue("openai.com" in chatgpt.domainSuffixes)

        // 2. ServiceRuleResolver applies disabled defaults & custom additions (suffix + exact)
        val sp = ServicePolicy(
            serviceId = "chatgpt",
            target = PolicyTargets.group("cg_us_ai"),
            customAddDomains = listOf("custom-ai.example.com", "=exact.ai.test"),
            disabledDefaultDomains = listOf("oaistatic.com"),
            includeApps = true,
            pinnedOnHome = true,
        )
        val eff = ServiceRuleResolver.resolve(chatgpt, sp)
        assertFalse("oaistatic.com" in eff.domainSuffixes)
        assertTrue("custom-ai.example.com" in eff.domainSuffixes)
        assertTrue("exact.ai.test" in eff.domains)
        assertTrue("com.openai.chatgpt" in eff.androidPackages)

        // 3. PolicyQuery evaluates ServicePolicy -> GROUP:cg_us_ai, while PersonalRule overrides ServicePolicy
        val (host, sources) = multiSubFixtures()
        val usGroup = CustomGroupDef(
            id = "cg_us_ai",
            name = "AI 专线",
            strategy = CustomGroupStrategy.SMART,
            filter = CustomNodeFilter(regions = listOf("美国")),
        )
        val cgRes = CustomGroupResolver.resolve(host.id, host, listOf(usGroup), sources, sources.mapValues { it.value.name })
        val servicePolicies = listOf(sp)

        val queryDomain = PolicyQuery.evaluate(
            config = host,
            mode = ProxyMode.RULE,
            scheme = Scheme.SMART,
            policy = ProfilePolicy(),
            adSettings = AdSettings(),
            settings = EffectiveSettings(),
            input = PolicyQueryInput(host = "api.openai.com"),
            customGroups = cgRes,
            servicePolicies = servicePolicies,
        )
        assertTrue(queryDomain.ok)
        assertEquals("cg_us_ai", queryDomain.target?.tag)
        assertEquals("AI 专线", queryDomain.targetLabel)
        assertEquals("服务分流「ChatGPT」", queryDomain.source)

        val queryApp = PolicyQuery.evaluate(
            config = host,
            mode = ProxyMode.RULE,
            scheme = Scheme.SMART,
            policy = ProfilePolicy(),
            adSettings = AdSettings(),
            settings = EffectiveSettings(),
            input = PolicyQueryInput(host = "unknown.example.net", appPackage = "com.openai.chatgpt"),
            customGroups = cgRes,
            servicePolicies = servicePolicies,
        )
        assertTrue(queryApp.ok)
        assertEquals("cg_us_ai", queryApp.target?.tag)
        assertEquals("服务分流「ChatGPT」", queryApp.source)

        // Personal rule beats ServicePolicy
        val overrideRule = PersonalRule("r1", RuleTypes.DOMAIN, "api.openai.com", Targets.DIRECT)
        val queryOverride = PolicyQuery.evaluate(
            config = host,
            mode = ProxyMode.RULE,
            scheme = Scheme.SMART,
            policy = ProfilePolicy(personalRules = listOf(overrideRule)),
            adSettings = AdSettings(),
            settings = EffectiveSettings(),
            input = PolicyQueryInput(host = "api.openai.com"),
            customGroups = cgRes,
            servicePolicies = servicePolicies,
        )
        assertTrue(queryOverride.ok)
        assertEquals(com.wisp.core.policy.PolicyTarget.DIRECT, queryOverride.target)
        assertTrue(queryOverride.source.contains("个人规则"))

        // 4. Compiler compiles custom group + foreign outbounds + local service-chatgpt.json rule-set
        val out = Compiler.compile(
            config = host,
            mode = ProxyMode.RULE,
            settings = EffectiveSettings(),
            scheme = Scheme.SMART,
            customGroups = cgRes,
            servicePolicies = servicePolicies,
        )
        assertTrue(out.configJson.isNotBlank())
        val rsEntry = out.ruleSetFiles.entries.firstOrNull { it.key.endsWith("service-chatgpt.json") }
        assertNotNull(rsEntry, "Expected compiled local service rule-set file")
        val rsJson = rsEntry.value.toString(Charsets.UTF_8)
        assertTrue(rsJson.contains("openai.com"))
        assertTrue(rsJson.contains("custom-ai.example.com"))
        assertTrue(rsJson.contains("exact.ai.test"))
        assertFalse(rsJson.contains("oaistatic.com"))

        val root = Json.parseToJsonElement(out.configJson).jsonObject
        val outbounds = root["outbounds"]!!.jsonArray.map { it.jsonObject }
        val tags = outbounds.mapNotNull { it["tag"]?.jsonPrimitive?.content }.toSet()
        assertTrue("cg_us_ai" in tags, "Custom group outbound tag missing in compiled sing-box JSON")
        assertTrue(tags.any { it.startsWith("cgn:") }, "Cross-subscription node outbound missing")

        val route = root["route"]!!.jsonObject
        val ruleSets = route["rule_set"]!!.jsonArray.map { it.jsonObject["tag"]!!.jsonPrimitive.content }
        assertTrue("service-chatgpt" in ruleSets)
        val rules = route["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(
            rules.any { r ->
                r["outbound"]?.jsonPrimitive?.content == "cg_us_ai" &&
                    r["rule_set"]?.jsonArray?.any { it.jsonPrimitive.content == "service-chatgpt" } == true
            },
        )
        assertTrue(
            rules.any { r ->
                r["outbound"]?.jsonPrimitive?.content == "cg_us_ai" &&
                    r["package_name"]?.jsonArray?.any { it.jsonPrimitive.content == "com.openai.chatgpt" } == true
            },
        )
    }

    @Test
    fun policyAuditor_acceptsActiveCustomGroupsAndFlagsDeletedOnes() {
        val (host, _) = multiSubFixtures()
        val cg = CustomGroupDef(id = "cg_us_ai", name = "AI 专线", enabled = true)
        val globalRule = PersonalRule("gr1", RuleTypes.DOMAIN_SUFFIX, "claude.ai", PolicyTargets.group("cg_us_ai"))
        val globalPolicy = ProfilePolicy(
            personalRules = listOf(globalRule),
            appPolicies = mapOf("com.openai.chatgpt" to PolicyTargets.group("cg_us_ai")),
        )

        // Healthy when custom group exists & enabled
        val okIssues = PolicyAuditor.audit(host, ProfilePolicy(), globalPolicy, customGroups = listOf(cg))
        assertTrue(okIssues.isEmpty(), "Expected 0 issues for valid custom group, got: $okIssues")

        // Flagged when custom group is removed
        val badIssues = PolicyAuditor.audit(host, ProfilePolicy(), globalPolicy, customGroups = emptyList())
        assertEquals(2, badIssues.size)
        assertTrue(badIssues.all { it.kind == AuditIssueKind.INVALID_TARGET && it.scope == PolicyScope.GLOBAL })
    }

    @Test
    fun bundledServiceCatalog_hotUpdateOverrideAndResetWorkCleanly() {
        try {
            val customJson = """
                {
                  "version": "2026.12.26-hot",
                  "services": [
                    {
                      "id": "custom_svc",
                      "name": "测试服务",
                      "category": "AI 服务",
                      "domainSuffixes": ["test-hot.example.com"],
                      "probeUrl": "https://test-hot.example.com"
                    }
                  ]
                }
            """.trimIndent()
            assertNotNull(BundledServiceCatalog.installOverride(customJson, minServices = 1))
            assertEquals("2026.12.26-hot", BundledServiceCatalog.data.version)
            assertEquals(1, BundledServiceCatalog.data.services.size)
            assertNotNull(BundledServiceCatalog.data.byId("custom_svc"))

            // Invalid JSON or empty services must be rejected without clobbering current override
            assertNull(BundledServiceCatalog.installOverride("""{"version":"bad","services":[]}""", minServices = 1))
            assertEquals("2026.12.26-hot", BundledServiceCatalog.data.version)
        } finally {
            BundledServiceCatalog.clearOverride()
        }
        assertEquals(18, BundledServiceCatalog.data.services.size)
        assertNull(BundledServiceCatalog.data.byId("custom_svc"))
    }
}
