package com.wisp.app.feature.connections

import com.wisp.app.service.ConnectionUi
import com.wisp.app.data.ConnectionStore

/** Pure app-source and connection-filter helpers (PRD §3.8 B, CONTRACT §13.3). JVM-testable, no Android. */

/** Package identity for "只看此应用": only unambiguous single-package connections qualify. */
fun singleAppPackage(conn: ConnectionUi): String? =
    conn.packageNames.filter { it.isNotBlank() }.distinct().singleOrNull()

/**
 * App label for the secondary line:
 * - 1 package: cached label (falls back to package name before background resolution finishes)
 * - multiple packages: "N 个应用" — never attributes a shared socket to one app
 * - no package evidence: "未知应用" — never guesses and never calls it direct just because unseen
 */
fun appSourceText(conn: ConnectionUi, labels: Map<String, String> = emptyMap()): String {
    val pkgs = conn.packageNames.filter { it.isNotBlank() }.distinct()
    return when (pkgs.size) {
        0 -> "未知应用"
        1 -> labels[pkgs[0]]?.takeIf { it.isNotBlank() } ?: pkgs[0]
        else -> "${pkgs.size} 个应用"
    }
}

/** Secondary line is always "应用 · 实际出口"; exit is the connection's own recorded exit. */
fun connectionSecondaryLine(appText: String, exitLabel: String): String = "$appText · $exitLabel"

/** Search matches app label, package name, target/domain/address and recorded exit / tags. */
fun connectionMatchesQuery(
    conn: ConnectionUi,
    labels: Map<String, String>,
    exitLabel: String,
    query: String,
): Boolean {
    val q = query.trim()
    if (q.isEmpty()) return true
    if (conn.destination.contains(q, ignoreCase = true) ||
        conn.domain.contains(q, ignoreCase = true) ||
        conn.destinationAddress.contains(q, ignoreCase = true) ||
        exitLabel.contains(q, ignoreCase = true) ||
        conn.outbound.contains(q, ignoreCase = true) ||
        conn.chain.any { it.contains(q, ignoreCase = true) }
    ) return true
    if (conn.packageNames.any { it.contains(q, ignoreCase = true) }) return true
    if (conn.packageNames.any { (labels[it] ?: "").contains(q, ignoreCase = true) }) return true
    return appSourceText(conn, labels).contains(q, ignoreCase = true)
}

/** Display-only filter state; never touches rules, per-app scope or kernel state. */
data class ConnectionFilterState(
    val query: String = "",
    val kind: Int = 0, // 0 all, 1 proxy, 2 direct, 3 reject (matches outboundKind)
    val onlyPackage: String? = null,
    /** v1.6.0: show only connections created after the latest in-session policy edit. */
    val onlyAfterEdit: Boolean = false,
    /** v2.0.0: optional filter by policy group or proxy chain tag in the connection chain. */
    val policyTag: String? = null,
) {
    val isActive: Boolean get() = query.isNotBlank() || kind != 0 || onlyPackage != null || onlyAfterEdit || !policyTag.isNullOrBlank()
    fun cleared(): ConnectionFilterState = ConnectionFilterState()
}

/** Filtering and closing operate on the full snapshot. Only rendering is capped. */
internal class ActiveSelection(val matches: List<ConnectionUi>) {
    val visible = matches.take(ConnectionStore.MAX_DISPLAY_ACTIVE)
}

/**
 * Applies display filters while preserving the incoming list order (no row reordering/jumping).
 * [kindOf] and [exitLabel] come from the single event-based outbound helpers so filters and labels agree.
 */
fun filterConnections(
    list: List<ConnectionUi>,
    state: ConnectionFilterState,
    labels: Map<String, String>,
    kindOf: (ConnectionUi) -> Int,
    exitLabel: (ConnectionUi) -> String,
    editGenerationFor: ((ConnectionUi) -> Int?)? = null,
): List<ConnectionUi> {
    if (!state.isActive) return list
    val query = state.query.trim()
    val pTag = state.policyTag?.takeIf { it.isNotBlank() }
    return list.filter { conn ->
        val passAfterEdit = if (!state.onlyAfterEdit) true else {
            val gen = editGenerationFor?.invoke(conn)
            gen != null && conn.sessionGeneration >= gen
        }
        val passPolicy = pTag == null || conn.outbound == pTag || conn.chain.any { it == pTag }
        passAfterEdit &&
            passPolicy &&
            (state.onlyPackage == null || singleAppPackage(conn) == state.onlyPackage) &&
            (state.kind == 0 || kindOf(conn) == state.kind) &&
            (query.isEmpty() || connectionMatchesQuery(conn, labels, exitLabel(conn), query))
    }
}
