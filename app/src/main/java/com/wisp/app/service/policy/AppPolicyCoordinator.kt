package com.wisp.app.service.policy

import com.wisp.app.data.PolicyStore
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.APP_FOLLOW
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProfilePolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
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
    private val owner: CoroutineScope,
    private val mutex: Mutex = Mutex(),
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
        fun canAssign(packageName: String): Boolean
        fun isCurrent(profileId: String): Boolean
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

    suspend fun setAppPolicy(
        profileId: String,
        packageName: String,
        rawTarget: String?,
        shownConfig: WispConfig? = null,
        requireCurrent: Boolean = false,
    ): Outcome = submit {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return@submit Outcome(false, message = "应用包名无效")
        val target = rawTarget?.trim()?.takeIf { it.isNotEmpty() && it != APP_FOLLOW }
        edit(profileId, shownConfig, requireCurrent, pkg, target)
    }

    suspend fun resetAll(profileId: String, shownConfig: WispConfig? = null): Outcome = submit {
        edit(profileId, shownConfig, false, null, null)
    }

    // The application owns the transaction. Closing a sheet cancels only its wait.
    private suspend fun submit(block: suspend () -> Outcome): Outcome = owner.async {
        try {
            mutex.withLock { block() }
        } catch (e: CancellationException) {
            if (!isActive) throw e
            Outcome(false, message = "连接已变化，请重试")
        } catch (_: Exception) {
            Outcome(false, message = "应用分流保存失败，请重试")
        }
    }.await()

    private suspend fun edit(
        profileId: String,
        shownConfig: WispConfig?,
        requireCurrent: Boolean,
        pkg: String?,
        target: String?,
    ): Outcome {
        val config = host.loadConfig(profileId) ?: return Outcome(false, message = "配置已删除或不可读")
        if (config.id != profileId || (shownConfig != null && config != shownConfig) ||
            (requireCurrent && !host.isCurrent(profileId))
        ) return Outcome(false, message = "配置已变化，请重新选择")
        if (pkg != null && target != null) {
            if (!host.canAssign(pkg)) return Outcome(false, message = "应用已不可用")
            validateTarget(config, target)?.let { return Outcome(false, message = it) }
        }

        val current = policyStore.policyFor(profileId)
        val old = current.appPolicies
        val next = when {
            pkg == null -> emptyMap()
            target == null -> old - pkg
            else -> old + (pkg to target)
        }
        if (old == next) return Outcome(true)
        val affected = if (pkg == null) old.keys else setOf(pkg)
        val ctx = host.activeContext()
        if (ctx == null || !ctx.isRuleMode || ctx.profileId != profileId) {
            if (!policyStore.replaceAppPolicies(profileId, old, next)) return Outcome(false, message = "应用分流保存失败")
            host.log("已保存应用分流，规则模式下生效", false)
            return Outcome(true)
        }

        var wrote = false
        val generation = runCatching {
            host.applyCandidate(ctx.epoch, profileId, affected, current.copy(appPolicies = next)) {
                check(host.activeContext() == ctx && host.loadConfig(profileId) == config)
                check(!requireCurrent || host.isCurrent(profileId))
                check(pkg == null || target == null || host.canAssign(pkg))
                check(policyStore.replaceAppPolicies(profileId, old, next))
                wrote = true
            }
        }.getOrNull()
        if (generation == null) {
            if (wrote && !withContext(NonCancellable) { policyStore.replaceAppPolicies(profileId, next, old) }) {
                host.log("应用分流未能恢复，请核对当前策略", true)
                return Outcome(false, message = "恢复失败，请核对当前策略")
            }
            return Outcome(false, message = "分流未应用，请核对当前配置")
        }
        host.log(if (pkg == null) "已恢复 ${affected.size} 个应用跟随规则" else "已应用分流：$pkg → ${target ?: "跟随规则"}", false)
        return Outcome(true, appliedLive = true, appliedGeneration = generation)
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
}
