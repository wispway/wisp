package com.wisp.core

import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProbeSpec
import com.wisp.core.compile.ProxyMode
import com.wisp.core.compile.ResourceSnapshot
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.parse.ProfileParser
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.AttachedMissingPolicy
import com.wisp.core.policy.AttachedNodeResolver
import com.wisp.core.policy.ChainCompatSeverity
import com.wisp.core.policy.ChainCompatibility
import com.wisp.core.policy.ChainHop
import com.wisp.core.policy.ChainHopKind
import com.wisp.core.policy.CompositeRuleHelper
import com.wisp.core.policy.ConflictResolution
import com.wisp.core.policy.CustomGroupDef
import com.wisp.core.policy.CustomGroupResolver
import com.wisp.core.policy.CustomGroupStrategy
import com.wisp.core.policy.CustomNodeFilter
import com.wisp.core.policy.CustomNodeRef
import com.wisp.core.policy.CustomRuleSet
import com.wisp.core.policy.HopRole
import com.wisp.core.policy.LogicalMode
import com.wisp.core.policy.NodePerformanceSnapshot
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyAuditor
import com.wisp.core.policy.PolicyEngine
import com.wisp.core.policy.PolicyImportDecisions
import com.wisp.core.policy.PolicyImportMode
import com.wisp.core.policy.PolicyParseResult
import com.wisp.core.policy.PolicyQuery
import com.wisp.core.policy.PolicyQueryInput
import com.wisp.core.policy.PolicyTarget
import com.wisp.core.policy.PolicyTargetKind
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.PolicyTransfer
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.ProxyChainDef
import com.wisp.core.policy.ProxyChainResolver
import com.wisp.core.policy.RouteTopologyResolver
import com.wisp.core.policy.RuleConditionGroup
import com.wisp.core.policy.RulePredicate
import com.wisp.core.policy.RulePredicateKind
import com.wisp.core.policy.Scheme
import com.wisp.core.policy.ServicePolicy
import com.wisp.core.policy.ServiceProbeStatus
import com.wisp.core.policy.SmartNodeScorer
import com.wisp.core.policy.SmartPreference
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class V1110AdvancedOrchestrationTest {

    private fun fixtureConfigs(): Triple<WispConfig, WispConfig, Map<String, WispConfig>> {
        val hk1 = Node("hk1", "香港 01", NodeTypes.TROJAN, "hk1.secret.net", 443, NodeParams(password = "hk-pass-1"))
        val hk2 = Node("hk2", "香港 02", NodeTypes.VLESS, "hk2.secret.net", 443, NodeParams(uuid = "11111111-1111-1111-1111-111111111111"))
        val subA = WispConfig(
            id = "sub_a",
            name = "主力订阅",
            nodes = listOf(hk1, hk2),
            groups = listOf(Group("g_default", "默认代理", GroupType.SELECT, listOf("hk1", "hk2"))),
            defaultProxy = "g_default",
        )
        val usRes = Node("us1", "美国原生家宽", NodeTypes.SOCKS, "us.secret.net", 1080, NodeParams(username = "u", password = "us-secret-pw"))
        val usHy2 = Node("us2", "美国 Hy2", NodeTypes.HYSTERIA2, "us-hy2.secret.net", 8443, NodeParams(password = "hy2-pass"))
        val subB = WispConfig(
            id = "sub_b",
            name = "落地专线",
            nodes = listOf(usRes, usHy2),
            groups = listOf(Group("g_b", "美国组", GroupType.SELECT, listOf("us1", "us2"))),
            defaultProxy = "g_b",
        )
        return Triple(subA, subB, mapOf("sub_a" to subA, "sub_b" to subB))
    }

    @Test
    fun negativePortsAreNotOpenRanges() {
        assertNull(CompositeRuleHelper.normalizePortSpec("-80"))
        assertNull(CompositeRuleHelper.normalizePortSpec("443-"))
        assertEquals(":80", CompositeRuleHelper.normalizePortSpec(":80"))
        assertEquals("443:", CompositeRuleHelper.normalizePortSpec("443:"))
        assertEquals("8000:8080", CompositeRuleHelper.normalizePortSpec("8000-8080"))
        val json = """{
            "outbounds":[{"type":"http","tag":"HK","server":"hk.demo.test","server_port":8080}],
            "route":{"rules":[{"port":-80,"action":"reject"}],"final":"HK"}
        }"""
        fun accepted(raw: String) = ProfileParser.parse(raw, "p_port", "Ports", "2026-12-26T00:00:00Z", null).ok
        assertTrue(accepted(json.replace("-80", "80")))
        assertFalse(accepted(json))
    }

    @Test
    fun compositeRule_validatesCompilesAndEvaluatesKleeneThreeValuedLogic() {
        val (subA, _, _) = fixtureConfigs()
        val group = RuleConditionGroup(
            mode = LogicalMode.AND,
            predicates = listOf(
                RulePredicate(RulePredicateKind.PACKAGE_NAME, "com.android.chrome"),
                RulePredicate(RulePredicateKind.DOMAIN_SUFFIX, "github.com"),
                RulePredicate(RulePredicateKind.PORT, "443"),
                RulePredicate(RulePredicateKind.NETWORK, "tcp"),
                RulePredicate(RulePredicateKind.PROTOCOL, "quic", invert = true),
            ),
        )
        assertNull(CompositeRuleHelper.validate(group))
        val rule = PersonalRule(
            id = "r_comp",
            type = RuleTypes.COMPOSITE,
            value = CompositeRuleHelper.summarize(group),
            target = Targets.DIRECT,
            name = "Chrome 访问 GitHub",
            composite = group,
        )
        val policy = ProfilePolicy(personalRules = listOf(rule))

        // 1. Exact match -> TRUE
        val qHit = PolicyQuery.evaluate(
            config = subA, mode = ProxyMode.RULE, scheme = Scheme.SMART,
            policy = policy, adSettings = AdSettings(), settings = EffectiveSettings(),
            input = PolicyQueryInput(host = "api.github.com", appPackage = "com.android.chrome", port = 443, network = "tcp", protocol = "tls"),
        )
        assertEquals(PolicyTarget.DIRECT, qHit.target)
        assertTrue(qHit.source.contains("Chrome 访问 GitHub"))

        // 2. Kleene AND(FALSE, UNKNOWN) = FALSE: unrelated domain with unknown app must NOT produce false warning or match
        val qMiss = PolicyQuery.evaluate(
            config = subA, mode = ProxyMode.RULE, scheme = Scheme.SMART,
            policy = policy, adSettings = AdSettings(), settings = EffectiveSettings(),
            input = PolicyQueryInput(host = "openai.com"),
        )
        assertEquals(PolicyTarget.PROXY, qMiss.target)
        assertTrue(qMiss.conditions.none { it.contains("Chrome 访问 GitHub") })

        // 3. Kleene AND(TRUE, UNKNOWN) = UNKNOWN: matching domain without app records provisional note and does not falsely match
        val qUnknown = PolicyQuery.evaluate(
            config = subA, mode = ProxyMode.RULE, scheme = Scheme.SMART,
            policy = policy, adSettings = AdSettings(), settings = EffectiveSettings(),
            input = PolicyQueryInput(host = "github.com"),
        )
        assertEquals(PolicyTarget.PROXY, qUnknown.target)
        assertTrue(qUnknown.conditions.any { it.contains("Chrome 访问 GitHub") })

        // 4. Inverted predicate: protocol=quic fails the rule
        val qQuic = PolicyQuery.evaluate(
            config = subA, mode = ProxyMode.RULE, scheme = Scheme.SMART,
            policy = policy, adSettings = AdSettings(), settings = EffectiveSettings(),
            input = PolicyQueryInput(host = "github.com", appPackage = "com.android.chrome", port = 443, network = "tcp", protocol = "quic"),
        )
        assertEquals(PolicyTarget.PROXY, qQuic.target)

        // 5. Compiler emits valid sing-box logical JSON
        val compiled = Compiler.compile(
            config = subA, mode = ProxyMode.RULE, settings = EffectiveSettings(),
            policy = policy, scheme = Scheme.SMART,
        )
        val routeRules = Json.parseToJsonElement(compiled.configJson).jsonObject["route"]!!.jsonObject["rules"]!!.jsonArray
        val logicalRule = routeRules.firstOrNull { it.jsonObject["type"]?.jsonPrimitive?.content == "logical" }?.jsonObject
        assertNotNull(logicalRule)
        assertEquals("and", logicalRule["mode"]?.jsonPrimitive?.content)
        assertEquals("direct", logicalRule["outbound"]?.jsonPrimitive?.content)
        val subRules = logicalRule["rules"]!!.jsonArray
        assertEquals(5, subRules.size)
        assertEquals(443, subRules[2].jsonObject["port"]!!.jsonArray.single().jsonPrimitive.int)
        assertTrue(subRules[4].jsonObject["invert"]!!.jsonPrimitive.boolean)

        // 6. Nesting > 2 rejected cleanly
        val tooDeep = RuleConditionGroup(
            subgroups = listOf(
                RuleConditionGroup(
                    subgroups = listOf(RuleConditionGroup(predicates = listOf(RulePredicate(RulePredicateKind.PORT, "443")))),
                ),
            ),
        )
        assertNotNull(CompositeRuleHelper.validate(tooDeep))
    }

    @Test
    fun compositeRule_withCustomRuleSetDeclaresRuleSetAndSkipsWhenUncached() {
        val (subA, _, _) = fixtureConfigs()
        val crs = CustomRuleSet(id = "crs_dev", name = "Dev", url = "https://ex.test/dev.txt", format = "text", behavior = "domain", enabled = true)
        val group = RuleConditionGroup(
            mode = LogicalMode.AND,
            predicates = listOf(
                RulePredicate(RulePredicateKind.RULE_SET, "crs_dev"),
                RulePredicate(RulePredicateKind.PORT, "8000:8080"),
            ),
        )
        val policy = ProfilePolicy(
            personalRules = listOf(PersonalRule("r_rs", RuleTypes.COMPOSITE, "Dev:8000-8080", Targets.DIRECT, composite = group)),
        )
        // Uncached -> skipped with warning, never emits dangling rule_set tag
        val skipped = Compiler.compile(
            config = subA, mode = ProxyMode.RULE, settings = EffectiveSettings(),
            policy = policy, customRuleSets = listOf(crs), scheme = Scheme.SMART,
        )
        assertTrue(skipped.warnings.any { it.message.contains("Dev") })
        val skippedRules = Json.parseToJsonElement(skipped.configJson).jsonObject["route"]!!.jsonObject["rules"]!!.jsonArray
        assertTrue(skippedRules.none { it.jsonObject["type"]?.jsonPrimitive?.content == "logical" })

        // Cached -> compiled with custom-crs_dev rule_set and port_range
        val ok = Compiler.compile(
            config = subA, mode = ProxyMode.RULE, settings = EffectiveSettings(),
            policy = policy, customRuleSets = listOf(crs),
            resources = ResourceSnapshot(customRuleSetContents = mapOf("crs_dev" to "github.com\n")),
            scheme = Scheme.SMART,
        )
        val root = Json.parseToJsonElement(ok.configJson).jsonObject["route"]!!.jsonObject
        val rsTags = root["rule_set"]!!.jsonArray.map { it.jsonObject["tag"]!!.jsonPrimitive.content }
        assertTrue("custom-crs_dev" in rsTags)
        val logical = root["rules"]!!.jsonArray.first { it.jsonObject["type"]?.jsonPrimitive?.content == "logical" }.jsonObject
        assertEquals("8000:8080", logical["rules"]!!.jsonArray[1].jsonObject["port_range"]!!.jsonArray.single().jsonPrimitive.content)
    }

    @Test
    fun singBoxImporter_losslesslyConvertsLogicalInvertPortNetworkProtocolAndRejectsExcessDepth() {
        val sb = """
            {
              "outbounds": [
                {"type": "direct", "tag": "direct"},
                {"type": "shadowsocks", "tag": "HK", "server": "hk.demo.test", "server_port": 8388, "method": "aes-256-gcm", "password": "pw"}
              ],
              "route": {
                "rules": [
                  {"protocol": ["quic"], "network": "udp", "port": 443, "action": "reject"},
                  {
                    "type": "logical",
                    "mode": "and",
                    "rules": [
                      {"package_name": "com.android.chrome"},
                      {"domain_suffix": ["github.com", "githubusercontent.com"]},
                      {"port_range": "8000:8080", "invert": true}
                    ],
                    "outbound": "HK"
                  }
                ],
                "final": "HK"
              }
            }
        """.trimIndent()
        val parsed = ProfileParser.parse(sb, "p_sb2", "SB", "2026-12-26T00:00:00Z", "https://sub.demo.test/sb.json")
        assertTrue(parsed.ok, "Unexpected errors: ${parsed.errors}")
        val cfg = requireNotNull(parsed.config)
        val compRules = cfg.rules.filter { it.type == RuleTypes.COMPOSITE }
        assertEquals(2, compRules.size)
        assertEquals(Targets.REJECT, compRules[0].target)

        // Compiles cleanly back to sing-box JSON
        val compiled = Compiler.compile(cfg, ProxyMode.RULE, EffectiveSettings(), scheme = Scheme.ORIGINAL)
        val outRules = Json.parseToJsonElement(compiled.configJson).jsonObject["route"]!!.jsonObject["rules"]!!.jsonArray
        assertTrue(outRules.count { it.jsonObject["type"]?.jsonPrimitive?.content == "logical" } >= 2)

        // Depth > 2 must fail import cleanly
        val tooDeep = """
            {
              "outbounds": [{"type": "http", "tag": "HK", "server": "hk.demo.test", "server_port": 8080}],
              "route": {
                "rules": [
                  {
                    "type": "logical", "mode": "and", "outbound": "HK",
                    "rules": [{
                      "type": "logical", "mode": "or",
                      "rules": [{
                        "type": "logical", "mode": "and",
                        "rules": [{"domain": "a.test"}]
                      }]
                    }]
                  }
                ],
                "final": "HK"
              }
            }
        """.trimIndent()
        val deepOutcome = ProfileParser.parse(tooDeep, "p_deep", "Deep", "2026-12-26T00:00:00Z", null)
        assertFalse(deepOutcome.ok)
    }

    @Test
    fun twoHopProxyChain_supportsGroupAsFrontAndChainInsideGroupWithCycleGuardAndTopology() {
        val (subA, subB, allSources) = fixtureConfigs()
        val usNode = subB.nodes.first { it.id == "us1" }
        val usRef = CustomNodeRef("sub_b", "us1", AttachedNodeResolver.nodeParamHash(usNode), usNode.name, subB.name)

        // 1. Custom group cg_hk (HK entry auto) + ProxyChain pc_hk_us (cg_hk -> us1) + Custom group cg_ai (includes pc_hk_us)
        val hkGroup = CustomGroupDef("cg_hk", "香港优选", strategy = CustomGroupStrategy.LATENCY, filter = CustomNodeFilter(regions = listOf("香港")))
        val chain = ProxyChainDef(
            id = "pc_hk_us",
            name = "港美专线",
            front = ChainHop(kind = ChainHopKind.CUSTOM_GROUP, groupId = "cg_hk", cachedLabel = "香港优选"),
            exit = ChainHop(kind = ChainHopKind.NODE, node = usRef, cachedLabel = usNode.name, cachedSourceName = subB.name),
        )
        val aiGroup = CustomGroupDef(
            id = "cg_ai",
            name = "AI 专用",
            strategy = CustomGroupStrategy.MANUAL,
            dynamicEnabled = false,
            chainIds = listOf("pc_hk_us"),
        )
        // Deliberately add cyclic chain inclusion on cg_hk -> pc_hk_us (must be blocked!)
        val cyclicHk = hkGroup.copy(chainIds = listOf("pc_hk_us"))

        val rawGroups = CustomGroupResolver.resolve(subA.id, subA, listOf(cyclicHk, aiGroup), allSources)
        val chainsRes = ProxyChainResolver.resolve(subA.id, subA, listOf(chain), rawGroups, allSources)
        val finalGroups = CustomGroupResolver.attachChains(rawGroups, chainsRes, subA.defaultProxy)

        val resolvedChain = chainsRes.byId("pc_hk_us")!!
        assertTrue(resolvedChain.available)
        assertEquals("cg_hk", resolvedChain.frontTag)
        assertEquals(1, resolvedChain.exitNodes.size)
        assertEquals("cg_hk", resolvedChain.exitNodes.single().detourTag)

        // Cycle on cg_hk was blocked; non-cyclic cg_ai accepted pc_hk_us!
        assertTrue(finalGroups.byId("cg_hk")!!.chainMemberIds.isEmpty())
        assertTrue(finalGroups.warnings.any { it.contains("循环引用") })
        val resolvedAi = finalGroups.byId("cg_ai")!!
        assertEquals(listOf("pc_hk_us"), resolvedAi.chainMemberIds)
        assertFalse(resolvedAi.emptyFallback)

        // Compile end-to-end with ChatGPT -> cg_ai
        val compiled = Compiler.compile(
            config = subA,
            mode = ProxyMode.RULE,
            settings = EffectiveSettings(),
            scheme = Scheme.SMART,
            customGroups = finalGroups,
            proxyChains = chainsRes,
            servicePolicies = listOf(ServicePolicy("chatgpt", PolicyTargets.group("cg_ai"))),
        )
        val outbounds = Json.parseToJsonElement(compiled.configJson).jsonObject["outbounds"]!!.jsonArray
        val chainOut = outbounds.firstOrNull { it.jsonObject["tag"]?.jsonPrimitive?.content == "pc_hk_us" }?.jsonObject
        assertNotNull(chainOut)
        assertEquals("socks", chainOut["type"]?.jsonPrimitive?.content)
        assertEquals("cg_hk", chainOut["detour"]?.jsonPrimitive?.content)
        // TCP detoured exit omits local domain_resolver so landing host resolves remotely through front relay
        assertNull(chainOut["domain_resolver"])

        // Probe selector includes pc_hk_us for end-to-end diagnostics!
        val probeSel = outbounds.first { it.jsonObject["tag"]?.jsonPrimitive?.content == ProbeSpec.selectorTag(0) }.jsonObject
        assertTrue(probeSel["outbounds"]!!.jsonArray.any { it.jsonPrimitive.content == "pc_hk_us" })

        // RouteTopology expands live hops cleanly: ChatGPT -> AI 专用 -> 港美专线 -> 中转 香港 01 -> 落地 美国原生家宽
        val topo = RouteTopologyResolver.resolve(
            config = subA,
            target = PolicyTarget.group("cg_ai"),
            customGroups = finalGroups,
            proxyChains = chainsRes,
            kernelSelected = mapOf("cg_ai" to "pc_hk_us", "cg_hk" to "hk1"),
            requireLive = true,
            originLabel = "ChatGPT",
        )
        assertTrue(topo.isLive)
        assertEquals("pc_hk_us", topo.leafNodeId)
        assertEquals(
            listOf(HopRole.ORIGIN, HopRole.GROUP, HopRole.CHAIN, HopRole.RELAY_FRONT, HopRole.EXIT_NODE),
            topo.hops.map { it.role },
        )
        assertEquals("香港 01", topo.hops[3].label)
        assertEquals("美国原生家宽", topo.hops[4].label)
        assertTrue(topo.compactSummary().contains("中转 香港 01"))
        assertTrue(topo.compactSummary().contains("落地 美国原生家宽"))
    }

    @Test
    fun proxyChain_enforcesCompatibilityMatrixExitGroupCapAndFailClosedReject() {
        val (subA, subB, allSources) = fixtureConfigs()
        val httpFront = Node("h1", "HTTP 入口", NodeTypes.HTTP, "h.test", 8080)
        val hy2Exit = subB.nodes.first { it.id == "us2" }
        val ssFront = Node("s1", "SS 入口", NodeTypes.SHADOWSOCKS, "s.test", 8388, NodeParams(method = "aes-256-gcm", password = "p"))

        // 1. HTTP -> Hysteria2 is BLOCKED
        val blocked = ChainCompatibility.evaluate(listOf(httpFront), listOf(hy2Exit))
        assertTrue(blocked.any { it.severity == ChainCompatSeverity.BLOCK })

        // 2. Proven no-UDP front -> Hysteria2 emits WARN
        val udpWarn = ChainCompatibility.evaluate(
            listOf(ssFront), listOf(hy2Exit),
            frontUdpSupport = mapOf("sub_a|s1" to false),
        )
        assertTrue(udpWarn.any { it.severity == ChainCompatSeverity.WARN && it.message.contains("UDP") })

        // 3. Self-loop is BLOCKED
        val selfLoop = ChainCompatibility.evaluate(
            listOf(ssFront), listOf(ssFront),
            frontSingleKey = "sub_a" to "s1",
            exitSingleKey = "sub_a" to "s1",
        )
        assertTrue(selfLoop.any { it.severity == ChainCompatSeverity.BLOCK })

        // 4. Landing custom group caps at 12 members and clones detoured outbounds
        val manyNodes = (1..15).map { i -> Node("u$i", "美国 $i", NodeTypes.TROJAN, "u$i.test", 443, NodeParams(password = "p$i")) }
        val bigSub = WispConfig(id = "sub_big", name = "大落地", nodes = manyNodes, groups = emptyList(), defaultProxy = "u1")
        val hkGroup = CustomGroupDef("cg_hk", "香港", filter = CustomNodeFilter(regions = listOf("香港")))
        val usGroup = CustomGroupDef("cg_us", "美国", filter = CustomNodeFilter(regions = listOf("美国")))
        val srcs = allSources + ("sub_big" to bigSub)
        val groups = CustomGroupResolver.resolve(subA.id, subA, listOf(hkGroup, usGroup), srcs)
        val dualGroupChain = ProxyChainDef(
            id = "pc_dual",
            name = "双组链",
            front = ChainHop(ChainHopKind.CUSTOM_GROUP, groupId = "cg_hk"),
            exit = ChainHop(ChainHopKind.CUSTOM_GROUP, groupId = "cg_us"),
        )
        val res = ProxyChainResolver.resolve(subA.id, subA, listOf(dualGroupChain), groups, srcs)
        val rc = res.byId("pc_dual")!!
        assertTrue(rc.available)
        assertTrue(rc.exitIsGroup)
        assertEquals(ProxyChainResolver.MAX_EXIT_GROUP_MEMBERS, rc.exitNodes.size)
        assertTrue(rc.exitTruncatedCount > 0)
        assertNotNull(rc.exitGroup)

        // 5. Missing hop + onMissing=REJECT fails closed to REJECT (never DIRECT!)
        val brokenChain = ProxyChainDef(
            id = "pc_dead",
            name = "独享链",
            front = ChainHop(ChainHopKind.NODE, node = CustomNodeRef("gone", "n1", "h")),
            exit = ChainHop(ChainHopKind.NODE, node = CustomNodeRef("sub_b", "us1", "")),
            onMissing = AttachedMissingPolicy.REJECT,
        )
        val brokenRes = ProxyChainResolver.resolve(subA.id, subA, listOf(brokenChain), groups, allSources)
        assertFalse(brokenRes.byId("pc_dead")!!.available)
        val qr = PolicyQuery.evaluate(
            config = subA, mode = ProxyMode.RULE, scheme = Scheme.SMART,
            policy = ProfilePolicy(personalRules = listOf(PersonalRule("r1", RuleTypes.DOMAIN, "secret.ai", brokenChain.policyTarget))),
            adSettings = AdSettings(), settings = EffectiveSettings(),
            input = PolicyQueryInput("secret.ai"),
            proxyChains = brokenRes,
        )
        assertEquals(PolicyTarget.REJECT, qr.target)

        // 6. Auditor recognizes active chain and flags deleted chain
        val auditClean = PolicyAuditor.audit(
            subA, ProfilePolicy(),
            ProfilePolicy(personalRules = listOf(PersonalRule("r_ok", RuleTypes.DOMAIN, "a.test", dualGroupChain.policyTarget))),
            proxyChains = listOf(dualGroupChain),
        )
        assertTrue(auditClean.isEmpty())
        val auditBroken = PolicyAuditor.audit(
            subA, ProfilePolicy(),
            ProfilePolicy(personalRules = listOf(PersonalRule("r_bad", RuleTypes.DOMAIN, "a.test", "CHAIN:pc_deleted"))),
            proxyChains = listOf(dualGroupChain),
        )
        assertEquals(1, auditBroken.size)
    }

    @Test
    fun smartPreferencePresets_rankHonestWeightsAndDetectMissingThroughput() {
        val stableUs = NodePerformanceSnapshot("p", "us", avgLatencyMs = 170, jitterMs = 6, lossPercent = 0, serviceResults = mapOf("chatgpt" to ServiceProbeStatus.REACHABLE))
        val fastFlaky = NodePerformanceSnapshot("p", "hk", avgLatencyMs = 45, jitterMs = 60, lossPercent = 15, serviceResults = mapOf("chatgpt" to ServiceProbeStatus.RESTRICTED))
        val highBw = NodePerformanceSnapshot("p", "jp", avgLatencyMs = 130, jitterMs = 8, downloadMbps = 140.0)
        val lowLatNoBw = NodePerformanceSnapshot("p", "sg", avgLatencyMs = 42, jitterMs = 4, downloadMbps = null)

        assertTrue(
            SmartNodeScorer.score(stableUs, 170, 0.98f, "chatgpt", SmartPreference.RELIABILITY) >
                SmartNodeScorer.score(fastFlaky, 45, 0.70f, "chatgpt", SmartPreference.RELIABILITY),
        )
        assertTrue(
            SmartNodeScorer.score(lowLatNoBw, 42, 0.95f, null, SmartPreference.LOW_LATENCY) >
                SmartNodeScorer.score(highBw, 130, 0.95f, null, SmartPreference.LOW_LATENCY),
        )
        assertTrue(
            SmartNodeScorer.score(highBw, 130, 0.95f, null, SmartPreference.THROUGHPUT) >
                SmartNodeScorer.score(lowLatNoBw, 42, 0.95f, null, SmartPreference.THROUGHPUT),
        )

        val (subA, _, allSources) = fixtureConfigs()
        val g = CustomGroupResolver.resolve(subA.id, subA, listOf(CustomGroupDef("cg_t", "影音", smartPreference = SmartPreference.THROUGHPUT)), allSources).groups.single()
        assertFalse(SmartNodeScorer.hasThroughputData(g.members, emptyMap()))
        assertTrue(SmartNodeScorer.hasThroughputData(g.members, mapOf("sub_a|hk1" to highBw)))
    }

    @Test
    fun policyBackupV3_exportsZeroCredentialsAndRestoresGroupsServicesChainsAndCompositeRules() {
        val (subA, subB, allSources) = fixtureConfigs()
        val usNode = subB.nodes.first { it.id == "us1" }
        val usHash = AttachedNodeResolver.nodeParamHash(usNode)
        val hkGroup = CustomGroupDef("cg_hk", "香港优选", smartPreference = SmartPreference.LOW_LATENCY, filter = CustomNodeFilter(sourceProfileIds = listOf("sub_a"), regions = listOf("香港")))
        val chain = ProxyChainDef(
            id = "pc_hk_us",
            name = "港美专线",
            front = ChainHop(ChainHopKind.CUSTOM_GROUP, groupId = "cg_hk", cachedLabel = "香港优选"),
            exit = ChainHop(ChainHopKind.NODE, node = CustomNodeRef("sub_b", "us1", usHash, usNode.name, subB.name), cachedLabel = usNode.name),
        )
        val compRule = PersonalRule(
            id = "r_c1",
            type = RuleTypes.COMPOSITE,
            value = "Chrome 且 github.com",
            target = PolicyTargets.group("cg_hk"),
            name = "开发规则",
            composite = RuleConditionGroup(
                mode = LogicalMode.AND,
                predicates = listOf(
                    RulePredicate(RulePredicateKind.PACKAGE_NAME, "com.android.chrome"),
                    RulePredicate(RulePredicateKind.DOMAIN_SUFFIX, "github.com"),
                ),
            ),
        )
        val global = ProfilePolicy(personalRules = listOf(compRule))
        val svcPolicies = mapOf("chatgpt" to ServicePolicy("chatgpt", chain.policyTarget, pinnedOnHome = true))

        val backup = PolicyTransfer.exportBackup(
            globalPolicy = global,
            adSettings = AdSettings(enabled = true),
            profileConfig = subA,
            customGroups = listOf(hkGroup),
            servicePolicies = svcPolicies,
            proxyChains = listOf(chain),
            allSourceConfigs = allSources.values,
            exportedAtMs = 1_750_000_000_000L,
            appVersion = "1.11.0",
        )
        assertEquals(3, backup.version)
        // Strip local subscription UUIDs on export
        assertTrue(backup.customGroups!!.single().filter.sourceProfileIds.isEmpty())
        val encoded = PolicyTransfer.encode(backup)

        // ZERO-CREDENTIAL INVARIANT: no host, password, or UUID ever leaks into backup JSON!
        assertFalse(encoded.contains("hk1.secret.net"))
        assertFalse(encoded.contains("us.secret.net"))
        assertFalse(encoded.contains("us-secret-pw"))
        assertFalse(encoded.contains("hk-pass-1"))
        assertFalse(encoded.contains("11111111-1111-1111-1111-111111111111"))

        val parsed = assertIs<PolicyParseResult.Ok>(PolicyTransfer.parse(encoded)).backup

        // Case A: New phone has a subscription containing the same US node (same paramHash, different ID/name!) -> auto-matches safely!
        val newPhoneSub = WispConfig(
            id = "new_p",
            name = "新手机订阅",
            nodes = listOf(usNode.copy(id = "renamed_us", name = "Renamed US")),
            groups = listOf(Group("g_new", "默认代理", GroupType.SELECT, listOf("renamed_us"))),
            defaultProxy = "g_new",
        )
        val planOk = PolicyTransfer.planImport(
            backup = parsed,
            currentGlobal = ProfilePolicy(),
            currentProfile = null,
            currentAdSettings = AdSettings(),
            targetConfig = newPhoneSub,
            installedPackages = emptySet(),
            appRoutingSupported = true,
            mode = PolicyImportMode.MERGE,
            allLocalConfigs = mapOf("new_p" to newPhoneSub),
        )
        assertEquals(1, planOk.readyCustomGroups.size)
        assertEquals(1, planOk.readyProxyChains.size)
        assertEquals(0, planOk.unresolvedProxyChains.size)
        assertEquals(1, planOk.readyServicePolicies.size)
        assertEquals(1, planOk.readyRules.size)
        assertTrue(planOk.missingTargets.isEmpty())

        val applied = PolicyTransfer.applyPlan(
            plan = planOk,
            currentGlobal = ProfilePolicy(),
            currentProfile = null,
            currentAdSettings = AdSettings(),
            decisions = PolicyImportDecisions(),
            idFactory = { "new_id" },
        )
        assertEquals(1, applied.nextCustomGroups!!.size)
        assertEquals(1, applied.nextProxyChains!!.size)
        assertEquals("renamed_us", applied.nextProxyChains!!.single().exit.node!!.sourceNodeId)
        assertEquals(chain.policyTarget, applied.nextServicePolicies!!["chatgpt"]?.target)
        assertTrue(applied.nextGlobal.personalRules.single().isComposite)
        assertEquals("开发规则", applied.nextGlobal.personalRules.single().name)

        // Case B: New phone has a node with the SAME display name "美国原生家宽" but DIFFERENT server/paramHash -> MUST NOT guess!
        val decoySub = WispConfig(
            id = "decoy_p",
            name = "不同节点",
            nodes = listOf(usNode.copy(id = "decoy_us", server = "other.host.net")),
            groups = listOf(Group("g_d", "默认代理", GroupType.SELECT, listOf("decoy_us"))),
            defaultProxy = "g_d",
        )
        val planUnresolved = PolicyTransfer.planImport(
            backup = parsed,
            currentGlobal = ProfilePolicy(),
            currentProfile = null,
            currentAdSettings = AdSettings(),
            targetConfig = decoySub,
            installedPackages = emptySet(),
            appRoutingSupported = true,
            mode = PolicyImportMode.MERGE,
            allLocalConfigs = mapOf("decoy_p" to decoySub),
        )
        assertEquals(0, planUnresolved.readyProxyChains.size)
        assertEquals(1, planUnresolved.unresolvedProxyChains.size)
    }

    @Test
    fun alternatingGroupAndChainReferencesCannotCloseACycle() {
        val (host, _, sources) = fixtureConfigs()
        val groups = listOf(
            CustomGroupDef("cg_a", "A", chainIds = listOf("pc_b")),
            CustomGroupDef("cg_b", "B", chainIds = listOf("pc_a")),
        )
        val defs = listOf("a", "b").map { id ->
            ProxyChainDef("pc_$id", id, ChainHop(ChainHopKind.CUSTOM_GROUP, groupId = "cg_$id"),
                ChainHop(node = CustomNodeRef("sub_b", "us1")))
        }
        val raw = CustomGroupResolver.resolve(host.id, host, groups, sources)
        val chains = ProxyChainResolver.resolve(host.id, host, defs, raw, sources)
        val attached = CustomGroupResolver.attachChains(raw, chains, host.defaultProxy)
        assertEquals(1, attached.groups.sumOf { it.chainMemberIds.size })
        assertTrue(attached.warnings.any { "循环" in it })
        assertTrue(attached.groups.all { it.members.isNotEmpty() })
    }

    @Test
    fun nativeRelayValidatesNestedMembersInsteadOfOnlyDirectChildren() {
        val (host, _, sources) = fixtureConfigs()
        val cfg = host.copy(groups = host.groups + listOf(
            Group("g_nested", "Nested", GroupType.SELECT, listOf("g_default")),
            Group("g_mixed", "Mixed", GroupType.SELECT, listOf("hk1", "g_direct")),
            Group("g_direct", "Direct", GroupType.SELECT, listOf(Targets.DIRECT)),
        ))
        fun resolve(id: String) = ProxyChainResolver.resolve(cfg.id, cfg, listOf(ProxyChainDef(
            "pc_test", "Test", ChainHop(ChainHopKind.PROFILE_GROUP, groupId = id, profileId = cfg.id),
            ChainHop(node = CustomNodeRef("sub_b", "us1")), onMissing = AttachedMissingPolicy.REJECT,
        )), CustomGroupResolver.resolve(cfg.id, cfg, emptyList(), sources), sources).chains.single()
        assertFalse(resolve("g_mixed").available)
        assertTrue(resolve("g_nested").available)
    }

    @Test
    fun compositeIpSetResolvesDomainsBeforeEvaluatingPersonalRule() {
        val (host, _, _) = fixtureConfigs()
        val set = CustomRuleSet("crs_ip", "IP", "https://example.test/ip.txt", format = "text", behavior = "ipcidr")
        val group = RuleConditionGroup(predicates = listOf(RulePredicate(RulePredicateKind.NETWORK, "tcp")),
            subgroups = listOf(RuleConditionGroup(predicates = listOf(RulePredicate(RulePredicateKind.RULE_SET, set.id)))))
        val policy = ProfilePolicy(listOf(PersonalRule("r_ip", RuleTypes.COMPOSITE, "IP", Targets.REJECT, composite = group)))
        val result = Compiler.compile(host, ProxyMode.RULE, EffectiveSettings(), scheme = Scheme.SMART,
            policy = policy, customRuleSets = listOf(set),
            resources = ResourceSnapshot(customRuleSetContents = mapOf(set.id to "203.0.113.0/24")))
        val rules = Json.parseToJsonElement(result.configJson).jsonObject["route"]!!.jsonObject["rules"]!!.jsonArray
        val resolve = rules.indexOfFirst { it.jsonObject["action"]?.jsonPrimitive?.content == "resolve" }
        val logical = rules.indexOfFirst { it.jsonObject["type"]?.jsonPrimitive?.content == "logical" }
        assertTrue(resolve in 0 until logical, rules.toString())
    }

    @Test
    fun unsupportedAppRoutingSkipsInvertedOriginalPackageRule() {
        val (host, _, _) = fixtureConfigs()
        val group = RuleConditionGroup(predicates = listOf(RulePredicate(RulePredicateKind.PACKAGE_NAME, "com.example.app", true)))
        val cfg = host.copy(rules = listOf(com.wisp.core.model.Rule(id = "r_app", type = RuleTypes.COMPOSITE,
            value = "Not app", target = Targets.REJECT, composite = group)))
        val policy = PolicyEngine.build(cfg, Scheme.ORIGINAL, appRoutingSupported = false)
        assertTrue(policy.entries.none { it.ruleId == "r_app" })
        assertTrue(policy.warnings.any { "应用" in it.message })
    }

    @Test
    fun mergeRequiresAConflictDecisionBeforeChangingLocalService() {
        val local = mapOf("chatgpt" to ServicePolicy("chatgpt", Targets.DIRECT))
        val incoming = mapOf("chatgpt" to ServicePolicy("chatgpt", Targets.REJECT))
        val backup = PolicyTransfer.exportBackup(ProfilePolicy(), AdSettings(), servicePolicies = incoming)
        val plan = PolicyTransfer.planImport(backup, ProfilePolicy(), null, AdSettings(), null, emptySet(), true,
            PolicyImportMode.MERGE, currentServicePolicies = local)
        fun apply(decision: ConflictResolution) = PolicyTransfer.applyPlan(plan, ProfilePolicy(), null, AdSettings(),
            PolicyImportDecisions(defaultConflict = decision), emptyList(), local, emptyList()) { "id" }
        val kept = apply(ConflictResolution.KEEP_LOCAL)
        assertEquals(local, kept.nextServicePolicies)
        assertEquals(0, kept.summary.appliedServicePolicies)
        assertEquals(1, plan.conflicts.size)
        assertEquals(incoming, apply(ConflictResolution.USE_BACKUP).nextServicePolicies)
    }

    @Test
    fun backupRebindsManualMembersAndSelectedNodeByUniqueFingerprint() {
        val (host, _, sources) = fixtureConfigs()
        val refs = host.nodes.map { CustomNodeRef(host.id, it.id, AttachedNodeResolver.nodeParamHash(it)) }
        val manual = CustomGroupDef("cg_fixed", "Fixed", strategy = CustomGroupStrategy.MANUAL, dynamicEnabled = false,
            manualMembers = refs, selectedNode = refs.last())
        val encoded = PolicyTransfer.encode(PolicyTransfer.exportBackup(ProfilePolicy(), AdSettings(),
            customGroups = listOf(manual), allSourceConfigs = sources.values))
        assertFalse(host.id in encoded || host.nodes.first().server in encoded || "hk-pass-1" in encoded)
        val backup = assertIs<PolicyParseResult.Ok>(PolicyTransfer.parse(encoded)).backup
        val renamed = host.copy(id = "other", nodes = host.nodes.map { it.copy(id = "new_${it.id}") })
        fun restore(extra: Map<String, WispConfig>) = PolicyTransfer.planImport(backup, ProfilePolicy(), null,
            AdSettings(), renamed, emptySet(), true, PolicyImportMode.MERGE, allLocalConfigs = extra).readyCustomGroups.single()
        val restored = restore(emptyMap())
        assertEquals(listOf("new_hk1", "new_hk2"), restored.manualMembers.map { it.sourceNodeId })
        assertEquals("new_hk2", restored.selectedNode?.sourceNodeId)
        assertEquals("other", restored.selectedNode?.sourceProfileId)
        val ambiguous = restore(sources)
        assertTrue(ambiguous.manualMembers.isEmpty())
        assertNull(ambiguous.selectedNode)
    }

    @Test
    fun nativeRelayBackupRequiresAUniqueSourceAndMatchingGroup() {
        val (host, other, sources) = fixtureConfigs()
        val chain = ProxyChainDef("pc_native", "Native",
            ChainHop(ChainHopKind.PROFILE_GROUP, profileId = host.id, groupId = host.defaultProxy),
            ChainHop(node = CustomNodeRef(other.id, "us1")))
        val encoded = PolicyTransfer.encode(PolicyTransfer.exportBackup(ProfilePolicy(), AdSettings(),
            proxyChains = listOf(chain), allSourceConfigs = sources.values))
        assertFalse(host.id in encoded || host.defaultProxy in encoded || "hk-pass-1" in encoded)
        val backup = assertIs<PolicyParseResult.Ok>(PolicyTransfer.parse(encoded)).backup
        fun restore(cfg: WispConfig, duplicate: Boolean = false) = PolicyTransfer.planImport(backup, ProfilePolicy(), null,
            AdSettings(), cfg, emptySet(), true, PolicyImportMode.REPLACE,
            allLocalConfigs = if (duplicate) sources else mapOf(other.id to other))
        val renamed = host.copy(id = "new-source")
        val restored = restore(renamed).readyProxyChains.single()
        assertEquals(renamed.id, restored.front.profileId)
        assertEquals(host.defaultProxy, restored.front.groupId)
        assertEquals(1, restore(renamed, duplicate = true).unresolvedProxyChains.size)
        val changed = renamed.copy(groups = listOf(host.groups.single().copy(members = listOf("hk2"))))
        assertEquals(1, restore(changed).unresolvedProxyChains.size)
    }

    @Test
    fun restoreNeverBroadensASourceRestrictedGroupToAllSubscriptions() {
        val (host, other, sources) = fixtureConfigs()
        val group = CustomGroupDef("cg_only", "Only A", filter = CustomNodeFilter(sourceProfileIds = listOf(host.id)))
        val encoded = PolicyTransfer.encode(PolicyTransfer.exportBackup(ProfilePolicy(), AdSettings(), customGroups = listOf(group),
            allSourceConfigs = sources.values))
        assertFalse(host.id in encoded)
        val backup = assertIs<PolicyParseResult.Ok>(PolicyTransfer.parse(encoded)).backup
        val renamed = host.copy(id = "renamed", nodes = host.nodes.reversed())
        fun plan(cfg: WispConfig) = PolicyTransfer.planImport(backup, ProfilePolicy(), null, AdSettings(), cfg, emptySet(),
            true, PolicyImportMode.MERGE, allLocalConfigs = mapOf(other.id to other))
        val matched = plan(renamed).readyCustomGroups.single()
        assertEquals(listOf("renamed"), matched.filter.sourceProfileIds)
        assertTrue(matched.dynamicEnabled)
        val missing = plan(other)
        assertFalse(missing.readyCustomGroups.single().dynamicEnabled)
        assertEquals(listOf(group.name), missing.incompleteGroups)
    }

    @Test
    fun validatorChecksCompositeRuleStructureAndRuleSetRefs() {
        val (host, _, _) = fixtureConfigs()
        val missingGroup = host.copy(
            rules = listOf(
                com.wisp.core.model.Rule(id = "r_bad1", type = RuleTypes.COMPOSITE, value = "broken", target = Targets.DIRECT, composite = null),
                com.wisp.core.model.Rule(id = "r_m", type = RuleTypes.MATCH, target = host.defaultProxy),
            ),
        )
        assertTrue(com.wisp.core.validate.Validator.validate(missingGroup).any { it.where == "rules[0]" })

        val badRuleSet = host.copy(
            rules = listOf(
                com.wisp.core.model.Rule(
                    id = "r_bad2",
                    type = RuleTypes.COMPOSITE,
                    value = "rs",
                    target = Targets.DIRECT,
                    composite = RuleConditionGroup(
                        predicates = listOf(RulePredicate(RulePredicateKind.RULE_SET, "rs_missing")),
                    ),
                ),
                com.wisp.core.model.Rule(id = "r_m", type = RuleTypes.MATCH, target = host.defaultProxy),
            ),
        )
        assertTrue(com.wisp.core.validate.Validator.validate(badRuleSet).any { "rs_missing" in it.message })
    }

    @Test
    fun policyAuditorFlagsUnavailableResolvedProxyChainTargets() {
        val (host, _, _) = fixtureConfigs()
        val chain = ProxyChainDef(
            id = "pc_broken",
            name = "Broken",
            front = ChainHop(ChainHopKind.NODE, CustomNodeRef("p_deleted", "n_gone")),
            exit = ChainHop(ChainHopKind.NODE, CustomNodeRef(host.id, "hk1")),
        )
        val chainsRes = ProxyChainResolver.resolve(host.id, host, listOf(chain), com.wisp.core.policy.CustomGroupResolution(), mapOf(host.id to host))
        val global = ProfilePolicy(
            personalRules = listOf(
                PersonalRule("pr_1", RuleTypes.DOMAIN_SUFFIX, "example.com", PolicyTargets.chain(chain.id)),
            ),
        )
        val issues = PolicyAuditor.audit(host, ProfilePolicy(), global, proxyChains = listOf(chain), proxyChainResolution = chainsRes)
        assertEquals(1, issues.size)
        assertEquals("pr_1", issues.single().ruleId)
    }
}
