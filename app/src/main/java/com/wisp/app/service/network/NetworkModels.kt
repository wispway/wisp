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
) {
    val label: String
        get() = when (transport) {
            NetworkTransport.WIFI -> if (ssid != null) "Wi-Fi · $ssid" else "Wi-Fi"
            NetworkTransport.CELLULAR -> "蜂窝网络"
            NetworkTransport.ETHERNET -> "有线网络"
            NetworkTransport.OTHER -> "其他网络"
        }

    /** Identity of the underlying link for debouncing; ignores VALIDATED flaps and signal details. */
    val changeKey: String get() = "$networkId|${transport.name}|${ssid.orEmpty()}"
}

enum class RecoveryPhase { IDLE, WAITING_NETWORK, CONFIRMING, RECOVERING, BACKOFF, RECOVERED, FAILED }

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
    /** Inline home banner only during active recovery, link wait or actionable failure. */
    val showInline: Boolean
        get() = phase == RecoveryPhase.WAITING_NETWORK || phase == RecoveryPhase.CONFIRMING ||
            phase == RecoveryPhase.RECOVERING || phase == RecoveryPhase.BACKOFF ||
            (phase == RecoveryPhase.FAILED && statusText != null)

    val settingsSummary: String
        get() = when (phase) {
            RecoveryPhase.WAITING_NETWORK -> "等待网络"
            RecoveryPhase.CONFIRMING, RecoveryPhase.RECOVERING, RecoveryPhase.BACKOFF -> "恢复中"
            RecoveryPhase.FAILED -> "需重试"
            else -> lastRecoveryMs?.let { "${it} ms · 重试 $lastRetries 次" } ?: "自动监控"
        }
}
