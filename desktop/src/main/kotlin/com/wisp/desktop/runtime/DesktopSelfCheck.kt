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

        // 1. Core status & routing mode
        items += when {
            profiles.activeProfile == null -> SelfCheckItem(
                id = "core",
                title = "代理核心与模式",
                severity = SelfCheckSeverity.ERROR,
                summary = "尚未导入可用订阅或节点配置",
                advice = "请先在「订阅」页导入订阅链接或配置文件",
            )
            settings.mode == ProxyMode.DIRECT -> SelfCheckItem(
                id = "core",
                title = "代理核心与模式",
                severity = SelfCheckSeverity.WARN,
                summary = "当前处于「直连模式」，所有流量均不经代理",
                advice = "如需访问海外服务，请切换回「智能分流」或「全局代理」",
                fixAction = SelfCheckFixAction.SWITCH_SMART_RULE,
                fixLabel = "切回智能分流",
            )
            !runtime.isRunning -> SelfCheckItem(
                id = "core",
                title = "代理核心与模式",
                severity = SelfCheckSeverity.ERROR,
                summary = "代理核心未启动（当前状态：${runtime.phase.name}）",
                advice = "启动代理后即可接管网络流量",
                fixAction = SelfCheckFixAction.START_PROXY,
                fixLabel = "立即启动代理",
            )
            activePort == null -> SelfCheckItem(
                id = "core",
                title = "代理核心与模式",
                severity = SelfCheckSeverity.ERROR,
                summary = "运行中的代理端口不可用，请重新启动代理",
            )
            runtime.compileWarnings.isNotEmpty() -> SelfCheckItem(
                id = "core",
                title = "代理核心与模式",
                severity = SelfCheckSeverity.WARN,
                summary = "运行中（${modeLabel(settings.mode)} / ${Scheme.label(scheme)}），存在 ${runtime.compileWarnings.size} 条规则警告",
                advice = runtime.compileWarnings.first(),
            )
            else -> SelfCheckItem(
                id = "core",
                title = "代理核心与模式",
                severity = SelfCheckSeverity.OK,
                summary = "核心运行正常 · ${modeLabel(settings.mode)}（${Scheme.label(scheme)}）",
                advice = "sing-box ${runtime.singBoxVersion} · 端口 127.0.0.1:$activePort",
            )
        }

        // 2. Traffic takeover consistency (System Proxy registry vs TUN)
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
                title = "系统流量接管",
                severity = SelfCheckSeverity.OK,
                summary = if (actualDesc == "off") "未启动代理，系统代理保持关闭" else "检测到其他程序正在接管系统代理",
                advice = if (actualDesc == "off") "启动代理后将自动按设置接管流量" else "若未开启其他代理工具，启动 Wisp 时将自动覆盖接管",
            )
            activePort == null -> SelfCheckItem(
                id = "takeover",
                title = "系统流量接管",
                severity = SelfCheckSeverity.WARN,
                summary = "代理端口不可用，无法确认接管状态",
            )
            settings.tunEnabled && settings.systemProxy -> SelfCheckItem(
                id = "takeover",
                title = "系统流量接管",
                severity = SelfCheckSeverity.WARN,
                summary = "TUN 虚拟网卡与系统代理同时开启，可能导致部分应用连接冲突",
                advice = "TUN 已接管整机 TCP/UDP 流量，建议关闭系统代理避免重复转发",
                fixAction = SelfCheckFixAction.DISABLE_CONFLICTING_SYSTEM_PROXY,
                fixLabel = "仅保留 TUN 接管",
            )
            !settings.tunEnabled && !settings.systemProxy -> SelfCheckItem(
                id = "takeover",
                title = "系统流量接管",
                severity = SelfCheckSeverity.WARN,
                summary = "系统代理与 TUN 均未开启，仅手动指定端口的应用会走代理",
                advice = "普通使用建议开启「系统代理」或「TUN 虚拟网卡」",
                fixAction = SelfCheckFixAction.REPAIR_SYSTEM_PROXY,
                fixLabel = "开启系统代理",
            )
            settings.tunEnabled -> {
                val stack = EffectiveSettings.normalizeTunStack(settings.tunStack)
                if (stack != EffectiveSettings.TUN_STACK_GVISOR) {
                    SelfCheckItem(
                        id = "takeover",
                        title = "系统流量接管",
                        severity = SelfCheckSeverity.WARN,
                        summary = "TUN 已开启（当前协议栈：${stack.uppercase()}）",
                        advice = "若遇到客户端 0 字节卡死，建议在「设置 → 网络」将 TUN 协议栈切换为 GVISOR",
                    )
                } else {
                    SelfCheckItem(
                        id = "takeover",
                        title = "系统流量接管",
                        severity = SelfCheckSeverity.OK,
                        summary = "TUN 虚拟网卡接管正常（GVISOR 协议栈）",
                        advice = "所有桌面应用（含不遵循系统代理的客户端）均会自动经过分流",
                    )
                }
            }
            actualDesc != "wisp($expectedServer)" -> SelfCheckItem(
                id = "takeover",
                title = "系统流量接管",
                severity = SelfCheckSeverity.ERROR,
                summary = "Windows 系统代理已被外部程序修改或关闭",
                advice = "当前系统代理未指向 Wisp（127.0.0.1:$activePort），点击右侧一键恢复",
                fixAction = SelfCheckFixAction.REPAIR_SYSTEM_PROXY,
                fixLabel = "一键恢复接管",
            )
            else -> SelfCheckItem(
                id = "takeover",
                title = "系统流量接管",
                severity = SelfCheckSeverity.OK,
                summary = "Windows 系统代理接管正常（$expectedServer）",
                advice = "若个别桌面软件（如聊天工具、游戏、终端）仍不走代理，可在概览开启「TUN 虚拟网卡」",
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
                title = "分流链路连通性",
                severity = SelfCheckSeverity.WARN,
                summary = "代理未运行，跳过链路连通测试",
                advice = "启动代理后重新体检即可测试当前分流链路",
            )
            probeOk -> SelfCheckItem(
                id = "node",
                title = "分流链路连通性",
                severity = if (probeMs > 2500L) SelfCheckSeverity.WARN else SelfCheckSeverity.OK,
                summary = if (probeMs > 2500L) "测试链路可达但延迟偏高（${probeMs} ms）" else "测试链路连通正常（${probeMs} ms）",
                advice = "测试遵循当前分流规则，可能直连；节点测速请前往「代理」页",
            )
            else -> SelfCheckItem(
                id = "node",
                title = "分流链路连通性",
                severity = SelfCheckSeverity.ERROR,
                summary = "测试链路未收到预期响应",
                advice = "请检查网络和分流规则，或前往「代理」页单独测速",
            )
        }

        // 4. Stalled 0-byte active connection scan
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
                title = "实时连接健康度",
                severity = SelfCheckSeverity.OK,
                summary = "当前无活跃代理连接",
                advice = "启动后如遇到软件一直转圈，再点一次体检即可定位卡死进程",
            )
            stalled.isNotEmpty() -> SelfCheckItem(
                id = "connections",
                title = "实时连接健康度",
                severity = SelfCheckSeverity.WARN,
                summary = "检测到 ${stalled.size} 条持续 0 字节无响应连接" +
                    if (stalledProcs.isNotEmpty()) "（${stalledProcs.joinToString("、")}）" else "",
                advice = "常见原因：所选节点丢包/不可用、或目标应用需要开启 TUN 虚拟网卡并切换为 GVISOR 协议栈",
            )
            else -> SelfCheckItem(
                id = "connections",
                title = "实时连接健康度",
                severity = SelfCheckSeverity.OK,
                summary = "当前 ${runtime.connections.size} 条活跃连接均无 0 字节卡死",
                advice = "收发通道状态正常",
            )
        }

        // 5. Built-in smart routing data & DNS state
        val data = BundledPolicyData.data
        items += if (scheme == Scheme.SMART && (!data.hasDomesticDomains || !data.hasDomesticIps)) {
            SelfCheckItem(
                id = "policy",
                title = "分流规则库与 DNS",
                severity = SelfCheckSeverity.WARN,
                summary = "内置国内分流数据不完整，国内网站可能误走代理",
                advice = "请在「设置 → 规则库」更新内置分流数据",
            )
        } else {
            val dataVer = data.version.ifBlank { "内置" }
            SelfCheckItem(
                id = "policy",
                title = "分流规则库与 DNS",
                severity = SelfCheckSeverity.OK,
                summary = "规则库就绪（$dataVer）· 方案：${Scheme.label(scheme)}",
                advice = if (settings.fakeIp) "已启用 Fake-IP 与直连 DNS 例外" else "已启用标准 DNS 分流",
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
