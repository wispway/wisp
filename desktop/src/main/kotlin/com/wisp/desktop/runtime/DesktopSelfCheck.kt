package com.wisp.desktop.runtime

import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.LocalNetworkOptions
import com.wisp.core.compile.ProxyMode
import com.wisp.core.policy.BundledPolicyData
import com.wisp.core.policy.Scheme
import com.wisp.desktop.data.DesktopProfileState
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.DesktopSettings
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Proxy
import java.time.Instant
import java.util.concurrent.TimeUnit

enum class SelfCheckSeverity { OK, WARN, ERROR }

enum class SelfCheckFixAction {
    NONE,
    START_PROXY,
    SWITCH_SMART_RULE,
    REPAIR_SYSTEM_PROXY,
    DISABLE_CONFLICTING_SYSTEM_PROXY,
}

data class SelfCheckItem(
    val id: String,
    val title: String,
    val severity: SelfCheckSeverity,
    val summary: String,
    val advice: String = "",
    val fixAction: SelfCheckFixAction = SelfCheckFixAction.NONE,
    val fixLabel: String = "",
)

data class SelfCheckReport(
    val generatedAtUtc: String,
    val items: List<SelfCheckItem>,
    val systemProxyActual: String,
    val stalledZeroByteCount: Int,
    val stalledProcesses: List<String>,
    val probeLatencyMs: Long?,
) {
    val hasError: Boolean get() = items.any { it.severity == SelfCheckSeverity.ERROR }
    val hasWarning: Boolean get() = items.any { it.severity == SelfCheckSeverity.WARN }
}

/**
 * Automated, zero-jargon 5-point desktop health check for troubleshooting when users
 * cannot describe why a website or application fails to connect.
 */
object DesktopSelfCheck {
    private val safeProcName = Regex("""[A-Za-z0-9._-]{1,64}""")

    fun run(
        settings: DesktopSettings,
        profiles: DesktopProfileState,
        runtime: DesktopRuntimeState,
        runningMixedPort: Int?,
        systemProxyReader: () -> SystemProxySnapshot? = DesktopUpdateChecker::readWindowsSystemProxy,
        connectivityProbe: (Int) -> Pair<Boolean, Long> = { probeViaMixedPort(it) },
        nowMs: Long = System.currentTimeMillis(),
    ): SelfCheckReport {
        val items = mutableListOf<SelfCheckItem>()
        val scheme = Scheme.normalize(settings.routingScheme)
        val activePort = runningMixedPort?.takeIf { runtime.isRunning && LocalNetworkOptions.validPort(it) }

        // 1. Connection & mode status (consumer-friendly copy)
        items += when {
            profiles.activeProfile == null -> SelfCheckItem(
                id = "core",
                title = "连接状态",
                severity = SelfCheckSeverity.ERROR,
                summary = "尚未添加订阅配置",
                advice = "前往「订阅」页导入后即可使用",
            )
            settings.mode == ProxyMode.DIRECT -> SelfCheckItem(
                id = "core",
                title = "连接状态",
                severity = SelfCheckSeverity.WARN,
                summary = "当前为直连模式",
                advice = "所有访问暂不经过代理",
                fixAction = SelfCheckFixAction.SWITCH_SMART_RULE,
                fixLabel = "切回智能分流",
            )
            !runtime.isRunning -> SelfCheckItem(
                id = "core",
                title = "连接状态",
                severity = SelfCheckSeverity.ERROR,
                summary = "代理尚未开启",
                fixAction = SelfCheckFixAction.START_PROXY,
                fixLabel = "立即开启",
            )
            activePort == null -> SelfCheckItem(
                id = "core",
                title = "连接状态",
                severity = SelfCheckSeverity.ERROR,
                summary = "代理服务状态异常",
                advice = "请尝试重新开关代理",
            )
            runtime.compileWarnings.isNotEmpty() -> SelfCheckItem(
                id = "core",
                title = "连接状态",
                severity = SelfCheckSeverity.WARN,
                summary = "运行中（${modeLabel(settings.mode)}），部分规则未生效",
                advice = runtime.compileWarnings.first(),
            )
            else -> SelfCheckItem(
                id = "core",
                title = "连接状态",
                severity = SelfCheckSeverity.OK,
                summary = "运行正常 · ${modeLabel(settings.mode)}",
            )
        }

        // 2. Traffic takeover consistency (System Proxy vs TUN)
        val sysSnap = runCatching { systemProxyReader() }.getOrNull()
        val expectedServer = activePort?.let { "127.0.0.1:$it" }
        val actualDesc = when {
            sysSnap == null || sysSnap.proxyEnable != 1 -> "off"
            expectedServer != null && sysSnap.proxyServer.equals(expectedServer, ignoreCase = true) -> "wisp($expectedServer)"
            else -> "other"
        }

        items += when {
            !runtime.isRunning -> SelfCheckItem(
                id = "takeover",
                title = "网络接管",
                severity = SelfCheckSeverity.OK,
                summary = if (actualDesc == "off") "待机中" else "检测到其他代理正在接管系统网络",
            )
            activePort == null -> SelfCheckItem(
                id = "takeover",
                title = "网络接管",
                severity = SelfCheckSeverity.WARN,
                summary = "无法确认接管状态",
            )
            settings.tunEnabled && settings.systemProxy -> SelfCheckItem(
                id = "takeover",
                title = "网络接管",
                severity = SelfCheckSeverity.WARN,
                summary = "虚拟网卡与系统代理同时开启，可能引起冲突",
                fixAction = SelfCheckFixAction.DISABLE_CONFLICTING_SYSTEM_PROXY,
                fixLabel = "自动处理",
            )
            !settings.tunEnabled && !settings.systemProxy -> SelfCheckItem(
                id = "takeover",
                title = "网络接管",
                severity = SelfCheckSeverity.WARN,
                summary = "尚未开启系统网络接管",
                fixAction = SelfCheckFixAction.REPAIR_SYSTEM_PROXY,
                fixLabel = "开启接管",
            )
            settings.tunEnabled -> {
                val stack = EffectiveSettings.normalizeTunStack(settings.tunStack)
                if (stack != EffectiveSettings.TUN_STACK_GVISOR) {
                    SelfCheckItem(
                        id = "takeover",
                        title = "网络接管",
                        severity = SelfCheckSeverity.WARN,
                        summary = "虚拟网卡已开启（非推荐兼容模式）",
                        advice = "如遇部分客户端连接异常，建议在「设置 → 网络」切换至 GVISOR",
                    )
                } else {
                    SelfCheckItem(
                        id = "takeover",
                        title = "网络接管",
                        severity = SelfCheckSeverity.OK,
                        summary = "虚拟网卡接管正常",
                    )
                }
            }
            actualDesc != "wisp($expectedServer)" -> SelfCheckItem(
                id = "takeover",
                title = "网络接管",
                severity = SelfCheckSeverity.ERROR,
                summary = "系统代理异常，可能被其他软件修改",
                fixAction = SelfCheckFixAction.REPAIR_SYSTEM_PROXY,
                fixLabel = "一键恢复",
            )
            else -> SelfCheckItem(
                id = "takeover",
                title = "网络接管",
                severity = SelfCheckSeverity.OK,
                summary = "系统代理接管正常",
                advice = "若个别桌面软件仍无法联网，可在概览开启虚拟网卡",
            )
        }

        // 3. The mixed inbound obeys routing rules; the test may go direct.
        val (probeOk, probeMs) = if (activePort != null) {
            runCatching { connectivityProbe(activePort) }.getOrDefault(false to 0L)
        } else {
            false to 0L
        }
        items += when {
            !runtime.isRunning -> SelfCheckItem(
                id = "node",
                title = "线路连通",
                severity = SelfCheckSeverity.WARN,
                summary = "未开启代理，已跳过测试",
            )
            probeOk -> SelfCheckItem(
                id = "node",
                title = "线路连通",
                severity = if (probeMs > 2500L) SelfCheckSeverity.WARN else SelfCheckSeverity.OK,
                summary = if (probeMs > 2500L) "连接较慢（${probeMs} ms）" else "连接畅通（${probeMs} ms）",
                advice = if (probeMs > 2500L) "建议在「代理」页切换延迟更低的节点" else "",
            )
            else -> SelfCheckItem(
                id = "node",
                title = "线路连通",
                severity = SelfCheckSeverity.ERROR,
                summary = "当前线路暂时不可用",
                advice = "请前往「代理」页测速并切换节点",
            )
        }

        // 4. Stalled active connection scan
        val stalled = runtime.connections.filter { conn ->
            !conn.isReject &&
                conn.downloadBytes == 0L &&
                conn.uploadBytes == 0L &&
                (nowMs - conn.startEpochMs) >= 2500L
        }
        val stalledProcs = stalled.mapNotNull { c ->
            c.process.trim().takeIf { it.isNotEmpty() && safeProcName.matches(it) }
        }.distinct().take(6)

        items += when {
            !runtime.isRunning -> SelfCheckItem(
                id = "connections",
                title = "应用连接",
                severity = SelfCheckSeverity.OK,
                summary = "当前无活跃连接",
            )
            stalled.isNotEmpty() -> {
                val displayApps = stalledProcs.map { it.removeSuffix(".exe").removeSuffix(".EXE") }.distinct()
                SelfCheckItem(
                    id = "connections",
                    title = "应用连接",
                    severity = SelfCheckSeverity.WARN,
                    summary = "发现无响应连接" + if (displayApps.isNotEmpty()) "（${displayApps.joinToString("、")}）" else "",
                    advice = "建议切换节点或开启虚拟网卡后重试",
                )
            }
            else -> SelfCheckItem(
                id = "connections",
                title = "应用连接",
                severity = SelfCheckSeverity.OK,
                summary = "全部活跃连接收发正常",
            )
        }

        // 5. Built-in smart routing data state
        val data = BundledPolicyData.data
        items += if (scheme == Scheme.SMART && (!data.hasDomesticDomains || !data.hasDomesticIps)) {
            SelfCheckItem(
                id = "policy",
                title = "智能分流",
                severity = SelfCheckSeverity.WARN,
                summary = "分流规则库需要更新",
                advice = "请前往「设置」更新规则数据",
            )
        } else {
            SelfCheckItem(
                id = "policy",
                title = "智能分流",
                severity = SelfCheckSeverity.OK,
                summary = "${Scheme.label(scheme)}已就绪",
            )
        }

        return SelfCheckReport(
            generatedAtUtc = Instant.ofEpochMilli(nowMs).toString(),
            items = items,
            systemProxyActual = actualDesc,
            stalledZeroByteCount = stalled.size,
            stalledProcesses = stalledProcs,
            probeLatencyMs = if (probeOk) probeMs else null,
        )
    }

    private fun modeLabel(mode: ProxyMode): String = when (mode) {
        ProxyMode.RULE -> "智能分流"
        ProxyMode.GLOBAL -> "全局代理"
        ProxyMode.DIRECT -> "直连模式"
    }

    private fun probeViaMixedPort(mixedPort: Int): Pair<Boolean, Long> {
        val builder = OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .followRedirects(false)
            .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", mixedPort)))
        val t0 = System.nanoTime()
        val ok = runCatching {
            builder.build()
                .newCall(Request.Builder().url("https://www.gstatic.com/generate_204").head().build())
                .execute()
                .use { it.code == 204 }
        }.getOrDefault(false)
        val ms = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
        return ok to ms
    }
}
