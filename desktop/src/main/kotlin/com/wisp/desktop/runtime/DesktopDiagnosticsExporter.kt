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
        appendLine("tunEnabled=${settings.tunEnabled} (stack=${com.wisp.core.compile.EffectiveSettings.normalizeTunStack(settings.tunStack)}, mtu=${settings.tunMtu})")
        appendLine("mode=${settings.mode}")
        appendLine("mixedPort=${settings.mixedPort}, allowLan=${settings.allowLan}, fakeIp=${settings.fakeIp}, ipv6=${settings.ipv6Enabled}")
        appendLine("processProxyMode=${settings.processProxyMode}, allowCount=${settings.allowProcesses.size}, disallowCount=${settings.disallowProcesses.size}")
        appendLine("hotkeysEnabled=${settings.hotkeysEnabled}, networkScenesEnabled=${settings.networkScenesEnabled}")
        appendLine("egress=${runtime.egress.countryCode.takeIf { it.matches(Regex("[A-Z]{2}")) } ?: "unknown"}")
        appendLine()
        appendLine("[Inventory]")
        appendLine("profileCount=${profiles.profiles.size}")
        appendLine("activeProfileNodes=${profiles.activeProfile?.meta?.nodeCount ?: 0}")
        appendLine("globalRules=${policy.global.personalRules.size}, appPolicies=${policy.global.appPolicies.size}")
        appendLine("customGroups=${policy.customGroups.size}, servicePolicies=${policy.servicePolicies.size}, proxyChains=${policy.proxyChains.size}")
    }

    fun exportZip(
        destination: File,
        settings: DesktopSettings,
        profiles: DesktopProfileState,
        policy: DesktopPolicyState,
        runtime: DesktopRuntimeState,
        logs: List<String>,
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
            }
            Files.move(tmp, destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            destination
        } finally {
            Files.deleteIfExists(tmp)
        }
    }
}
