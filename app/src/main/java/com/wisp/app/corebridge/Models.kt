package com.wisp.app.corebridge

/** Plain JVM-facing snapshots produced by the kernel bridge. */
data class CoreStatus(
    val memory: Long = 0,
    val goroutines: Int = 0,
    val connectionsIn: Int = 0,
    val connectionsOut: Int = 0,
    val trafficAvailable: Boolean = false,
    val uplink: Long = 0,
    val downlink: Long = 0,
    val uplinkTotal: Long = 0,
    val downlinkTotal: Long = 0,
)

data class CoreLogLine(
    val level: Int,
    val message: String,
    val timestampMs: Long = System.currentTimeMillis(),
)

data class CoreGroupItem(
    val tag: String,
    val type: String,
    val urlTestTime: Long,
    val urlTestDelay: Int,
)

data class CoreGroup(
    val tag: String,
    val type: String,
    val selectable: Boolean,
    val selected: String,
    val isExpand: Boolean,
    val items: List<CoreGroupItem>,
)

internal const val RECENT_CONNECTION_WINDOW_MS = 180_000L

data class CoreConnection(
    val id: String,
    val inbound: String,
    val inboundType: String,
    val network: String,
    val protocol: String,
    val source: String,
    val destination: String,
    val domain: String,
    val rule: String,
    val outbound: String,
    val outboundType: String,
    val chain: List<String>,
    val upload: Long,
    val download: Long,
    val createdAtMs: Long,
    val packageNames: List<String> = emptyList(),
    val closedAtMs: Long = 0L,
)

interface CoreEventListener {
    fun onStatus(status: CoreStatus)
    fun onGroups(groups: List<CoreGroup>)
    fun onOutbounds(items: List<CoreGroupItem>)
    fun onConnections(connections: List<CoreConnection>)
    fun onAppFlowSamples(samples: List<com.wisp.app.data.AppFlowSample>) = Unit
    fun onProxyTrafficConfirmed(nodeId: String) = Unit
    fun onLogs(lines: List<CoreLogLine>)
    fun onLogsCleared()
    fun onClientConnected()
    fun onClientDisconnected(message: String)
}

fun logLevelName(level: Int): String = when (level) {
    0 -> "panic"
    1 -> "fatal"
    2 -> "error"
    3 -> "warn"
    4 -> "info"
    5 -> "debug"
    6 -> "trace"
    else -> "info"
}

fun logLevelOf(name: String): Int = when (name.lowercase()) {
    "panic" -> 0
    "fatal" -> 1
    "error" -> 2
    "warn", "warning" -> 3
    "info" -> 4
    "debug" -> 5
    "trace" -> 6
    else -> 4
}
