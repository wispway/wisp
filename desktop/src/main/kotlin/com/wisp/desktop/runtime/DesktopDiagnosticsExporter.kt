package com.wisp.desktop.runtime

import com.wisp.core.policy.BundledPolicyData
import com.wisp.desktop.data.DesktopPolicyState
import com.wisp.desktop.data.DesktopProfileState
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.DesktopSettings
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Exports a strictly sanitized `.zip` diagnostic bundle for Windows Desktop support & troubleshooting.
 * Never includes node credentials, subscription URLs, JWT/refresh tokens, or private keys.
 */
object DesktopDiagnosticsExporter {
    // Kernel output contains arbitrary server responses, node labels and multi-line JSON.
    // Export only diagnostic vocabulary, never a partially masked free-form message.
    private val signals = Regex(
        """(?i)\b(?:trace|debug|info|warn|error|fatal|panic|inbound|outbound|dns|tcp|udp|tls|tun|timeout|connection refused|connection reset|network unreachable|no route to host|permission denied|address already in use|certificate|handshake|failed|closed|started)\b""",
    )
    private val localOrigin = Regex("""(?:^|\s)(http://(?:127\.0\.0\.1|localhost):[0-9]{1,5})(?=\s|$)""")
    private val version = Regex("""[0-9]{1,6}(?:[.-][0-9]{1,6}){1,4}""")

    fun sanitizeLogLine(line: String): String {
        val text = line.take(8192)
        val fields = signals.findAll(text).map { it.value.lowercase() }.distinct().take(12).toMutableList()
        localOrigin.find(text)?.let { fields.add(it.groupValues[1]) }
        return fields.joinToString(" ").ifEmpty { "[REDACTED]" }
    }

    fun buildSummary(
        settings: DesktopSettings,
        profiles: DesktopProfileState,
        policy: DesktopPolicyState,
        runtime: DesktopRuntimeState,
    ): String = buildString {
        appendLine("Wisp Desktop Sanitized Diagnostic Summary")
        appendLine("generatedAtUtc=${Instant.now()}")
        appendLine("appVersion=${DesktopUpdateChecker.CURRENT_VERSION}")
        appendLine("singBoxVersion=${runtime.singBoxVersion.takeIf(version::matches) ?: "unknown"}")
        appendLine("os=${System.getProperty("os.name")} ${System.getProperty("os.version")} (${System.getProperty("os.arch")})")
        appendLine("java=${System.getProperty("java.version")}")
        appendLine("policyDataVersion=${BundledPolicyData.data.version.takeIf(version::matches) ?: "unknown"} (overridden=${BundledPolicyData.isOverridden})")
        appendLine()
        appendLine("[Runtime]")
        appendLine("phase=${runtime.phase}")
        appendLine("systemProxy=${settings.systemProxy}")
        appendLine("tunEnabled=${settings.tunEnabled} (stack=${com.wisp.core.compile.EffectiveSettings.normalizeTunStack(settings.tunStack)}, mtu=${settings.tunMtu}, serviceReady=${runtime.tunServiceInstalled})")
        appendLine("mode=${settings.mode}, routingScheme=${com.wisp.core.policy.Scheme.normalize(settings.routingScheme)}")
        appendLine("mixedPort=${settings.mixedPort}, allowLan=${settings.allowLan}, fakeIp=${settings.fakeIp}, ipv6=${settings.ipv6Enabled}")
        appendLine("processProxyMode=${settings.processProxyMode}, allowCount=${settings.allowProcesses.size}, disallowCount=${settings.disallowProcesses.size}")
        appendLine("hotkeysEnabled=${settings.hotkeysEnabled}, networkScenesEnabled=${settings.networkScenesEnabled}")
        appendLine("egress=${runtime.egress.countryCode.takeIf { it.matches(Regex("[A-Z]{2}")) } ?: "unknown"}")
        appendLine("activeConnections=${runtime.connections.size}, compileWarnings=${runtime.compileWarnings.size}")
        appendLine()
        appendLine("[Inventory]")
        appendLine("profileCount=${profiles.profiles.size}")
        appendLine("activeProfileNodes=${profiles.activeProfile?.meta?.nodeCount ?: 0}")
        appendLine("globalRules=${policy.global.personalRules.size}, appPolicies=${policy.global.appPolicies.size}")
        appendLine("customGroups=${policy.customGroups.size}, servicePolicies=${policy.servicePolicies.size}, proxyChains=${policy.proxyChains.size}")
    }

    /**
     * Compact, strictly sanitized diagnostic snippet that users can copy and send directly
     * when they encounter an issue they don't know how to describe.
     * Never contains credentials, URLs, node names, or user IP addresses.
     */
    fun buildShareableReport(
        settings: DesktopSettings,
        profiles: DesktopProfileState,
        runtime: DesktopRuntimeState,
        selfCheck: SelfCheckReport?,
        logs: List<String>,
    ): String = buildString {
        val scheme = com.wisp.core.policy.Scheme.normalize(settings.routingScheme)
        val stack = com.wisp.core.compile.EffectiveSettings.normalizeTunStack(settings.tunStack)
        appendLine("=== Wisp 脱敏排障摘要 ===")
        appendLine("版本: Wisp v${DesktopUpdateChecker.CURRENT_VERSION} / sing-box ${runtime.singBoxVersion.takeIf(version::matches) ?: "unknown"}")
        appendLine("系统: ${System.getProperty("os.name")} ${System.getProperty("os.version")} (${System.getProperty("os.arch")})")
        appendLine("状态: ${runtime.phase} | 模式=${settings.mode} | 方案=$scheme | 规则库=${BundledPolicyData.data.version.takeIf(version::matches) ?: "bundled"}")
        appendLine("接管: systemProxy=${settings.systemProxy} | tun=${settings.tunEnabled} ($stack, svc=${runtime.tunServiceInstalled}) | port=${settings.mixedPort} | fakeIp=${settings.fakeIp}")
        appendLine("概况: 配置数=${profiles.profiles.size} | 活跃连接=${runtime.connections.size} | 出口=${runtime.egress.countryCode.takeIf { it.matches(Regex("[A-Z]{2}")) } ?: "unknown"} | 警告=${runtime.compileWarnings.size}")
        if (selfCheck != null) {
            appendLine("体检: sysProxyActual=${selfCheck.systemProxyActual} | 0B停滞=${selfCheck.stalledZeroByteCount}" +
                (if (selfCheck.stalledProcesses.isNotEmpty()) " (${selfCheck.stalledProcesses.joinToString(",")})" else "") +
                (selfCheck.probeLatencyMs?.let { " | 节点延迟=${it}ms" } ?: ""))
            for (item in selfCheck.items) {
                val badge = when (item.severity) {
                    SelfCheckSeverity.OK -> "OK"
                    SelfCheckSeverity.WARN -> "WARN"
                    SelfCheckSeverity.ERROR -> "ERR"
                }
                appendLine("  [$badge] ${item.title}: ${item.summary}")
            }
        }
        val logSignals = logs.takeLast(30).map(::sanitizeLogLine).filter { it != "[REDACTED]" }.takeLast(8)
        if (logSignals.isNotEmpty()) {
            appendLine("近期日志信号:")
            logSignals.forEach { appendLine("  - $it") }
        }
    }

    fun exportZip(
        destination: File,
        settings: DesktopSettings,
        profiles: DesktopProfileState,
        policy: DesktopPolicyState,
        runtime: DesktopRuntimeState,
        logs: List<String>,
        selfCheck: SelfCheckReport? = null,
    ): Result<File> = runCatching {
        destination.parentFile?.mkdirs()
        val tmp = Files.createTempFile(destination.absoluteFile.parentFile.toPath(), "wisp-diag-", ".tmp")
        try {
            ZipOutputStream(Files.newOutputStream(tmp)).use { zos ->
                fun addText(name: String, content: String) {
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(content.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
                addText("summary.txt", buildSummary(settings, profiles, policy, runtime))
                val sanitizedLogs = logs.takeLast(400).joinToString("\n") { sanitizeLogLine(it) }
                addText("runtime-logs.txt", sanitizedLogs.ifBlank { "(no logs recorded)" })
                if (selfCheck != null) {
                    addText("self-check.txt", buildShareableReport(settings, profiles, runtime, selfCheck, logs))
                }
            }
            Files.move(tmp, destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            destination
        } finally {
            Files.deleteIfExists(tmp)
        }
    }
}
