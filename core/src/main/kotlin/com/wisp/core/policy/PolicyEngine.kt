package com.wisp.core.policy

import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.Rule
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig

enum class PolicyLayer { PERSONAL, CUSTOM_RULE_SET, SCENE, APP, SERVICE, SCHEME, ORIGINAL, TEMPORARY }

sealed interface PolicyCondition {
    data class DomainExact(val value: String) : PolicyCondition
    data class DomainSuffix(val value: String) : PolicyCondition
    data class DomainKeyword(val value: String) : PolicyCondition
    data class IpCidr(val value: String) : PolicyCondition
    data class GeoIp(val code: String) : PolicyCondition
    data class GeoSite(val code: String) : PolicyCondition
    data class RuleSet(val id: String) : PolicyCondition
    data class CustomRuleSetRef(val id: String, val name: String, val format: String, val behavior: String) : PolicyCondition
    data class ServiceRuleRef(val rules: EffectiveServiceRules) : PolicyCondition
    data class Composite(val group: RuleConditionGroup, val isPersonal: Boolean, val summary: String) : PolicyCondition
    data class AppPackage(val packageName: String) : PolicyCondition
    data object LocalNetwork : PolicyCondition {
        // Deliberately exclude carrier NAT, documentation ranges and Fake-IP space.
        val prefixes = listOf(
            "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "127.0.0.0/8",
            "fc00::/7", "fe80::/10", "::1/128",
        ).map { requireNotNull(IpPrefix.parse(it)) }
    }
    data object BundledDomesticDomains : PolicyCondition
    data object BundledDomesticIps : PolicyCondition
}

enum class PolicyTargetKind { DIRECT, REJECT, DEFAULT_PROXY, NODE, GROUP, CHAIN }

data class PolicyTarget(val kind: PolicyTargetKind, val tag: String? = null) {
    companion object {
        val DIRECT = PolicyTarget(PolicyTargetKind.DIRECT)
        val REJECT = PolicyTarget(PolicyTargetKind.REJECT)
        val PROXY = PolicyTarget(PolicyTargetKind.DEFAULT_PROXY)
        fun node(id: String) = PolicyTarget(PolicyTargetKind.NODE, id)
        fun group(id: String) = PolicyTarget(PolicyTargetKind.GROUP, id)
        fun chain(id: String) = PolicyTarget(PolicyTargetKind.CHAIN, id)
    }
}

data class PolicyEntry(
    val layer: PolicyLayer,
    val condition: PolicyCondition,
    val target: PolicyTarget,
    /** Human-readable origin shown by rule queries, e.g. "个人规则「example.com」". */
    val source: String,
    val ruleId: String? = null,
    /** True when the configured target no longer exists and was replaced by the default proxy. */
    val fallback: Boolean = false,
    /** Original rule's no-resolve option (null for personal/app entries). */
    val noResolve: Boolean? = null,
    /** Optional exact destination port (used by temporary exceptions). */
    val port: Int? = null,
    /** Scope of personal/app overrides (GLOBAL vs PROFILE); null for scheme/original/temporary layers. */
    val scope: PolicyScope? = null,
)

data class AdFilterPlan(
    val builtin: DomainRuleSet,
    val customBlock: DomainRuleSet,
    val allow: DomainRuleSet,
    val builtinAvailable: Boolean,
) {
    val hasAnyBlock: Boolean get() = !customBlock.isEmpty || (builtinAvailable && !builtin.isEmpty)
}

/**
 * The single ordered effective policy for a profile in rule mode (CONTRACT §10 B).
 * Compiler turns it into sing-box routes; rule queries evaluate the exact same entries.
 */
data class EffectivePolicy(
    val scheme: String,
    val defaultProxyTag: String,
    val defaultProxyName: String,
    val adFilter: AdFilterPlan?,
    val entries: List<PolicyEntry>,
    val finalTarget: PolicyTarget,
    val warnings: List<Diagnostic>,
    val domesticDomainsAvailable: Boolean,
    val domesticIpsAvailable: Boolean,
    val adBuiltinAvailable: Boolean,
)

object PolicyEngine {
    // P2P relays and region checks need the same egress as the domestic control plane.
    // Match the exact Android package, never a vendor prefix or every UDP connection.
    val smartDirectApps = mapOf("com.netease.uuremote" to "UU 远程")

    fun build(
        config: WispConfig,
        scheme: String?,
        policy: ProfilePolicy = ProfilePolicy(),
        adSettings: AdSettings = AdSettings(),
        data: PolicyData = BundledPolicyData.data,
        appRoutingSupported: Boolean = true,
        temporaryRules: List<TemporaryException> = emptyList(),
        globalPolicy: ProfilePolicy = ProfilePolicy(),
        customRuleSets: List<CustomRuleSet> = emptyList(),
        sceneAppOverrides: Map<String, String> = emptyMap(),
        sceneName: String? = null,
        servicePolicies: List<ServicePolicy> = emptyList(),
        serviceCatalog: ServiceCatalogData = BundledServiceCatalog.data,
        proxyChains: ProxyChainResolution = ProxyChainResolution(),
    ): EffectivePolicy {
        val normalizedScheme = Scheme.normalize(scheme)
        val warnings = mutableListOf<Diagnostic>()
        val defaultProxyName = config.groups.firstOrNull { it.id == config.defaultProxy }?.name
            ?: config.nodes.firstOrNull { it.id == config.defaultProxy }?.name
            ?: config.defaultProxy.ifBlank { "默认代理" }

        val adFilter = if (adSettings.enabled) {
            val builtinOk = data.hasAdDomains
            if (!builtinOk && adSettings.blockDomains.isEmpty()) {
                warnings += Diagnostic(
                    Codes.W_POLICY_DATA_MISSING, "policy.ad", "内置广告域名数据不可用，广告拦截未生效",
                )
            }
            AdFilterPlan(
                builtin = data.adDomains,
                customBlock = DomainRuleSet(suffixes = adSettings.blockDomains.map(::normalizeDomain).filter { it.isNotEmpty() }.distinct()),
                allow = DomainRuleSet(suffixes = adSettings.allowDomains.map(::normalizeDomain).filter { it.isNotEmpty() }.distinct()),
                builtinAvailable = builtinOk,
            )
        } else null

        data class Resolved(val target: PolicyTarget, val fallback: Boolean)
        fun resolve(raw: String?, source: String): Resolved {
            val value = raw?.trim().orEmpty()
            fun fallback(): Resolved {
                warnings += Diagnostic(
                    Codes.W_POLICY_TARGET_FALLBACK, "policy.${source.take(40)}",
                    "规则「$source」的目标已不存在，已回退到默认代理",
                )
                return Resolved(PolicyTarget.PROXY, true)
            }
            val target = when {
                value == PolicyTargets.PROXY || value.isEmpty() -> PolicyTarget.PROXY
                value == Targets.DIRECT -> PolicyTarget.DIRECT
                value == Targets.REJECT -> PolicyTarget.REJECT
                value.startsWith("NODE:") -> {
                    val id = value.removePrefix("NODE:")
                    if (config.nodes.any { it.id == id }) PolicyTarget.node(id)
                    else {
                        val missingRef = policy.attachedNodes.firstOrNull { it.outboundTag == id }
                        if (missingRef?.onMissing == AttachedMissingPolicy.REJECT) {
                            val label = missingRef.cachedNodeName.ifBlank { missingRef.sourceNodeId }
                            warnings += Diagnostic(
                                Codes.W_POLICY_TARGET_FALLBACK, "policy.${source.take(40)}",
                                "附加节点「$label」已失效，规则「$source」已按防泄漏策略拒绝连接",
                            )
                            return Resolved(PolicyTarget.REJECT, true)
                        }
                        return fallback()
                    }
                }
                value.startsWith("GROUP:") -> {
                    val id = value.removePrefix("GROUP:")
                    if (config.groups.any { it.id == id }) PolicyTarget.group(id) else return fallback()
                }
                value.startsWith("CHAIN:") -> {
                    val id = value.removePrefix("CHAIN:")
                    val rc = proxyChains.byId(id)
                    when {
                        rc != null && rc.available && (config.nodes.any { it.id == id } || config.groups.any { it.id == id }) ->
                            PolicyTarget.chain(id)
                        rc != null && !rc.available && rc.def.onMissing == AttachedMissingPolicy.REJECT -> {
                            warnings += Diagnostic(
                                Codes.W_POLICY_TARGET_FALLBACK, "policy.${source.take(40)}",
                                "链式代理「${rc.def.name}」不可用，规则「$source」已按防泄漏策略拒绝连接",
                            )
                            return Resolved(PolicyTarget.REJECT, true)
                        }
                        else -> return fallback()
                    }
                }
                config.nodes.any { it.id == value } -> PolicyTarget.node(value)
                config.groups.any { it.id == value } -> PolicyTarget.group(value)
                else -> return fallback()
            }
            return Resolved(target, false)
        }

        val entries = mutableListOf<PolicyEntry>()

        // 0. Temporary exceptions: emitted after ad layer by Compiler/PolicyQuery, before personal rules.
        // Caller passes only active rules for this profile; exact match, never widened to suffix.
        temporaryRules.forEach { rule ->
            val value = rule.value.trim()
            val condition: PolicyCondition? = when (rule.type) {
                com.wisp.core.model.RuleTypes.DOMAIN ->
                    if (value.isNotEmpty()) PolicyCondition.DomainExact(normalizeDomain(value)) else null
                com.wisp.core.model.RuleTypes.IP_CIDR, com.wisp.core.model.RuleTypes.IP_CIDR6 ->
                    if (IpPrefix.parse(value) != null) PolicyCondition.IpCidr(value) else null
                com.wisp.core.model.RuleTypes.PACKAGE_NAME ->
                    if (appRoutingSupported && value.isNotEmpty()) PolicyCondition.AppPackage(value) else null
                else -> null
            }
            if (condition == null || rule.target !in TemporaryRules.allowedTargets) {
                if (rule.type == com.wisp.core.model.RuleTypes.PACKAGE_NAME && !appRoutingSupported) {
                    warnings += Diagnostic(
                        Codes.W_POLICY_TARGET_FALLBACK, "policy.temporary.${rule.id}",
                        "当前系统版本不支持临时应用策略「${rule.value}」，已跳过",
                    )
                } else {
                    warnings += Diagnostic(
                        Codes.W_POLICY_TARGET_FALLBACK, "policy.temporary.${rule.id}",
                        "临时例外「${rule.value}」的匹配值或目标无效，已跳过",
                    )
                }
                return@forEach
            }
            val sourcePrefix = if (rule.isAppRule) "临时应用策略" else "临时例外"
            entries += PolicyEntry(
                layer = PolicyLayer.TEMPORARY,
                condition = condition,
                target = resolve(rule.target, sourcePrefix).let {
                    if (rule.target == PolicyTargets.PROXY) PolicyTarget.PROXY else it.target
                },
                source = "$sourcePrefix · ${TemporaryRules.targetLabel(rule.target)}",
                ruleId = rule.id,
                noResolve = if (condition is PolicyCondition.IpCidr) true else null,
                port = rule.port,
            )
        }

        // 1. Personal rules: profile overrides first, then cross-profile global rules, top to bottom.
        val ruleSetNamesById = customRuleSets.associate { it.id to it.name }
        val globalRuleSetIds = customRuleSets.filter { it.profileId == null }.mapTo(HashSet()) { it.id }
        fun emitPersonalRules(rules: List<PersonalRule>, scope: PolicyScope) {
            rules.forEach { rule ->
                if (!rule.enabled) return@forEach
                val prefix = if (scope == PolicyScope.GLOBAL) "通用规则" else "个人规则"
                val title = rule.displayTitle(ruleSetName = { ruleSetNamesById[it] ?: it })
                val source = "$prefix「$title」"
                val condition = personalCondition(rule, ruleSetNamesById)
                if (condition == null) {
                    warnings += Diagnostic(
                        Codes.W_POLICY_TARGET_FALLBACK, "policy.personal.${rule.id}",
                        "$source 的类型或匹配值无效，已跳过",
                    )
                    return@forEach
                }
                if (condition is PolicyCondition.Composite) {
                    if (CompositeRuleHelper.containsAppPredicate(condition.group) && !appRoutingSupported) {
                        warnings += Diagnostic(
                            Codes.W_POLICY_TARGET_FALLBACK, "policy.personal.${rule.id}",
                            "当前系统版本不支持组合规则「$title」中的应用条件，已跳过",
                        )
                        return@forEach
                    }
                    if (scope == PolicyScope.GLOBAL) {
                        val refIds = CompositeRuleHelper.referencedRuleSetIds(condition.group)
                        if (refIds.any { it !in globalRuleSetIds }) {
                            warnings += Diagnostic(
                                Codes.W_POLICY_TARGET_FALLBACK, "policy.personal.${rule.id}",
                                "$source 引用了配置专属规则集，无法作为通用规则生效，已跳过",
                            )
                            return@forEach
                        }
                    }
                }
                if (scope == PolicyScope.GLOBAL && !PolicyTargets.isGlobalAllowed(rule.target)) {
                    warnings += Diagnostic(
                        Codes.W_POLICY_TARGET_FALLBACK, "policy.personal.${rule.id}",
                        "$source 指向了特定节点或策略组，无法作为通用规则生效，已跳过",
                    )
                    return@forEach
                }
                val resolved = resolve(rule.target, source)
                entries += PolicyEntry(
                    layer = PolicyLayer.PERSONAL,
                    condition = condition,
                    target = resolved.target,
                    source = source,
                    ruleId = rule.id,
                    fallback = resolved.fallback,
                    scope = scope,
                )
            }
        }
        emitPersonalRules(policy.personalRules, PolicyScope.PROFILE)
        emitPersonalRules(globalPolicy.personalRules, PolicyScope.GLOBAL)

        // 1.5. Custom remote rule-sets: profile-bound first, then global (after personal rules, before app/scheme).
        fun emitCustomRuleSets(sets: List<CustomRuleSet>, scope: PolicyScope) {
            sets.forEach { rs ->
                if (!rs.enabled) return@forEach
                val source = "外部规则集「${rs.name}」"
                if (scope == PolicyScope.GLOBAL && !PolicyTargets.isGlobalAllowed(rs.target)) {
                    warnings += Diagnostic(
                        Codes.W_POLICY_TARGET_FALLBACK, "policy.custom_ruleset.${rs.id}",
                        "$source 指向特定节点或策略组，无法作为通用规则集生效，已跳过",
                    )
                    return@forEach
                }
                val resolved = resolve(rs.target, source)
                entries += PolicyEntry(
                    layer = PolicyLayer.CUSTOM_RULE_SET,
                    condition = PolicyCondition.CustomRuleSetRef(rs.id, rs.name, rs.format, rs.behavior),
                    target = resolved.target,
                    source = source,
                    ruleId = rs.id,
                    fallback = resolved.fallback,
                    scope = scope,
                )
            }
        }
        emitCustomRuleSets(customRuleSets.filter { it.profileId == config.id }, PolicyScope.PROFILE)
        emitCustomRuleSets(customRuleSets.filter { it.profileId == null }, PolicyScope.GLOBAL)

        // 1.8. Runtime network scene app overrides (active only while matched scene is applied;
        // takes precedence over permanent app policies, yields to temporary exceptions).
        val sceneOverriddenPackages = LinkedHashSet<String>()
        if (appRoutingSupported && sceneAppOverrides.isNotEmpty()) {
            val labelPrefix = sceneName?.takeIf { it.isNotBlank() }?.let { "场景「$it」" } ?: "网络场景"
            sceneAppOverrides.entries
                .filter { it.key.isNotBlank() && it.value.isNotBlank() && it.value != APP_FOLLOW }
                .sortedBy { it.key }
                .forEach { (pkg, target) ->
                    val source = "$labelPrefix · 应用策略「$pkg」"
                    val resolved = resolve(target, source)
                    sceneOverriddenPackages += pkg
                    entries += PolicyEntry(
                        layer = PolicyLayer.SCENE,
                        condition = PolicyCondition.AppPackage(pkg),
                        target = resolved.target,
                        source = source,
                        fallback = resolved.fallback,
                    )
                }
        }

        // 2. App overrides: profile overrides global (explicit APP_FOLLOW in profile cancels a global override).
        val effectiveApps = LinkedHashMap<String, Pair<String, PolicyScope>>()
        if (appRoutingSupported) {
            globalPolicy.appPolicies.entries
                .filter { it.value.isNotBlank() && it.value != APP_FOLLOW && PolicyTargets.isGlobalAllowed(it.value) }
                .forEach { (pkg, target) -> effectiveApps[pkg] = target to PolicyScope.GLOBAL }
            policy.appPolicies.entries
                .forEach { (pkg, target) ->
                    if (target.isBlank() || target == APP_FOLLOW) effectiveApps.remove(pkg)
                    else effectiveApps[pkg] = target to PolicyScope.PROFILE
                }
        }
        effectiveApps.entries
            .sortedBy { it.key }
            .forEach { (pkg, pair) ->
                if (pkg in sceneOverriddenPackages) return@forEach
                val (target, scope) = pair
                val source = if (scope == PolicyScope.GLOBAL) "通用应用策略「$pkg」" else "应用策略「$pkg」"
                val resolved = resolve(target, source)
                entries += PolicyEntry(
                    layer = PolicyLayer.APP,
                    condition = PolicyCondition.AppPackage(pkg),
                    target = resolved.target,
                    source = source,
                    fallback = resolved.fallback,
                    scope = scope,
                )
            }

        // 2.5. Service-level routing (v1.10.0): curated services mapped to domains, CIDRs, and Android apps.
        val serviceHandledPackages = LinkedHashSet<String>()
        for (sp in servicePolicies) {
            if (!sp.isActive) continue
            val def = serviceCatalog.byId(sp.serviceId) ?: continue
            val eff = ServiceRuleResolver.resolve(def, sp)
            val source = "服务分流「${def.name}」"
            val resolved = resolve(sp.target, source)
            if (appRoutingSupported) {
                for (pkg in eff.androidPackages) {
                    if (pkg in sceneOverriddenPackages || pkg in effectiveApps) continue
                    serviceHandledPackages += pkg
                    entries += PolicyEntry(
                        layer = PolicyLayer.SERVICE,
                        condition = PolicyCondition.AppPackage(pkg),
                        target = resolved.target,
                        source = source,
                        ruleId = "svc_${def.id}",
                        fallback = resolved.fallback,
                    )
                }
            }
            if (eff.hasNetworkRules) {
                entries += PolicyEntry(
                    layer = PolicyLayer.SERVICE,
                    condition = PolicyCondition.ServiceRuleRef(eff),
                    target = resolved.target,
                    source = source,
                    ruleId = "svc_${def.id}",
                    fallback = resolved.fallback,
                )
            }
        }

        // 3. Scheme / original rules.
        val finalTarget: PolicyTarget
        when (normalizedScheme) {
            Scheme.SMART -> {
                if (appRoutingSupported) {
                    for ((pkg, name) in smartDirectApps) {
                        if (pkg in effectiveApps || pkg in serviceHandledPackages) continue
                        entries += PolicyEntry(
                            PolicyLayer.SCHEME, PolicyCondition.AppPackage(pkg), PolicyTarget.DIRECT,
                            "智能分流 · $name",
                        )
                    }
                }
                entries += PolicyEntry(
                    PolicyLayer.SCHEME, PolicyCondition.LocalNetwork, PolicyTarget.DIRECT, "智能分流 · 本地网络",
                )
                val domainsOk = data.hasDomesticDomains
                val ipsOk = data.hasDomesticIps
                if (domainsOk) {
                    entries += PolicyEntry(
                        PolicyLayer.SCHEME, PolicyCondition.BundledDomesticDomains, PolicyTarget.DIRECT,
                        "智能分流 · 国内域名",
                    )
                }
                if (ipsOk) {
                    entries += PolicyEntry(
                        PolicyLayer.SCHEME, PolicyCondition.BundledDomesticIps, PolicyTarget.DIRECT,
                        "智能分流 · 国内 IP",
                    )
                }
                if (!domainsOk || !ipsOk) {
                    val missing = when {
                        domainsOk -> "国内 IP 数据"
                        ipsOk -> "国内域名数据"
                        else -> "国内分流数据"
                    }
                    warnings += Diagnostic(
                        Codes.W_POLICY_DATA_MISSING, "policy.smart", "${missing}不可用，未识别的流量按默认代理处理",
                    )
                }
                finalTarget = PolicyTarget.PROXY
            }
            Scheme.PROXY_ONLY -> {
                finalTarget = PolicyTarget.DIRECT
            }
            else -> {
                var matchTarget: PolicyTarget? = null
                for (rule in config.rules) {
                    if (rule.type == RuleTypes.MATCH) {
                        matchTarget = resolve(rule.target, "原配置 其他流量").target
                        break
                    }
                    val condition = configRuleCondition(rule)
                    if (condition == null) {
                        warnings += Diagnostic(
                            Codes.W_POLICY_TARGET_FALLBACK, "policy.original.${rule.id}",
                            "原配置规则「${rule.type}」类型无效，已跳过",
                        )
                        continue
                    }
                    if (!appRoutingSupported && condition is PolicyCondition.Composite &&
                        CompositeRuleHelper.containsAppPredicate(condition.group)
                    ) {
                        warnings += Diagnostic(
                            Codes.W_POLICY_TARGET_FALLBACK, "policy.original.${rule.id}",
                            "当前系统版本不支持原配置规则「${condition.summary}」中的应用条件，已跳过",
                        )
                        continue
                    }
                    val resolved = resolve(rule.target, "原配置 ${rule.type} ${rule.value.orEmpty()}".trim())
                    entries += PolicyEntry(
                        layer = PolicyLayer.ORIGINAL,
                        condition = condition,
                        target = resolved.target,
                        source = originalLabel(rule),
                        ruleId = rule.id,
                        fallback = resolved.fallback,
                        noResolve = rule.noResolve,
                    )
                }
                finalTarget = matchTarget ?: PolicyTarget.PROXY
            }
        }

        return EffectivePolicy(
            scheme = normalizedScheme,
            defaultProxyTag = config.defaultProxy,
            defaultProxyName = defaultProxyName,
            adFilter = adFilter,
            entries = entries,
            finalTarget = finalTarget,
            warnings = warnings.distinctBy { it.code to it.where },
            domesticDomainsAvailable = data.hasDomesticDomains,
            domesticIpsAvailable = data.hasDomesticIps,
            adBuiltinAvailable = data.hasAdDomains,
        )
    }

    fun personalCondition(rule: PersonalRule, ruleSetNames: Map<String, String> = emptyMap()): PolicyCondition? {
        if (rule.type == RuleTypes.COMPOSITE) {
            val raw = rule.composite ?: return null
            val norm = CompositeRuleHelper.normalize(raw) ?: return null
            val summary = rule.name?.trim()?.takeIf { it.isNotEmpty() }
                ?: CompositeRuleHelper.summarize(norm, ruleSetName = { ruleSetNames[it] ?: it })
            return PolicyCondition.Composite(norm, isPersonal = true, summary = summary)
        }
        val value = rule.value.trim()
        if (value.isEmpty()) return null
        return when (rule.type) {
            RuleTypes.DOMAIN -> PolicyCondition.DomainExact(normalizeDomain(value))
            RuleTypes.DOMAIN_SUFFIX -> PolicyCondition.DomainSuffix(normalizeDomain(value))
            RuleTypes.DOMAIN_KEYWORD -> value.lowercase().let { if (it.isEmpty()) null else PolicyCondition.DomainKeyword(it) }
            RuleTypes.IP_CIDR, RuleTypes.IP_CIDR6 -> PolicyCondition.IpCidr(value)
            else -> null
        }
    }

    private fun configRuleCondition(rule: Rule): PolicyCondition? {
        if (rule.type == RuleTypes.COMPOSITE) {
            val raw = rule.composite ?: return null
            val norm = CompositeRuleHelper.normalize(raw) ?: return null
            val summary = rule.value?.trim()?.takeIf { it.isNotEmpty() } ?: CompositeRuleHelper.summarize(norm)
            return PolicyCondition.Composite(norm, isPersonal = false, summary = summary)
        }
        val value = rule.value?.trim().orEmpty()
        return when (rule.type) {
            RuleTypes.DOMAIN -> PolicyCondition.DomainExact(normalizeDomain(value))
            RuleTypes.DOMAIN_SUFFIX -> PolicyCondition.DomainSuffix(normalizeDomain(value))
            RuleTypes.DOMAIN_KEYWORD -> PolicyCondition.DomainKeyword(value.lowercase())
            RuleTypes.IP_CIDR, RuleTypes.IP_CIDR6 -> PolicyCondition.IpCidr(value)
            RuleTypes.GEOIP -> PolicyCondition.GeoIp(value)
            RuleTypes.GEOSITE -> PolicyCondition.GeoSite(value.lowercase())
            RuleTypes.RULE_SET -> PolicyCondition.RuleSet(value)
            else -> {
                // Keep original unknown types visible to the compiler as an invalid rule.
                null
            }
        }
    }

    fun originalLabel(rule: Rule): String = when (rule.type) {
        RuleTypes.DOMAIN -> "域名 ${rule.value.orEmpty()}"
        RuleTypes.DOMAIN_SUFFIX -> "域名后缀 ${rule.value.orEmpty()}"
        RuleTypes.DOMAIN_KEYWORD -> "关键词 ${rule.value.orEmpty()}"
        RuleTypes.IP_CIDR, RuleTypes.IP_CIDR6 -> "IP ${rule.value.orEmpty()}"
        RuleTypes.GEOIP -> "GEOIP ${rule.value.orEmpty()}"
        RuleTypes.GEOSITE -> "GEOSITE ${rule.value.orEmpty()}"
        RuleTypes.RULE_SET -> "规则集 ${rule.value.orEmpty()}"
        RuleTypes.COMPOSITE -> "组合条件 ${rule.value ?: rule.composite?.let { CompositeRuleHelper.summarize(it) }.orEmpty()}"
        RuleTypes.MATCH -> "其他流量"
        else -> rule.type
    }

    /** Resolves a target to the sing-box outbound tag (or direct/reject marker). */
    fun outboundTag(target: PolicyTarget, config: WispConfig): String? = when (target.kind) {
        PolicyTargetKind.DIRECT -> Targets.DIRECT
        PolicyTargetKind.REJECT -> Targets.REJECT
        PolicyTargetKind.DEFAULT_PROXY -> config.defaultProxy
        PolicyTargetKind.NODE -> target.tag?.takeIf { id -> config.nodes.any { it.id == id } } ?: config.defaultProxy
        PolicyTargetKind.GROUP -> target.tag?.takeIf { id -> config.groups.any { it.id == id } } ?: config.defaultProxy
        PolicyTargetKind.CHAIN -> target.tag?.takeIf { id ->
            config.nodes.any { it.id == id } || config.groups.any { it.id == id }
        } ?: config.defaultProxy
    }

    fun targetLabel(config: WispConfig?, target: PolicyTarget): String = when (target.kind) {
        PolicyTargetKind.DIRECT -> "直连"
        PolicyTargetKind.REJECT -> "拒绝"
        PolicyTargetKind.DEFAULT_PROXY -> {
            val name = config?.let { c ->
                c.groups.firstOrNull { it.id == c.defaultProxy }?.name
                    ?: c.nodes.firstOrNull { it.id == c.defaultProxy }?.name
            }
            if (name.isNullOrBlank() || name.trim() == "默认代理") "默认代理" else "默认代理 · $name"
        }
        PolicyTargetKind.NODE -> config?.nodes?.firstOrNull { it.id == target.tag }?.name ?: (target.tag ?: "未知节点")
        PolicyTargetKind.GROUP -> config?.groups?.firstOrNull { it.id == target.tag }?.name ?: (target.tag ?: "未知策略组")
        PolicyTargetKind.CHAIN -> config?.groups?.firstOrNull { it.id == target.tag }?.name
            ?: config?.nodes?.firstOrNull { it.id == target.tag }?.name
            ?: (target.tag ?: "未知链路")
    }

    fun targetForRaw(config: WispConfig, raw: String?): PolicyTarget {
        val value = raw?.trim().orEmpty()
        return when {
            value == PolicyTargets.PROXY || value.isEmpty() -> PolicyTarget.PROXY
            value == Targets.DIRECT -> PolicyTarget.DIRECT
            value == Targets.REJECT -> PolicyTarget.REJECT
            value.startsWith("NODE:") -> {
                val id = value.removePrefix("NODE:")
                if (config.nodes.any { it.id == id }) PolicyTarget.node(id) else PolicyTarget.PROXY
            }
            value.startsWith("GROUP:") -> {
                val id = value.removePrefix("GROUP:")
                if (config.groups.any { it.id == id }) PolicyTarget.group(id) else PolicyTarget.PROXY
            }
            value.startsWith("CHAIN:") -> {
                val id = value.removePrefix("CHAIN:")
                if (config.nodes.any { it.id == id } || config.groups.any { it.id == id }) PolicyTarget.chain(id) else PolicyTarget.PROXY
            }
            config.nodes.any { it.id == value } -> PolicyTarget.node(value)
            config.groups.any { it.id == value } -> PolicyTarget.group(value)
            else -> PolicyTarget.PROXY
        }
    }
}

const val APP_FOLLOW = "FOLLOW"

/** Converts the current mode/scheme/policy into the ordered plan. */
fun buildEffectivePolicy(
    config: WispConfig,
    scheme: String?,
    policy: ProfilePolicy,
    adSettings: AdSettings,
    data: PolicyData = BundledPolicyData.data,
): EffectivePolicy = PolicyEngine.build(config, scheme, policy, adSettings, data)
