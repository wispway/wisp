package com.wisp.app.service.network

enum class NetworkTransport { WIFI, CELLULAR, ETHERNET, OTHER }

data class NetworkSnapshot(
    val networkId: String,
    val transport: NetworkTransport,
    /** Underlying network advertises INTERNET capability and link is up (not VPN). */
    val connected: Boolean,
    /** Android validated internet access on this network. */
    val validated: Boolean,
    /** Real SSID when readable (with permission); null when unknown or not Wi-Fi. */
    val ssid: String? = null,
    /** Android flagged this link as behind a captive portal (hotel/cafe sign-in). */
    val captivePortal: Boolean = false,
) {
    val label: String
        get() = when (transport) {
            NetworkTransport.WIFI -> if (ssid != null) "Wi-Fi · $ssid" else "Wi-Fi"
            NetworkTransport.CELLULAR -> "蜂窝网络"
            NetworkTransport.ETHERNET -> "有线网络"
            NetworkTransport.OTHER -> "其他网络"
        }

    /** Identity of the underlying link for debouncing; ignores RSSI/bandwidth noise. */
    val changeKey: String get() = "$networkId|${transport.name}|${ssid.orEmpty()}|$connected|$captivePortal"
}

enum class RecoveryPhase { IDLE, WAITING_NETWORK, CONFIRMING, RECOVERING, BACKOFF, RECOVERED, UNCONFIRMED, FAILED }

data class RecoveryUiState(
    val phase: RecoveryPhase = RecoveryPhase.IDLE,
    val networkLabel: String? = null,
    val statusText: String? = null,
    val attempt: Int = 0,
    val lastRecoveryMs: Long? = null,
    val lastRetries: Int = 0,
    val lastRecoveryAtMs: Long? = null,
    /** Desired override for current network (null = following user's saved scheme). */
    val overrideScheme: String? = null,
    /** Override scheme actually applied in the running kernel. */
    val appliedOverrideScheme: String? = null,
) {
    /** Routine probes run silently; only a lost link or an actionable failure needs a row. */
    val showInline: Boolean
        get() = phase == RecoveryPhase.WAITING_NETWORK || phase == RecoveryPhase.FAILED

    val settingsSummary: String
        get() = when (phase) {
            RecoveryPhase.WAITING_NETWORK -> "等待网络"
            RecoveryPhase.CONFIRMING, RecoveryPhase.RECOVERING, RecoveryPhase.BACKOFF -> "恢复中"
            RecoveryPhase.UNCONFIRMED -> "未确认可达"
            RecoveryPhase.FAILED -> "需重试"
            else -> lastRecoveryMs?.let { "${it} ms · 重试 $lastRetries 次" } ?: "自动监控"
        }
}
