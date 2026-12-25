package com.wisp.core.compile

import com.wisp.core.model.Diagnostic
import com.wisp.core.policy.EffectivePolicy

enum class ProxyMode { RULE, GLOBAL, DIRECT }

enum class PerAppMode(val key: String) {
    ALL("all"), ALLOW("allow"), DISALLOW("disallow");

    companion object {
        fun fromKey(key: String?): PerAppMode = entries.firstOrNull { it.key == key } ?: ALL
    }
}

data class EffectiveSettings(
    val fakeIp: Boolean = true,
    val directDns: String = "223.5.5.5",
    val remoteDoh: String = "https://1.1.1.1/dns-query",
    val perAppMode: PerAppMode = PerAppMode.ALL,
    val allowPackages: List<String> = emptyList(),
    val disallowPackages: List<String> = emptyList(),
    val logLevel: String = "info",
    /** Per-install credential for the loopback probe listeners (ProbeSpec). */
    val probeSecret: String = "wisp-local-probe",
    /** Connection ownership is separate from VPN include/exclude lists. */
    val appRoutingSupported: Boolean = true,
    /** v1.4.0: expose local mixed HTTP+SOCKS5 proxy on LAN (0.0.0.0:[mixedPort]). */
    val allowLan: Boolean = false,
    val mixedPort: Int = 7890,
    /** v1.4.0: static local DNS host overrides (exact domain -> IPv4/IPv6). */
    val customHosts: Map<String, String> = emptyMap(),
)

/**
 * Snapshot of already verified resources available for one compile.
 * All files are copied or converted into [workDirRel]/rule_sets.
 */
data class ResourceSnapshot(
    val workDirRel: String = "work/session",
    val geoipFiles: Map<String, ByteArray> = emptyMap(),
    val geositeFiles: Map<String, ByteArray> = emptyMap(),
    val ruleSetContents: Map<String, String> = emptyMap(),
    val customRuleSetBinary: Map<String, ByteArray> = emptyMap(),
    val customRuleSetContents: Map<String, String> = emptyMap(),
)

data class CompileResult(
    val configJson: String,
    /** Relative path (to libbox working dir) -> content. */
    val ruleSetFiles: Map<String, ByteArray>,
    val warnings: List<Diagnostic>,
    /** Only entries actually emitted after resource validation. Null outside rule mode. */
    val appliedPolicy: EffectivePolicy?,
)
