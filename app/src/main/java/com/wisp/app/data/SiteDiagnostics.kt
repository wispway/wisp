package com.wisp.app.data

import com.wisp.app.corebridge.CoreGroup
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.LocalNetworkOptions
import com.wisp.core.compile.PerAppMode
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.GroupType
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.CustomRuleSet
import com.wisp.core.policy.EffectivePolicy
import com.wisp.core.policy.PolicyQuery
import com.wisp.core.policy.PolicyQueryInput
import com.wisp.core.policy.PolicyTarget
import com.wisp.core.policy.PolicyTargetKind
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.TemporaryException
import com.wisp.core.policy.parseIpAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress

enum class SiteStepStatus { OK, WARN, FAIL, INFO }

data class SiteDiagnosisStep(
    val title: String,
    val summary: String,
    val detail: String? = null,
    val status: SiteStepStatus,
)

data class ResolvedTargetChain(
    val path: List<String>,
    val leafNodeId: String?,
    val leafNodeName: String?,
    val isDirect: Boolean = false,
)

data class SiteDnsResult(
    val addresses: List<String>,
    val elapsedMs: Int,
    val error: String? = null,
)

data class SiteDiagnosisContext(
    val profileId: String,
    val config: WispConfig,
    val liveSession: Boolean,
    val contextLabel: String,
    val mode: ProxyMode,
    val scheme: String,
    val policy: ProfilePolicy,
    val globalPolicy: ProfilePolicy,
    val adSettings: AdSettings,
    val customRuleSets: List<CustomRuleSet>,
    val temporaryRules: List<TemporaryException>,
    val sceneAppOverrides: Map<String, String>,
    val sceneName: String?,
    val effectiveSettings: EffectiveSettings,
    val appliedPolicy: EffectivePolicy?,
    val selections: Map<String, String>,
    val kernelGroups: List<CoreGroup>,
    val appPackage: String? = null,
    val attachedNodes: com.wisp.core.policy.AttachedNodeResolution = com.wisp.core.policy.AttachedNodeResolution(),
    val customGroups: com.wisp.core.policy.CustomGroupResolution = com.wisp.core.policy.CustomGroupResolution(),
    val servicePolicies: List<com.wisp.core.policy.ServicePolicy> = emptyList(),
    val proxyChains: com.wisp.core.policy.ProxyChainResolution = com.wisp.core.policy.ProxyChainResolution(),
) {
    internal fun resolvedRoute(target: PolicyTarget?, groups: List<CoreGroup> = kernelGroups): ResolvedTargetChain {
        val full = com.wisp.core.policy.ProxyChainResolver.injectOutbounds(
            com.wisp.core.policy.CustomGroupResolver.injectOutbounds(
                com.wisp.core.policy.AttachedNodeResolver.injectOutbounds(config, attachedNodes), customGroups,
            ), proxyChains,
        )
        val defaults = com.wisp.core.policy.CustomGroupResolver.defaultSelections(customGroups)
        return SiteDiagnostics.resolveTargetChain(full, target, groups, defaults + selections)
    }

    internal fun topology(target: PolicyTarget, groups: List<CoreGroup> = kernelGroups) =
        com.wisp.core.policy.RouteTopologyResolver.resolve(
            config = com.wisp.core.policy.AttachedNodeResolver.injectOutbounds(config, attachedNodes),
            target = target, customGroups = customGroups, proxyChains = proxyChains,
            kernelSelected = groups.associate { it.tag to it.selected },
            savedSelections = selections, requireLive = liveSession,
        )

    internal fun matchesRoute(report: SiteDiagnosisReport, groups: List<CoreGroup>): Boolean {
        val target = report.target ?: return true
        val chain = resolvedRoute(target, groups)
        return chain.leafNodeId == report.resolvedNodeId && chain.isDirect == report.isDirect &&
            topology(target, groups) == report.topology
    }
}

data class SiteDiagnosisReport(
    val profileId: String,
    val isDirect: Boolean,
    val usesDefaultProxy: Boolean,
    val host: String,
    val isIp: Boolean,
    val liveSession: Boolean,
    val contextLabel: String,
    val target: PolicyTarget?,
    val targetLabel: String,
    val ruleSource: String,
    val resolvedPath: List<String>,
    val resolvedNodeId: String?,
    val resolvedNodeName: String?,
    val routeStep: SiteDiagnosisStep,
    val dnsStep: SiteDiagnosisStep,
    val probeStep: SiteDiagnosisStep,
    val headline: String,
    val failureReason: String?,
    val overallStatus: SiteStepStatus,
    val conditions: List<String> = emptyList(),
    val canEditRule: Boolean = false,
    val proxyLatencyMs: Int? = null,
    val measuredAtMs: Long = System.currentTimeMillis(),
    val topology: com.wisp.core.policy.RouteTopology? = null,
)

/**
 * Pure, testable end-to-end site diagnosis engine (v1.5.0):
 * Evaluates exact route match (live or next-launch), resolves group chain to leaf node,
 * checks local hosts / DNS, and runs a real probe along the exact matching path without
 * ever leaking proxy tests onto the direct host network.
 */
object SiteDiagnostics {
    fun normalizeHost(raw: String): String? {
        var s = raw.trim()
        if (s.isEmpty()) return null
        val schemeIdx = s.indexOf("://")
        if (schemeIdx >= 0) {
            if (s.substring(0, schemeIdx).lowercase() !in setOf("http", "https")) return null
            s = s.substring(schemeIdx + 3)
        }
        // Strip path, query, fragment
        val cutIdx = s.indexOfAny(charArrayOf('/', '?', '#'))
        if (cutIdx >= 0) s = s.substring(0, cutIdx)
        // Strip optional userinfo@
        val atIdx = s.lastIndexOf('@')
        if (atIdx >= 0) s = s.substring(atIdx + 1)
        fun validPort(value: String) = value.all { it.isDigit() } && (value.toIntOrNull() ?: 0) in 1..65535
        // The diagnostic tests HTTPS on 443, but malformed pasted authorities are not valid hosts.
        s = when {
            s.startsWith("[") -> {
                val close = s.indexOf(']')
                if (close <= 1) return null
                val tail = s.substring(close + 1)
                if (tail.isNotEmpty() && (!tail.startsWith(':') || !validPort(tail.drop(1)))) return null
                val literal = s.substring(1, close)
                if (':' !in literal || LocalNetworkOptions.address(literal) == null) return null
                literal
            }
            s.count { it == ':' } == 1 -> {
                if (!validPort(s.substringAfter(':'))) return null
                s.substringBefore(':')
            }
            else -> s
        }
        val cleaned = s.removeSuffix(".").lowercase()
        if (cleaned.isEmpty() || cleaned.length > 253) return null
        if (LocalNetworkOptions.address(cleaned) != null) return cleaned
        if (!cleaned.matches(Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)*$"))) {
            return null
        }
        return cleaned
    }

    /** Expands a PolicyTarget (DEFAULT_PROXY / GROUP / NODE) down to the concrete leaf node & display chain. */
    fun resolveTargetChain(
        config: WispConfig,
        target: PolicyTarget?,
        kernelGroups: List<CoreGroup>,
        selections: Map<String, String>,
        requireLive: Boolean = false,
    ): ResolvedTargetChain {
        if (target == null) return ResolvedTargetChain(emptyList(), null, null)
        when (target.kind) {
            PolicyTargetKind.DIRECT -> return ResolvedTargetChain(listOf("直连"), null, null, isDirect = true)
            PolicyTargetKind.REJECT -> return ResolvedTargetChain(listOf("拒绝"), null, null)
            else -> Unit
        }
        val nodesById = config.nodes.associateBy { it.id }
        val groupsById = config.groups.associateBy { it.id }
        val startId = when (target.kind) {
            PolicyTargetKind.DEFAULT_PROXY -> config.defaultProxy
            PolicyTargetKind.GROUP, PolicyTargetKind.NODE, PolicyTargetKind.CHAIN -> target.tag
            else -> null
        } ?: return ResolvedTargetChain(emptyList(), null, null)

        val path = mutableListOf<String>()
        val seen = HashSet<String>()
        var current: String? = startId
        var depth = 0
        while (current != null && depth < 16 && seen.add(current)) {
            val node = nodesById[current]
            if (node != null) {
                path += node.name
                return ResolvedTargetChain(path, node.id, node.name)
            }
            val group = groupsById[current] ?: break
            path += group.name
            val kg = kernelGroups.firstOrNull { it.tag == group.id }
            val kernelPick = kg?.selected?.let {
                if (it == com.wisp.core.model.Reserved.DIRECT_OUTBOUND) com.wisp.core.model.Targets.DIRECT else it
            }?.takeIf { it in group.members }
            val next = if (requireLive || group.type == GroupType.URL_TEST) {
                kernelPick
            } else {
                kernelPick ?: selections[group.id]?.takeIf { it in group.members } ?: group.members.firstOrNull()
            }
            if (next == com.wisp.core.model.Targets.DIRECT) {
                path += "直连"
                return ResolvedTargetChain(path, null, null, isDirect = true)
            }
            current = next
            depth++
        }
        return ResolvedTargetChain(path, null, null)
    }

    suspend fun systemDnsResolve(host: String, timeoutMs: Long = 4_000L): SiteDnsResult = withContext(Dispatchers.IO) {
        val started = System.nanoTime()
        try {
            val addrs = withTimeoutOrNull(timeoutMs) {
                InetAddress.getAllByName(host).mapNotNull { it.hostAddress }.distinct()
            }
            val elapsed = ((System.nanoTime() - started) / 1_000_000L).toInt().coerceAtLeast(1)
            when {
                addrs == null -> SiteDnsResult(emptyList(), elapsed, "DNS 解析超时")
                addrs.isEmpty() -> SiteDnsResult(emptyList(), elapsed, "未返回可用 IP 地址")
                else -> SiteDnsResult(addrs, elapsed, null)
            }
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            val elapsed = ((System.nanoTime() - started) / 1_000_000L).toInt().coerceAtLeast(1)
            SiteDnsResult(emptyList(), elapsed, classifyError(t.message ?: t.javaClass.simpleName))
        }
    }

    suspend fun diagnose(
        rawHost: String,
        ctx: SiteDiagnosisContext,
        dnsResolver: suspend (String) -> SiteDnsResult = ::systemDnsResolve,
        directProbe: suspend (url: String, connectIp: String?) -> ProbeOutcome,
        proxyProbe: suspend (nodeId: String, url: String, connectIp: String?) -> ProbeOutcome,
    ): SiteDiagnosisReport? {
        val host = normalizeHost(rawHost) ?: return null
        val address = parseIpAddress(host)
        val isIp = address != null

        // 1. Exact route evaluation (live applied policy or next-launch policy)
        val queryResult = PolicyQuery.evaluate(
            config = ctx.config,
            mode = ctx.mode,
            scheme = ctx.scheme,
            policy = ctx.policy,
            adSettings = ctx.adSettings,
            settings = ctx.effectiveSettings,
            input = PolicyQueryInput(host = host, appPackage = ctx.appPackage, port = 443, network = "tcp", protocol = "tls"),
            appliedPolicy = if (ctx.liveSession) ctx.appliedPolicy else null,
            temporaryRules = ctx.temporaryRules,
            globalPolicy = ctx.globalPolicy,
            customRuleSets = ctx.customRuleSets,
            sceneAppOverrides = ctx.sceneAppOverrides,
            sceneName = ctx.sceneName,
            attachedNodes = ctx.attachedNodes,
            customGroups = ctx.customGroups,
            servicePolicies = ctx.servicePolicies,
            proxyChains = ctx.proxyChains,
        )
        // GLOBAL and out-of-scope apps can bypass the rule engine's Fake-IP guard.
        if (!queryResult.ok || (address != null && ctx.effectiveSettings.fakeIp && PolicyQuery.isFakeIp(address))) {
            val reason = queryResult.error ?: "虚拟 IP 无法判断走向，请查询原域名"
            return SiteDiagnosisReport(
                profileId = ctx.profileId, host = host, isIp = isIp, liveSession = ctx.liveSession,
                contextLabel = ctx.contextLabel, target = null, targetLabel = "", ruleSource = "",
                isDirect = false, usesDefaultProxy = false, resolvedPath = emptyList(),
                resolvedNodeId = null, resolvedNodeName = null, headline = reason, failureReason = null,
                routeStep = SiteDiagnosisStep("分流命中", "无法判断", status = SiteStepStatus.WARN),
                dnsStep = SiteDiagnosisStep("DNS 解析", "未发起解析", status = SiteStepStatus.INFO),
                probeStep = SiteDiagnosisStep("连通测试", "未发起连接", status = SiteStepStatus.INFO),
                overallStatus = SiteStepStatus.WARN,
            )
        }
        val target = requireNotNull(queryResult.target)
        val targetLabel = queryResult.targetLabel.ifBlank { "未知" }
        val ruleSource = queryResult.source.ifBlank { "默认分流" }
        val topology = ctx.topology(target)
        val chain = ctx.resolvedRoute(target)
        val isDirect = chain.isDirect
        val isReject = target.kind == PolicyTargetKind.REJECT
        val isProxy = !isDirect && !isReject

        val routeSummary = when {
            isReject -> "拒绝访问"
            isDirect -> "直连"
            chain.leafNodeName != null -> "代理 · ${chain.leafNodeName}"
            else -> "代理 · $targetLabel"
        }
        val routeDetail = buildString {
            append(if (queryResult.conditional) "参考命中：$ruleSource" else "命中：$ruleSource")
            if (topology.hops.size > 1) {
                append("\n路径：${topology.compactSummary()}")
            } else if (chain.path.size > 1) {
                append("\n链路：${chain.path.joinToString(" → ")}")
            }
        }
        val routeStep = SiteDiagnosisStep(
            title = "分流命中",
            summary = routeSummary,
            detail = routeDetail,
            status = if (isReject) SiteStepStatus.WARN else SiteStepStatus.OK,
        )

        // 2. DNS step
        val customHostIp = if (!isIp) {
            ctx.effectiveSettings.customHosts.entries
                .firstOrNull { LocalNetworkOptions.host(it.key) == host }?.value?.let(LocalNetworkOptions::address)
        } else null

        val dnsStep: SiteDiagnosisStep
        var localDnsFailed = false
        var connectIp = customHostIp
        var proxyLatencyMs: Int? = null
        when {
            isIp -> {
                dnsStep = SiteDiagnosisStep(
                    title = "DNS 解析",
                    summary = "目标为 IP 地址，无需解析",
                    detail = host,
                    status = SiteStepStatus.INFO,
                )
            }
            isReject -> {
                dnsStep = SiteDiagnosisStep(
                    title = "DNS 解析",
                    summary = "命中拦截规则，未发起解析",
                    detail = null,
                    status = SiteStepStatus.INFO,
                )
            }
            customHostIp != null -> {
                dnsStep = SiteDiagnosisStep(
                    title = "DNS 解析",
                    summary = "命中本地 Host 映射 · 0 ms",
                    detail = "$host → $customHostIp",
                    status = SiteStepStatus.OK,
                )
            }
            isProxy -> {
                val dnsHint = buildString {
                    if (ctx.effectiveSettings.fakeIp) append("Fake-IP 已启用 · ")
                    append("远程 DNS：${ctx.effectiveSettings.remoteDoh}")
                }
                dnsStep = SiteDiagnosisStep(
                    title = "DNS 解析",
                    summary = if (ctx.liveSession) "代理解析 · 未单独观测" else "预计由代理解析 · 未发起查询",
                    detail = dnsHint,
                    status = SiteStepStatus.INFO,
                )
            }
            else -> {
                val dns = dnsResolver(host)
                if (dns.error == null && dns.addresses.isNotEmpty()) {
                    connectIp = dns.addresses.first()
                    val previewIps = dns.addresses.take(3).joinToString("、") +
                        if (dns.addresses.size > 3) " 等 ${dns.addresses.size} 个" else ""
                    dnsStep = SiteDiagnosisStep(
                        title = "DNS 解析",
                        summary = "解析正常 · ${dns.elapsedMs} ms",
                        detail = previewIps,
                        status = SiteStepStatus.OK,
                    )
                } else {
                    localDnsFailed = true
                    dnsStep = SiteDiagnosisStep(
                        title = "DNS 解析",
                        summary = "域名解析失败",
                        detail = dns.error ?: "未能解析该域名",
                        status = SiteStepStatus.FAIL,
                    )
                }
            }
        }

        // 3. Real reachability probe strictly along the matched path
        val probeUrl = "https://${if (isIp && host.contains(':')) "[$host]" else host}/"
        val probeStep: SiteDiagnosisStep
        val headline: String
        val failureReason: String?
        val overall: SiteStepStatus

        when {
            isReject -> {
                probeStep = SiteDiagnosisStep(
                    title = "连通测试",
                    summary = "连接已按拦截规则拒绝",
                    detail = "如需放行，可直接改为直连或代理后复测",
                    status = SiteStepStatus.INFO,
                )
                headline = "该网站已被规则拦截"
                failureReason = "命中「$ruleSource」，连接会被直接阻断"
                overall = SiteStepStatus.WARN
            }
            isDirect -> {
                if (localDnsFailed) {
                    probeStep = SiteDiagnosisStep(
                        title = "连通测试",
                        summary = "因域名解析失败未发起连接",
                        detail = "可尝试改走代理，或检查本地 DNS 设置",
                        status = SiteStepStatus.FAIL,
                    )
                    headline = "直连域名解析失败"
                    failureReason = dnsStep.detail ?: "本机 DNS 无法解析该域名"
                    overall = SiteStepStatus.FAIL
                } else {
                    when (val res = directProbe(probeUrl, connectIp)) {
                        is ProbeOutcome.Ok -> {
                            val ms = res.response.elapsedMs.toInt().coerceAtLeast(1)
                            val code = res.response.status
                            when {
                                code in 200..399 -> {
                                    probeStep = SiteDiagnosisStep(
                                        title = "连通测试",
                                        summary = "直连可达 · $ms ms",
                                        detail = "HTTPS 响应 $code",
                                        status = SiteStepStatus.OK,
                                    )
                                    headline = "直连访问正常（$ms ms）"
                                    failureReason = null
                                    overall = SiteStepStatus.OK
                                }
                                code == 401 || code == 403 || code == 451 -> {
                                    probeStep = SiteDiagnosisStep(
                                        title = "连通测试",
                                        summary = "直连已连通，但站点限制访问 · $ms ms",
                                        detail = "HTTPS 响应 $code（可能是地区或权限限制）",
                                        status = SiteStepStatus.WARN,
                                    )
                                    headline = "直连可达，但目标站点限制访问"
                                    failureReason = "服务器返回 HTTP $code，可尝试改走代理验证"
                                    overall = SiteStepStatus.WARN
                                }
                                else -> {
                                    probeStep = SiteDiagnosisStep(
                                        title = "连通测试",
                                        summary = "直连已连通 · HTTP $code · $ms ms",
                                        detail = if (code >= 500) "目标站点服务端异常" else "站点返回状态码 $code",
                                        status = if (code >= 500) SiteStepStatus.WARN else SiteStepStatus.OK,
                                    )
                                    headline = if (code >= 500) "直连可达，目标服务异常（$code）" else "直连访问正常（$ms ms）"
                                    failureReason = if (code >= 500) "目标服务器返回 HTTP $code" else null
                                    overall = if (code >= 500) SiteStepStatus.WARN else SiteStepStatus.OK
                                }
                            }
                        }
                        is ProbeOutcome.Failed -> {
                            val why = classifyError(res.reason)
                            probeStep = SiteDiagnosisStep(
                                title = "连通测试",
                                summary = "直连失败",
                                detail = why,
                                status = SiteStepStatus.FAIL,
                            )
                            headline = "直连访问失败"
                            failureReason = "$why，可尝试改走代理后重新验证"
                            overall = SiteStepStatus.FAIL
                        }
                    }
                }
            }
            !ctx.liveSession -> {
                val expectedNode = chain.leafNodeName ?: targetLabel
                probeStep = SiteDiagnosisStep(
                    title = "连通测试",
                    summary = "当前未连接，跳过代理实测",
                    detail = "连接后将经由「$expectedNode」访问；连上后点「重新验证」即可实测真实链路",
                    status = SiteStepStatus.INFO,
                )
                headline = "下次连接将走「$expectedNode」"
                failureReason = null
                overall = SiteStepStatus.INFO
            }
            chain.leafNodeId == null -> {
                probeStep = SiteDiagnosisStep(
                    title = "连通测试",
                    summary = "未解析出具体落地节点",
                    detail = "请先在代理页确认该策略组已选定可用节点",
                    status = SiteStepStatus.WARN,
                )
                headline = "策略组尚未确定落地节点"
                failureReason = "无法确认「$targetLabel」的实际出口节点"
                overall = SiteStepStatus.WARN
            }
            else -> {
                val nodeId = chain.leafNodeId
                val nodeName = chain.leafNodeName ?: nodeId
                when (val res = proxyProbe(nodeId, probeUrl, connectIp)) {
                    is ProbeOutcome.Ok -> {
                        val ms = res.response.elapsedMs.toInt().coerceAtLeast(1)
                        val code = res.response.status
                        proxyLatencyMs = ms
                        when {
                            code in 200..399 -> {
                                probeStep = SiteDiagnosisStep(
                                    title = "连通测试",
                                    summary = "通过「$nodeName」可达 · $ms ms",
                                    detail = "HTTPS 响应 $code",
                                    status = SiteStepStatus.OK,
                                )
                                headline = "通过「$nodeName」访问正常（$ms ms）"
                                failureReason = null
                                overall = SiteStepStatus.OK
                            }
                            code == 401 || code == 403 || code == 451 -> {
                                probeStep = SiteDiagnosisStep(
                                    title = "连通测试",
                                    summary = "节点可达，但目标站点限制访问 · $ms ms",
                                    detail = "HTTPS 响应 $code（当前节点地区或 IP 可能受限）",
                                    status = SiteStepStatus.WARN,
                                )
                                headline = "节点可达，但目标站点限制访问"
                                failureReason = "「$nodeName」已连通目标站，但返回 HTTP $code，可尝试切换其他地区节点"
                                overall = SiteStepStatus.WARN
                            }
                            else -> {
                                probeStep = SiteDiagnosisStep(
                                    title = "连通测试",
                                    summary = "通过「$nodeName」已连通 · HTTP $code · $ms ms",
                                    detail = if (code >= 500) "目标站点服务端异常" else "站点返回状态码 $code",
                                    status = if (code >= 500) SiteStepStatus.WARN else SiteStepStatus.OK,
                                )
                                headline = if (code >= 500) "节点可达，目标服务异常（$code）" else "通过「$nodeName」访问正常（$ms ms）"
                                failureReason = if (code >= 500) "目标服务器返回 HTTP $code" else null
                                overall = if (code >= 500) SiteStepStatus.WARN else SiteStepStatus.OK
                            }
                        }
                    }
                    is ProbeOutcome.Failed -> {
                        // A failed site, certificate or DNS lookup alone does not prove a bad node.
                        val why = classifyError(res.reason)
                        probeStep = SiteDiagnosisStep(
                            title = "连通测试",
                            summary = "经由「$nodeName」连接失败",
                            detail = why,
                            status = SiteStepStatus.FAIL,
                        )
                        headline = "通过「$nodeName」访问失败"
                        failureReason = "$why，可切换节点或改为直连后重新验证"
                        overall = SiteStepStatus.FAIL
                    }
                }
            }
        }

        return SiteDiagnosisReport(
            profileId = ctx.profileId,
            isDirect = isDirect,
            usesDefaultProxy = target.kind == PolicyTargetKind.DEFAULT_PROXY ||
                (target.kind == PolicyTargetKind.GROUP && target.tag == ctx.config.defaultProxy),
            canEditRule = ctx.mode == ProxyMode.RULE && (ctx.appPackage.isNullOrBlank() || when (ctx.effectiveSettings.perAppMode) {
                PerAppMode.ALL -> true
                PerAppMode.ALLOW -> ctx.appPackage in ctx.effectiveSettings.allowPackages
                PerAppMode.DISALLOW -> ctx.appPackage !in ctx.effectiveSettings.disallowPackages
            }),
            proxyLatencyMs = proxyLatencyMs,
            host = host,
            isIp = isIp,
            liveSession = ctx.liveSession,
            contextLabel = ctx.contextLabel,
            target = target,
            targetLabel = targetLabel,
            ruleSource = ruleSource,
            resolvedPath = chain.path,
            resolvedNodeId = chain.leafNodeId,
            resolvedNodeName = chain.leafNodeName,
            routeStep = routeStep,
            dnsStep = dnsStep,
            probeStep = probeStep,
            headline = headline,
            failureReason = failureReason,
            overallStatus = overall,
            conditions = queryResult.conditions,
            topology = topology,
        )
    }

    internal fun classifyError(raw: String): String {
        val s = Redactor.sanitize(raw).lowercase()
        return when {
            "超时" in s || "timeout" in s || "timed out" in s -> "连接超时，目标或代理节点无响应"
            "ssl" in s || "tls" in s || "handshake" in s || "certificate" in s -> "TLS 握手或证书校验失败"
            "unknownhost" in s || "nodename" in s || "resolve" in s || "dns" in s -> "目标域名无法解析"
            "socks 状态 4" in s || "host unreachable" in s -> "代理节点无法解析或到达目标主机"
            "socks 状态 5" in s || "refused" in s -> "目标拒绝连接"
            "socks 状态 3" in s || "network is unreachable" in s -> "网络不可达"
            "reset" in s || "eof" in s || "closed" in s -> "连接被对端中断或重置"
            else -> Redactor.sanitize(raw).ifBlank { "连接失败" }.take(64)
        }
    }
}
