package com.wisp.app.service.policy

import com.wisp.app.data.PolicyStore
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.APP_FOLLOW
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProfilePolicy
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Transactional per-app policy editor shared by the connections page and the rules sheet
 * (PRD §3.9, CONTRACT §14.2).
 *
 * - Re-validates source profile, package name and target existence against the latest config.
 * - In live RULE mode for the running profile: compiles and activates on the alternate runtime
 *   slot before committing to [PolicyStore], rolling back on failure.
 * - Offline, in GLOBAL/DIRECT mode, or on a non-running profile: saves to [PolicyStore] without
 *   implicitly starting VPN, switching modes or altering VPN scope.
 */
class AppPolicyCoordinator(
    private val policyStore: PolicyStore,
    private val host: Host,
) {
    data class ActiveContext(
        val epoch: Long,
        val profileId: String,
        val isRuleMode: Boolean,
    )

    data class Outcome(
        val ok: Boolean,
        val appliedLive: Boolean = false,
        val appliedGeneration: Int? = null,
        val message: String? = null,
    )

    interface Host {
        fun activeContext(): ActiveContext?
        suspend fun loadConfig(profileId: String): WispConfig?
        /**
         * Activates [candidatePolicy] for [profileId], running [commit] only after kernel reload
         * succeeds. Returns the new in-session connection generation on success, or null on failure.
         */
        suspend fun applyCandidate(
            epoch: Long,
            profileId: String,
            affectedPackages: Set<String>,
            candidatePolicy: ProfilePolicy,
            commit: suspend () -> Unit,
        ): Int?
        fun log(message: String, isWarning: Boolean)
    }

    private val mutex = Mutex()

    suspend fun setAppPolicy(
        profileId: String,
        packageName: String,
        rawTarget: String?,
    ): Outcome = mutex.withLock {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return@withLock Outcome(false, message = "应用包名无效")

        val config = host.loadConfig(profileId)
            ?: return@withLock Outcome(false, message = "配置已删除或不可读")

        val target = rawTarget?.trim()?.takeIf { it.isNotEmpty() && it != APP_FOLLOW }
        if (target != null) {
            val invalid = validateTarget(config, target)
            if (invalid != null) return@withLock Outcome(false, message = invalid)
        }

        val current = policyStore.policyFor(profileId)
        val existing = current.appPolicies[pkg]
        if (existing == target) {
            return@withLock Outcome(true, appliedLive = false)
        }

        val nextMap = current.appPolicies.toMutableMap().apply {
            if (target == null) remove(pkg) else put(pkg, target)
        }
        val candidate = current.copy(appPolicies = nextMap)

        val ctx = host.activeContext()
        val liveForCurrent = ctx != null && ctx.isRuleMode && ctx.profileId == profileId
        if (!liveForCurrent) {
            val saved = policyStore.setAppPolicy(profileId, pkg, target)
            if (!saved) return@withLock Outcome(false, message = "应用分流保存失败")
            host.log("已保存应用分流：$pkg → ${target ?: "跟随规则"}（待规则模式连接生效）", false)
            return@withLock Outcome(true, appliedLive = false)
        }

        val prevPolicy = current
        var wrote = false
        val newGen = runCatching {
            host.applyCandidate(ctx!!.epoch, profileId, setOf(pkg), candidate) {
                check(policyStore.setAppPolicy(profileId, pkg, target)) { "应用分流写入存储失败" }
                wrote = true
            }
        }.getOrNull()

        if (newGen == null) {
            if (wrote) restoreAppPolicies(profileId, prevPolicy)
            return@withLock Outcome(false, message = "内核未能应用更改，已保留原策略")
        }
        host.log("已应用应用分流：$pkg → ${target ?: "跟随规则"}", false)
        Outcome(true, appliedLive = true, appliedGeneration = newGen)
    }

    suspend fun resetAll(profileId: String): Outcome = mutex.withLock {
        val config = host.loadConfig(profileId)
            ?: return@withLock Outcome(false, message = "配置已删除或不可读")
        val current = policyStore.policyFor(profileId)
        if (current.appPolicies.isEmpty()) return@withLock Outcome(true, appliedLive = false)

        val affected = current.appPolicies.keys.toSet()
        val candidate = current.copy(appPolicies = emptyMap())
        val ctx = host.activeContext()
        val liveForCurrent = ctx != null && ctx.isRuleMode && ctx.profileId == profileId
        if (!liveForCurrent) {
            val saved = policyStore.resetAppPolicies(profileId)
            if (!saved) return@withLock Outcome(false, message = "恢复跟随保存失败")
            host.log("已清除 ${config.name} 的全部应用分流（待规则模式连接生效）", false)
            return@withLock Outcome(true, appliedLive = false)
        }

        val prevPolicy = current
        var wrote = false
        val newGen = runCatching {
            host.applyCandidate(ctx!!.epoch, profileId, affected, candidate) {
                check(policyStore.resetAppPolicies(profileId)) { "恢复跟随写入存储失败" }
                wrote = true
            }
        }.getOrNull()

        if (newGen == null) {
            if (wrote) restoreAppPolicies(profileId, prevPolicy)
            return@withLock Outcome(false, message = "内核未能应用更改，已保留原策略")
        }
        host.log("已恢复 ${affected.size} 个应用为跟随规则", false)
        Outcome(true, appliedLive = true, appliedGeneration = newGen)
    }

    private fun validateTarget(config: WispConfig, target: String): String? {
        if (!PolicyTargets.isValid(target)) return "分流目标无效"
        return when {
            target == Targets.DIRECT || target == Targets.REJECT || target == PolicyTargets.PROXY -> null
            target.startsWith("NODE:") -> {
                val id = target.removePrefix("NODE:")
                if (config.nodes.any { it.id == id }) null else "所选节点已不存在，请重新选择"
            }
            target.startsWith("GROUP:") -> {
                val id = target.removePrefix("GROUP:")
                if (config.groups.any { it.id == id }) null else "所选策略组已不存在，请重新选择"
            }
            else -> "分流目标无效"
        }
    }

    private suspend fun restoreAppPolicies(profileId: String, snapshot: ProfilePolicy) = withContext(NonCancellable) {
        val current = policyStore.policyFor(profileId)
        val keys = (current.appPolicies.keys + snapshot.appPolicies.keys).distinct()
        var ok = true
        for (k in keys) {
            val want = snapshot.appPolicies[k]
            if (current.appPolicies[k] != want) {
                if (!policyStore.setAppPolicy(profileId, k, want)) ok = false
            }
        }
        if (!ok) host.log("应用分流回滚失败", true)
    }
}
