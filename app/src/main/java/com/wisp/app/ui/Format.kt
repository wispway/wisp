package com.wisp.app.ui

import com.wisp.core.model.Node
import com.wisp.core.model.NodeTypes
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Always HH:MM:SS for the running-session readout (home and connections share it). */
fun formatDurationHms(ms: Long): String {
    val total = ms.coerceAtLeast(0L) / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
}

/**
 * Human relative time for a stored ISO-8601 timestamp: "今天 09:10", "昨天 09:10" or "1 月 18 日 09:10".
 * Unparseable values are returned trimmed and never invented.
 */
fun relativeTime(iso: String?, nowMs: Long = System.currentTimeMillis()): String {
    val raw = iso?.trim().orEmpty()
    if (raw.isEmpty()) return "未知"
    val instant = runCatching { Instant.parse(raw) }.getOrNull() ?: return raw.take(19).replace('T', ' ')
    val zone = ZoneId.systemDefault()
    val time = instant.atZone(zone)
    val now = Instant.ofEpochMilli(nowMs).atZone(zone)
    val hm = time.format(DateTimeFormatter.ofPattern("HH:mm", Locale.US))
    return when {
        time.toLocalDate() == now.toLocalDate() -> "今天 $hm"
        time.toLocalDate() == now.toLocalDate().minusDays(1) -> "昨天 $hm"
        time.year == now.year -> "${time.monthValue} 月 ${time.dayOfMonth} 日 $hm"
        else -> "${time.year} 年 ${time.monthValue} 月 ${time.dayOfMonth} 日"
    }
}

/** Node protocol label used under node names, e.g. "VLESS · Reality", "Trojan", "Shadowsocks". */
fun nodeProtocolLabel(node: Node): String {
    val base = when (node.type.lowercase()) {
        NodeTypes.SHADOWSOCKS -> "Shadowsocks"
        NodeTypes.VMESS -> "VMess"
        NodeTypes.VLESS -> "VLESS"
        NodeTypes.TROJAN -> "Trojan"
        NodeTypes.HYSTERIA2 -> "Hysteria2"
        NodeTypes.TUIC -> "TUIC"
        else -> node.type.uppercase(Locale.US)
    }
    return if (node.tls?.reality != null) "$base · Reality" else base
}

/** Compact traffic amount with a unit, e.g. "74.6 GB", "100 GB", "512 MB". */
fun formatTrafficAmount(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = safe.toDouble()
    var idx = 0
    while (value >= 1024.0 && idx < units.lastIndex) {
        value /= 1024.0
        idx++
    }
    val text = when {
        idx == 0 -> safe.toString()
        value >= 100.0 -> String.format(Locale.US, "%.0f", value)
        else -> String.format(Locale.US, "%.1f", value)
    }
    return "$text ${units[idx]}"
}

/**
 * Expiry label for a subscription end date: "1 月 18 日到期", or with the year when it differs
 * from the current year. Past dates read "已到期". Never called without a valid timestamp.
 */
fun expireLabel(expireEpochSec: Long, nowMs: Long = System.currentTimeMillis()): String {
    val zone = ZoneId.systemDefault()
    val date = Instant.ofEpochSecond(expireEpochSec).atZone(zone)
    val now = Instant.ofEpochMilli(nowMs).atZone(zone)
    val md = "${date.monthValue} 月 ${date.dayOfMonth} 日"
    val labeled = if (date.year != now.year) "${date.year} 年 $md" else md
    return if (date.toLocalDate().isBefore(now.toLocalDate())) "已于 $labeled 到期" else "$labeled 到期"
}
