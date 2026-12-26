package com.wisp.core

import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProbeSpec
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Codes
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.AttachedNodeRef
import com.wisp.core.policy.AttachedNodeResolver
import com.wisp.core.policy.AuditFixAction
import com.wisp.core.policy.AuditIssueKind
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyAuditor
import com.wisp.core.policy.PolicyImportDecisions
import com.wisp.core.policy.PolicyImportMode
import com.wisp.core.policy.PolicyParseResult
import com.wisp.core.policy.PolicyQuery
import com.wisp.core.policy.PolicyQueryInput
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.PolicyTransfer
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.Scheme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class V160AttachedNodesAndPortabilityTest {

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
        nodes = listOf(ssNode("n1", "香港 01", "hk1.example.com")),
        groups = listOf(Group("g_default", "默认代理", GroupType.SELECT, listOf("n1"))),
        defaultProxy = "g_default",
    )

    private fun sourceConfig(nodeId: String = "n1", nodeName: String = "美国独享") = WispConfig(
        id = "p_solo",
        name = "自建节点",
        nodes = listOf(ssNode(nodeId, nodeName, "us-home.example.com", 8443)),
        groups = listOf(Group("g_default", "默认代理", GroupType.SELECT, listOf(nodeId))),
        defaultProxy = "g_default",
    )

    @Test
    fun attachedNodeResolution_followsRenamedNodeByParamHashAndIsolatesOutbounds() {
        val host = hostConfig()
        val initialSource = sourceConfig("n1", "美国独享")
        val ref = AttachedNodeRef(
            id = "ref_us",
            sourceProfileId = "p_solo",
            sourceNodeId = "n1",
            paramHash = AttachedNodeResolver.nodeParamHash(initialSource.nodes.single()),
            cachedNodeName = "美国独享",
            cachedSourceName = "自建节点",
        )

        // Source updates and changes both node ID and display name, keeping identical server/port/params
        val renamedSource = sourceConfig("n_new_99", "美国家宽 01")
        val res = AttachedNodeResolver.resolve(
            hostProfileId = host.id,
            refs = listOf(ref),
            sourceConfigs = mapOf("p_solo" to renamedSource),
            sourceNames = mapOf("p_solo" to "自建节点"),
        )

        assertTrue(res.missing.isEmpty())
        assertEquals(1, res.resolved.size)
        val item = res.resolved.single()
        assertEquals("ext:ref_us", item.outboundTag)
        assertEquals("美国家宽 01 · 自建节点", item.displayLabel)
        assertEquals("n_new_99", res.updatedRefs["ref_us"]?.sourceNodeId)

        // Host config itself stays unpolluted; only injected view carries ext:ref_us
        val injected = AttachedNodeResolver.injectOutbounds(host, res)
        assertEquals(1, host.nodes.size)
        assertEquals(2, injected.nodes.size)
        assertEquals(host.groups, injected.groups)
        assertEquals(host.dns, injected.dns)
        assertTrue(injected.nodes.any { it.id == "ext:ref_us" })
    }

    @Test
    fun compilerAndPolicyAuditor_emitAttachedOutboundAndSafelyFallbackMissingToDefaultProxy() {
        val host = hostConfig()
        val src = sourceConfig("n1", "美国独享")
        val ref = AttachedNodeRef(
            id = "ref_us",
            sourceProfileId = "p_solo",
            sourceNodeId = "n1",
            paramHash = AttachedNodeResolver.nodeParamHash(src.nodes.single()),
            cachedNodeName = "美国独享",
            cachedSourceName = "自建节点",
        )
        val policy = ProfilePolicy(
            personalRules = listOf(
                PersonalRule("r_ai", RuleTypes.DOMAIN_SUFFIX, "chatgpt.com", ref.policyTarget, enabled = true),
            ),
            attachedNodes = listOf(ref),
        )

        // 1. Active attached node compiles isolated outbound + probe slot + route rule
        val okRes = AttachedNodeResolver.resolve(host.id, listOf(ref), mapOf("p_solo" to src))
        val compiledOk = Compiler.compile(
            config = host,
            mode = ProxyMode.RULE,
            settings = EffectiveSettings(),
            policy = policy,
            scheme = Scheme.SMART,
            attachedNodes = okRes,
        )
        val jsonOk = Json.parseToJsonElement(compiledOk.configJson).jsonObject
        val outbounds = jsonOk["outbounds"]!!.jsonArray
        assertTrue(outbounds.any { it.jsonObject["tag"]?.jsonPrimitive?.content == "ext:ref_us" })
        val probeSel = outbounds.first { it.jsonObject["tag"]?.jsonPrimitive?.content == ProbeSpec.selectorTag(0) }.jsonObject
        assertTrue(probeSel["outbounds"]!!.jsonArray.any { it.jsonPrimitive.content == "ext:ref_us" })
        val routeRules = jsonOk["route"]!!.jsonObject["rules"]!!.jsonArray
        val aiRule = routeRules.firstOrNull { r ->
            r.jsonObject["domain_suffix"]?.jsonArray?.any { it.jsonPrimitive.content == "chatgpt.com" } == true
        }?.jsonObject
        assertNotNull(aiRule)
        assertEquals("ext:ref_us", aiRule["outbound"]?.jsonPrimitive?.content)
        assertTrue(PolicyAuditor.audit(host, policy, ProfilePolicy(), okRes).isEmpty())

        // Rule query also resolves to the attached node display label
        val qr = PolicyQuery.evaluate(
            config = host,
            mode = ProxyMode.RULE,
            scheme = Scheme.SMART,
            policy = policy,
            adSettings = AdSettings(),
            settings = EffectiveSettings(),
            input = PolicyQueryInput("chatgpt.com"),
            attachedNodes = okRes,
        )
        assertEquals("美国独享 · 自建节点", qr.targetLabel)

        // 2. Deleted source profile -> NEVER silently falls back to DIRECT! Must safely fall back to defaultProxy.
        val missingRes = AttachedNodeResolver.resolve(host.id, listOf(ref), emptyMap())
        assertEquals(1, missingRes.missing.size)
        val compiledMissing = Compiler.compile(
            config = host,
            mode = ProxyMode.RULE,
            settings = EffectiveSettings(),
            policy = policy,
            scheme = Scheme.SMART,
            attachedNodes = missingRes,
        )
        assertTrue(compiledMissing.warnings.any { it.code == Codes.W_POLICY_TARGET_FALLBACK && it.message.contains("美国独享") })
        val jsonMissing = Json.parseToJsonElement(compiledMissing.configJson).jsonObject
        val missingRouteRules = jsonMissing["route"]!!.jsonObject["rules"]!!.jsonArray
        val fallbackRule = missingRouteRules.firstOrNull { r ->
            r.jsonObject["domain_suffix"]?.jsonArray?.any { it.jsonPrimitive.content == "chatgpt.com" } == true
        }?.jsonObject
        assertNotNull(fallbackRule)
        assertEquals("g_default", fallbackRule["outbound"]?.jsonPrimitive?.content)
        assertFalse(fallbackRule["outbound"]?.jsonPrimitive?.content == "direct")

        val issues = PolicyAuditor.audit(host, policy, ProfilePolicy(), missingRes)
        assertEquals(1, issues.size)
        assertEquals(AuditIssueKind.INVALID_TARGET, issues.single().kind)
        assertEquals(AuditFixAction.REPOINT_DEFAULT_PROXY, issues.single().fixAction)
        assertTrue(issues.single().reason.contains("附加节点"))
    }

    @Test
    fun policyTransferV2_separatesPortableFromAndroidAppsAndRemainsBackwardCompatibleWithV1() {
        val globalPolicy = ProfilePolicy(
            personalRules = listOf(PersonalRule("g1", RuleTypes.DOMAIN_SUFFIX, "openai.com", PolicyTargets.PROXY)),
            appPolicies = mapOf("com.netease.uu" to Targets.DIRECT),
        )
        val ads = AdSettings(enabled = true, allowDomains = listOf("ok.example.com"), blockDomains = listOf("ad.example.com"))
        val backup = PolicyTransfer.exportBackup(
            globalPolicy = globalPolicy,
            adSettings = ads,
            appVersion = "1.6.0",
        )
        assertEquals(PolicyTransfer.VERSION, backup.version)
        assertEquals(PolicyTransfer.PLATFORM_ANDROID, backup.platform)
        assertEquals(1, backup.portable?.globalRules?.size)
        assertEquals(1, backup.platformApps?.androidGlobal?.size)

        val encoded = PolicyTransfer.encode(backup)
        val reparsed = assertIs<PolicyParseResult.Ok>(PolicyTransfer.parse(encoded)).backup
        assertEquals(backup, reparsed)

        // Legacy v1 JSON backup continues to parse cleanly
        val v1Json = """{"format":"wisp-policy","version":1,"globalRules":[{"type":"DOMAIN","value":"example.com","target":"DIRECT","enabled":true}]}"""
        val v1Parsed = assertIs<PolicyParseResult.Ok>(PolicyTransfer.parse(v1Json)).backup
        assertEquals(1, v1Parsed.version)
        assertEquals(1, v1Parsed.globalRules?.size)

        // Future Windows v2 backup carrying only `portable` + `platformApps.windowsGlobal` imports portable rules cleanly on Android
        val windowsV2Json = """
            {
              "format": "wisp-policy",
              "version": 2,
              "platform": "windows",
              "portable": {
                "globalRules": [{"type":"DOMAIN_SUFFIX","value":"claude.ai","target":"PROXY","enabled":true}],
                "adSettings": {"enabled":true,"allowDomains":[],"blockDomains":["ads.test.com"]}
              },
              "platformApps": {
                "windowsGlobal": [{"processName":"Code.exe","target":"DIRECT"}]
              }
            }
        """.trimIndent()
        val winParsed = assertIs<PolicyParseResult.Ok>(PolicyTransfer.parse(windowsV2Json)).backup
        assertEquals(PolicyTransfer.PLATFORM_WINDOWS, winParsed.platform)
        assertEquals(1, winParsed.globalRules?.size)
        assertEquals("claude.ai", winParsed.globalRules?.single()?.value)
        assertEquals(true, winParsed.adSettings?.enabled)
        assertTrue(winParsed.globalApps.isNullOrEmpty())
    }

    @Test
    fun coreModule_containsZeroAndroidDependencies() {
        val candidates = listOf(
            File("src/main/kotlin"),
            File("core/src/main/kotlin"),
        )
        val root = candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate core/src/main/kotlin from ${File(".").absolutePath}")
        val violations = mutableListOf<String>()
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            file.readLines().forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("import android.") || trimmed.startsWith("import androidx.")) {
                    violations += "${file.name}:${idx + 1}: $trimmed"
                }
            }
        }
        assertTrue(violations.isEmpty(), ":core must stay 100% pure JVM without Android imports, found: $violations")
    }

    @Test
    fun restoringProfileRulesNeverUnhooksLocalAttachedNodes() {
        val ref = AttachedNodeRef("ref1", "p_solo", "n1")
        val current = ProfilePolicy(attachedNodes = listOf(ref), appPolicies = mapOf("com.local" to ref.policyTarget))
        val json = """{"format":"wisp-policy","version":2,"profileSection":{"personalRules":[
            {"type":"DOMAIN","value":"sample.org","target":"PROXY","enabled":true}]}}"""
        val backup = assertIs<PolicyParseResult.Ok>(PolicyTransfer.parse(json)).backup
        for (mode in PolicyImportMode.entries) {
            val plan = PolicyTransfer.planImport(backup, ProfilePolicy(), current, AdSettings(), hostConfig(), emptySet(), true, mode)
            val result = PolicyTransfer.applyPlan(plan, ProfilePolicy(), current, AdSettings(), PolicyImportDecisions()) { "r1" }
            val restored = assertNotNull(result.nextProfile)
            assertEquals(current.attachedNodes, restored.attachedNodes)
            assertEquals(current.appPolicies, restored.appPolicies)
            assertEquals("sample.org", restored.personalRules.single().value)
        }
    }

    @Test
    fun desktopReplacementDoesNotClearAndroidAppsFromEmptyLegacyMirrors() {
        val json = """{"format":"wisp-policy","version":2,"platform":"windows","globalApps":[],
            "profileSection":{"appPolicies":[],"personalRules":[]},"portable":{"globalRules":[]},
            "platformApps":{"windowsGlobal":[{"processName":"Code.exe","target":"PROXY"}]}}"""
        val backup = assertIs<PolicyParseResult.Ok>(PolicyTransfer.parse(json)).backup
        val current = ProfilePolicy(appPolicies = mapOf("com.local" to Targets.DIRECT))
        val plan = PolicyTransfer.planImport(backup, current, current, AdSettings(), hostConfig(), emptySet(), true, PolicyImportMode.REPLACE)
        val restored = PolicyTransfer.applyPlan(plan, current, current, AdSettings(), PolicyImportDecisions()) { "r1" }
        assertEquals(current.appPolicies, restored.nextGlobal.appPolicies)
        assertEquals(current.appPolicies, restored.nextProfile?.appPolicies)
    }

    @Test
    fun androidProfileAppsCanBeTheOnlyV2Section() {
        val json = """{"format":"wisp-policy","version":2,"platformApps":{"androidProfile":[
            {"packageName":"com.local","target":"PROXY"}]}}"""
        val backup = assertIs<PolicyParseResult.Ok>(PolicyTransfer.parse(json)).backup
        assertEquals("com.local", backup.profileSection?.appPolicies?.single()?.packageName)
        assertEquals(null, backup.profileSection?.personalRules)
    }

    @Test
    fun inconsistentV2MirrorsCannotEraseRulesDuringReplacement() {
        val json = """{"format":"wisp-policy","version":2,"globalRules":[],"portable":{"globalRules":[
            {"type":"DOMAIN","value":"sample.org","target":"PROXY","enabled":true}]}}"""
        assertIs<PolicyParseResult.Error>(PolicyTransfer.parse(json))
    }
}
