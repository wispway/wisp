package com.wisp.core.compile

import com.wisp.core.convert.RuleSetConverter
import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.DnsConfig
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.Reserved
import com.wisp.core.model.Rule
import com.wisp.core.model.RuleSet
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.TlsConfig
import com.wisp.core.model.Transport
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.BundledPolicyData
import com.wisp.core.policy.DomainRuleSet
import com.wisp.core.policy.EffectivePolicy
import com.wisp.core.policy.PolicyCondition
import com.wisp.core.policy.PolicyData
import com.wisp.core.policy.PolicyEngine
import com.wisp.core.policy.PolicyEntry
import com.wisp.core.policy.PolicyTargetKind
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.Scheme
import com.wisp.core.util.NetUtil
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Pure, deterministic WispConfig -> sing-box config compiler (CONTRACT §4).
 * No IO, no clock, no network. Same input bytes always yield the same output bytes.
 */
object Compiler {
    const val TUN_TAG = "tun-in"
    const val MIXED_TAG = "mixed-in"
    const val DNS_HOSTS = "dns-hosts"
    const val DNS_BOOTSTRAP = "dns-bootstrap"
    const val DNS_DIRECT = "dns-direct"
    const val DNS_REMOTE = "dns-remote"
    const val DNS_FAKEIP = "dns-fakeip"
    const val GEOSITE_CN_TAG = "geosite-cn"
    const val DEFAULT_URLTEST_URL = "https://www.gstatic.com/generate_204"
    const val POLICY_DOMESTIC_DOMAINS_TAG = "policy-domestic-domains"
    const val POLICY_DOMESTIC_IPS_TAG = "policy-domestic-ips"
    const val POLICY_AD_BLOCK_TAG = "policy-ad-block"
    const val POLICY_AD_ALLOW_TAG = "policy-ad-allow"
    const val CUSTOM_RULESET_TAG_PREFIX = "custom-"
    const val SERVICE_RULESET_TAG_PREFIX = "service-"
    private const val FAKEIP_RANGE = "198.18.0.0/15"
    private const val FAKEIP_RANGE6 = "fc00::/18"

    fun compile(
        config: WispConfig,
        mode: ProxyMode,
        settings: EffectiveSettings,
        selections: Map<String, String> = emptyMap(),
        resources: ResourceSnapshot = ResourceSnapshot(),
        policy: ProfilePolicy = ProfilePolicy(),
        adSettings: AdSettings = AdSettings(),
        scheme: String? = null,
        policyData: PolicyData = BundledPolicyData.data,
        temporaryRules: List<com.wisp.core.policy.TemporaryException> = emptyList(),
        globalPolicy: ProfilePolicy = ProfilePolicy(),
        customRuleSets: List<com.wisp.core.policy.CustomRuleSet> = emptyList(),
        sceneAppOverrides: Map<String, String> = emptyMap(),
        sceneName: String? = null,
        attachedNodes: com.wisp.core.policy.AttachedNodeResolution = com.wisp.core.policy.AttachedNodeResolution(),
        customGroups: com.wisp.core.policy.CustomGroupResolution = com.wisp.core.policy.CustomGroupResolution(),
        servicePolicies: List<com.wisp.core.policy.ServicePolicy> = emptyList(),
        serviceCatalog: com.wisp.core.policy.ServiceCatalogData = com.wisp.core.policy.BundledServiceCatalog.data,
        proxyChains: com.wisp.core.policy.ProxyChainResolution = com.wisp.core.policy.ProxyChainResolution(),
    ): CompileResult {
        require(mode != ProxyMode.DIRECT) { "direct mode does not compile a config" }
        val config = com.wisp.core.policy.ProxyChainResolver.injectOutbounds(
            com.wisp.core.policy.CustomGroupResolver.injectOutbounds(
                com.wisp.core.policy.AttachedNodeResolver.injectOutbounds(config, attachedNodes),
                customGroups,
            ),
            proxyChains,
        )
        val effectiveSelections = com.wisp.core.policy.CustomGroupResolver.defaultSelections(customGroups) + selections
        val warnings = mutableListOf<Diagnostic>()
        for (warnMsg in customGroups.warnings) {
            warnings += Diagnostic(Codes.W_POLICY_TARGET_FALLBACK, "policy.custom_groups", warnMsg)
        }
        for (warnMsg in proxyChains.warnings) {
            warnings += Diagnostic(Codes.W_POLICY_TARGET_FALLBACK, "policy.proxy_chains", warnMsg)
        }
        for (missing in attachedNodes.missing) {
            val tail = if (missing.ref.onMissing == com.wisp.core.policy.AttachedMissingPolicy.REJECT) {
                "相关规则已按防泄漏策略拒绝连接"
            } else {
                "相关规则已安全回退默认代理"
            }
            warnings += Diagnostic(
                Codes.W_POLICY_TARGET_FALLBACK,
                "policy.attached.${missing.ref.id}",
                "附加节点「${missing.label}」已失效（${missing.reason}），$tail",
            )
        }
        val ruleMode = mode == ProxyMode.RULE
        val defaultProxyTag = outboundTag(config.defaultProxy)
        val ruleSetFiles = LinkedHashMap<String, ByteArray>()
        val ruleSetDirPrefix = resources.workDirRel.trimEnd('/') + "/rule_sets"

        // Resolve which geo/rule-set resources can be used.
        val availableGeoip = resources.geoipFiles.keys
        val availableGeosite = resources.geositeFiles.keys
        val convertedRuleSets = LinkedHashMap<String, RuleSetConverter.Converted>()
        val binaryRuleSets = LinkedHashSet<String>()
        for (rs in config.ruleSets) {
            if (rs.format == RuleSet.FORMAT_SRS) {
                if (rs.id in resources.ruleSetBinary) binaryRuleSets += rs.id
                continue
            }
            val content = resources.ruleSetContents[rs.id] ?: continue
            if (rs.format == RuleSet.FORMAT_JSON) {
                val parsed = runCatching {
                    kotlinx.serialization.json.Json.parseToJsonElement(content) as? JsonObject
                }.getOrNull() ?: continue
                val matchesIp = content.contains("\"ip_cidr\"")
                convertedRuleSets[rs.id] = RuleSetConverter.Converted(parsed.toString(), matchesIp)
                continue
            }
            try {
                convertedRuleSets[rs.id] = RuleSetConverter.convertRules(rs.behavior, rs.format, content)
            } catch (_: Exception) {
                // Treated as missing during compilation; reported below if referenced.
            }
        }

        val convertedCustomSets = LinkedHashMap<String, RuleSetConverter.Converted>()
        for (crs in customRuleSets) {
            require(com.wisp.core.policy.CustomRuleSet.SAFE_ID.matches(crs.id)) { "规则集 ID 无效" }
            if (crs.format == "srs") continue
            val content = resources.customRuleSetContents[crs.id] ?: continue
            try {
                convertedCustomSets[crs.id] = RuleSetConverter.convertRules(crs.behavior, crs.format, content)
            } catch (_: Exception) {
                // Reported below if referenced.
            }
        }

        val declaredGeoip = LinkedHashSet<String>()
        val declaredGeosite = LinkedHashSet<String>()
        val declaredRuleSets = LinkedHashSet<String>()
        val declaredCustomBinary = LinkedHashSet<String>()
        val declaredCustomSource = LinkedHashSet<String>()
        val declaredServiceSets = LinkedHashMap<String, com.wisp.core.policy.EffectiveServiceRules>()

        fun tagFor(target: String): String = when (target) {
            Targets.DIRECT -> Reserved.DIRECT_OUTBOUND
            else -> target
        }

        val effective: EffectivePolicy? = if (ruleMode) {
            PolicyEngine.build(
                config, scheme, policy, adSettings, policyData, settings.appRoutingSupported,
                temporaryRules, globalPolicy, customRuleSets, sceneAppOverrides, sceneName,
                servicePolicies, serviceCatalog, proxyChains,
            ).also { warnings += it.warnings }
        } else null
        var useDomesticDomainsSet = false
        var useDomesticIpsSet = false
        var useAdBlockSet = false
        var useAdAllowSet = false

        // Single effective policy -> ordered route rules (same plan rule queries consume).
        val businessRules = mutableListOf<JsonObject>()
        val emittedEntries = mutableListOf<PolicyEntry>()
        var finalTag = defaultProxyTag
        var matchIsReject = false
        var resolveAdded = false
        if (ruleMode && effective != null) {
            val ad = effective.adFilter
            if (ad != null && ad.hasAnyBlock) {
                val blockJson = domainRuleSetJson(ad.builtin, ad.customBlock)
                ruleSetFiles["$ruleSetDirPrefix/policy-ad-block.json"] = blockJson!!.toByteArray()
                useAdBlockSet = true
                val allowJson = domainRuleSetJson(DomainRuleSet(), ad.allow)
                if (allowJson != null) {
                    ruleSetFiles["$ruleSetDirPrefix/policy-ad-allow.json"] = allowJson.toByteArray()
                    useAdAllowSet = true
                    businessRules += buildJsonObject {
                        put("type", "logical")
                        put("mode", "and")
                        putJsonArray("rules") {
                            add(buildJsonObject { putJsonArray("rule_set") { add(JsonPrimitive(POLICY_AD_BLOCK_TAG)) } })
                            add(buildJsonObject {
                                putJsonArray("rule_set") { add(JsonPrimitive(POLICY_AD_ALLOW_TAG)) }
                                put("invert", true)
                            })
                        }
                        put("action", "reject")
                    }
                } else {
                    businessRules += buildJsonObject {
                        putJsonArray("rule_set") { add(JsonPrimitive(POLICY_AD_BLOCK_TAG)) }
                        put("action", "reject")
                    }
                }
            }
            for (entry in effective.entries) {
                val cond = entry.condition
                val fields = when (cond) {
                    is PolicyCondition.DomainExact -> mapOf("domain" to listOf(cond.value))
                    is PolicyCondition.DomainSuffix -> mapOf("domain_suffix" to listOf(cond.value))
                    is PolicyCondition.DomainKeyword -> mapOf("domain_keyword" to listOf(cond.value))
                    is PolicyCondition.IpCidr -> mapOf("ip_cidr" to listOf(cond.value))
                    is PolicyCondition.AppPackage -> mapOf(
                        (if (settings.useProcessNameForApps) "process_name" else "package_name") to listOf(cond.packageName),
                    )
                    PolicyCondition.LocalNetwork -> mapOf("ip_cidr" to PolicyCondition.LocalNetwork.prefixes.map { it.text })
                    PolicyCondition.BundledDomesticDomains -> {
                        if (!effective.domesticDomainsAvailable) {
                            warnings += Diagnostic(
                                Codes.W_POLICY_DATA_MISSING, "policy.smart",
                                "国内域名数据不可用，已跳过国内域名直连",
                            )
                            continue
                        }
                        useDomesticDomainsSet = true
                        mapOf("rule_set" to listOf(POLICY_DOMESTIC_DOMAINS_TAG))
                    }
                    PolicyCondition.BundledDomesticIps -> {
                        if (!effective.domesticIpsAvailable) {
                            warnings += Diagnostic(
                                Codes.W_POLICY_DATA_MISSING, "policy.smart",
                                "国内 IP 数据不可用，已跳过国内 IP 直连",
                            )
                            continue
                        }
                        useDomesticIpsSet = true
                        mapOf("rule_set" to listOf(POLICY_DOMESTIC_IPS_TAG))
                    }
                    is PolicyCondition.GeoIp -> {
                        val code = cond.code
                        if (code !in availableGeoip) {
                            warnings += Diagnostic(
                                Codes.W_COMPILE_RESOURCE_MISSING, policyWhere(entry),
                                "缺少 geoip-$code 资源，已跳过该规则",
                            )
                            continue
                        }
                        declaredGeoip += code
                        mapOf("rule_set" to listOf("geoip-$code"))
                    }
                    is PolicyCondition.GeoSite -> {
                        val code = cond.code
                        if (code !in availableGeosite) {
                            warnings += Diagnostic(
                                Codes.W_COMPILE_RESOURCE_MISSING, policyWhere(entry),
                                "缺少 geosite-$code 资源，已跳过该规则",
                            )
                            continue
                        }
                        declaredGeosite += code
                        mapOf("rule_set" to listOf("geosite-$code"))
                    }
                    is PolicyCondition.RuleSet -> {
                        val id = cond.id
                        if (id !in convertedRuleSets && id !in binaryRuleSets) {
                            warnings += Diagnostic(
                                Codes.W_COMPILE_RESOURCE_MISSING, policyWhere(entry),
                                "规则集内容不可用，已跳过该规则",
                            )
                            continue
                        }
                        declaredRuleSets += id
                        mapOf("rule_set" to listOf(id))
                    }
                    is PolicyCondition.CustomRuleSetRef -> {
                        val id = cond.id
                        val tag = "$CUSTOM_RULESET_TAG_PREFIX$id"
                        if (cond.format == "srs") {
                            if (id !in resources.customRuleSetBinary) {
                                warnings += Diagnostic(
                                    Codes.W_COMPILE_RESOURCE_MISSING, "policy.custom_ruleset.$id",
                                    "外部规则集「${cond.name}」尚未缓存，已跳过",
                                )
                                continue
                            }
                            declaredCustomBinary += id
                            mapOf("rule_set" to listOf(tag))
                        } else {
                            if (id !in convertedCustomSets) {
                                warnings += Diagnostic(
                                    Codes.W_COMPILE_RESOURCE_MISSING, "policy.custom_ruleset.$id",
                                    "外部规则集「${cond.name}」内容不可用，已跳过",
                                )
                                continue
                            }
                            declaredCustomSource += id
                            mapOf("rule_set" to listOf(tag))
                        }
                    }
                    is PolicyCondition.ServiceRuleRef -> {
                        val svcTag = "$SERVICE_RULESET_TAG_PREFIX${cond.rules.serviceId}"
                        declaredServiceSets[svcTag] = cond.rules
                        mapOf("rule_set" to listOf(svcTag))
                    }
                    is PolicyCondition.Composite -> {
                        // Handled below via structured logical/default JSON emitter
                        emptyMap()
                    }
                }
                val target = PolicyEngine.outboundTag(entry.target, config) ?: config.defaultProxy
                val ruleJson = if (cond is PolicyCondition.Composite) {
                    val missingRs = declareCompositeRuleSets(
                        group = cond.group,
                        isPersonal = cond.isPersonal,
                        customRuleSets = customRuleSets,
                        resources = resources,
                        convertedCustomSets = convertedCustomSets,
                        convertedRuleSets = convertedRuleSets,
                        binaryRuleSets = binaryRuleSets,
                        declaredCustomBinary = declaredCustomBinary,
                        declaredCustomSource = declaredCustomSource,
                        declaredRuleSets = declaredRuleSets,
                    )
                    if (missingRs != null) {
                        warnings += Diagnostic(
                            Codes.W_COMPILE_RESOURCE_MISSING, policyWhere(entry),
                            "组合规则「${cond.summary}」引用的规则集「$missingRs」不可用，已跳过",
                        )
                        continue
                    }
                    compileCompositeRuleJson(cond.group, cond.isPersonal, target, settings.useProcessNameForApps)
                } else {
                    policyRuleJson(fields, target, entry.port)
                }
                val matchesIp = when (cond) {
                    is PolicyCondition.IpCidr, is PolicyCondition.GeoIp -> true
                    is PolicyCondition.RuleSet -> cond.id in binaryRuleSets || convertedRuleSets[cond.id]?.matchesIp == true
                    is PolicyCondition.CustomRuleSetRef -> cond.format == "srs" || convertedCustomSets[cond.id]?.matchesIp == true
                    is PolicyCondition.ServiceRuleRef -> cond.rules.ipCidrs.isNotEmpty()
                    is PolicyCondition.Composite -> com.wisp.core.policy.CompositeRuleHelper.containsIpPredicate(cond.group) ||
                        com.wisp.core.policy.CompositeRuleHelper.referencedRuleSetIds(cond.group).any { id ->
                            if (cond.isPersonal) id in declaredCustomBinary || convertedCustomSets[id]?.matchesIp == true
                            else id in binaryRuleSets || convertedRuleSets[id]?.matchesIp == true
                        }
                    else -> false
                }
                // Kernel Lookup follows DNS rules but excludes Fake-IP. Place it before the first
                // IP rule that needs resolution; bundled smart IP data never resolves domains.
                if (!resolveAdded && matchesIp && entry.layer != com.wisp.core.policy.PolicyLayer.APP &&
                    cond != PolicyCondition.BundledDomesticIps && entry.layer != com.wisp.core.policy.PolicyLayer.SCHEME &&
                    entry.noResolve != true
                ) {
                    businessRules += buildJsonObject { put("action", "resolve") }
                    resolveAdded = true
                }
                emittedEntries += entry
                businessRules += ruleJson
            }
            val finalOutbound = PolicyEngine.outboundTag(effective.finalTarget, config) ?: config.defaultProxy
            if (finalOutbound == Targets.REJECT) {
                matchIsReject = true
                finalTag = defaultProxyTag
            } else {
                finalTag = tagFor(finalOutbound)
            }
        }

        // DNS direct-exception: bundled domestic domains for smart scheme, geosite-cn otherwise.
        var dnsDirectException = false
        var dnsUsesBundled = false
        if (ruleMode) {
            if (effective?.scheme == Scheme.SMART && effective.domesticDomainsAvailable) {
                dnsDirectException = true
                dnsUsesBundled = true
            } else if ("cn" in availableGeosite) {
                dnsDirectException = true
                declaredGeosite += "cn"
            } else {
                warnings += Diagnostic(
                    Codes.W_COMPILE_GEOSITE_CN_MISSING, "dns",
                    "缺少 geosite-cn 资源，已取消国内域名直连解析例外",
                )
            }
        }
        val routeRuleSets = mutableListOf<JsonObject>()
        if (useDomesticDomainsSet || dnsUsesBundled) {
            ruleSetFiles["$ruleSetDirPrefix/policy-domestic-domains.json"] =
                domainRuleSetJson(policyData.domesticDomains, DomainRuleSet())!!.toByteArray()
            routeRuleSets += localSourceRuleSet(POLICY_DOMESTIC_DOMAINS_TAG, "$ruleSetDirPrefix/policy-domestic-domains.json")
        }
        if (useDomesticIpsSet) {
            ruleSetFiles["$ruleSetDirPrefix/policy-domestic-ips.json"] =
                ipRuleSetJson(policyData.domesticIps.map { it.text }).toByteArray()
            routeRuleSets += localSourceRuleSet(POLICY_DOMESTIC_IPS_TAG, "$ruleSetDirPrefix/policy-domestic-ips.json")
        }
        if (useAdBlockSet) {
            routeRuleSets += localSourceRuleSet(POLICY_AD_BLOCK_TAG, "$ruleSetDirPrefix/policy-ad-block.json")
        }
        if (useAdAllowSet) {
            routeRuleSets += localSourceRuleSet(POLICY_AD_ALLOW_TAG, "$ruleSetDirPrefix/policy-ad-allow.json")
        }
        for (code in declaredGeoip.sorted()) {
            ruleSetFiles["$ruleSetDirPrefix/geoip-$code.srs"] = resources.geoipFiles.getValue(code)
            routeRuleSets += localBinaryRuleSet("geoip-$code", "$ruleSetDirPrefix/geoip-$code.srs")
        }
        for (code in declaredGeosite.sorted()) {
            ruleSetFiles["$ruleSetDirPrefix/geosite-$code.srs"] = resources.geositeFiles.getValue(code)
            routeRuleSets += localBinaryRuleSet("geosite-$code", "$ruleSetDirPrefix/geosite-$code.srs")
        }
        for (rs in config.ruleSets) {
            if (rs.id !in declaredRuleSets) continue
            if (rs.id in binaryRuleSets) {
                ruleSetFiles["$ruleSetDirPrefix/${rs.id}.srs"] = resources.ruleSetBinary.getValue(rs.id)
                routeRuleSets += localBinaryRuleSet(rs.id, "$ruleSetDirPrefix/${rs.id}.srs")
            } else if (rs.id in convertedRuleSets) {
                ruleSetFiles["$ruleSetDirPrefix/${rs.id}.json"] = convertedRuleSets.getValue(rs.id).json.toByteArray()
                routeRuleSets += localSourceRuleSet(rs.id, "$ruleSetDirPrefix/${rs.id}.json")
            }
        }
        for (id in declaredCustomBinary.sorted()) {
            ruleSetFiles["$ruleSetDirPrefix/custom-$id.srs"] = resources.customRuleSetBinary.getValue(id)
            routeRuleSets += localBinaryRuleSet("custom-$id", "$ruleSetDirPrefix/custom-$id.srs")
        }
        for (id in declaredCustomSource.sorted()) {
            val converted = convertedCustomSets[id] ?: continue
            ruleSetFiles["$ruleSetDirPrefix/custom-$id.json"] = converted.json.toByteArray()
            routeRuleSets += localSourceRuleSet("custom-$id", "$ruleSetDirPrefix/custom-$id.json")
        }
        for ((tag, svcRules) in declaredServiceSets) {
            val jsonText = serviceRuleSetJson(svcRules) ?: continue
            ruleSetFiles["$ruleSetDirPrefix/$tag.json"] = jsonText.toByteArray()
            routeRuleSets += localSourceRuleSet(tag, "$ruleSetDirPrefix/$tag.json")
        }

        // Outbounds & WireGuard Endpoints (sing-box 1.14 requires WireGuard under top-level endpoints).
        val outbounds = mutableListOf<JsonObject>()
        val endpoints = mutableListOf<JsonObject>()
        outbounds += buildJsonObject {
            put("type", "direct")
            put("tag", Reserved.DIRECT_OUTBOUND)
        }
        for (node in config.nodes) {
            if (node.type == NodeTypes.WIREGUARD) endpoints += compileWireGuardEndpoint(node, ipv6Enabled = settings.ipv6Enabled)
            else outbounds += compileNode(node, ipv6Enabled = settings.ipv6Enabled)
        }
        val defaultProbeUrl = settings.probeUrl.trim().takeIf { NetUtil.isValidHttpsUrl(it) } ?: DEFAULT_URLTEST_URL
        for (group in config.groups) outbounds += compileGroup(group, effectiveSelections, defaultProbeUrl)
        // Internal probe selectors: one hidden selector per concurrent probe slot so a manual
        // speed test can target a single node (or proxy chain) without changing user selection.
        val probeTargets = (config.nodes.map { it.id } + proxyChains.exitGroups.map { it.id }).distinct()
        val probeSlots = if (settings.enableProbeSlots) ProbeSpec.SLOT_COUNT else 0
        val probeSecret = settings.probeSecret.ifBlank { "wisp-local-probe" }
        for (slot in 0 until probeSlots) {
            outbounds += buildJsonObject {
                put("type", "selector")
                put("tag", ProbeSpec.selectorTag(slot))
                putJsonArray("outbounds") { probeTargets.forEach { add(JsonPrimitive(it)) } }
                probeTargets.firstOrNull()?.let { put("default", it) }
            }
        }

        // DNS.
        val dns = compileDns(config, ruleMode, settings, dnsDirectException, dnsUsesBundled, defaultProxyTag)

        // Route actions. Probe traffic is matched first so no business rule can reroute it.
        val routeRules = mutableListOf<JsonObject>()
        for (slot in 0 until probeSlots) {
            routeRules += buildJsonObject {
                putJsonArray("inbound") { add(JsonPrimitive(ProbeSpec.inboundTag(slot))) }
                put("action", "route")
                put("outbound", ProbeSpec.selectorTag(slot))
            }
        }
        if (settings.allowLan) {
            routeRules += buildJsonObject {
                put("type", "logical")
                put("mode", "and")
                putJsonArray("rules") {
                    add(buildJsonObject { put("inbound", MIXED_TAG) })
                    add(buildJsonObject {
                        putJsonArray("source_ip_cidr") {
                            for (cidr in listOf("127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16")) {
                                add(JsonPrimitive(cidr))
                            }
                        }
                        put("invert", true)
                    })
                }
                put("action", "reject")
            }
        }
        routeRules += buildJsonObject {
            put("action", "sniff")
            putJsonArray("sniffer") {
                add(JsonPrimitive("http"))
                add(JsonPrimitive("tls"))
                add(JsonPrimitive("quic"))
                add(JsonPrimitive("dns"))
            }
            put("timeout", "${EffectiveSettings.normalizeSniffTimeoutMs(settings.sniffTimeoutMs)}ms")
        }
        routeRules += buildJsonObject {
            put("protocol", "dns")
            put("action", "hijack-dns")
        }
        if (settings.useProcessNameForApps && settings.perAppMode != PerAppMode.ALL) {
            val allow = settings.perAppMode == PerAppMode.ALLOW
            val processes = (if (allow) settings.allowPackages else settings.disallowPackages)
                .map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
            // Legacy mixed-only callers can leave inactive TUN options unset.
            require(!allow || !settings.enableTun || processes.isNotEmpty()) { "E-APP-001: 没有可用的所选进程" }
            if (processes.isNotEmpty()) {
                routeRules += buildJsonObject {
                    putJsonArray("process_name") { processes.forEach { add(JsonPrimitive(it)) } }
                    if (allow) put("invert", true)
                    put("action", "route")
                    put("outbound", tagFor(Targets.DIRECT))
                }
            }
        }
        routeRules += businessRules
        if (ruleMode && matchIsReject) {
            routeRules += buildJsonObject { put("action", "reject") }
        }

        val root = buildJsonObject {
            put("log", buildJsonObject {
                put("level", normalizeLogLevel(settings.logLevel))
                put("timestamp", true)
            })
            // libbox creates a selector cache even without an explicit cache_file. Never let
            // a previous profile's g_default override the choice compiled from DataStore.
            putJsonObject("experimental") {
                if (settings.enableSelectorCache) putJsonObject("cache_file") {
                    put("enabled", true)
                    put("path", "${resources.workDirRel}/selector.db")
                }
                val clashAddr = settings.clashApiAddress?.trim()?.takeIf { it.isNotEmpty() }
                if (clashAddr != null) {
                    putJsonObject("clash_api") {
                        put("external_controller", clashAddr)
                        val clashSecret = settings.clashApiSecret?.trim()?.takeIf { it.isNotEmpty() }
                        if (clashSecret != null) put("secret", clashSecret)
                    }
                }
            }
            put("dns", dns)
            put("inbounds", buildJsonArray {
                require(settings.enableTun || settings.allowLan || settings.enableMixedInbound) {
                    "至少需要启用 TUN 或本地混合代理入站"
                }
                if (settings.enableTun) {
                    add(compileTun(settings))
                }
                if (settings.allowLan || settings.enableMixedInbound) {
                    require(LocalNetworkOptions.validPort(settings.mixedPort)) { "局域网端口无效或与内核测速端口冲突" }
                    add(buildJsonObject {
                        put("type", "mixed")
                        put("tag", MIXED_TAG)
                        put("listen", if (settings.allowLan) "0.0.0.0" else "127.0.0.1")
                        put("listen_port", settings.mixedPort)
                    })
                }
                for (slot in 0 until probeSlots) {
                    add(buildJsonObject {
                        put("type", "socks")
                        put("tag", ProbeSpec.inboundTag(slot))
                        put("listen", "127.0.0.1")
                        put("listen_port", ProbeSpec.port(slot))
                        putJsonArray("users") {
                            add(buildJsonObject {
                                put("username", ProbeSpec.USERNAME)
                                put("password", probeSecret)
                            })
                        }
                    })
                }
            })
            if (endpoints.isNotEmpty()) put("endpoints", JsonArray(endpoints))
            put("outbounds", JsonArray(outbounds))
            put("route", buildJsonObject {
                put("rules", JsonArray(routeRules))
                if (routeRuleSets.isNotEmpty()) put("rule_set", JsonArray(routeRuleSets))
                put("final", finalTag)
                // Only pin outbound sockets to a detected physical interface when TUN is active
                // (prevents TUN routing loops). In pure System Proxy mode on Windows, letting the
                // OS routing table choose the NIC avoids false interface pinning on multi-NIC hosts.
                if (settings.enableTun) put("auto_detect_interface", true)
                if (settings.useProcessNameForApps) put("find_process", true)
                putDomainResolver("default_domain_resolver", DNS_DIRECT, settings.ipv6Enabled)
            })
        }
        return CompileResult(
            WispJsonCompact.encodeToString(JsonObject.serializer(), root), ruleSetFiles, warnings,
            effective?.copy(entries = emittedEntries.toList()),
        )
    }

    private val WispJsonCompact = kotlinx.serialization.json.Json { prettyPrint = true; prettyPrintIndent = "  " }

    private fun localBinaryRuleSet(tag: String, path: String) = buildJsonObject {
        put("type", "local")
        put("tag", tag)
        put("format", "binary")
        put("path", path)
    }

    private fun localSourceRuleSet(tag: String, path: String) = buildJsonObject {
        put("type", "local")
        put("tag", tag)
        put("format", "source")
        put("path", path)
    }

    private fun policyWhere(entry: PolicyEntry): String =
        if (entry.ruleId != null) "rules.${entry.ruleId}" else "policy.${entry.layer.name.lowercase()}"

    private fun policyRuleJson(
        fields: Map<String, List<String>>,
        target: String,
        port: Int? = null,
    ): JsonObject = buildJsonObject {
        for ((k, v) in fields) putJsonArray(k) { v.forEach { add(JsonPrimitive(it)) } }
        if (port != null) putJsonArray("port") { add(JsonPrimitive(port)) }
        if (target == Targets.REJECT) {
            put("action", "reject")
        } else {
            put("action", "route")
            put("outbound", if (target == Targets.DIRECT) Reserved.DIRECT_OUTBOUND else target)
        }
    }

    private fun domainRuleSetJson(primary: DomainRuleSet, extra: DomainRuleSet): String? {
        val suffixes = (primary.suffixes + extra.suffixes).distinct()
        val exact = (primary.exact + extra.exact).distinct()
        if (suffixes.isEmpty() && exact.isEmpty()) return null
        val rules = buildJsonArray {
            add(buildJsonObject {
                if (suffixes.isNotEmpty()) putJsonArray("domain_suffix") { suffixes.forEach { add(JsonPrimitive(it)) } }
                if (exact.isNotEmpty()) putJsonArray("domain") { exact.forEach { add(JsonPrimitive(it)) } }
            })
        }
        return buildJsonObject {
            put("version", 1)
            put("rules", rules)
        }.toString()
    }

    private fun ipRuleSetJson(cidrs: List<String>): String {
        val rules = buildJsonArray {
            add(buildJsonObject { putJsonArray("ip_cidr") { cidrs.forEach { add(JsonPrimitive(it)) } } })
        }
        return buildJsonObject {
            put("version", 1)
            put("rules", rules)
        }.toString()
    }

    private fun serviceRuleSetJson(svc: com.wisp.core.policy.EffectiveServiceRules): String? {
        if (!svc.hasNetworkRules) return null
        val rules = buildJsonArray {
            add(buildJsonObject {
                if (svc.domainSuffixes.isNotEmpty()) putJsonArray("domain_suffix") { svc.domainSuffixes.forEach { add(JsonPrimitive(it)) } }
                if (svc.domains.isNotEmpty()) putJsonArray("domain") { svc.domains.forEach { add(JsonPrimitive(it)) } }
                if (svc.ipCidrs.isNotEmpty()) putJsonArray("ip_cidr") { svc.ipCidrs.forEach { add(JsonPrimitive(it)) } }
            })
        }
        return buildJsonObject {
            put("version", 1)
            put("rules", rules)
        }.toString()
    }

    private fun declareCompositeRuleSets(
        group: com.wisp.core.policy.RuleConditionGroup,
        isPersonal: Boolean,
        customRuleSets: List<com.wisp.core.policy.CustomRuleSet>,
        resources: ResourceSnapshot,
        convertedCustomSets: Map<String, RuleSetConverter.Converted>,
        convertedRuleSets: Map<String, RuleSetConverter.Converted>,
        binaryRuleSets: Set<String>,
        declaredCustomBinary: MutableSet<String>,
        declaredCustomSource: MutableSet<String>,
        declaredRuleSets: MutableSet<String>,
    ): String? {
        val ids = com.wisp.core.policy.CompositeRuleHelper.referencedRuleSetIds(group)
        for (id in ids) {
            if (isPersonal) {
                val crs = customRuleSets.firstOrNull { it.id == id } ?: return id
                if (crs.format == "srs") {
                    if (id !in resources.customRuleSetBinary) return crs.name
                    declaredCustomBinary += id
                } else {
                    if (id !in convertedCustomSets) return crs.name
                    declaredCustomSource += id
                }
            } else {
                if (id !in convertedRuleSets && id !in binaryRuleSets) return id
                declaredRuleSets += id
            }
        }
        return null
    }

    private fun compileCompositeRuleJson(
        group: com.wisp.core.policy.RuleConditionGroup,
        isPersonal: Boolean,
        target: String,
        useProcessNameForApps: Boolean = false,
    ): JsonObject {
        val body = compileConditionGroupBody(group, isPersonal, useProcessNameForApps)
        return buildJsonObject {
            body.forEach { (k, v) -> put(k, v) }
            if (target == Targets.REJECT) {
                put("action", "reject")
            } else {
                put("action", "route")
                put("outbound", if (target == Targets.DIRECT) Reserved.DIRECT_OUTBOUND else target)
            }
        }
    }

    private fun compileConditionGroupBody(
        group: com.wisp.core.policy.RuleConditionGroup,
        isPersonal: Boolean,
        useProcessNameForApps: Boolean,
    ): JsonObject {
        // Single atomic predicate without group-level invert can emit flat sing-box default rule fields.
        if (group.subgroups.isEmpty() && group.predicates.size == 1 && !group.invert) {
            return compilePredicateJson(group.predicates.single(), isPersonal, useProcessNameForApps)
        }
        return buildJsonObject {
            put("type", "logical")
            put("mode", if (group.mode == com.wisp.core.policy.LogicalMode.OR) "or" else "and")
            if (group.invert) put("invert", true)
            putJsonArray("rules") {
                group.predicates.forEach { add(compilePredicateJson(it, isPersonal, useProcessNameForApps)) }
                group.subgroups.forEach { add(compileConditionGroupBody(it, isPersonal, useProcessNameForApps)) }
            }
        }
    }

    private fun compilePredicateJson(
        p: com.wisp.core.policy.RulePredicate,
        isPersonal: Boolean,
        useProcessNameForApps: Boolean,
    ): JsonObject = buildJsonObject {
        when (p.kind) {
            com.wisp.core.policy.RulePredicateKind.DOMAIN -> putJsonArray("domain") { add(JsonPrimitive(p.value)) }
            com.wisp.core.policy.RulePredicateKind.DOMAIN_SUFFIX -> putJsonArray("domain_suffix") { add(JsonPrimitive(p.value)) }
            com.wisp.core.policy.RulePredicateKind.DOMAIN_KEYWORD -> putJsonArray("domain_keyword") { add(JsonPrimitive(p.value)) }
            com.wisp.core.policy.RulePredicateKind.IP_CIDR -> putJsonArray("ip_cidr") { add(JsonPrimitive(p.value)) }
            com.wisp.core.policy.RulePredicateKind.PORT -> {
                if (com.wisp.core.policy.CompositeRuleHelper.isPortRangeSpec(p.value)) {
                    putJsonArray("port_range") { add(JsonPrimitive(p.value)) }
                } else {
                    putJsonArray("port") { add(JsonPrimitive(p.value.toInt())) }
                }
            }
            com.wisp.core.policy.RulePredicateKind.NETWORK -> putJsonArray("network") { add(JsonPrimitive(p.value)) }
            com.wisp.core.policy.RulePredicateKind.PROTOCOL -> putJsonArray("protocol") { add(JsonPrimitive(p.value)) }
            com.wisp.core.policy.RulePredicateKind.PACKAGE_NAME -> putJsonArray(
                if (useProcessNameForApps) "process_name" else "package_name",
            ) { add(JsonPrimitive(p.value)) }
            com.wisp.core.policy.RulePredicateKind.RULE_SET -> {
                val tag = if (isPersonal) "$CUSTOM_RULESET_TAG_PREFIX${p.value}" else p.value
                putJsonArray("rule_set") { add(JsonPrimitive(tag)) }
            }
        }
        if (p.invert) put("invert", true)
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.putDomainResolver(
        key: String,
        serverTag: String,
        ipv6Enabled: Boolean,
    ) {
        if (ipv6Enabled) {
            put(key, serverTag)
        } else {
            putJsonObject(key) {
                put("server", serverTag)
                put("strategy", "ipv4_only")
            }
        }
    }

    internal fun compileWireGuardEndpoint(
        node: Node,
        tag: String = node.id,
        ipv6Enabled: Boolean = true,
    ): JsonObject = buildJsonObject {
        val p = node.params
        put("type", "wireguard")
        put("tag", tag)
        putJsonArray("address") {
            p.localAddress.orEmpty().forEach { add(JsonPrimitive(it)) }
        }
        put("private_key", p.privateKey.orEmpty())
        p.mtu?.takeIf { it in 1280..9000 }?.let { put("mtu", it) }
        val detourTag = node.detour?.takeIf { it.isNotBlank() }
        if (detourTag != null) put("detour", detourTag)
        else putDomainResolver("domain_resolver", DNS_DIRECT, ipv6Enabled)
        putJsonArray("peers") {
            add(buildJsonObject {
                put("address", node.server)
                put("port", node.port)
                put("public_key", p.peerPublicKey.orEmpty())
                p.preSharedKey?.takeIf { it.isNotBlank() }?.let { put("pre_shared_key", it) }
                putJsonArray("allowed_ips") {
                    add(JsonPrimitive("0.0.0.0/0"))
                    add(JsonPrimitive("::/0"))
                }
                p.reserved?.takeIf { it.size == 3 }?.let { res ->
                    putJsonArray("reserved") { res.forEach { add(JsonPrimitive(it)) } }
                }
            })
        }
    }

    internal fun compileNode(
        node: Node,
        tag: String = node.id,
        ipv6Enabled: Boolean = true,
    ): JsonObject = buildJsonObject {
        put("type", node.type)
        put("tag", tag)
        put("server", node.server)
        val p = node.params
        val hy2Ports = if (node.type == NodeTypes.HYSTERIA2) p.serverPorts?.filter { it.isNotBlank() }.orEmpty() else emptyList()
        if (hy2Ports.isEmpty()) {
            put("server_port", node.port)
        } else {
            putJsonArray("server_ports") { hy2Ports.forEach { add(JsonPrimitive(it)) } }
            p.hopInterval?.takeIf { it.isNotBlank() }?.let { put("hop_interval", it) }
        }
        val detourTag = node.detour?.takeIf { it.isNotBlank() }
        if (detourTag != null) {
            put("detour", detourTag)
            if (node.type in setOf(NodeTypes.HYSTERIA2, NodeTypes.TUIC)) {
                putDomainResolver("domain_resolver", DNS_DIRECT, ipv6Enabled)
            }
        } else {
            putDomainResolver("domain_resolver", DNS_DIRECT, ipv6Enabled)
        }
        when (node.type) {
            NodeTypes.SHADOWSOCKS -> {
                val ssMethod = p.method?.trim()?.let { if (com.wisp.core.model.Shadowsocks2022.is2022Method(it)) it.lowercase() else it }
                put("method", ssMethod)
                put("password", p.password)
                p.plugin?.let { put("plugin", it) }
                p.pluginOpts?.let { put("plugin_opts", it) }
            }
            NodeTypes.VMESS -> {
                put("uuid", p.uuid)
                put("alter_id", p.alterId ?: 0)
                put("security", p.security ?: "auto")
            }
            NodeTypes.VLESS -> {
                put("uuid", p.uuid)
                if (!p.flow.isNullOrBlank()) put("flow", p.flow)
            }
            NodeTypes.TROJAN -> put("password", p.password)
            NodeTypes.HYSTERIA2 -> {
                put("password", p.password)
                p.obfs?.let { obfs ->
                    putJsonObject("obfs") {
                        put("type", obfs.type)
                        put("password", obfs.password)
                    }
                }
                p.upMbps?.let { put("up_mbps", it) }
                p.downMbps?.let { put("down_mbps", it) }
            }
            NodeTypes.TUIC -> {
                put("uuid", p.uuid)
                put("password", p.password)
                p.congestionControl?.let { put("congestion_control", it) }
                p.udpRelayMode?.let { put("udp_relay_mode", it) }
            }
            NodeTypes.ANYTLS -> {
                put("password", p.password)
                p.idleSessionCheckInterval?.takeIf { it.isNotBlank() }?.let { put("idle_session_check_interval", it) }
                p.idleSessionTimeout?.takeIf { it.isNotBlank() }?.let { put("idle_session_timeout", it) }
                p.minIdleSession?.takeIf { it >= 0 }?.let { put("min_idle_session", it) }
            }
            NodeTypes.SOCKS -> {
                put("version", "5")
                if (!p.username.isNullOrEmpty()) put("username", p.username)
                if (!p.password.isNullOrEmpty()) put("password", p.password)
            }
            NodeTypes.HTTP -> {
                if (!p.username.isNullOrEmpty()) put("username", p.username)
                if (!p.password.isNullOrEmpty()) put("password", p.password)
            }
        }
        val tlsRequired = node.type in setOf(NodeTypes.TROJAN, NodeTypes.HYSTERIA2, NodeTypes.TUIC, NodeTypes.ANYTLS)
        node.tls?.let { tls ->
            if (tls.enabled || tlsRequired) put("tls", compileTls(tls))
        }
        if (node.tls == null && tlsRequired) {
            put("tls", buildJsonObject { put("enabled", true) })
        }
        node.transport?.let { tr ->
            if (tr.type != "tcp") put("transport", compileTransport(tr))
        }
    }

    private fun compileTls(tls: TlsConfig): JsonObject = buildJsonObject {
        put("enabled", true)
        tls.sni?.takeIf { it.isNotBlank() }?.let { put("server_name", it) }
        if (tls.insecure == true) put("insecure", true)
        tls.alpn?.takeIf { it.isNotEmpty() }?.let { alpn ->
            putJsonArray("alpn") { alpn.forEach { add(JsonPrimitive(it)) } }
        }
        // Reality requires uTLS even when the provider omitted the fingerprint.
        val fingerprint = tls.fingerprint?.takeIf { it in Reserved.UTLS_FINGERPRINTS }
            ?: if (tls.reality != null) "chrome" else null
        fingerprint?.let { fp ->
            putJsonObject("utls") {
                put("enabled", true)
                put("fingerprint", fp)
            }
        }
        tls.reality?.let { r ->
            putJsonObject("reality") {
                put("enabled", true)
                put("public_key", r.publicKey)
                r.shortId?.let { put("short_id", it) }
            }
        }
    }

    private fun compileTransport(tr: Transport): JsonObject = buildJsonObject {
        put("type", tr.type)
        when (tr.type) {
            "ws" -> {
                put("path", tr.path?.takeIf { it.isNotBlank() } ?: "/")
                val headers = LinkedHashMap<String, String>()
                if (!tr.host.isNullOrBlank()) headers["Host"] = tr.host
                tr.headers?.forEach { (k, v) -> headers[k] = v }
                if (headers.isNotEmpty()) putJsonObject("headers") { headers.forEach { (k, v) -> put(k, v) } }
            }
            "grpc" -> {
                tr.serviceName?.takeIf { it.isNotBlank() }?.let { put("service_name", it) }
            }
            "http" -> {
                tr.path?.takeIf { it.isNotBlank() }?.let { put("path", it) }
                if (!tr.host.isNullOrBlank()) {
                    val hosts = tr.host.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    putJsonArray("host") { hosts.forEach { add(JsonPrimitive(it)) } }
                }
            }
            "httpupgrade" -> {
                put("path", tr.path?.takeIf { it.isNotBlank() } ?: "/")
                tr.host?.takeIf { it.isNotBlank() }?.let { put("host", it) }
                tr.headers?.takeIf { it.isNotEmpty() }?.let { headers ->
                    putJsonObject("headers") { headers.forEach { (k, v) -> put(k, v) } }
                }
            }
        }
    }

    internal fun compileGroup(
        group: Group,
        selections: Map<String, String>,
        defaultUrlTestUrl: String = Compiler.DEFAULT_URLTEST_URL,
    ): JsonObject = buildJsonObject {
        val type = if (group.type == GroupType.URL_TEST) "urltest" else "selector"
        put("type", type)
        put("tag", group.id)
        val memberTags = group.members.map { if (it == Targets.DIRECT) Reserved.DIRECT_OUTBOUND else it }
        putJsonArray("outbounds") { memberTags.forEach { add(JsonPrimitive(it)) } }
        if (type == "selector") {
            val saved = selections[group.id]
            val chosen = if (saved != null && saved in group.members) {
                if (saved == Targets.DIRECT) Reserved.DIRECT_OUTBOUND else saved
            } else {
                memberTags.first()
            }
            put("default", chosen)
        } else {
            put("url", group.url?.takeIf { it.isNotBlank() } ?: defaultUrlTestUrl)
            put("interval", "${group.intervalSec}s")
            put("tolerance", group.toleranceMs)
        }
    }

    private fun compileUpstreamDnsServer(
        tag: String,
        upstream: String,
        ensureBootstrap: () -> Unit,
    ): JsonObject {
        require(NetUtil.isValidDirectDns(upstream)) { "直连 DNS 需为 IPv4、DoH 或 DoT 地址" }
        if (NetUtil.isIpv4(upstream)) {
            return buildJsonObject {
                put("type", "udp")
                put("tag", tag)
                put("server", upstream)
            }
        }
        val doh = NetUtil.parseHttps(upstream)
        if (doh != null) {
            val needsBootstrap = !NetUtil.isIp(doh.host)
            if (needsBootstrap) ensureBootstrap()
            return buildJsonObject {
                put("type", "https")
                put("tag", tag)
                put("server", doh.host)
                if (doh.port != 443) put("server_port", doh.port)
                put("path", doh.path)
                if (needsBootstrap) put("domain_resolver", DNS_BOOTSTRAP)
                putJsonObject("tls") { put("enabled", true) }
            }
        }
        val dot = requireNotNull(NetUtil.parseTlsDns(upstream)) { "直连 DNS 地址无效" }
        val needsBootstrap = !NetUtil.isIp(dot.host)
        if (needsBootstrap) ensureBootstrap()
        return buildJsonObject {
            put("type", "tls")
            put("tag", tag)
            put("server", dot.host)
            if (dot.port != 853) put("server_port", dot.port)
            if (needsBootstrap) put("domain_resolver", DNS_BOOTSTRAP)
            putJsonObject("tls") { put("enabled", true) }
        }
    }

    internal fun compileDirectDnsServers(directDns: String): List<JsonObject> {
        val out = mutableListOf<JsonObject>()
        var hasBootstrap = false
        val srv = compileUpstreamDnsServer(DNS_DIRECT, directDns) {
            if (!hasBootstrap) {
                hasBootstrap = true
                out += buildJsonObject {
                    put("type", "udp")
                    put("tag", DNS_BOOTSTRAP)
                    put("server", "223.5.5.5")
                }
            }
        }
        out += srv
        return out
    }

    private fun compileDns(
        config: WispConfig, ruleMode: Boolean, settings: EffectiveSettings,
        dnsDirectException: Boolean, dnsUsesBundled: Boolean, defaultProxyTag: String,
    ): JsonObject {
        val dnsSettings = DnsConfig(
            fakeIp = settings.fakeIp,
            directDns = settings.directDns,
            remoteDoh = settings.remoteDoh,
        )
        require(NetUtil.isValidDirectDns(dnsSettings.directDns)) { "直连 DNS 需为 IPv4、DoH 或 DoT 地址" }
        val parsedDoh = requireNotNull(NetUtil.parseHttps(dnsSettings.remoteDoh)) { "远程 DoH 地址无效" }
        val validHosts = LinkedHashMap<String, String>()
        settings.customHosts.entries.sortedBy { it.key.lowercase() }.forEach { (rawHost, rawIp) ->
            val host = LocalNetworkOptions.host(rawHost) ?: return@forEach
            val ip = LocalNetworkOptions.address(rawIp) ?: return@forEach
            validHosts[host] = ip
        }
        val validDnsMappings = LinkedHashMap<String, String>()
        settings.dnsMappings.entries.sortedBy { it.key.lowercase() }.forEach { (rawDomain, rawUpstream) ->
            val domain = LocalNetworkOptions.host(rawDomain) ?: return@forEach
            val upstream = rawUpstream.trim()
            if (NetUtil.isValidDirectDns(upstream)) validDnsMappings[domain] = upstream
        }
        val servers = mutableListOf<JsonObject>()
        if (validHosts.isNotEmpty()) {
            servers += buildJsonObject {
                put("type", "hosts")
                put("tag", DNS_HOSTS)
                putJsonObject("predefined") {
                    validHosts.forEach { (domain, ip) ->
                        putJsonArray(domain) { add(JsonPrimitive(ip)) }
                    }
                }
            }
        }
        val directServers = compileDirectDnsServers(dnsSettings.directDns)
        var hasBootstrap = directServers.any { (it["tag"] as? JsonPrimitive)?.content == DNS_BOOTSTRAP }
        servers += directServers
        val mappedGroups = LinkedHashMap<String, MutableList<String>>()
        validDnsMappings.forEach { (domain, upstream) ->
            mappedGroups.getOrPut(upstream) { mutableListOf() }.add(domain)
        }
        val mappedRuleSpecs = mutableListOf<Pair<String, List<String>>>()
        mappedGroups.entries.forEachIndexed { idx, (upstream, domains) ->
            val tag = "dns-map-${idx + 1}"
            val srv = compileUpstreamDnsServer(tag, upstream) {
                if (!hasBootstrap) {
                    hasBootstrap = true
                    servers += buildJsonObject {
                        put("type", "udp")
                        put("tag", DNS_BOOTSTRAP)
                        put("server", "223.5.5.5")
                    }
                }
            }
            servers += srv
            // DNS rules are first-match. Keep one upstream per tag, but split
            // suffixes by depth so a parent cannot shadow a child on another tag.
            domains.groupBy { domain -> domain.count { it == '.' } }.values.forEach { sameDepth ->
                mappedRuleSpecs += tag to sameDepth
            }
        }
        servers += buildJsonObject {
            put("type", "https")
            put("tag", DNS_REMOTE)
            put("server", parsedDoh.host)
            if (parsedDoh.port != 443) put("server_port", parsedDoh.port)
            put("path", parsedDoh.path)
            put("detour", defaultProxyTag)
            put("domain_resolver", DNS_DIRECT)
            putJsonObject("tls") { put("enabled", true) }
        }
        val useFakeIpV6 = dnsSettings.fakeIp && settings.ipv6Enabled && settings.fakeIpV6
        if (dnsSettings.fakeIp) {
            servers += buildJsonObject {
                put("type", "fakeip")
                put("tag", DNS_FAKEIP)
                put("inet4_range", EffectiveSettings.normalizeFakeIpRange(settings.fakeIpInet4Range))
                if (useFakeIpV6) put("inet6_range", FAKEIP_RANGE6)
            }
        }
        val rules = mutableListOf<JsonObject>()
        if (validHosts.isNotEmpty()) {
            rules += buildJsonObject {
                putJsonArray("domain") { validHosts.keys.forEach { add(JsonPrimitive(it)) } }
                put("server", DNS_HOSTS)
            }
        }
        for ((tag, domains) in mappedRuleSpecs.sortedByDescending { (_, names) -> names.first().count { it == '.' } }) {
            rules += buildJsonObject {
                putJsonArray("domain_suffix") { domains.forEach { add(JsonPrimitive(it)) } }
                put("server", tag)
            }
        }
        if (ruleMode && dnsDirectException) {
            rules += buildJsonObject {
                put("rule_set", if (dnsUsesBundled) POLICY_DOMESTIC_DOMAINS_TAG else GEOSITE_CN_TAG)
                put("server", DNS_DIRECT)
            }
        }
        if (dnsSettings.fakeIp) {
            rules += buildJsonObject {
                putJsonArray("query_type") {
                    add(JsonPrimitive("A"))
                    if (useFakeIpV6) add(JsonPrimitive("AAAA"))
                }
                put("server", DNS_FAKEIP)
            }
        }
        return buildJsonObject {
            put("servers", JsonArray(servers))
            if (rules.isNotEmpty()) put("rules", JsonArray(rules))
            put("final", DNS_REMOTE)
            if (!settings.ipv6Enabled) put("strategy", "ipv4_only")
            put("reverse_mapping", true)
        }
    }

    private fun compileTun(settings: EffectiveSettings): JsonObject = buildJsonObject {
        put("type", "tun")
        put("tag", TUN_TAG)
        putJsonArray("address") {
            add(JsonPrimitive("172.19.0.1/30"))
            if (settings.ipv6Enabled) add(JsonPrimitive("fdfe:dcba:9876::1/126"))
        }
        put("mtu", settings.tunMtu.coerceIn(1280, 9000))
        put("stack", EffectiveSettings.normalizeTunStack(settings.tunStack))
        put("auto_route", true)
        put("strict_route", true)
        if (!settings.useProcessNameForApps) {
            when (settings.perAppMode) {
                PerAppMode.ALLOW -> {
                    require(settings.allowPackages.any { it.isNotBlank() }) { "E-APP-001: 没有可用的所选应用" }
                    putJsonArray("include_package") { settings.allowPackages.distinct().sorted().forEach { add(JsonPrimitive(it)) } }
                }
                PerAppMode.DISALLOW -> if (settings.disallowPackages.isNotEmpty()) {
                    putJsonArray("exclude_package") { settings.disallowPackages.distinct().sorted().forEach { add(JsonPrimitive(it)) } }
                }
                PerAppMode.ALL -> Unit
            }
        }
    }

    private fun normalizeLogLevel(level: String): String {
        val l = level.lowercase()
        return if (l in setOf("trace", "debug", "info", "warn", "error", "fatal", "panic")) l else "info"
    }

    private fun outboundTag(target: String): String = when (target) {
        Targets.DIRECT -> Reserved.DIRECT_OUTBOUND
        else -> target
    }
}
