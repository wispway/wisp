package com.wisp.core.policy

import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.PerAppMode
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.WispConfig
import java.net.URI

/** Input for rule query: a host/IP and optional app context (CONTRACT §10 B). */
data class PolicyQueryInput(
    val host: String,
    val appPackage: String? = null,
    val port: Int? = null,
    val network: String? = null,
    val protocol: String? = null,
)

data class PolicyQueryResult(
    /** Final predicted target, null when the input is invalid. */
    val target: PolicyTarget? = null,
    val targetLabel: String = "",
    /** Which rule/layer decided the outcome. */
    val source: String = "",
    /** Conditions that make this prediction provisional (actual resolution, missing app, resource). */
    val conditions: List<String> = emptyList(),
    val error: String? = null,
    val conditional: Boolean = conditions.isNotEmpty(),
) {
    val ok: Boolean get() = error == null && target != null
}

object PolicyQuery {
    private val fakeRange = requireNotNull(IpPrefix.parse(EffectiveSettings.DEFAULT_FAKEIP_RANGE))
    fun isFakeIp(address: ByteArray, range: String = EffectiveSettings.DEFAULT_FAKEIP_RANGE): Boolean {
        val normalized = EffectiveSettings.normalizeFakeIpRange(range)
        val prefix = if (normalized == EffectiveSettings.DEFAULT_FAKEIP_RANGE) fakeRange else IpPrefix.parse(normalized)
        return prefix?.contains(address) == true
    }

    fun evaluate(
        config: WispConfig?,
        mode: ProxyMode,
        scheme: String?,
        policy: ProfilePolicy,
        adSettings: AdSettings,
        settings: EffectiveSettings,
        input: PolicyQueryInput,
        data: PolicyData = BundledPolicyData.data,
        appliedPolicy: EffectivePolicy? = null,
        temporaryRules: List<TemporaryException> = emptyList(),
        globalPolicy: ProfilePolicy = ProfilePolicy(),
        customRuleSets: List<CustomRuleSet> = emptyList(),
        sceneAppOverrides: Map<String, String> = emptyMap(),
        sceneName: String? = null,
        attachedNodes: AttachedNodeResolution = AttachedNodeResolution(),
        customGroups: CustomGroupResolution = CustomGroupResolution(),
        servicePolicies: List<ServicePolicy> = emptyList(),
        serviceCatalog: ServiceCatalogData = BundledServiceCatalog.data,
        proxyChains: ProxyChainResolution = ProxyChainResolution(),
    ): PolicyQueryResult {
        val baseConfig = config ?: return PolicyQueryResult(error = "没有可用配置")
        val evalConfig = ProxyChainResolver.injectOutbounds(
            CustomGroupResolver.injectOutbounds(
                AttachedNodeResolver.injectOutbounds(baseConfig, attachedNodes),
                customGroups,
            ),
            proxyChains,
        )
        val raw = normalizeQueryHost(input.host) ?: return PolicyQueryResult(error = "请输入域名或 IP")
        val ip = parseIpAddress(raw)
        val isIp = ip != null
        val domain = if (isIp) "" else normalizeDomain(raw)
        val app = input.appPackage?.trim()?.takeIf { it.isNotEmpty() }
        val scope: Boolean? = when (settings.perAppMode) {
            PerAppMode.ALL -> true
            PerAppMode.ALLOW -> if (app == null) null else app in settings.allowPackages
            PerAppMode.DISALLOW -> if (app == null) null else app !in settings.disallowPackages
        }

        val notes = mutableListOf<String>()
        fun finish(target: PolicyTarget, source: String, conditions: List<String>, cfg: WispConfig = evalConfig): PolicyQueryResult {
            val lbl = if (target.kind == PolicyTargetKind.CHAIN) {
                proxyChains.byId(target.tag.orEmpty())?.def?.name ?: PolicyEngine.targetLabel(cfg, target)
            } else {
                PolicyEngine.targetLabel(cfg, target)
            }
            return PolicyQueryResult(
                target = target,
                targetLabel = lbl,
                source = source,
                conditions = (conditions + notes).distinct(),
                conditional = conditions.isNotEmpty(),
            )
        }

        if (mode == ProxyMode.DIRECT) {
            return finish(PolicyTarget.DIRECT, "直连模式（未启用 VPN）", emptyList())
        }
        if (mode == ProxyMode.GLOBAL) {
            if (scope == false) return finish(PolicyTarget.DIRECT, "接管范围外（分应用代理）", emptyList())
            val conditions = mutableListOf<String>()
            if (scope == null) conditions += "未指定应用：结果取决于该应用是否在接管范围内"
            return finish(PolicyTarget.PROXY, "全局模式", conditions)
        }

        if (scope == false) return finish(PolicyTarget.DIRECT, "接管范围外（分应用代理）", emptyList())
        val conditions = mutableListOf<String>()
        if (scope == null) conditions += "未指定应用：若在接管范围外将直连"

        if (ip != null && settings.fakeIp && isFakeIp(ip, settings.fakeIpInet4Range)) {
            return PolicyQueryResult(error = "虚拟 IP 无法判断走向，请查询原域名")
        }
        val effective = appliedPolicy ?: PolicyEngine.build(
            evalConfig, scheme, policy, adSettings, data, settings.appRoutingSupported,
            temporaryRules, globalPolicy, customRuleSets, sceneAppOverrides, sceneName,
            servicePolicies, serviceCatalog, proxyChains,
        )
        val ruleSetNames = customRuleSets.associate { it.id to it.name } +
            evalConfig.ruleSets.associate { it.id to it.name }

        // 1. Ad layer: allow list only skips this layer; then custom reject, then built-in reject.
        val ad = effective.adFilter
        if (ad != null) {
            if (isIp) {
                notes += "广告规则仅按域名匹配，IP 查询跳过广告层"
            } else {
                if (ad.allow.matches(domain)) {
                    notes += "广告过滤已放行该域名，继续后续规则"
                } else if (!ad.customBlock.isEmpty && ad.customBlock.matches(domain)) {
                    return finish(PolicyTarget.REJECT, "广告过滤 · 自定义拦截", conditions)
                } else if (ad.builtinAvailable && !ad.builtin.isEmpty && ad.builtin.matches(domain)) {
                    return finish(PolicyTarget.REJECT, "广告过滤 · 内置规则", conditions)
                } else if (!ad.builtinAvailable && ad.customBlock.isEmpty) {
                    conditions += "内置广告域名数据不可用，广告拦截未生效"
                }
            }
        }

        // 2. Ordered entries: personal -> app -> scheme/original.
        var appNoteAdded = false
        var resolved = false
        for (entry in effective.entries) {
            val cond = entry.condition
            var matched = false
            when (cond) {
                is PolicyCondition.AppPackage -> {
                    if (app == null) {
                        // With no app selected, show the ordinary destination route. A bundled
                        // app exception should not turn every unrelated lookup into a warning.
                        if (entry.layer == PolicyLayer.SCHEME) {
                            notes += "未指定应用：不含智能分流内置的应用例外"
                        } else if (!appNoteAdded) {
                            conditions += "未指定应用：应用策略未参与判断"
                            appNoteAdded = true
                        }
                        continue
                    }
                    matched = cond.packageName == app
                }
                is PolicyCondition.DomainExact -> matched = !isIp && domain == cond.value
                is PolicyCondition.DomainSuffix -> matched = !isIp && (domain == cond.value || domain.endsWith(".${cond.value}"))
                is PolicyCondition.DomainKeyword -> matched = !isIp && domain.contains(cond.value)
                is PolicyCondition.IpCidr -> {
                    if (!isIp) {
                        if (entry.noResolve == true && !resolved) continue
                        resolved = true
                        conditions += "按域名查询：实际解析若命中「${entry.source}」将得到该规则去向"
                        continue
                    }
                    if (entry.layer == PolicyLayer.ORIGINAL || entry.layer == PolicyLayer.PERSONAL || entry.layer == PolicyLayer.TEMPORARY) {
                        matched = IpPrefix.parse(cond.value)?.contains(ip!!) == true
                    }
                }
                is PolicyCondition.GeoIp -> {
                    if (!isIp && entry.noResolve == true && !resolved) continue
                    resolved = true
                    conditions += if (isIp) "GEOIP 规则「${cond.code}」依赖已生效资源，无法离线判定"
                    else "按域名查询：GEOIP 规则「${cond.code}」依赖实际解析与已生效资源"
                    continue
                }
                is PolicyCondition.GeoSite -> {
                    if (isIp) continue
                    conditions += "GEOSITE 规则「${cond.code}」依赖已生效资源，无法离线判定"
                    continue
                }
                is PolicyCondition.RuleSet -> {
                    conditions += "规则集「${cond.id}」依赖已生效资源，无法离线判定"
                    continue
                }
                is PolicyCondition.CustomRuleSetRef -> {
                    conditions += "外部规则集「${cond.name}」依赖已缓存内容，无法离线判定"
                    continue
                }
                is PolicyCondition.ServiceRuleRef -> {
                    matched = if (isIp) {
                        cond.rules.matchesIp(ip!!)
                    } else {
                        cond.rules.matchesDomain(domain)
                    }
                    if (!matched && !isIp && cond.rules.ipCidrs.isNotEmpty() && resolved) {
                        conditions += "实际解析若命中「${entry.source}」的 IP 段将按该服务分流"
                    }
                }
                is PolicyCondition.Composite -> {
                    val evalCtx = CompositeEvalContext(
                        isIp = isIp,
                        domain = domain,
                        ip = ip,
                        appPackage = app,
                        port = input.port,
                        network = input.network,
                        protocol = input.protocol,
                        appRoutingSupported = settings.appRoutingSupported,
                        ruleSetNames = ruleSetNames,
                    )
                    val (state, unkNotes) = CompositeRuleHelper.evaluate(cond.group, evalCtx)
                    when (state) {
                        TriState.TRUE -> matched = true
                        TriState.FALSE -> matched = false
                        TriState.UNKNOWN -> {
                            if (CompositeRuleHelper.containsIpPredicate(cond.group) && !isIp) resolved = true
                            conditions += unkNotes.map { "「${entry.source}」$it" }
                            continue
                        }
                    }
                }
                PolicyCondition.LocalNetwork -> {
                    if (!isIp) {
                        if (resolved) conditions += "实际解析若命中本地网络则直连"
                        continue
                    }
                    matched = PolicyCondition.LocalNetwork.prefixes.any { it.contains(ip!!) }
                }
                PolicyCondition.BundledDomesticDomains -> {
                    if (isIp) continue
                    if (!effective.domesticDomainsAvailable) continue
                    matched = effective.domesticDomainsAvailable && data.domesticDomains.matches(domain)
                }
                PolicyCondition.BundledDomesticIps -> {
                    if (!effective.domesticIpsAvailable) continue
                    if (!isIp) {
                        if (resolved || !settings.fakeIp) conditions += "实际连接若使用国内 IP 则直连"
                        continue
                    }
                    matched = data.domesticIps.any { it.contains(ip!!) }
                }
            }
            if (matched && entry.port != null) {
                if (input.port != null && input.port != entry.port) {
                    matched = false
                } else if (input.port == null) {
                    conditions += "临时例外限端口 ${entry.port}（查询未指定端口）"
                }
            }
            if (matched) {
                if (entry.fallback) {
                    conditions += if (entry.target == PolicyTarget.REJECT) {
                        "「${entry.source}」指向的附加节点已失效，已按防泄漏策略拒绝连接"
                    } else {
                        "「${entry.source}」的目标已不存在，已回退到默认代理"
                    }
                }
                return finish(entry.target, entry.source, conditions, evalConfig)
            }
        }

        // 3. Scheme fallback.
        val source = when (effective.scheme) {
            Scheme.SMART -> "智能分流 · 其余流量"
            Scheme.PROXY_ONLY -> "仅指定代理 · 其余直连"
            else -> "原配置 · 其他流量"
        }
        if (effective.scheme == Scheme.SMART && !effective.domesticDomainsAvailable && !effective.domesticIpsAvailable && !isIp) {
            conditions += "国内分流数据不可用，无法判定的流量按默认代理处理"
        }
        return finish(effective.finalTarget, source, conditions, evalConfig)
    }

    /**
     * Accepts a hostname, IP literal, host:port or full URL and returns a bare host or IPv6 literal.
     * Returns null when the value is empty or obviously invalid.
     */
    fun normalizeQueryHost(raw: String): String? {
        var s = raw.trim()
        if (s.isEmpty()) return null
        if (s.contains("://")) {
            s = runCatching { URI(s).host }.getOrNull()?.trim().orEmpty()
            if (s.isEmpty()) return null
        }
        if (s.startsWith("[")) {
            val end = s.indexOf(']')
            if (end <= 1) return null
            val inside = s.substring(1, end)
            rip(inside)?.let { return it }
            return null
        }
        val colonCount = s.count { it == ':' }
        if (colonCount == 1) {
            val host = s.substringBefore(':')
            val port = s.substringAfter(':')
            if (port.isNotEmpty() && port.all { it.isDigit() } && host.isNotEmpty()) s = host
        }
        s = s.trimEnd('.')
        if (s.isEmpty()) return null
        if (parseIpAddress(s) != null) return s
        val lower = s.lowercase()
        if (lower.length > 253) return null
        if (!lower.matches(Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*$"))) return null
        if (!lower.contains('.')) return null
        return lower
    }

    private fun rip(value: String): String? = if (parseIpAddress(value) != null) value else null
}
