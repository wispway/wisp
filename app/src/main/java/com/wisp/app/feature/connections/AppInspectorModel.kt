package com.wisp.app.feature.connections

import com.wisp.app.service.ConnectionUi
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.EffectivePolicy

/**
 * Pure JVM, memory-only short-window app inspection engine (v1.2.0).
 * Never writes history to disk; aggregates one app's destinations, matched rule reasons,
 * outbound mix, and clean before/after comparisons after an in-place routing adjustment.
 */

data class ObservedTargetSummary(
    val host: String,
    val requestCount: Int,
    val activeCount: Int,
    val totalBytes: Long,
    val exitSummary: ExitSummary,
    val ruleReason: String,
    val primaryKind: Int, // 1 proxy, 2 direct, 3 reject, 0 unknown
    val sampleConnection: ConnectionUi,
)

data class RouteBreakdown(
    val totalRequests: Int = 0,
    val proxyCount: Int = 0,
    val directCount: Int = 0,
    val rejectCount: Int = 0,
    val unknownCount: Int = 0,
    val totalBytes: Long = 0L,
    val proxyBytes: Long = 0L,
    val directBytes: Long = 0L,
    val rejectBytes: Long = 0L,
) {
    val isEmpty: Boolean get() = totalRequests == 0
    val proxyFraction: Float get() = if (totalRequests <= 0) 0f else proxyCount.toFloat() / totalRequests
    val directFraction: Float get() = if (totalRequests <= 0) 0f else directCount.toFloat() / totalRequests
    val rejectFraction: Float get() = if (totalRequests <= 0) 0f else rejectCount.toFloat() / totalRequests
}

data class AppInspectionReport(
    val packageName: String,
    val startedAtMs: Long,
    val hasAdjustment: Boolean,
    val overall: RouteBreakdown,
    val beforeBreakdown: RouteBreakdown,
    val afterBreakdown: RouteBreakdown,
    val beforeTargets: List<ObservedTargetSummary>,
    val afterTargets: List<ObservedTargetSummary>,
    val activeOldConnectionIds: List<String>,
)

class AppInspectionCollector(
    val packageName: String,
    val startedAtMs: Long,
    initialPolicyGen: Int? = null,
) {
    private val observed = LinkedHashMap<String, ConnectionUi>()
    var policyChangedAtGen: Int? = initialPolicyGen
        private set

    fun markPolicyAdjusted(newGeneration: Int) {
        policyChangedAtGen = newGeneration
    }

    fun clear() {
        observed.clear()
        policyChangedAtGen = null
    }

    /** Ingests a live snapshot; retains flows created during observation or active during observation. */
    fun ingest(allActive: List<ConnectionUi>, recentClosed: List<ConnectionUi>) {
        fun accept(conn: ConnectionUi) {
            if (singleAppPackage(conn) != packageName) return
            val key = "${conn.id}#${conn.createdAtMs}"
            if (key in observed || conn.isActive || conn.createdAtMs >= startedAtMs) {
                observed[key] = conn
            }
        }
        for (c in allActive) accept(c)
        for (c in recentClosed) accept(c)
    }

    fun buildReport(
        config: WispConfig?,
        appliedPolicy: EffectivePolicy?,
        activeMode: ProxyMode?,
        labels: Map<String, String> = emptyMap(),
        customRuleSetNames: Map<String, String> = emptyMap(),
    ): AppInspectionReport {
        val all = observed.values.toList()
        val cutGen = policyChangedAtGen
        val (beforeList, afterList) = if (cutGen != null) {
            all.partition { it.sessionGeneration < cutGen }
        } else {
            all to emptyList()
        }
        val activeOldIds = if (cutGen != null) {
            beforeList.filter { it.isActive }.map { it.id }
        } else {
            all.filter { it.isActive }.map { it.id }
        }
        val beforeBreakdown = breakdownOf(beforeList, config)
        val afterBreakdown = breakdownOf(afterList, config)
        val overall = breakdownOf(all, config)
        val beforeTargets = aggregateTargets(
            beforeList, config, appliedPolicy, activeMode, labels, customRuleSetNames,
            isPreChange = cutGen != null,
        )
        val afterTargets = aggregateTargets(
            afterList, config, appliedPolicy, activeMode, labels, customRuleSetNames,
            isPreChange = false,
        )
        return AppInspectionReport(
            packageName = packageName,
            startedAtMs = startedAtMs,
            hasAdjustment = cutGen != null,
            overall = overall,
            beforeBreakdown = beforeBreakdown,
            afterBreakdown = afterBreakdown,
            beforeTargets = beforeTargets,
            afterTargets = afterTargets,
            activeOldConnectionIds = activeOldIds,
        )
    }

    private fun breakdownOf(list: List<ConnectionUi>, config: WispConfig?): RouteBreakdown {
        if (list.isEmpty()) return RouteBreakdown()
        var proxy = 0
        var direct = 0
        var reject = 0
        var unknown = 0
        var proxyBytes = 0L
        var directBytes = 0L
        var rejectBytes = 0L
        var totalBytes = 0L
        for (c in list) {
            val bytes = (c.upload + c.download).coerceAtLeast(0L)
            totalBytes += bytes
            when (recordedExit(config, c).kind) {
                1 -> { proxy++; proxyBytes += bytes }
                2 -> { direct++; directBytes += bytes }
                3 -> { reject++; rejectBytes += bytes }
                else -> unknown++
            }
        }
        return RouteBreakdown(
            totalRequests = list.size,
            proxyCount = proxy,
            directCount = direct,
            rejectCount = reject,
            unknownCount = unknown,
            totalBytes = totalBytes,
            proxyBytes = proxyBytes,
            directBytes = directBytes,
            rejectBytes = rejectBytes,
        )
    }

    private fun aggregateTargets(
        list: List<ConnectionUi>,
        config: WispConfig?,
        appliedPolicy: EffectivePolicy?,
        activeMode: ProxyMode?,
        labels: Map<String, String>,
        customRuleSetNames: Map<String, String>,
        isPreChange: Boolean,
    ): List<ObservedTargetSummary> {
        if (list.isEmpty()) return emptyList()
        val grouped = LinkedHashMap<String, MutableList<ConnectionUi>>()
        for (c in list) {
            val host = c.domain.trim().ifBlank {
                c.destination.substringBefore(':').ifBlank { c.destination }
            }
            grouped.getOrPut(host) { mutableListOf() } += c
        }
        return grouped.map { (host, conns) ->
            val sorted = conns.sortedByDescending { it.createdAtMs }
            val sample = sorted.first()
            val exitSummary = summarizeExits(conns, config)
            val reason = if (isPreChange) {
                previousRuleReason(sample).summary
            } else {
                translateRuleReason(sample, config, appliedPolicy, activeMode, labels, customRuleSetNames).summary
            }
            val primaryKind = exitSummary.distinctExits.firstOrNull()?.kind ?: 0
            ObservedTargetSummary(
                host = host,
                requestCount = conns.size,
                activeCount = conns.count { it.isActive },
                totalBytes = conns.sumOf { (it.upload + it.download).coerceAtLeast(0L) },
                exitSummary = exitSummary,
                ruleReason = reason,
                primaryKind = primaryKind,
                sampleConnection = sample,
            )
        }.sortedWith(
            compareByDescending<ObservedTargetSummary> { it.activeCount > 0 }
                .thenByDescending { it.requestCount }
                .thenByDescending { it.totalBytes },
        )
    }
}
