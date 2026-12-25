package com.wisp.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.wisp.core.policy.isIpAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress

enum class CheckStatus { OK, WARN, FAIL, SKIPPED }

enum class DiagnosisKind {
    HEALTHY,
    NO_NETWORK,
    CAPTIVE_PORTAL,
    DNS_ERROR,
    SUBSCRIPTION_ISSUE,
    UNKNOWN_NODE,
    NODE_UNREACHABLE,
    SITE_RESTRICTED,
    DISCONNECTED,
}

enum class DiagnosisActionKind {
    NONE,
    RETRY_CONNECT,
    SWITCH_NODE,
    REFRESH_SUBSCRIPTION,
    OPEN_NETWORK_SETTINGS,
    OPEN_PROFILES,
}

data class DiagnosisContext(
    val isSubscription: Boolean = false,
    val subscriptionExpired: Boolean = false,
    val subscriptionExhausted: Boolean = false,
    val canSwitchNode: Boolean = false,
)

data class DiagnosticCheck(
    val id: String,
    val group: String,
    val label: String,
    val status: CheckStatus,
    val detail: String,
    val elapsedMs: Long? = null,
)

/** Which path the proxy checks should use; decided by the caller from the live session. */
sealed interface DiagnosticsProxy {
    data object Disconnected : DiagnosticsProxy
    data object Direct : DiagnosticsProxy
    data object Unknown : DiagnosticsProxy
    data class Node(val nodeId: String, val name: String) : DiagnosticsProxy
}

data class DiagnosisReport(
    val conclusion: String,
    val actions: List<String>,
    val checks: List<DiagnosticCheck>,
    val exitIp: String? = null,
    val exitRegion: String? = null,
    val proxyTested: Boolean = false,
    val proxyReachable: Boolean = false,
    val kind: DiagnosisKind = DiagnosisKind.HEALTHY,
    val headline: String = conclusion,
    val detailLine: String? = null,
    val actionKind: DiagnosisActionKind = DiagnosisActionKind.NONE,
    val actionLabel: String? = null,
)

data class LocalNetworkState(
    val connected: Boolean,
    val transport: String,
    val captivePortal: Boolean = false,
    val validated: Boolean = true,
)
data class DnsResult(val ok: Boolean, val address: String? = null, val elapsedMs: Long = 0, val error: String? = null)

/** Side-effecting surface used by diagnostics; injectable for tests. */
interface DiagnosticsIo {
    suspend fun localNetwork(): LocalNetworkState
    suspend fun resolve(host: String, timeoutMs: Long): DnsResult
    suspend fun direct(url: String, timeoutMs: Long, maxBodyBytes: Int = 4096): ProbeOutcome
    suspend fun viaProxy(nodeId: String, url: String, timeoutMs: Long, maxBodyBytes: Int = 4096): ProbeOutcome
}

/**
 * Android implementation: local checks go out directly (Wisp is excluded from its own VPN),
 * proxy checks reuse the kernel's proven loopback probe slot for one specific node (CONTRACT §10 A),
 * so they never disturb the running session or the user's selection.
 */
class AndroidDiagnosticsIo(
    context: Context,
    private val probe: NodeProbe,
) : DiagnosticsIo {
    private val appContext = context.applicationContext
    private val connect = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    override suspend fun localNetwork(): LocalNetworkState = withContext(Dispatchers.IO) {
        val cm = connect ?: return@withContext LocalNetworkState(false, "未知", validated = false)
        val active = cm.activeNetwork
        val activeCaps = active?.let { cm.getNetworkCapabilities(it) }
        // When VPN is active, prefer inspecting the underlying physical link so Wi-Fi/cellular & portal state stay visible.
        val physicalCaps = if (activeCaps != null && !activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
            activeCaps
        } else {
            @Suppress("DEPRECATION")
            cm.allNetworks
                .mapNotNull { cm.getNetworkCapabilities(it) }
                .filter { !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) }
                .maxByOrNull { caps ->
                    (if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) 8 else 0) +
                        (if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) 4 else 0) +
                        (if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) 3 else 0) +
                        (if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) 2 else 0)
                }
        }
        val caps = physicalCaps ?: return@withContext LocalNetworkState(false, "无网络", validated = false)
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            return@withContext LocalNetworkState(false, "无网络", validated = false)
        }
        val transport = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi‑Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "移动网络"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "以太网"
            else -> "其他网络"
        }
        val captivePortal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        LocalNetworkState(true, transport, captivePortal = captivePortal, validated = validated)
    }

    override suspend fun resolve(host: String, timeoutMs: Long): DnsResult = withContext(Dispatchers.IO) {
        val started = System.nanoTime()
        try {
            val result = withTimeoutOrNull(timeoutMs) {
                val all = InetAddress.getAllByName(host)
                val chosen = all.firstOrNull { it.address.size == 4 } ?: all.firstOrNull()
                chosen?.hostAddress
            }
            val elapsed = (System.nanoTime() - started) / 1_000_000L
            if (result.isNullOrBlank()) DnsResult(false, elapsedMs = elapsed, error = "无响应")
            else DnsResult(true, result, elapsed)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            val elapsed = (System.nanoTime() - started) / 1_000_000L
            DnsResult(false, elapsedMs = elapsed, error = t.message ?: "解析失败")
        }
    }

    override suspend fun direct(url: String, timeoutMs: Long, maxBodyBytes: Int): ProbeOutcome =
        probe.fetchDirect(url, timeoutMs = timeoutMs, maxBodyBytes = maxBodyBytes)

    override suspend fun viaProxy(nodeId: String, url: String, timeoutMs: Long, maxBodyBytes: Int): ProbeOutcome =
        probe.fetch(nodeId, url, timeoutMs = timeoutMs, maxBodyBytes = maxBodyBytes)
}

/**
 * User-initiated network diagnosis (PRD §3.5 D / CONTRACT §10 D):
 * local network, local DNS, proxy reachability through the active node, exit IP/region of that
 * proxy request and a few fixed public sites. Conclusion and actionable failures come first.
 * No configuration, subscription, app list or browsing data is sent, and the exit IP is only
 * returned in memory (never logged or notified).
 */
class DiagnosticsRunner(
    private val io: DiagnosticsIo,
    private val localTimeoutMs: Long = 5_000L,
    private val proxyTimeoutMs: Long = 5_000L,
) {
    fun probe(): DiagnosticsIo = io

    suspend fun run(
        proxy: DiagnosticsProxy,
        contextHint: DiagnosisContext = DiagnosisContext(),
        onProgress: (String) -> Unit = {},
    ): DiagnosisReport {
        val checks = mutableListOf<DiagnosticCheck>()

        onProgress("检查本机网络")
        val net = io.localNetwork()
        if (!net.connected || net.captivePortal) return blockedLink(net)
        val primary = safeDirect(LOCAL_TARGET.url, localTimeoutMs)
        // A single blocked overseas endpoint says nothing about local connectivity.
        val primaryOk = primary is ProbeOutcome.Ok && LOCAL_TARGET.accepts(primary.response)
        val portalHijack = primary is ProbeOutcome.Ok && (primary.response.status in 300..399 ||
            (primary.response.status == 200 && primary.response.body.isNotBlank()))
        val direct = if (!primaryOk) safeDirect(DOMESTIC_SITE.url, localTimeoutMs) else primary
        val directOk = direct is ProbeOutcome.Ok && (primaryOk || (direct.response.status == 200 &&
            direct.response.body.contains("baidu", ignoreCase = true)))
        if (!net.validated && portalHijack && !directOk) return blockedLink(net)
        val localOk = directOk
        checks += when {
            directOk -> DiagnosticCheck(
                "local", GROUP_LOCAL, "本机网络", CheckStatus.OK,
                "${net.transport} · 直连正常（${direct.response.elapsedMs} ms）", direct.response.elapsedMs,
            )
            else -> DiagnosticCheck(
                "local", GROUP_LOCAL, "本机网络", CheckStatus.FAIL,
                "${net.transport} · 直连测试未通过（${failureReason(direct)}）",
            )
        }

        onProgress("检查本机 DNS")
        val dns = try {
            io.resolve(DNS_HOST, 4_000L)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DnsResult(false, error = e.message)
        }
        checks += if (dns.ok) {
            DiagnosticCheck(
                "dns", GROUP_LOCAL, "本机 DNS", CheckStatus.OK,
                "解析 $DNS_HOST 正常（${dns.elapsedMs} ms）", dns.elapsedMs,
            )
        } else {
            DiagnosticCheck(
                "dns", GROUP_LOCAL, "本机 DNS", CheckStatus.FAIL,
                "解析 $DNS_HOST 失败（${dns.error ?: "无响应"}）",
            )
        }

        var proxyTested = false
        var proxyReachable = false
        var exitIp: String? = null
        var exitRegion: String? = null
        val siteFails: Int
        val sitesTested: Int

        when (proxy) {
            DiagnosticsProxy.Disconnected, DiagnosticsProxy.Direct, DiagnosticsProxy.Unknown -> {
                val reason = when (proxy) {
                    DiagnosticsProxy.Direct -> "当前为直连模式，未测试"
                    DiagnosticsProxy.Unknown -> "无法确认代理节点，未测试"
                    else -> "未连接代理，未测试"
                }
                checks += DiagnosticCheck("proxy", GROUP_PROXY, "代理可达性", CheckStatus.SKIPPED, reason)
                checks += DiagnosticCheck("exit", GROUP_PROXY, "出口 IP / 地区", CheckStatus.SKIPPED, "未通过代理，未测试")
                // Without a proxy the sites are checked directly so the local result still has value.
                if (localOk) {
                    onProgress("检查常用站点连通性")
                    for (site in SITES) {
                        checks += siteCheckDirect(site)
                    }
                } else {
                    for (site in SITES) {
                        checks += DiagnosticCheck(site.id, GROUP_SITES, site.label, CheckStatus.SKIPPED, "本机网络不可用，未测试")
                    }
                }
                siteFails = checks.count { it.group == GROUP_SITES && it.status == CheckStatus.FAIL }
                sitesTested = checks.count { it.group == GROUP_SITES && it.status != CheckStatus.SKIPPED }
            }
            is DiagnosticsProxy.Node -> {
                proxyTested = true
                onProgress("检查代理可达性")
                val reach = reachable(proxy.nodeId)
                // A verified exit response is independent evidence when both 204 sites fail.
                val fallbackExit = if (reach == null) checkExit(proxy.nodeId, minOf(proxyTimeoutMs, 2_000L)) else null
                if (reach != null || fallbackExit is ExitResult.Found) {
                    proxyReachable = true
                    checks += DiagnosticCheck(
                        "proxy", GROUP_PROXY, "代理可达性", CheckStatus.OK,
                        if (reach != null) "${proxy.name} · 响应正常（$reach ms）" else "${proxy.name} · 出口响应正常", reach,
                    )
                } else {
                    checks += DiagnosticCheck(
                        "proxy", GROUP_PROXY, "代理可达性", CheckStatus.FAIL,
                        "${proxy.name} · 内置测试目标均无有效响应",
                    )
                }
                if (proxyReachable) {
                    onProgress("检测出口 IP 与地区")
                    val exit = fallbackExit ?: checkExit(proxy.nodeId)
                    when (exit) {
                        is ExitResult.Found -> {
                            exitIp = exit.ip
                            exitRegion = exit.region
                            checks += DiagnosticCheck(
                                "exit", GROUP_PROXY, "出口 IP / 地区", CheckStatus.OK,
                                exit.ip + (exit.region?.let { " · ${regionLabel(it)}" } ?: ""),
                            )
                        }
                        ExitResult.Unavailable -> checks += DiagnosticCheck(
                            "exit", GROUP_PROXY, "出口 IP / 地区", CheckStatus.WARN,
                            "出口查询服务暂不可用，不影响代理连接",
                        )
                    }
                    onProgress("检查常用站点连通性")
                    for (site in SITES) {
                        checks += siteCheckViaProxy(proxy.nodeId, site)
                    }
                } else {
                    checks += DiagnosticCheck(
                        "exit", GROUP_PROXY, "出口 IP / 地区", CheckStatus.WARN, "未能确认出口",
                    )
                    for (site in SITES) {
                        checks += DiagnosticCheck(site.id, GROUP_SITES, site.label, CheckStatus.SKIPPED, "代理连接待确认，未测试")
                    }
                }
                siteFails = checks.count { it.group == GROUP_SITES && it.status == CheckStatus.FAIL }
                sitesTested = checks.count { it.group == GROUP_SITES && it.status != CheckStatus.SKIPPED }
            }
        }

        val actions = mutableListOf<String>()
        if (!dns.ok) actions += "本机 DNS 测试失败，可检查系统 DNS 设置"
        val localLabel = if (dns.ok) "本机网络正常" else "直连可用，DNS 测试失败"
        val conclusion = when {
            proxy !is DiagnosticsProxy.Node -> {
                if (!directOk) {
                    actions += "请检查 ${net.transport} 是否需要登录或认证"
                    "本机网络已连接，但直连测试未通过"
                } else {
                    if (siteFails > 0) actions += "直连测试中有 $siteFails 个站点未通过"
                    when (proxy) {
                        DiagnosticsProxy.Unknown -> "$localLabel；无法确认代理节点"
                        DiagnosticsProxy.Direct -> "$localLabel；当前为直连模式"
                        else -> "$localLabel；未连接代理，仅完成本机检查"
                    }
                }
            }
            !proxyReachable -> {
                if (localOk) {
                    actions += "可稍后重试或切换节点"
                    "$localLabel，代理连接待确认"
                } else {
                    actions += "先恢复本机网络，再重新诊断代理"
                    "本机网络异常，代理也未能通过测试"
                }
            }
            else -> {
                val exitText = exitIp?.let { ip ->
                    "，出口 $ip" + (exitRegion?.let { "（${regionName(it)}）" } ?: "")
                } ?: ""
                if (siteFails == 1) actions += "单个站点未通过不代表节点失效，可稍后重试"
                if (siteFails > 1) actions += "可稍后重试或切换节点"
                if (!localOk) actions += "本机直连异常，代理路径可用"
                when {
                    sitesTested == 0 -> "代理可用$exitText"
                    siteFails == 0 -> "代理可用$exitText；常用站点均正常"
                    siteFails < sitesTested -> "代理可用$exitText；有 $siteFails 个站点未通过"
                    else -> "代理可用$exitText；但常用站点均未通过"
                }
            }
        }

        val subIssue = contextHint.isSubscription && (contextHint.subscriptionExpired || contextHint.subscriptionExhausted)
        val (kind, headline, detailLine, actionKind, actionLabel) = when {
            proxy is DiagnosticsProxy.Node && !proxyReachable && subIssue -> DiagnosisSummary(
                kind = DiagnosisKind.SUBSCRIPTION_ISSUE,
                headline = if (contextHint.subscriptionExpired) "当前订阅已到期" else "当前订阅流量已用尽",
                detailLine = "请续费后刷新订阅，或切换到其他可用配置",
                actionKind = DiagnosisActionKind.REFRESH_SUBSCRIPTION,
                actionLabel = "刷新订阅",
            )
            proxy is DiagnosticsProxy.Node && !proxyReachable && !dns.ok -> DiagnosisSummary(
                kind = DiagnosisKind.DNS_ERROR,
                headline = "域名解析异常",
                detailLine = "本机未能解析测试域名，请检查系统 DNS 设置",
                actionKind = DiagnosisActionKind.OPEN_NETWORK_SETTINGS,
                actionLabel = "打开网络设置",
            )
            proxy is DiagnosticsProxy.Node && !proxyReachable -> DiagnosisSummary(
                kind = DiagnosisKind.NODE_UNREACHABLE,
                headline = "暂未确认代理连接",
                detailLine = if (localOk) "本机直连正常，经过 ${proxy.name} 的测试未收到有效响应" else "本机网络与代理路径均未响应",
                actionKind = when {
                    !localOk -> DiagnosisActionKind.RETRY_CONNECT
                    contextHint.canSwitchNode -> DiagnosisActionKind.SWITCH_NODE
                    contextHint.isSubscription -> DiagnosisActionKind.REFRESH_SUBSCRIPTION
                    else -> DiagnosisActionKind.RETRY_CONNECT
                },
                actionLabel = when {
                    !localOk -> "重试连接"
                    contextHint.canSwitchNode -> "切换节点"
                    contextHint.isSubscription -> "刷新订阅"
                    else -> "重试连接"
                },
            )
            proxy is DiagnosticsProxy.Unknown -> DiagnosisSummary(
                kind = DiagnosisKind.UNKNOWN_NODE,
                headline = "暂未确认当前节点",
                detailLine = "可稍后重试或检查当前配置",
                actionKind = DiagnosisActionKind.OPEN_PROFILES,
                actionLabel = "查看配置",
            )
            proxy !is DiagnosticsProxy.Node && !dns.ok -> DiagnosisSummary(
                kind = DiagnosisKind.DNS_ERROR,
                headline = "域名解析异常",
                detailLine = "网络连接存在，但系统域名解析失败",
                actionKind = DiagnosisActionKind.OPEN_NETWORK_SETTINGS,
                actionLabel = "打开网络设置",
            )
            proxy !is DiagnosticsProxy.Node -> DiagnosisSummary(
                kind = DiagnosisKind.DISCONNECTED,
                headline = if (directOk) "本机网络正常" else "本机直连受限",
                detailLine = when (proxy) {
                    DiagnosticsProxy.Direct -> "当前为直连模式，未经过代理节点"
                    else -> "尚未开启代理连接"
                },
                actionKind = if (directOk) DiagnosisActionKind.NONE else DiagnosisActionKind.OPEN_NETWORK_SETTINGS,
                actionLabel = if (directOk) null else "打开网络设置",
            )
            !dns.ok -> DiagnosisSummary(
                kind = DiagnosisKind.DNS_ERROR,
                headline = "代理可用，本机域名解析异常",
                detailLine = "代理连接正常，但本机系统 DNS 未响应",
                actionKind = DiagnosisActionKind.OPEN_NETWORK_SETTINGS,
                actionLabel = "打开网络设置",
            )
            siteFails > 0 -> DiagnosisSummary(
                kind = DiagnosisKind.SITE_RESTRICTED,
                headline = "代理已连接，部分站点访问异常",
                detailLine = if (siteFails == 1) "单个目标未响应，通常属于目标网站波动" else "多个常用站点访问超时，可尝试更换节点",
                actionKind = if (siteFails > 1 && contextHint.canSwitchNode) DiagnosisActionKind.SWITCH_NODE else DiagnosisActionKind.NONE,
                actionLabel = if (siteFails > 1 && contextHint.canSwitchNode) "切换节点" else null,
            )
            else -> DiagnosisSummary(
                kind = DiagnosisKind.HEALTHY,
                headline = "代理连接正常",
                detailLine = exitIp?.let { ip ->
                    "当前出口 $ip" + (exitRegion?.let { " · ${regionName(it)}" } ?: "")
                } ?: "常用站点与代理通道均已通过检查",
                actionKind = DiagnosisActionKind.NONE,
                actionLabel = null,
            )
        }

        return DiagnosisReport(
            conclusion = conclusion,
            actions = actions.distinct(),
            checks = checks,
            exitIp = exitIp,
            exitRegion = exitRegion,
            proxyTested = proxyTested,
            proxyReachable = proxyReachable,
            kind = kind,
            headline = headline,
            detailLine = detailLine,
            actionKind = actionKind,
            actionLabel = actionLabel,
        )
    }

    private fun blockedLink(net: LocalNetworkState): DiagnosisReport {
        val title = if (net.connected) "当前网络需要登录认证" else "当前设备没有网络"
        val message = if (net.connected) "请先完成 ${net.transport} 登录" else "请检查 Wi-Fi 或移动数据开关"
        val checks = buildList {
            add(DiagnosticCheck("local", GROUP_LOCAL, "本机网络", CheckStatus.FAIL, title))
            add(DiagnosticCheck("dns", GROUP_LOCAL, "本机 DNS", CheckStatus.SKIPPED, "未测试"))
            add(DiagnosticCheck("proxy", GROUP_PROXY, "代理可达性", CheckStatus.SKIPPED, "未测试"))
            add(DiagnosticCheck("exit", GROUP_PROXY, "出口 IP / 地区", CheckStatus.SKIPPED, "未测试"))
            SITES.forEach { add(DiagnosticCheck(it.id, GROUP_SITES, it.label, CheckStatus.SKIPPED, "未测试")) }
        }
        return DiagnosisReport(
            conclusion = title, detailLine = message, actions = emptyList(), checks = checks,
            kind = if (net.connected) DiagnosisKind.CAPTIVE_PORTAL else DiagnosisKind.NO_NETWORK,
            actionKind = DiagnosisActionKind.OPEN_NETWORK_SETTINGS, actionLabel = "打开网络设置",
        )
    }

    private data class DiagnosisSummary(
        val kind: DiagnosisKind,
        val headline: String,
        val detailLine: String?,
        val actionKind: DiagnosisActionKind,
        val actionLabel: String?,
    )

    private suspend fun safeDirect(url: String, timeoutMs: Long): ProbeOutcome = try {
        io.direct(url, timeoutMs)
    } catch (t: Throwable) {
        if (t is kotlinx.coroutines.CancellationException) throw t
        ProbeOutcome.Failed(t.message ?: "连接失败")
    }

    /** Tries the built-in targets in order against one node; returns the first valid elapsed time. */
    private suspend fun reachable(nodeId: String): Long? {
        for (target in NodeProbe.SPEED_TARGETS) {
            val outcome = try {
                io.viaProxy(nodeId, target.url, proxyTimeoutMs, 1024)
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                ProbeOutcome.Failed(t.message ?: "连接失败")
            }
            if (outcome is ProbeOutcome.Ok && target.accepts(outcome.response)) return outcome.response.elapsedMs
        }
        return null
    }

    private sealed interface ExitResult {
        data class Found(val ip: String, val region: String?) : ExitResult
        data object Unavailable : ExitResult
    }

    private suspend fun checkExit(nodeId: String, timeoutMs: Long = proxyTimeoutMs): ExitResult {
        val primary = try {
            io.viaProxy(nodeId, EXIT_TRACE_URL, timeoutMs, 2048)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            ProbeOutcome.Failed(t.message ?: "连接失败")
        }
        if (primary is ProbeOutcome.Ok && primary.response.status == 200) {
            parseCloudflareTrace(primary.response.body)?.let { return ExitResult.Found(it.first, it.second) }
        }
        val fallback = try {
            io.viaProxy(nodeId, EXIT_IPINFO_URL, timeoutMs, 4096)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            ProbeOutcome.Failed(t.message ?: "连接失败")
        }
        if (fallback is ProbeOutcome.Ok && fallback.response.status == 200) {
            parseIpinfo(fallback.response.body)?.let { return ExitResult.Found(it.first, it.second) }
        }
        return ExitResult.Unavailable
    }

    private suspend fun siteCheckDirect(site: SiteTarget): DiagnosticCheck {
        val outcome = safeDirect(site.url, localTimeoutMs)
        return siteResult(site, outcome, "直连")
    }

    private suspend fun siteCheckViaProxy(nodeId: String, site: SiteTarget): DiagnosticCheck {
        val outcome = try {
            io.viaProxy(nodeId, site.url, proxyTimeoutMs, 1024)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            ProbeOutcome.Failed(t.message ?: "连接失败")
        }
        return siteResult(site, outcome, "经代理")
    }

    private fun siteResult(site: SiteTarget, outcome: ProbeOutcome, via: String): DiagnosticCheck {
        return if (outcome is ProbeOutcome.Ok && site.accepts(outcome.response)) {
            DiagnosticCheck(
                site.id, GROUP_SITES, site.label, CheckStatus.OK,
                "${site.name} · $via ${outcome.response.elapsedMs} ms", outcome.response.elapsedMs,
            )
        } else {
            DiagnosticCheck(
                site.id, GROUP_SITES, site.label, CheckStatus.FAIL,
                "${site.name} · ${via}失败（${failureReason(outcome)}）",
            )
        }
    }

    private fun failureReason(outcome: ProbeOutcome?): String {
        return when (outcome) {
            null -> "未测试"
            is ProbeOutcome.Failed -> outcome.reason.take(60)
            is ProbeOutcome.Ok -> "响应不符合预期（HTTP ${outcome.response.status}）"
        }
    }

    data class SiteTarget(
        val id: String,
        val label: String,
        val name: String,
        val url: String,
        val accept: (ProbeHttpResponse) -> Boolean,
    ) {
        fun accepts(response: ProbeHttpResponse): Boolean = accept(response)
    }

    data class FixedTarget(val url: String, val accept: (ProbeHttpResponse) -> Boolean) {
        fun accepts(response: ProbeHttpResponse): Boolean = accept(response)
    }

    companion object {
        const val GROUP_LOCAL = "本机"
        const val GROUP_PROXY = "代理"
        const val GROUP_SITES = "常用站点"

        const val DNS_HOST = "cp.cloudflare.com"
        const val EXIT_TRACE_URL = "https://www.cloudflare.com/cdn-cgi/trace"
        const val EXIT_IPINFO_URL = "https://ipinfo.io/json"

        val LOCAL_TARGET = FixedTarget("https://cp.cloudflare.com/generate_204") {
            it.status == 204 && it.body.isEmpty()
        }

        private val DOMESTIC_SITE = SiteTarget("site-cn", "国内站点", "百度", "https://www.baidu.com/") { it.status in 200..399 }
        val SITES: List<SiteTarget> = listOf(
            DOMESTIC_SITE,
            SiteTarget("site-global", "海外站点", "Google", "https://www.google.com/generate_204") {
                it.status == 204 && it.body.isEmpty()
            },
            SiteTarget("site-dev", "开发者站点", "GitHub", "https://github.com/") { it.status in 200..399 },
        )

        private fun validIp(value: String) = value.length in 2..45 &&
            value.all { it in "0123456789abcdefABCDEF:." } && isIpAddress(value)

        /** Extracts ip= and loc= from a Cloudflare trace body; rejects HTML/portal pages. */
        fun parseCloudflareTrace(body: String): Pair<String, String?>? {
            val field = HashMap<String, String>()
            for (raw in body.lineSequence()) {
                val line = raw.trim()
                val idx = line.indexOf('=')
                if (idx <= 0 || idx > 24) continue
                val key = line.substring(0, idx)
                if (key.any { !(it.isLetterOrDigit() || it == '_') }) continue
                field[key] = line.substring(idx + 1).trim()
            }
            val ip = field["ip"]?.takeIf(::validIp) ?: return null
            val loc = field["loc"]?.takeIf { Regex("^[A-Z]{2}$").matches(it) }
            return ip to loc
        }

        /** Extracts ip and country from ipinfo's JSON response. */
        fun parseIpinfo(body: String): Pair<String, String?>? {
            val fields = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
            fun string(key: String) = (fields[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val ip = string("ip")?.takeIf(::validIp) ?: return null
            val country = string("country")?.takeIf { it.matches(Regex("^[A-Z]{2}$")) }
            return ip to country
        }

        private val REGION_NAMES = mapOf(
                "US" to "美国", "JP" to "日本", "SG" to "新加坡", "HK" to "中国香港",
                "TW" to "中国台湾", "MO" to "中国澳门", "KR" to "韩国", "GB" to "英国",
                "DE" to "德国", "FR" to "法国", "CA" to "加拿大", "AU" to "澳大利亚",
                "NL" to "荷兰", "RU" to "俄罗斯", "IN" to "印度", "MY" to "马来西亚",
                "TH" to "泰国", "VN" to "越南", "PH" to "菲律宾", "ID" to "印度尼西亚",
                "TR" to "土耳其", "BR" to "巴西", "IT" to "意大利", "ES" to "西班牙",
                "CH" to "瑞士", "SE" to "瑞典", "FI" to "芬兰", "PL" to "波兰",
                "UA" to "乌克兰", "AE" to "阿联酋", "IL" to "以色列", "MX" to "墨西哥",
                "AR" to "阿根廷", "CL" to "智利", "NZ" to "新西兰", "IE" to "爱尔兰",
                "AT" to "奥地利", "BE" to "比利时", "CZ" to "捷克", "NO" to "挪威",
                "DK" to "丹麦", "PT" to "葡萄牙", "RO" to "罗马尼亚", "ZA" to "南非",
                "CN" to "中国", "LU" to "卢森堡", "LT" to "立陶宛", "LV" to "拉脱维亚",
                "EE" to "爱沙尼亚", "KZ" to "哈萨克斯坦", "PK" to "巴基斯坦", "BD" to "孟加拉国",
                "LK" to "斯里兰卡", "NP" to "尼泊尔", "MM" to "缅甸", "KH" to "柬埔寨",
                "LA" to "老挝", "MN" to "蒙古", "SA" to "沙特阿拉伯", "QA" to "卡塔尔",
                "KW" to "科威特", "EG" to "埃及", "NG" to "尼日利亚", "KE" to "肯尼亚",
                "MA" to "摩洛哥", "PE" to "秘鲁", "CO" to "哥伦比亚", "VE" to "委内瑞拉",
        )

        /** Region name without the code; unknown codes are shown as-is. */
        fun regionName(code: String): String {
            val c = code.uppercase()
            return REGION_NAMES[c] ?: c
        }

        /** Region label with its code for detail rows; unknown codes are shown once. */
        fun regionLabel(code: String): String {
            val c = code.uppercase()
            val name = REGION_NAMES[c]
            return if (name != null) "$name（$c）" else c
        }
    }
}
