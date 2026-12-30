package com.wisp.core.compile

import com.wisp.core.model.Diagnostic
import com.wisp.core.policy.EffectivePolicy
import com.wisp.core.util.NetUtil

enum class ProxyMode { RULE, GLOBAL, DIRECT }

enum class PerAppMode(val key: String) {
    ALL("all"), ALLOW("allow"), DISALLOW("disallow");

    companion object {
        fun fromKey(key: String?): PerAppMode = entries.firstOrNull { it.key == key } ?: ALL
    }
}

/** Shared by the editor and compiler so a saved local override can't silently disappear. */
object LocalNetworkOptions {
    fun validPort(port: Int) = port in 1024..65535 && port !in ProbeSpec.BASE_PORT until ProbeSpec.BASE_PORT + ProbeSpec.SLOT_COUNT

    private val label = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
    fun host(value: String): String? {
        val name = value.trim().lowercase().removeSuffix(".")
        return name.takeIf { it.length in 1..253 && !NetUtil.isIpv4(it) && it.split('.').all(label::matches) }
    }

    fun address(value: String): String? = value.trim().removeSurrounding("[", "]").takeIf {
        NetUtil.isIpv4(it) || ('%' !in it && NetUtil.isIpv6(it))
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
    /** v2.9.0: per-domain-suffix upstream DNS mappings (domain suffix -> IPv4 / DoH / DoT). */
    val dnsMappings: Map<String, String> = emptyMap(),
    /** v2.9.0: customizable connectivity / urltest probe target URL. */
    val probeUrl: String = Compiler.DEFAULT_URLTEST_URL,
    /** v2.0.0: TUN engine tuning & IPv6 controls (defaults keep legacy behavior & golden tests intact). */
    val tunStack: String = TUN_STACK_GVISOR,
    val tunMtu: Int = 1500,
    val ipv6Enabled: Boolean = true,
    val fakeIpV6: Boolean = false,
    /** v3.0.0: Expert kernel tuning knobs (defaults match legacy constants 1:1). */
    val sniffTimeoutMs: Int = DEFAULT_SNIFF_TIMEOUT_MS,
    val fakeIpInet4Range: String = DEFAULT_FAKEIP_RANGE,
    /** v2.3.0: Desktop/Windows runtime options (defaults preserve 100% Android golden behavior). */
    // Android uses libbox probe slots and a selector cache. Desktop uses Clash and persisted profile selections.
    val enableProbeSlots: Boolean = true,
    val enableSelectorCache: Boolean = true,
    val enableTun: Boolean = true,
    val enableMixedInbound: Boolean = false,
    val clashApiAddress: String? = null,
    val clashApiSecret: String? = null,
    val useProcessNameForApps: Boolean = false,
) {
    companion object {
        const val TUN_STACK_GVISOR = "gvisor"
        const val TUN_STACK_MIXED = "mixed"
        const val TUN_STACK_SYSTEM = "system"
        val TUN_STACKS = listOf(TUN_STACK_MIXED, TUN_STACK_GVISOR, TUN_STACK_SYSTEM)
        const val DEFAULT_SNIFF_TIMEOUT_MS = 100
        const val DEFAULT_FAKEIP_RANGE = "198.18.0.0/15"

        fun normalizeSniffTimeoutMs(raw: Int): Int = raw.coerceIn(50, 1000)

        fun normalizeFakeIpRange(raw: String?): String {
            val trimmed = raw?.trim().orEmpty()
            return if (NetUtil.isSingBoxCidr(trimmed, ipv6 = false)) trimmed else DEFAULT_FAKEIP_RANGE
        }

        fun normalizeTunStack(raw: String?): String = when (raw?.trim()?.lowercase()) {
            TUN_STACK_MIXED -> TUN_STACK_MIXED
            TUN_STACK_SYSTEM -> TUN_STACK_SYSTEM
            else -> TUN_STACK_GVISOR
        }
    }
}

/**
 * Snapshot of already verified resources available for one compile.
 * All files are copied or converted into [workDirRel]/rule_sets.
 */
data class ResourceSnapshot(
    val workDirRel: String = "work/session",
    val geoipFiles: Map<String, ByteArray> = emptyMap(),
    val geositeFiles: Map<String, ByteArray> = emptyMap(),
    val ruleSetContents: Map<String, String> = emptyMap(),
    val ruleSetBinary: Map<String, ByteArray> = emptyMap(),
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
