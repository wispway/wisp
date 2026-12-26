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
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.AttachedMissingPolicy
import com.wisp.core.policy.AttachedNodeLifecycle
import com.wisp.core.policy.AttachedNodeRef
import com.wisp.core.policy.AttachedNodeResolver
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyAuditor
import com.wisp.core.policy.PolicyQuery
import com.wisp.core.policy.PolicyQueryInput
import com.wisp.core.policy.PolicyTarget
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.Scheme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class V170AttachedLifecycleTest {

    private fun ssNode(id: String, name: String, server: String, port: Int = 443) = Node(
        id = id,
        name = name,
        type = NodeTypes.SHADOWSOCKS,
        server = server,
        port = port,
        params = NodeParams(method = "aes-256-gcm", password = "pw-$server"),
    )

    private fun hostConfig() = WispConfig(
        id = "p_main",
        name = "主力订阅",
        nodes = listOf(ssNode("hk1", "香港 01", "hk1.example.com")),
        groups = listOf(Group("g_main", "默认代理", GroupType.SELECT, listOf("hk1"))),
        defaultProxy = "g_main",
    )

    @Test
    fun missingAttachedNodeWithRejectPolicyCompilesFailClosedAndNeverLeaksToDefaultOrDirect() {
        val host = hostConfig()
        val ref = AttachedNodeRef(
            id = "home_us",
            sourceProfileId = "p_deleted",
            sourceNodeId = "us_res",
            cachedNodeName = "美国家宽",
            cachedSourceName = "家宽自建",
            onMissing = AttachedMissingPolicy.REJECT,
        )
        val policy = ProfilePolicy(
            attachedNodes = listOf(ref),
            personalRules = listOf(
                PersonalRule("r1", RuleTypes.DOMAIN, "claude.ai", ref.policyTarget, enabled = true),
            ),
            appPolicies = mapOf("com.openai.chatgpt" to ref.policyTarget),
        )
        val res = AttachedNodeResolver.resolve(host.id, policy.attachedNodes, emptyMap())
        assertEquals(1, res.missing.size)

        val compiled = Compiler.compile(
            config = host,
            mode = ProxyMode.RULE,
            settings = EffectiveSettings(appRoutingSupported = true),
            scheme = Scheme.ORIGINAL,
            policy = policy,
            adSettings = AdSettings(enabled = false),
            attachedNodes = res,
        )
        val rules = Json.parseToJsonElement(compiled.configJson).jsonObject["route"]!!.jsonObject["rules"]!!.jsonArray
        val claudeRule = rules.firstOrNull {
            it.jsonObject["domain"]?.jsonArray?.any { d -> d.jsonPrimitive.content == "claude.ai" } == true
        }
        assertNotNull(claudeRule)
        assertEquals("reject", claudeRule.jsonObject["action"]?.jsonPrimitive?.content)

        val appRule = rules.firstOrNull {
            it.jsonObject["package_name"]?.jsonArray?.any { p -> p.jsonPrimitive.content == "com.openai.chatgpt" } == true
        }
        assertNotNull(appRule)
        assertEquals("reject", appRule.jsonObject["action"]?.jsonPrimitive?.content)
        assertTrue(compiled.warnings.any { it.message.contains("防泄漏") })

        val q = PolicyQuery.evaluate(
            config = host,
            mode = ProxyMode.RULE,
            scheme = Scheme.ORIGINAL,
            policy = policy,
            adSettings = AdSettings(enabled = false),
            settings = EffectiveSettings(appRoutingSupported = true),
            input = PolicyQueryInput("claude.ai"),
            attachedNodes = res,
        )
        assertEquals(PolicyTarget.REJECT, q.target)
        assertTrue(q.conditions.any { it.contains("防泄漏") })

        val audit = PolicyAuditor.audit(host, policy, ProfilePolicy(), res)
        assertTrue(audit.all { it.reason.contains("防泄漏") })
    }

    @Test
    fun losslessRebindPreservesRefIdOnMissingAndAllRulesAppsAndScenes() {
        val oldNode = ssNode("old_us", "旧家宽", "old-us.example.com")
        val newNode = ssNode("new_us", "新家宽 02", "new-us.example.com")
        val original = AttachedNodeRef(
            id = "fixed_ref",
            sourceProfileId = "p_old",
            sourceNodeId = oldNode.id,
            paramHash = AttachedNodeResolver.nodeParamHash(oldNode),
            cachedNodeName = oldNode.name,
            cachedSourceName = "旧来源",
            onMissing = AttachedMissingPolicy.REJECT,
        )

        val rebound = AttachedNodeLifecycle.rebind(original, "p_new", newNode, "新来源")
        assertEquals("fixed_ref", rebound.id)
        assertEquals(original.policyTarget, rebound.policyTarget)
        assertEquals(AttachedMissingPolicy.REJECT, rebound.onMissing)
        assertEquals("p_new", rebound.sourceProfileId)
        assertEquals("new_us", rebound.sourceNodeId)
        assertEquals("新家宽 02", rebound.cachedNodeName)
        assertEquals("新来源", rebound.cachedSourceName)

        val newSrcConfig = WispConfig(id = "p_new", name = "新来源", nodes = listOf(newNode), groups = emptyList(), defaultProxy = "new_us")
        val resolved = AttachedNodeResolver.resolve("p_main", listOf(rebound), mapOf("p_new" to newSrcConfig))
        assertEquals(1, resolved.resolved.size)
        assertTrue(resolved.missing.isEmpty())
        assertEquals("ext:fixed_ref", resolved.resolved.single().outboundTag)
        assertEquals("new-us.example.com", resolved.resolved.single().node.server)
    }

    @Test
    fun usageDeletionAndSourceUpdateImpactComputeExactAffectedCounts() {
        val usNode = ssNode("us1", "美国独享", "us.example.com")
        val jpNode = ssNode("jp1", "日本家宽", "jp.example.com")
        val ref = AttachedNodeRef(
            id = "ref_us",
            sourceProfileId = "p_src",
            sourceNodeId = usNode.id,
            paramHash = AttachedNodeResolver.nodeParamHash(usNode),
            cachedNodeName = usNode.name,
            cachedSourceName = "独享来源",
            onMissing = AttachedMissingPolicy.REJECT,
        )
        val mainPolicy = ProfilePolicy(
            attachedNodes = listOf(ref),
            personalRules = listOf(
                PersonalRule("r1", RuleTypes.DOMAIN, "claude.ai", ref.policyTarget),
                PersonalRule("r2", RuleTypes.DOMAIN_SUFFIX, "openai.com", ref.policyTarget),
            ),
            appPolicies = mapOf("com.openai.chatgpt" to ref.policyTarget),
        )
        val scenes = mapOf("p_main" to mapOf("公司 Wi-Fi" to mapOf("com.slack" to ref.policyTarget)))
        val allPolicies = mapOf("p_main" to mainPolicy, "p_src" to ProfilePolicy())
        val names = mapOf("p_main" to "主力订阅", "p_src" to "独享来源")

        // Reverse usage
        val usage = AttachedNodeLifecycle.usageOf(ref.id, mainPolicy, scenes["p_main"]!!)
        assertEquals(2, usage.personalRules.size)
        assertEquals(listOf("com.openai.chatgpt"), usage.appPackages)
        assertEquals(listOf("公司 Wi-Fi" to "com.slack"), usage.sceneApps)
        assertEquals("2 条规则、1 个应用、1 项场景", usage.conciseSummary())

        // Referencing host lookup
        assertEquals(listOf("主力订阅"), AttachedNodeLifecycle.referencingHostsOfNode("p_src", usNode, allPolicies, names))
        assertTrue(AttachedNodeLifecycle.referencingHostsOfNode("p_src", jpNode, allPolicies, names).isEmpty())

        // Deletion impact
        val delImpact = AttachedNodeLifecycle.profileDeletionImpact("p_src", allPolicies, names, scenes)
        assertFalse(delImpact.isEmpty)
        assertEquals(1, delImpact.totalNodes)
        assertEquals(2, delImpact.totalRules)
        assertEquals(1, delImpact.totalApps)
        assertEquals(1, delImpact.totalSceneApps)
        assertTrue(delImpact.hasFailClosed)
        assertTrue(delImpact.formatWarning("删除")?.contains("防泄漏") == true)

        // Update impact: renamed node with same params -> 0 impact!
        val renamedSameParams = usNode.copy(id = "us1_new", name = "美国独享 Pro")
        val renamedCfg = WispConfig(id = "p_src", name = "独享来源", nodes = listOf(renamedSameParams, jpNode), groups = emptyList(), defaultProxy = "us1_new")
        val noImpact = AttachedNodeLifecycle.sourceUpdateImpact("p_src", renamedCfg, allPolicies, names, scenes)
        assertTrue(noImpact.isEmpty)

        // Update impact: node removed -> exact impact reported!
        val removedCfg = WispConfig(id = "p_src", name = "独享来源", nodes = listOf(jpNode), groups = emptyList(), defaultProxy = "jp1")
        val removedImpact = AttachedNodeLifecycle.sourceUpdateImpact("p_src", removedCfg, allPolicies, names, scenes)
        assertFalse(removedImpact.isEmpty)
        assertEquals(removedImpact, AttachedNodeLifecycle.sourceUpdateImpact(
            "p_src", removedCfg, allPolicies, names, scenes, previousConfig = renamedCfg,
        ))
        assertTrue(AttachedNodeLifecycle.sourceUpdateImpact(
            "p_src", removedCfg, allPolicies, names, scenes, previousConfig = removedCfg,
        ).isEmpty)
        assertEquals(1, removedImpact.totalNodes)
        assertEquals(2, removedImpact.totalRules)
    }

    @Test
    fun legacyV16AttachedRefJsonDefaultsToFallbackDefault() {
        val legacyJson = """{"id":"a1","sourceProfileId":"p2","sourceNodeId":"n2","paramHash":"abc","cachedNodeName":"US","cachedSourceName":"Solo"}"""
        val decoded = Json.decodeFromString(AttachedNodeRef.serializer(), legacyJson)
        assertEquals(AttachedMissingPolicy.FALLBACK_DEFAULT, decoded.onMissing)
    }
}
