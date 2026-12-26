package com.wisp.app.service.health

import com.wisp.app.feature.connections.recordedExit
import com.wisp.app.feature.connections.singleAppPackage
import com.wisp.app.service.ConnectionUi
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.PolicyTarget
import com.wisp.core.policy.PolicyTargetKind
import com.wisp.core.policy.PolicyTargets
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class VerificationScopeKind {
    APP,
    DOMAIN,
}

enum class VerificationStatus {
    WAITING,
    VERIFIED,
    STALE_REMAINING,
    MISMATCHED,
}

/**
 * Pure in-memory post-edit verification watch (v1.7.0):
 * Tracks one recently edited app or domain rule in the current session so Connections can
 * clearly distinguish (a) verified new connections, (b) lingering pre-edit long connections
 * (1-tap close!), and (c) genuine post-edit mismatches.
 */
data class RoutingVerificationWatch(
    val profileId: String,
    val kind: VerificationScopeKind,
    val targetKey: String,
    val displayName: String,
    val expectedRawTarget: String,
    val expectedLabel: String,
    val appliedGen: Int,
    val createdAtMs: Long = System.currentTimeMillis(),
    val domainRuleType: String = RuleTypes.DOMAIN,
)

data class RoutingVerificationSummary(
    val watch: RoutingVerificationWatch,
    val status: VerificationStatus,
    val matchedNewCount: Int,
    val mismatchedNewCount: Int,
    val stalePreEdit: List<ConnectionUi>,
    val actualMismatchExit: String?,
    val headline: String,
    val detail: String?,
)

object RoutingVerificationEvaluator {
    fun evaluate(
        watch: RoutingVerificationWatch,
        activeConns: List<ConnectionUi>,
        recentConns: List<ConnectionUi>,
        config: WispConfig?,
    ): RoutingVerificationSummary {
        val matchingActive = activeConns.filter { matchesScope(it, watch) }
        val matchingRecent = recentConns.filter { matchesScope(it, watch) }
        val allMatching = matchingActive + matchingRecent

        val expectedTarget = parseExpectedTarget(watch.expectedRawTarget)
        val stalePreEdit = matchingActive.filter { conn ->
            conn.sessionGeneration < watch.appliedGen &&
                (expectedTarget == null || !matchesExpectedExit(conn, expectedTarget, config))
        }
        val postEdit = allMatching.filter { it.sessionGeneration >= watch.appliedGen }

        if (expectedTarget == null) {
            // Follow-rules reset: verify once any fresh connection appears or stale connections exist.
            return when {
                postEdit.isNotEmpty() && stalePreEdit.isEmpty() -> RoutingVerificationSummary(
                    watch = watch,
                    status = VerificationStatus.VERIFIED,
                    matchedNewCount = postEdit.size,
                    mismatchedNewCount = 0,
                    stalePreEdit = emptyList(),
                    actualMismatchExit = null,
                    headline = "已恢复规则分流  新连接 ${postEdit.size}",
                    detail = null,
                )
                stalePreEdit.isNotEmpty() -> RoutingVerificationSummary(
                    watch = watch,
                    status = VerificationStatus.STALE_REMAINING,
                    matchedNewCount = postEdit.size,
                    mismatchedNewCount = 0,
                    stalePreEdit = stalePreEdit,
                    actualMismatchExit = null,
                    headline = "${watch.displayName} 仍有 ${stalePreEdit.size} 条旧连接",
                    detail = "断开旧连接后立即按新策略生效",
                )
                else -> RoutingVerificationSummary(
                    watch = watch,
                    status = VerificationStatus.WAITING,
                    matchedNewCount = 0,
                    mismatchedNewCount = 0,
                    stalePreEdit = emptyList(),
                    actualMismatchExit = null,
                    headline = "${watch.displayName} 已设为${watch.expectedLabel}",
                    detail = "产生新连接后自动校验",
                )
            }
        }

        val (matchedNew, mismatchedNew) = postEdit.filter { recordedExit(config, it).kind != 0 }
            .partition { matchesExpectedExit(it, expectedTarget, config) }

        return when {
            mismatchedNew.isNotEmpty() -> {
                val actualExit = recordedExit(config, mismatchedNew.first()).label.ifBlank { "其他出口" }
                RoutingVerificationSummary(
                    watch = watch,
                    status = VerificationStatus.MISMATCHED,
                    matchedNewCount = matchedNew.size,
                    mismatchedNewCount = mismatchedNew.size,
                    stalePreEdit = stalePreEdit,
                    actualMismatchExit = actualExit,
                    headline = "${watch.displayName} 有 ${mismatchedNew.size} 条新连接走了 $actualExit",
                    detail = "预期 ${watch.expectedLabel}，可能命中更高优先级规则",
                )
            }
            stalePreEdit.isNotEmpty() && matchedNew.isNotEmpty() -> RoutingVerificationSummary(
                watch = watch,
                status = VerificationStatus.STALE_REMAINING,
                matchedNewCount = matchedNew.size,
                mismatchedNewCount = 0,
                stalePreEdit = stalePreEdit,
                actualMismatchExit = null,
                headline = "新连接已走${watch.expectedLabel}，仍有 ${stalePreEdit.size} 条旧连接",
                detail = "断开旧连接即可彻底切到新线路",
            )
            stalePreEdit.isNotEmpty() -> RoutingVerificationSummary(
                watch = watch,
                status = VerificationStatus.STALE_REMAINING,
                matchedNewCount = 0,
                mismatchedNewCount = 0,
                stalePreEdit = stalePreEdit,
                actualMismatchExit = null,
                headline = "${watch.displayName} 仍有 ${stalePreEdit.size} 条旧连接",
                detail = "断开旧连接后将立即走${watch.expectedLabel}",
            )
            matchedNew.isNotEmpty() -> RoutingVerificationSummary(
                watch = watch,
                status = VerificationStatus.VERIFIED,
                matchedNewCount = matchedNew.size,
                mismatchedNewCount = 0,
                stalePreEdit = emptyList(),
                actualMismatchExit = null,
                headline = "${watch.displayName} 已走${watch.expectedLabel}  新连接 ${matchedNew.size}",
                detail = null,
            )
            else -> RoutingVerificationSummary(
                watch = watch,
                status = VerificationStatus.WAITING,
                matchedNewCount = 0,
                mismatchedNewCount = 0,
                stalePreEdit = emptyList(),
                actualMismatchExit = null,
                headline = "${watch.displayName} 已设为${watch.expectedLabel}",
                detail = "产生新连接后自动校验出口",
            )
        }
    }

    private fun matchesScope(conn: ConnectionUi, watch: RoutingVerificationWatch): Boolean = when (watch.kind) {
        VerificationScopeKind.APP -> singleAppPackage(conn) == watch.targetKey
        VerificationScopeKind.DOMAIN -> {
            val want = watch.targetKey.trim().lowercase().trimEnd('.')
            val rawHost = conn.domain.ifBlank { conn.destination.substringBefore(':') }
            val host = rawHost.trim().lowercase().trimEnd('.')
            want.isNotEmpty() && (host == want || (watch.domainRuleType == RuleTypes.DOMAIN_SUFFIX && host.endsWith(".$want")))
        }
    }

    private fun parseExpectedTarget(raw: String): PolicyTarget? = when {
        raw.isBlank() || raw == "FOLLOW" -> null
        raw == Targets.DIRECT -> PolicyTarget.DIRECT
        raw == Targets.REJECT -> PolicyTarget.REJECT
        raw == PolicyTargets.PROXY -> PolicyTarget.PROXY
        raw.startsWith("NODE:") -> PolicyTarget.node(raw.removePrefix("NODE:"))
        raw.startsWith("GROUP:") -> PolicyTarget.group(raw.removePrefix("GROUP:"))
        raw.startsWith("CHAIN:") -> PolicyTarget.chain(raw.removePrefix("CHAIN:"))
        else -> null
    }

    private fun matchesExpectedExit(
        conn: ConnectionUi,
        expected: PolicyTarget,
        config: WispConfig?,
    ): Boolean {
        val exit = recordedExit(config, conn)
        if (exit.kind == 0) return false
        return when (expected.kind) {
            PolicyTargetKind.DIRECT -> exit.kind == 2
            PolicyTargetKind.REJECT -> exit.kind == 3
            PolicyTargetKind.DEFAULT_PROXY -> {
                if (exit.kind != 1) return false
                val def = config?.defaultProxy
                def.isNullOrBlank() || conn.outbound == def || def in conn.chain
            }
            PolicyTargetKind.NODE -> exit.kind == 1 && (conn.outbound == expected.tag || expected.tag in conn.chain)
            PolicyTargetKind.GROUP -> exit.kind == 1 && (conn.outbound == expected.tag || expected.tag in conn.chain)
            PolicyTargetKind.CHAIN -> exit.kind == 1 && (conn.outbound == expected.tag || expected.tag in conn.chain)
        }
    }
}

/** In-memory holder for the active post-edit verification watch (never persisted to disk). */
class RoutingVerificationTracker {
    private val _watch = MutableStateFlow<RoutingVerificationWatch?>(null)
    val watch: StateFlow<RoutingVerificationWatch?> = _watch.asStateFlow()

    fun watchApp(
        profileId: String,
        packageName: String,
        appLabel: String,
        expectedRawTarget: String,
        expectedLabel: String,
        appliedGen: Int,
    ) {
        _watch.value = RoutingVerificationWatch(
            profileId = profileId,
            kind = VerificationScopeKind.APP,
            targetKey = packageName,
            displayName = appLabel.ifBlank { packageName },
            expectedRawTarget = expectedRawTarget,
            expectedLabel = expectedLabel,
            appliedGen = appliedGen,
        )
    }

    fun watchDomain(
        profileId: String,
        domain: String,
        expectedRawTarget: String,
        expectedLabel: String,
        appliedGen: Int,
        ruleType: String = RuleTypes.DOMAIN,
    ) {
        val clean = domain.trim().lowercase().trimEnd('.')
        if (clean.isEmpty()) return
        _watch.value = RoutingVerificationWatch(
            profileId = profileId,
            kind = VerificationScopeKind.DOMAIN,
            targetKey = clean,
            domainRuleType = ruleType,
            displayName = clean,
            expectedRawTarget = expectedRawTarget,
            expectedLabel = expectedLabel,
            appliedGen = appliedGen,
        )
    }

    fun clear() {
        _watch.value = null
    }

    fun clearIfProfileMismatch(profileId: String?) {
        val cur = _watch.value ?: return
        if (profileId == null || cur.profileId != profileId) _watch.value = null
    }
}
