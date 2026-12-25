package com.wisp.app.data

import android.os.Build
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.PerAppMode
import com.wisp.core.model.GroupType
import com.wisp.core.model.WispConfig

data class SelectionResult(
    val selections: Map<String, String>,
    val warnings: List<String>,
    val changed: Boolean,
)

object SettingsResolver {
    /** Only exclude the confirmed app. ALL may retain dormant lists from a previous mode. */
    internal fun excludingApp(settings: AppSettings, pkg: String, eligible: (String) -> Boolean): AppSettings? {
        if (pkg.isBlank() || !eligible(pkg)) return null
        return when (settings.perAppMode) {
            PerAppMode.ALL -> settings.copy(perAppMode = PerAppMode.DISALLOW, disallowPackages = setOf(pkg))
            PerAppMode.DISALLOW -> settings.copy(disallowPackages = settings.disallowPackages + pkg)
            PerAppMode.ALLOW -> {
                val left = settings.allowPackages - pkg
                if (pkg !in settings.allowPackages || left.none(eligible)) null else settings.copy(allowPackages = left)
            }
        }
    }

    fun effectiveSettings(
        config: WispConfig,
        settings: AppSettings,
        packageFilter: ((String) -> Boolean)? = null,
        selfPackage: String? = null,
    ): EffectiveSettings {
        val allow = settings.allowPackages
            .filter { it.isNotBlank() && it != selfPackage && (packageFilter == null || packageFilter(it)) }
            .toList()
        val disallow = settings.disallowPackages
            .filter { it.isNotBlank() && it != selfPackage && (packageFilter == null || packageFilter(it)) }
            .toList()
        return EffectiveSettings(
            appRoutingSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
            fakeIp = settings.fakeIpOverride ?: config.dns.fakeIp,
            directDns = settings.dnsDirect ?: config.dns.directDns,
            remoteDoh = settings.dnsRemote ?: config.dns.remoteDoh,
            perAppMode = settings.perAppMode,
            allowPackages = if (settings.perAppMode == PerAppMode.ALLOW) allow else emptyList(),
            disallowPackages = if (settings.perAppMode == PerAppMode.DISALLOW) disallow else emptyList(),
            logLevel = settings.logLevel,
            probeSecret = settings.probeSecret.ifBlank { "wisp-local-probe" },
        )
    }

    /** Keep only manual selections that still point at a direct member of a select group. */
    fun cleanSelections(config: WispConfig, saved: Map<String, String>): SelectionResult {
        if (saved.isEmpty()) return SelectionResult(emptyMap(), emptyList(), false)
        val cleaned = LinkedHashMap<String, String>()
        val warnings = mutableListOf<String>()
        for (group in config.groups) {
            val chosen = saved[group.id] ?: continue
            if (group.type != GroupType.SELECT) {
                warnings += "策略组「${group.name}」不是手选组，已忽略其手选记录"
                continue
            }
            if (chosen in group.members) {
                cleaned[group.id] = chosen
            } else {
                warnings += "策略组「${group.name}」的原手选成员已失效，已回退为默认选择"
            }
        }
        if (saved.keys.any { id -> config.groups.none { it.id == id } }) {
            warnings += "部分策略组已移除，对应手选记录已清理"
        }
        return SelectionResult(cleaned, warnings, cleaned != saved)
    }
}
