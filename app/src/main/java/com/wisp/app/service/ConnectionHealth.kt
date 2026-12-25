package com.wisp.app.service

import com.wisp.app.service.network.RecoveryPhase
import com.wisp.core.compile.ProxyMode

/**
 * Honest connection reachability state distinguishing VPN tunnel establishment from
 * actual proxy usability (v1.0.0). Shared by Home, Notification and Quick Settings Tile.
 */
enum class ConnectionHealth {
    HEALTHY,
    WAITING_NETWORK,
    RECOVERING,
    CHECKING,
    UNCONFIRMED,
    RECOVERY_FAILED,
}

object PauseDurations {
    const val MIN_5_MS: Long = 5 * 60_000L
    const val MIN_15_MS: Long = 15 * 60_000L
    const val MIN_30_MS: Long = 30 * 60_000L

    val presets: List<Pair<String, Long>> = listOf(
        "5 分钟" to MIN_5_MS,
        "15 分钟" to MIN_15_MS,
        "30 分钟" to MIN_30_MS,
    )

    fun formatRemaining(remainingMs: Long): String {
        val clamped = remainingMs.coerceAtLeast(0L)
        val totalSec = (clamped + 999L) / 1000L
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        return when {
            mins >= 1L && secs == 0L -> "$mins 分钟"
            mins >= 1L -> "${mins} 分 ${secs} 秒"
            else -> "$secs 秒"
        }
    }
}

fun RunState.connectionHealth(): ConnectionHealth {
    if (phase != ConnPhase.CONNECTED) return ConnectionHealth.HEALTHY
    val effectiveMode = activeMode ?: mode
    if (effectiveMode == ProxyMode.DIRECT) return ConnectionHealth.HEALTHY
    return when (recovery.phase) {
        RecoveryPhase.WAITING_NETWORK -> ConnectionHealth.WAITING_NETWORK
        RecoveryPhase.RECOVERING, RecoveryPhase.BACKOFF -> ConnectionHealth.RECOVERING
        RecoveryPhase.CONFIRMING -> ConnectionHealth.CHECKING
        RecoveryPhase.UNCONFIRMED -> ConnectionHealth.UNCONFIRMED
        RecoveryPhase.FAILED -> ConnectionHealth.RECOVERY_FAILED
        RecoveryPhase.IDLE, RecoveryPhase.RECOVERED -> ConnectionHealth.HEALTHY
    }
}
