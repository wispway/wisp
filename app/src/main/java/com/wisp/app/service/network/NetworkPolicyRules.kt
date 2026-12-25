package com.wisp.app.service.network

import com.wisp.app.data.AppSettings

/** Pure decision functions for network recovery and per-network routing scheme (CONTRACT §11 A). */
object NetworkPolicyRules {
    /** Absorbs transient Wi-Fi <-> 5G oscillation before probing or touching the running tunnel. */
    const val DEBOUNCE_MS = 650L
    const val PROBE_TIMEOUT_MS = 3_000L
    const val PASSIVE_RETRY_DELAY_MS = 1_200L
    const val MAX_ROUNDS = 8
    const val MAX_RELOADS_PER_CYCLE = 2
    /** Minimum cooldown between soft reloads so flaky cellular links never thrash the VPN service. */
    const val MIN_RELOAD_INTERVAL_MS = 12_000L
    /** Only run a passive wake verification after meaningful sleep/idle duration. */
    const val WAKE_RECHECK_IDLE_MS = 45_000L

    private val backoffs = longArrayOf(800L, 1_800L, 3_500L, 6_000L)

    fun backoffMs(index: Int): Long = when {
        index < 0 -> backoffs.first()
        index >= backoffs.size -> backoffs.last()
        else -> backoffs[index]
    }

    /**
     * Resolves the desired routing scheme for the current network.
     * - Auto scheme off → persisted user scheme.
     * - Wi-Fi with a matching SSID rule → that rule; SSID unknown/unmatched → persisted scheme (never cellular).
     * - Cellular with configured cellularScheme → cellularScheme; otherwise persisted scheme.
     * - Unconnected link or manual scheme hold → persisted scheme.
     */
    fun resolveTargetScheme(
        net: NetworkSnapshot?,
        settings: AppSettings,
        persistedScheme: String,
        manualSchemeHold: Boolean = false,
    ): String {
        val base = persistedScheme
        if (!settings.networkAutoScheme || manualSchemeHold) return base
        val current = net ?: return base
        if (!current.connected) return base
        return when (current.transport) {
            NetworkTransport.WIFI -> {
                val ssid = current.ssid?.takeIf { it.isNotBlank() } ?: return base
                settings.wifiSchemeMap[ssid] ?: base
            }
            NetworkTransport.CELLULAR -> settings.cellularScheme ?: base
            else -> base
        }
    }

    /** Normalizes raw WifiInfo SSID strings; returns null for Android's unknown placeholder. */
    fun cleanSsid(raw: String?): String? {
        val s = raw?.trim()?.removeSurrounding("\"")?.trim().orEmpty()
        if (s.isEmpty() || s.equals("<unknown ssid>", ignoreCase = true)) return null
        if (s.startsWith("0x") && s.length > 2 && (s.length - 2) % 2 == 0) {
            val hex = s.substring(2)
            if (hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
                return runCatching {
                    hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray().toString(Charsets.UTF_8)
                }.getOrNull()?.takeIf { it.isNotBlank() } ?: s
            }
        }
        return s
    }
}
