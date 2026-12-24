package com.wisp.core

import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.PerAppMode
import com.wisp.core.compile.ProbeSpec
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Codes
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.Rule
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.BundledPolicyData
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyData
import com.wisp.core.policy.PolicyEngine
import com.wisp.core.policy.PolicyQuery
import com.wisp.core.policy.PolicyQueryInput
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.Scheme
import com.wisp.core.model.Targets.DIRECT as DIRECT_TARGET
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyTest {
    private val n1 = Node(id = "n1", name = "香港一", type = "shadowsocks", server = "a.example", port = 8388)
    private val n2 = Node(id = "n2", name = "日本二", type = "shadowsocks", server = "b.example", port = 8388)

    private fun config(rules: List<Rule> = listOf(Rule(id = "r_001", type = RuleTypes.MATCH, target = "g_default"))) = WispConfig(
        id = "p_test",
        name = "测试",
        updatedAt = "2026-12-24T00:00:00Z",
        nodes = listOf(n1, n2),
        groups = listOf(
            Group(id = "g_default", name = "默认组", type = GroupType.SELECT, members = listOf("n1", "n2")),
            Group(id = "g_auto", name = "自动组", type = GroupType.URL_TEST, members = listOf("n1", "n2")),
        ),
        defaultProxy = "g_default",
        rules = rules,
    )

    private fun compile(
        cfg: WispConfig = config(),
        mode: ProxyMode = ProxyMode.RULE,
        policy: ProfilePolicy = ProfilePolicy(),
        ads: AdSettings = AdSettings(),
        scheme: String? = "smart",
        data: PolicyData = BundledPolicyData.data,
    ): kotlinx.serialization.json.JsonObject {
        val json = Compiler.compile(
            config = cfg,
            mode = mode,
            settings = EffectiveSettings(),
            policy = policy,
            adSettings = ads,
            scheme = scheme,
            policyData = data,
        ).configJson
        return Json.parseToJsonElement(json).jsonObject
    }

    private fun businessRules(root: JsonObject): List<JsonObject> {
        val rules = root.getValue("route").jsonObject.getValue("rules").jsonArray.map { it.jsonObject }
        return rules.drop(ProbeSpec.SLOT_COUNT + 2)
    }

    private fun query(
        cfg: WispConfig = config(),
        host: String,
        app: String? = null,
        scheme: String? = "smart",
        policy: ProfilePolicy = ProfilePolicy(),
        ads: AdSettings = AdSettings(),
        mode: ProxyMode = ProxyMode.RULE,
        settings: EffectiveSettings = EffectiveSettings(),
        data: PolicyData = BundledPolicyData.data,
    ) = PolicyQuery.evaluate(cfg, mode, scheme, policy, ads, settings, PolicyQueryInput(host, app), data)

    // ------------------------------------------------------------------ bundled data

    @Test fun bundledPolicyDataIsVerifiedAndUsable() {
        val data = BundledPolicyData.data
        assertEquals(3, data.datasetInfo.size)
        assertTrue(data.datasetInfo.all { it.sha256.length == 64 && it.sourceUrl.startsWith("https://") && it.license.isNotBlank() })
        assertTrue(data.hasDomesticDomains)
        assertTrue(data.hasDomesticIps)
        assertTrue(data.hasAdDomains)
        assertTrue(data.domesticDomains.matches("www.baidu.com"))
        assertTrue(data.domesticDomains.matches("baidu.com"))
        assertFalse(data.domesticDomains.matches("baidu.com.evil.example"))
        assertFalse(data.domesticDomains.matches("notbaidu.com"))
        assertTrue(data.domesticIpMatches(com.wisp.core.policy.parseIpAddress("1.1.8.8")!!))
        assertFalse(data.domesticIpMatches(com.wisp.core.policy.parseIpAddress("8.8.8.8")!!))
        assertTrue(data.adDomains.matches("ad.doubleclick.net"))
        assertFalse(data.adDomains.matches("notdoubleclick.net"))
    }

    // ------------------------------------------------------------------ compiler / scheme

    @Test fun smartSchemeCompilesBundledDomesticRulesAndProxyFinal() {
        val cfg = config(
            listOf(
                Rule(id = "r_001", type = RuleTypes.DOMAIN_SUFFIX, value = "corp.example", target = "n2"),
                Rule(id = "r_002", type = RuleTypes.MATCH, target = "n2"),
            ),
        )
        val json = Compiler.compile(cfg, ProxyMode.RULE, EffectiveSettings(), scheme = Scheme.SMART)
        val root = Json.parseToJsonElement(json.configJson).jsonObject
        val route = root.getValue("route").jsonObject
        assertEquals(JsonPrimitive("g_default"), route["final"])
        val rules = businessRules(root)
        // Smart ignores subscription rules: the original suite does not appear.
        assertTrue(rules.none { it["domain_suffix"] != null })
        assertTrue(rules.any { it["rule_set"]?.jsonArray?.single() == JsonPrimitive(Compiler.POLICY_DOMESTIC_DOMAINS_TAG) && it["outbound"] == JsonPrimitive("direct") })
        assertTrue(rules.any { it["rule_set"]?.jsonArray?.single() == JsonPrimitive(Compiler.POLICY_DOMESTIC_IPS_TAG) && it["outbound"] == JsonPrimitive("direct") })
        val ruleSets = route.getValue("rule_set").jsonArray.map { it.jsonObject }
        val domains = ruleSets.single { it["tag"] == JsonPrimitive(Compiler.POLICY_DOMESTIC_DOMAINS_TAG) }
        assertEquals(JsonPrimitive("source"), domains["format"])
        assertTrue(domains.getValue("path").jsonPrimitive.content.endsWith("rule_sets/policy-domestic-domains.json"))
        assertNotNull(json.ruleSetFiles.keys.firstOrNull { it.endsWith("policy-domestic-domains.json") })
        assertNotNull(json.ruleSetFiles.keys.firstOrNull { it.endsWith("policy-domestic-ips.json") })
        val dnsRules = root.getValue("dns").jsonObject.getValue("rules").jsonArray.map { it.jsonObject }
        assertTrue(dnsRules.any { it["rule_set"]?.jsonPrimitive?.content == Compiler.POLICY_DOMESTIC_DOMAINS_TAG })
        assertTrue(json.warnings.none { it.code == Codes.W_COMPILE_GEOSITE_CN_MISSING })
    }

    @Test fun proxyOnlySchemeEndsDirectWithoutBusinessRules() {
        val cfg = config(listOf(Rule(id = "r_001", type = RuleTypes.DOMAIN, value = "x.example", target = "n2")))
        val root = compile(cfg, policy = ProfilePolicy(), scheme = Scheme.PROXY_ONLY)
        val route = root.getValue("route").jsonObject
        assertEquals(JsonPrimitive("direct"), route["final"])
        val rules = businessRules(root)
        assertFalse(rules.any { it["domain"] != null })
        assertFalse(rules.any { r -> r["rule_set"]?.jsonArray?.any { it == JsonPrimitive(Compiler.POLICY_DOMESTIC_DOMAINS_TAG) } == true })
        // No smart rule sets are written for proxy-only.
        val ruleSets = route["rule_set"]?.let { it.jsonArray.map { r -> r.jsonObject["tag"] } }.orEmpty()
        assertFalse(ruleSets.any { it == JsonPrimitive(Compiler.POLICY_DOMESTIC_DOMAINS_TAG) })
    }

    @Test fun originalSchemeKeepsRulesResolveAndRejectMatch() {
        val cfg = config(
            listOf(
                Rule(id = "r_001", type = RuleTypes.DOMAIN_SUFFIX, value = "corp.example", target = "n2"),
                Rule(id = "r_002", type = RuleTypes.IP_CIDR, value = "10.0.0.0/8", target = "REJECT"),
                Rule(id = "r_003", type = RuleTypes.IP_CIDR, value = "192.168.0.0/16", target = "n2", noResolve = true),
                Rule(id = "r_004", type = RuleTypes.MATCH, target = "g_auto"),
            ),
        )
        val root = compile(cfg, scheme = Scheme.ORIGINAL)
        val route = root.getValue("route").jsonObject
        assertEquals(JsonPrimitive("g_auto"), route["final"])
        val rules = businessRules(root)
        val domainIdx = rules.indexOfFirst { it["domain_suffix"] != null }
        assertTrue(rules[domainIdx]["outbound"] == JsonPrimitive("n2"))
        // A single resolve precedes the first IP rule that does not opt out.
        val resolveIdx = rules.indexOfFirst { it["action"] == JsonPrimitive("resolve") }
        val ipRejectIdx = rules.indexOfFirst { it["ip_cidr"] != null && it["action"] == JsonPrimitive("reject") }
        val noResolveIdx = rules.indexOfFirst { it["ip_cidr"] != null && it["outbound"] == JsonPrimitive("n2") }
        assertTrue(resolveIdx in 0 until ipRejectIdx)
        assertTrue(resolveIdx < noResolveIdx)
        assertEquals(1, rules.count { it["action"] == JsonPrimitive("resolve") })
        // MATCH -> REJECT becomes a final unconditional reject, not route.final = REJECT.
        val rejectCfg = config(
            listOf(
                Rule(id = "r_001", type = RuleTypes.DOMAIN, value = "ok.example", target = "DIRECT"),
                Rule(id = "r_002", type = RuleTypes.MATCH, target = "REJECT"),
            ),
        )
        val rejectRoot = compile(rejectCfg, scheme = Scheme.ORIGINAL)
        val rejectRoute = rejectRoot.getValue("route").jsonObject
        assertEquals(JsonPrimitive("g_default"), rejectRoute["final"])
        val tail = rejectRoute.getValue("rules").jsonArray.last().jsonObject
        assertEquals(JsonPrimitive("reject"), tail["action"])
        assertEquals(1, tail.size)
    }

    @Test fun legacyNullSchemeIsOriginal() {
        val cfg = config(
            listOf(
                Rule(id = "r_001", type = RuleTypes.DOMAIN_SUFFIX, value = "legacy.example", target = "n2"),
                Rule(id = "r_002", type = RuleTypes.MATCH, target = DIRECT_TARGET),
            ),
        )
        val legacy = compile(cfg, scheme = null)
        val explicit = compile(cfg, scheme = Scheme.ORIGINAL)
        assertEquals(explicit.toString(), legacy.toString())
        assertEquals(JsonPrimitive("direct"), legacy.getValue("route").jsonObject["final"])
        assertEquals(Scheme.ORIGINAL, Scheme.normalize(null))
        assertEquals("原配置", Scheme.label(null))
        assertEquals("智能分流", Scheme.label(Scheme.SMART))
        assertEquals("仅指定代理", Scheme.label(Scheme.PROXY_ONLY))
    }

    @Test fun adFilterCompilesRejectWithAllowSkip() {
        val ads = AdSettings(enabled = true, allowDomains = listOf("keep.example.com"), blockDomains = listOf("custom-ads.example.com"))
        val json = Compiler.compile(config(), ProxyMode.RULE, EffectiveSettings(), adSettings = ads, scheme = Scheme.SMART)
        val root = Json.parseToJsonElement(json.configJson).jsonObject
        val first = businessRules(root).first()
        assertEquals(JsonPrimitive("logical"), first["type"])
        assertEquals(JsonPrimitive("and"), first["mode"])
        assertEquals(JsonPrimitive("reject"), first["action"])
        val parts = first.getValue("rules").jsonArray.map { it.jsonObject }
        assertEquals(Compiler.POLICY_AD_BLOCK_TAG, parts[0].getValue("rule_set").jsonArray.single().jsonPrimitive.content)
        assertEquals(JsonPrimitive(true), parts[1]["invert"])
        assertEquals(Compiler.POLICY_AD_ALLOW_TAG, parts[1].getValue("rule_set").jsonArray.single().jsonPrimitive.content)
        val blockFile = json.ruleSetFiles.entries.single { it.key.endsWith("policy-ad-block.json") }.value.decodeToString()
        assertTrue(blockFile.contains("\"custom-ads.example.com\""))
        assertTrue(blockFile.contains("\"doubleclick.net\""))
        val allowFile = json.ruleSetFiles.entries.single { it.key.endsWith("policy-ad-allow.json") }.value.decodeToString()
        assertTrue(allowFile.contains("\"keep.example.com\""))

        // Disabled ads emit no ad layer and no ad files.
        val off = Compiler.compile(config(), ProxyMode.RULE, EffectiveSettings(), scheme = Scheme.SMART)
        assertFalse(off.configJson.contains(Compiler.POLICY_AD_BLOCK_TAG))
        assertTrue(off.ruleSetFiles.keys.none { it.contains("policy-ad-") })

        // Custom block only (no allow list): a plain rule_set reject.
        val onlyBlock = Compiler.compile(
            config(), ProxyMode.RULE, EffectiveSettings(), scheme = Scheme.SMART,
            adSettings = AdSettings(enabled = true, blockDomains = listOf("ads.example")),
        )
        val onlyRoot = Json.parseToJsonElement(onlyBlock.configJson).jsonObject
        val onlyFirst = businessRules(onlyRoot).first()
        assertEquals(JsonPrimitive("reject"), onlyFirst["action"])
        assertEquals(Compiler.POLICY_AD_BLOCK_TAG, onlyFirst.getValue("rule_set").jsonArray.single().jsonPrimitive.content)
        val onlyBlockFile = onlyBlock.ruleSetFiles.entries.single { it.key.endsWith("policy-ad-block.json") }.value.decodeToString()
        assertTrue(onlyBlockFile.contains("\"ads.example\""))
        assertTrue(onlyBlockFile.contains("\"doubleclick.net\""))
    }

    @Test fun personalAppAndSchemeOrderWithFallbackWarnings() {
        val policy = ProfilePolicy(
            personalRules = listOf(
                PersonalRule(id = "pr_1", type = RuleTypes.DOMAIN, value = "one.example", target = PolicyTargets.node("n2")),
                PersonalRule(id = "pr_2", type = RuleTypes.DOMAIN_SUFFIX, value = "two.example", target = "DIRECT", enabled = false),
                PersonalRule(id = "pr_3", type = RuleTypes.IP_CIDR, value = "203.0.113.0/24", target = PolicyTargets.PROXY),
                PersonalRule(id = "pr_4", type = RuleTypes.DOMAIN_KEYWORD, value = "gone", target = PolicyTargets.node("n_missing")),
            ),
            appPolicies = mapOf(
                "com.zeta" to PolicyTargets.node("n2"),
                "com.alpha" to "DIRECT",
                "com.follow" to "FOLLOW",
            ),
        )
        val json = Compiler.compile(config(), ProxyMode.RULE, EffectiveSettings(), policy = policy, scheme = Scheme.SMART)
        val root = Json.parseToJsonElement(json.configJson).jsonObject
        val business = businessRules(root)
        // Personal order: pr_1, pr_3 (resolve precedes pr_3), pr_4; disabled pr_2 skipped.
        assertTrue(business[0]["domain"] != null)
        assertEquals(JsonPrimitive("n2"), business[0]["outbound"])
        val resolveIdx = business.indexOfFirst { it["action"] == JsonPrimitive("resolve") }
        assertTrue(resolveIdx > 0)
        val ipIdx = business.indexOfFirst { it["ip_cidr"] != null }
        assertEquals(resolveIdx + 1, ipIdx)
        assertEquals(JsonPrimitive("g_default"), business[ipIdx]["outbound"])
        val keywordIdx = business.indexOfFirst { it["domain_keyword"] != null }
        assertEquals(JsonPrimitive("g_default"), business[keywordIdx]["outbound"])
        // App overrides sorted by package name after personal entries, before smart rules.
        val appA = business.indexOfFirst { it["package_name"] != null && it["package_name"]!!.jsonArray.single() == JsonPrimitive("com.alpha") }
        val appZ = business.indexOfFirst { it["package_name"] != null && it["package_name"]!!.jsonArray.single() == JsonPrimitive("com.zeta") }
        assertTrue(appA in (keywordIdx + 1) until appZ)
        assertEquals(JsonPrimitive("direct"), business[appA]["outbound"])
        assertEquals(JsonPrimitive("n2"), business[appZ]["outbound"])
        val smartIdx = business.indexOfFirst { r -> r["rule_set"]?.jsonArray?.any { it == JsonPrimitive(Compiler.POLICY_DOMESTIC_DOMAINS_TAG) } == true }
        assertTrue(smartIdx > appZ)
        // FOLLOW is not compiled as an app rule.
        assertFalse(json.configJson.contains("com.follow"))
        assertTrue(json.warnings.any { it.code == Codes.W_POLICY_TARGET_FALLBACK && it.message.contains("gone") })
    }

    @Test fun missingPolicyDataDegradesWithoutPretending() {
        val empty = PolicyData()
        val json = Compiler.compile(config(), ProxyMode.RULE, EffectiveSettings(), scheme = Scheme.SMART, policyData = empty)
        assertTrue(json.warnings.any { it.code == Codes.W_POLICY_DATA_MISSING })
        val root = Json.parseToJsonElement(json.configJson).jsonObject
        assertEquals(JsonPrimitive("g_default"), root.getValue("route").jsonObject["final"])
        assertFalse(json.configJson.contains(Compiler.POLICY_DOMESTIC_DOMAINS_TAG))
        assertFalse(json.configJson.contains(Compiler.POLICY_DOMESTIC_IPS_TAG))

        val adOff = Compiler.compile(
            config(), ProxyMode.RULE, EffectiveSettings(), scheme = Scheme.SMART,
            adSettings = AdSettings(enabled = true), policyData = empty,
        )
        assertTrue(adOff.warnings.any { it.code == Codes.W_POLICY_DATA_MISSING && it.where == "policy.ad" })
        assertFalse(adOff.configJson.contains(Compiler.POLICY_AD_BLOCK_TAG))
        // Custom block still works with missing built-in data.
        val custom = Compiler.compile(
            config(), ProxyMode.RULE, EffectiveSettings(), scheme = Scheme.SMART,
            adSettings = AdSettings(enabled = true, blockDomains = listOf("ads.example")), policyData = empty,
        )
        assertTrue(custom.configJson.contains(Compiler.POLICY_AD_BLOCK_TAG))
    }

    @Test fun compileIsDeterministicForPolicyInput() {
        val policy = ProfilePolicy(
            personalRules = listOf(PersonalRule(id = "pr_1", type = RuleTypes.DOMAIN_SUFFIX, value = "Example.COM", target = PolicyTargets.PROXY)),
            appPolicies = mapOf("com.a" to "DIRECT"),
        )
        val ads = AdSettings(enabled = true, allowDomains = listOf("ok.example"), blockDomains = listOf("bad.example"))
        fun run() = Compiler.compile(config(), ProxyMode.RULE, EffectiveSettings(), policy = policy, adSettings = ads, scheme = Scheme.SMART)
        assertEquals(run().configJson, run().configJson)
        assertEquals(run().ruleSetFiles.mapValues { it.value.decodeToString() }, run().ruleSetFiles.mapValues { it.value.decodeToString() })
    }

    // ------------------------------------------------------------------ rule queries

    @Test fun querySmartDomesticForeignAndIp() {
        val cfg = config()
        val domestic = query(cfg, "www.baidu.com")
        assertTrue(domestic.ok)
        assertEquals(DIRECT_TARGET, PolicyEngine.outboundTag(domestic.target!!, cfg))
        assertEquals("直连", domestic.targetLabel)
        assertEquals("智能分流 · 国内域名", domestic.source)
        assertFalse(domestic.conditional)

        val foreign = query(cfg, "www.example.com")
        assertEquals("g_default", PolicyEngine.outboundTag(foreign.target!!, cfg))
        assertEquals("默认代理 · 默认组", foreign.targetLabel)
        assertEquals("智能分流 · 其余流量", foreign.source)
        assertFalse(foreign.conditional)

        val domesticIp = query(cfg, "1.1.8.8")
        assertEquals(DIRECT_TARGET, PolicyEngine.outboundTag(domesticIp.target!!, cfg))
        assertEquals("智能分流 · 国内 IP", domesticIp.source)

        val foreignIp = query(cfg, "8.8.8.8")
        assertEquals("g_default", PolicyEngine.outboundTag(foreignIp.target!!, cfg))
        assertEquals("智能分流 · 其余流量", foreignIp.source)

        // URL / host:port / IPv6 forms all normalize to the same host.
        assertEquals("智能分流 · 国内域名", query(cfg, "https://www.baidu.com:443/search?q=1").source)
        assertEquals("智能分流 · 国内域名", query(cfg, "www.baidu.com:8443").source)
        assertEquals("默认代理 · 默认组", query(cfg, "[2001:4860:4860::8888]:443").targetLabel)
    }

    @Test fun queryAdLayersRespectAllowAndDomainBoundary() {
        val ads = AdSettings(enabled = true, allowDomains = listOf("allowed.example.com"), blockDomains = listOf("custom-ads.example.com"))
        val cfg = config()
        val builtin = query(cfg, "ad.doubleclick.net", ads = ads)
        assertEquals("拒绝", builtin.targetLabel)
        assertEquals("广告过滤 · 内置规则", builtin.source)

        val boundary = query(cfg, "doubleclick.net.evil.example", ads = ads)
        assertEquals("默认代理 · 默认组", boundary.targetLabel)
        assertEquals("智能分流 · 其余流量", boundary.source)

        val custom = query(cfg, "x.custom-ads.example.com", ads = ads)
        assertEquals("拒绝", custom.targetLabel)
        assertEquals("广告过滤 · 自定义拦截", custom.source)

        // Allow list skips only the ad layer; later rules still decide (personal rule first).
        val policy = ProfilePolicy(personalRules = listOf(PersonalRule(id = "pr_1", type = RuleTypes.DOMAIN_SUFFIX, value = "allowed.example.com", target = "DIRECT")))
        val allowed = query(cfg, "sub.allowed.example.com", ads = ads, policy = policy)
        assertEquals("直连", allowed.targetLabel)
        assertEquals("个人规则「allowed.example.com」", allowed.source)
        assertTrue(allowed.conditions.any { it.contains("放行") })

        // Without a personal rule the allowed domain falls through to the scheme.
        val fallthrough = query(cfg, "allowed.example.com", ads = ads)
        assertEquals("默认代理 · 默认组", fallthrough.targetLabel)
        assertTrue(fallthrough.conditions.any { it.contains("放行") })

        // Ads disabled: built-in list does nothing.
        val off = query(cfg, "ad.doubleclick.net", ads = AdSettings(enabled = false))
        assertEquals("默认代理 · 默认组", off.targetLabel)

        // IP queries skip the domain-only ad layer.
        val ip = query(cfg, "8.8.8.8", ads = ads)
        assertEquals("默认代理 · 默认组", ip.targetLabel)
        assertTrue(ip.conditions.any { it.contains("IP 查询跳过广告层") })
    }

    @Test fun queryPersonalRulesOrderingDisableAndFallback() {
        val cfg = config()
        val policy = ProfilePolicy(
            personalRules = listOf(
                PersonalRule(id = "pr_1", type = RuleTypes.DOMAIN, value = "example.com", target = "REJECT"),
                PersonalRule(id = "pr_2", type = RuleTypes.DOMAIN_SUFFIX, value = "example.com", target = "DIRECT"),
                PersonalRule(id = "pr_3", type = RuleTypes.DOMAIN_KEYWORD, value = "baidu", target = "REJECT", enabled = false),
                PersonalRule(id = "pr_4", type = RuleTypes.IP_CIDR, value = "1.2.3.0/24", target = PolicyTargets.node("n2")),
                PersonalRule(id = "pr_5", type = RuleTypes.DOMAIN_SUFFIX, value = "broken.example", target = PolicyTargets.node("n_gone")),
            ),
        )
        val exact = query(cfg, "example.com", policy = policy, scheme = Scheme.ORIGINAL)
        assertEquals("拒绝", exact.targetLabel)
        assertEquals("个人规则「example.com」", exact.source)
        val sub = query(cfg, "a.example.com", policy = policy, scheme = Scheme.ORIGINAL)
        assertEquals("直连", sub.targetLabel)
        assertEquals("个人规则「example.com」", sub.source)
        // Disabled keyword does not override the smart scheme.
        val keyword = query(cfg, "www.baidu.com", policy = policy, scheme = Scheme.SMART)
        assertEquals("智能分流 · 国内域名", keyword.source)
        val ip = query(cfg, "1.2.3.4", policy = policy, scheme = Scheme.SMART)
        assertEquals("日本二", ip.targetLabel)
        assertEquals("个人规则「1.2.3.0/24」", ip.source)
        // A removed node target falls back to the default proxy with an explicit note.
        val fallback = query(cfg, "x.broken.example", policy = policy, scheme = Scheme.SMART)
        assertEquals("默认代理 · 默认组", fallback.targetLabel)
        assertEquals("个人规则「broken.example」", fallback.source)
        assertTrue(fallback.conditions.any { it.contains("已不存在，已回退到默认代理") })
    }

    @Test fun queryAppPoliciesAndMissingContext() {
        val cfg = config()
        val policy = ProfilePolicy(
            appPolicies = mapOf(
                "com.video" to "DIRECT",
                "com.chat" to PolicyTargets.node("n2"),
                "com.follow" to "FOLLOW",
            ),
        )
        val video = query(cfg, "www.baidu.com", app = "com.video", policy = policy)
        assertEquals("直连", video.targetLabel)
        assertEquals("应用策略「com.video」", video.source)
        val chat = query(cfg, "www.example.com", app = "com.chat", policy = policy)
        assertEquals("日本二", chat.targetLabel)
        assertEquals("应用策略「com.chat」", chat.source)
        // FOLLOW behaves like no entry.
        val follow = query(cfg, "www.baidu.com", app = "com.follow", policy = policy)
        assertEquals("智能分流 · 国内域名", follow.source)
        // Missing app context cannot evaluate app rules; result stays provisional.
        val noApp = query(cfg, "www.baidu.com", app = null, policy = policy)
        assertEquals("智能分流 · 国内域名", noApp.source)
        assertTrue(noApp.conditions.any { it.contains("未指定应用") })
        // A personal rule still beats app policies (personal first).
        val personalFirst = ProfilePolicy(
            personalRules = listOf(PersonalRule(id = "pr_1", type = RuleTypes.DOMAIN_SUFFIX, value = "baidu.com", target = "REJECT")),
            appPolicies = mapOf("com.video" to "DIRECT"),
        )
        val hit = query(cfg, "www.baidu.com", app = "com.video", policy = personalFirst)
        assertEquals("拒绝", hit.targetLabel)
    }

    @Test fun queryOriginalProxyOnlyGlobalAndDirectModes() {
        val cfg = config(
            listOf(
                Rule(id = "r_001", type = RuleTypes.DOMAIN_SUFFIX, value = "corp.example", target = "DIRECT"),
                Rule(id = "r_002", type = RuleTypes.GEOIP, value = "cn", target = PolicyTargets.node("n2")),
                Rule(id = "r_003", type = RuleTypes.RULE_SET, value = "rs_custom", target = "REJECT"),
                Rule(id = "r_004", type = RuleTypes.MATCH, target = "REJECT"),
            ),
        )
        val originalDirect = query(cfg, "a.corp.example", scheme = Scheme.ORIGINAL)
        assertEquals("直连", originalDirect.targetLabel)
        assertEquals("域名后缀 corp.example", originalDirect.source)

        val originalFallback = query(cfg, "other.example", scheme = Scheme.ORIGINAL)
        assertEquals("拒绝", originalFallback.targetLabel)
        assertEquals("原配置 · 其他流量", originalFallback.source)
        // Earlier unknown geo/rule-set rules are reported as conditions, not skipped silently.
        assertTrue(originalFallback.conditions.any { it.contains("GEOIP") })
        assertTrue(originalFallback.conditions.any { it.contains("规则集「rs_custom」") })
        // Legacy null scheme behaves like original.
        assertEquals(originalDirect.targetLabel, query(cfg, "a.corp.example", scheme = null).targetLabel)

        val proxyOnly = query(cfg, "www.baidu.com", scheme = Scheme.PROXY_ONLY)
        assertEquals("直连", proxyOnly.targetLabel)
        assertEquals("仅指定代理 · 其余直连", proxyOnly.source)

        val global = query(cfg, "www.baidu.com", scheme = Scheme.SMART, mode = ProxyMode.GLOBAL)
        assertEquals("默认代理 · 默认组", global.targetLabel)
        assertEquals("全局模式", global.source)

        val direct = query(cfg, "www.baidu.com", mode = ProxyMode.DIRECT)
        assertEquals("直连", direct.targetLabel)
        assertEquals("直连模式（未启用 VPN）", direct.source)
    }

    @Test fun queryPerAppScopeFollowsVpnAllowDisallow() {
        val cfg = config()
        val allow = EffectiveSettings(perAppMode = PerAppMode.ALLOW, allowPackages = listOf("com.browser"))
        val inScope = query(cfg, "www.baidu.com", app = "com.browser", settings = allow)
        assertEquals("直连", inScope.targetLabel)
        assertEquals("智能分流 · 国内域名", inScope.source)
        val outOfScope = query(cfg, "www.baidu.com", app = "com.other", settings = allow)
        assertEquals("直连", outOfScope.targetLabel)
        assertEquals("接管范围外（分应用代理）", outOfScope.source)
        val unknownApp = query(cfg, "www.baidu.com", app = null, settings = allow)
        assertEquals("智能分流 · 国内域名", unknownApp.source)
        assertTrue(unknownApp.conditions.any { it.contains("接管范围") })

        val disallow = EffectiveSettings(perAppMode = PerAppMode.DISALLOW, disallowPackages = listOf("com.bank"))
        assertEquals("接管范围外（分应用代理）", query(cfg, "www.baidu.com", app = "com.bank", settings = disallow).source)
        assertEquals("智能分流 · 国内域名", query(cfg, "www.baidu.com", app = "com.browser", settings = disallow).source)

        // Global mode still respects the VPN scope.
        val globalOut = query(cfg, "www.baidu.com", app = "com.other", mode = ProxyMode.GLOBAL, settings = allow)
        assertEquals("接管范围外（分应用代理）", globalOut.source)
        val globalUnknown = query(cfg, "www.baidu.com", app = null, mode = ProxyMode.GLOBAL, settings = allow)
        assertEquals("全局模式", globalUnknown.source)
        assertTrue(globalUnknown.conditions.any { it.contains("未指定应用") })
    }

    @Test fun queryDomainAgainstIpRuleMarksResolutionCondition() {
        val cfg = config(
            listOf(
                Rule(id = "r_001", type = RuleTypes.IP_CIDR, value = "203.0.113.0/24", target = "n2"),
                Rule(id = "r_002", type = RuleTypes.DOMAIN_SUFFIX, value = "ok.example", target = "DIRECT"),
                Rule(id = "r_003", type = RuleTypes.MATCH, target = "REJECT"),
            ),
        )
        // A domain query cannot evaluate an earlier IP rule offline, so the answer is conditional.
        val res = query(cfg, "ok.example", scheme = Scheme.ORIGINAL)
        assertEquals("直连", res.targetLabel)
        assertEquals("域名后缀 ok.example", res.source)
        assertTrue(res.conditions.any { it.contains("按域名查询") && it.contains("203.0.113.0/24") })
        assertTrue(res.conditional)
    }

    @Test fun queryRejectsInvalidInputAndMissingData() {
        val cfg = config()
        assertEquals("请输入域名或 IP", query(cfg, "").error)
        assertEquals("请输入域名或 IP", query(cfg, "not a host").error)
        assertEquals("请输入域名或 IP", query(cfg, "localhost").error)
        assertEquals("没有可用配置", PolicyQuery.evaluate(null, ProxyMode.RULE, "smart", ProfilePolicy(), AdSettings(), EffectiveSettings(), PolicyQueryInput("a.com")).error)
        assertNull(PolicyQuery.normalizeQueryHost(""))
        assertEquals("example.com", PolicyQuery.normalizeQueryHost("HTTPS://Example.COM/path"))
        assertEquals("2001:db8::1", PolicyQuery.normalizeQueryHost("[2001:db8::1]:443"))

        // Missing bundled data cannot classify domestic traffic; the result says so.
        val missing = query(cfg, "www.baidu.com", data = PolicyData())
        assertEquals("默认代理 · 默认组", missing.targetLabel)
        assertEquals("智能分流 · 其余流量", missing.source)
        assertTrue(missing.conditions.any { it.contains("国内分流数据不可用") })
    }

    @Test fun targetHelpersResolveLabelsAndRawNotation() {
        val cfg = config()
        assertEquals("直连", PolicyEngine.targetLabel(cfg, PolicyEngine.targetForRaw(cfg, "DIRECT")))
        assertEquals("拒绝", PolicyEngine.targetLabel(cfg, PolicyEngine.targetForRaw(cfg, "REJECT")))
        assertEquals("默认代理 · 默认组", PolicyEngine.targetLabel(cfg, PolicyEngine.targetForRaw(cfg, PolicyTargets.PROXY)))
        val generated = cfg.copy(groups = cfg.groups.map { if (it.id == cfg.defaultProxy) it.copy(name = "默认代理") else it })
        assertEquals("默认代理", PolicyEngine.targetLabel(generated, PolicyEngine.targetForRaw(generated, PolicyTargets.PROXY)))
        assertEquals("日本二", PolicyEngine.targetLabel(cfg, PolicyEngine.targetForRaw(cfg, PolicyTargets.node("n2"))))
        assertEquals("自动组", PolicyEngine.targetLabel(cfg, PolicyEngine.targetForRaw(cfg, PolicyTargets.group("g_auto"))))
        assertEquals("默认代理 · 默认组", PolicyEngine.targetLabel(cfg, PolicyEngine.targetForRaw(cfg, PolicyTargets.node("gone"))))
        assertEquals("日本二", PolicyEngine.targetLabel(cfg, PolicyEngine.targetForRaw(cfg, "n2")))
        assertTrue(PolicyTargets.isValid("DIRECT") && PolicyTargets.isValid("REJECT") && PolicyTargets.isValid("PROXY"))
        assertTrue(PolicyTargets.isValid(PolicyTargets.node("n1")) && PolicyTargets.isValid(PolicyTargets.group("g_auto")))
        assertFalse(PolicyTargets.isValid("n1"))
    }

    @Test fun queryUsesEmittedPlanNotUnappliedChangesOrUnavailableResources() {
        val cfg = config(listOf(
            Rule(id = "geo", type = RuleTypes.GEOIP, value = "cn", target = "REJECT"),
            Rule(id = "match", type = RuleTypes.MATCH, target = "DIRECT"),
        ))
        val settings = EffectiveSettings()
        val compiled = Compiler.compile(cfg, ProxyMode.RULE, settings, scheme = Scheme.ORIGINAL)
        val edits = ProfilePolicy(appPolicies = mapOf("app.b" to PolicyTargets.node("n2")))
        val actual = PolicyQuery.evaluate(cfg, ProxyMode.RULE, Scheme.SMART, edits, AdSettings(), settings,
            PolicyQueryInput("203.0.113.11", "app.b"), appliedPolicy = compiled.appliedPolicy)
        assertEquals("直连", actual.targetLabel)
        assertFalse(actual.conditional)
        assertEquals("日本二", query(cfg, "203.0.113.11", app = "app.b", policy = edits).targetLabel)
    }

    @Test fun noResolveDoesNotInventAConditionAndVirtualIpsAreNotRealDestinations() {
        val cfg = config(listOf(
            Rule(id = "ip", type = RuleTypes.IP_CIDR, value = "203.0.113.0/24", target = "REJECT", noResolve = true),
            Rule(id = "match", type = RuleTypes.MATCH, target = "DIRECT"),
        ))
        assertFalse(query(cfg, "other.example", scheme = Scheme.ORIGINAL).conditional)
        assertEquals("拒绝", query(cfg, "203.0.113.8", scheme = Scheme.ORIGINAL).targetLabel)
        assertNotNull(query(cfg, "198.19.255.255", settings = EffectiveSettings(fakeIp = true)).error)
        assertTrue(query(cfg, "198.20.0.1", ads = AdSettings(enabled = true)).let { it.ok && !it.conditional })
    }
}
