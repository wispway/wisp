package com.wisp.desktop.runtime

import com.wisp.core.policy.BundledPolicyData
import com.wisp.desktop.data.DesktopPolicyState
import com.wisp.desktop.data.DesktopProfileState
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.DesktopSettings
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Exports a strictly sanitized `.zip` diagnostic bundle for Windows Desktop support & troubleshooting.
 * Never includes node credentials, subscription URLs, JWT/refresh tokens, or private keys.
 */
object DesktopDiagnosticsExporter {
    private val secretPatterns = listOf(
        Regex("""(?i)(Bearer\s+)[A-Za-z0-9._~+/=-]+"""),
        Regex("""(?i)(password|secret|token|uuid|private_key|public_key|pre_shared_key|auth_str|obfs_password)\s*[:=]\s*["']?[^\s"',}]+"""),
        Regex("""https?://[^\s"'<>]+"""),
    )

    fun sanitizeLogLine(line: String): String {
        var out = line
        out = secretPatterns[0].replace(out, "$1[REDACTED]")
        out = secretPatterns[1].replace(out) { m -> "${m.groupValues[1]}=[REDACTED]" }
        out = secretPatterns[2].replace(out) { m ->
            val u = m.value
            if (u.startsWith("http://127.0.0.1") || u.startsWith("http://localhost")) u else "[URL_REDACTED]"
        }
        return out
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
        appendLine("singBoxVersion=${runtime.singBoxVersion}")
        appendLine("os=${System.getProperty("os.name")} ${System.getProperty("os.version")} (${System.getProperty("os.arch")})")
        appendLine("java=${System.getProperty("java.version")}")
        appendLine("policyDataVersion=${BundledPolicyData.data.version} (overridden=${BundledPolicyData.isOverridden})")
        appendLine()
        appendLine("[Runtime]")
        appendLine("phase=${runtime.phase}")
        appendLine("systemProxy=${settings.systemProxy}")
        appendLine("tunEnabled=${settings.tunEnabled} (stack=${settings.tunStack}, mtu=${settings.tunMtu})")
        appendLine("mode=${settings.mode}")
        appendLine("mixedPort=${settings.mixedPort}, allowLan=${settings.allowLan}, fakeIp=${settings.fakeIp}, ipv6=${settings.ipv6Enabled}")
        appendLine("processProxyMode=${settings.processProxyMode}, allowCount=${settings.allowProcesses.size}, disallowCount=${settings.disallowProcesses.size}")
        appendLine("hotkeysEnabled=${settings.hotkeysEnabled}, networkScenesEnabled=${settings.networkScenesEnabled}")
        appendLine("egress=${runtime.egress.countryCode} ${runtime.egress.org}".trim())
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
        val tmp = File(destination.parentFile, "${destination.name}.tmp")
        try {
            ZipOutputStream(FileOutputStream(tmp)).use { zos ->
                fun addText(name: String, content: String) {
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(content.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
                addText("summary.txt", buildSummary(settings, profiles, policy, runtime))
                val sanitizedLogs = logs.takeLast(400).joinToString("\n") { sanitizeLogLine(it) }
                addText("runtime-logs.txt", sanitizedLogs.ifBlank { "(no logs recorded)" })
            }
            if (destination.exists()) destination.delete()
            if (!tmp.renameTo(destination)) {
                tmp.copyTo(destination, overwrite = true)
                tmp.delete()
            }
            destination
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }
}
