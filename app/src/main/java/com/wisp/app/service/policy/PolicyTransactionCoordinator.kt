package com.wisp.app.service.policy

import com.wisp.app.data.PolicyState
import com.wisp.app.data.PolicyStore
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.APP_FOLLOW
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.AuditFixAction
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyAuditIssue
import com.wisp.core.policy.PolicyScope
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
 * Unified transactional coordinator for all two-tier policy edits (v0.8.0):
 * - Cross-profile GLOBAL rules & app policies (abstract targets only: DIRECT / REJECT / PROXY)
 * - Per-profile overrides (higher precedence than GLOBAL; may bind to profile nodes/groups)
 * - Personal rules (upsert, toggle, delete, reorder, promote-to-global, batch commit)
 * - Ad blocking toggles & lists
 * - One-tap fixes for [PolicyAuditIssue]
 *
 * Shares the session gate mutex so edits serialize cleanly with connects, reloads and switches,
 * soft-reload atomically in live RULE mode, and roll back via CAS if the kernel rejects.
 */
class PolicyTransactionCoordinator(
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
        fun canAssignApp(packageName: String): Boolean
        fun isCurrent(profileId: String): Boolean
        suspend fun loadConfig(profileId: String): WispConfig?
        suspend fun applyCandidate(
            epoch: Long,
            profileId: String,
            affectedPackages: Set<String>,
            candidateState: PolicyState,
            commit: suspend () -> Unit,
        ): Int?
        fun log(message: String, isWarning: Boolean)
    }

    /**
     * Sets an app policy in either [PolicyScope.GLOBAL] (cross-profile, abstract targets) or
     * [PolicyScope.PROFILE] (current profile override / node or group binding).
     *
     * When [scope] is GLOBAL and [rawTarget] is a node/group, automatically narrows to PROFILE.
     * When setting a GLOBAL target (or restoring global follow), clears any conflicting profile override.
     * When setting PROFILE follow while a GLOBAL override exists, records explicit APP_FOLLOW in profile.
     */
    suspend fun setAppPolicy(
        profileId: String,
        packageName: String,
        rawTarget: String?,
        scope: PolicyScope,
        shownConfig: WispConfig? = null,
        requireCurrent: Boolean = false,
    ): Outcome = submit {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return@submit Outcome(false, message = "应用包名无效")
        val target = rawTarget?.trim()?.takeIf { it.isNotEmpty() && it != APP_FOLLOW }
        val effectiveScope = if (target != null && !PolicyTargets.isGlobalAllowed(target)) {
            PolicyScope.PROFILE
        } else scope

        val config = host.loadConfig(profileId) ?: return@submit Outcome(false, message = "配置已删除或不可读")
        if (config.id != profileId || (shownConfig != null && config != shownConfig) ||
            (requireCurrent && !host.isCurrent(profileId))
        ) return@submit Outcome(false, message = "配置已变化，请重新选择")
        if (target != null) {
            if (!host.canAssignApp(pkg)) return@submit Outcome(false, message = "应用已不可用")
            validateTarget(config, target, effectiveScope)?.let { return@submit Outcome(false, message = it) }
        }

        val logText = when (effectiveScope) {
            PolicyScope.GLOBAL -> if (target == null) "已恢复通用应用分流：$pkg → 跟随规则" else "已设置通用应用分流：$pkg → $target"
            PolicyScope.PROFILE -> if (target == null) "已设置仅当前配置：$pkg → 跟随规则" else "已设置当前配置应用分流：$pkg → $target"
        }
        mutateAndApply(profileId, config, requireCurrent, setOf(pkg), logText) { old ->
            val prof = old.policyFor(profileId)
            when (effectiveScope) {
                PolicyScope.GLOBAL -> {
                    val nextGlobalApps = if (target == null) old.global.appPolicies - pkg else old.global.appPolicies + (pkg to target)
                    // Clear any per-profile override for this app so the global change takes effect immediately.
                    val nextProfApps = prof.appPolicies - pkg
                    val nextProfiles = if (nextProfApps == prof.appPolicies) old.profiles
                    else old.profiles + (profileId to prof.copy(appPolicies = nextProfApps))
                    old.copy(global = old.global.copy(appPolicies = nextGlobalApps), profiles = nextProfiles)
                }
                PolicyScope.PROFILE -> {
                    val hasGlobal = pkg in old.global.appPolicies
                    val nextProfApps = when {
                        target != null -> prof.appPolicies + (pkg to target)
                        hasGlobal -> prof.appPolicies + (pkg to APP_FOLLOW)
                        else -> prof.appPolicies - pkg
                    }
                    old.copy(profiles = old.profiles + (profileId to prof.copy(appPolicies = nextProfApps)))
                }
            }
        }
    }

    /** Promotes a profile-scoped abstract app policy to cross-profile GLOBAL tier. */
    suspend fun promoteAppPolicyToGlobal(profileId: String, packageName: String): Outcome = submit {
        val pkg = packageName.trim()
        val config = host.loadConfig(profileId) ?: return@submit Outcome(false, message = "配置已删除或不可读")
        val old = policyStore.current()
        val raw = old.policyFor(profileId).appPolicies[pkg]
            ?: return@submit Outcome(false, message = "该应用没有当前配置专属策略")
        if (!PolicyTargets.isGlobalAllowed(raw)) {
            return@submit Outcome(false, message = "指定节点或策略组仅支持当前配置，无法设为通用")
        }
        mutateAndApply(profileId, config, false, setOf(pkg), "已将 $pkg 应用分流设为通用") { st ->
            val prof = st.policyFor(profileId)
            st.copy(
                global = st.global.copy(appPolicies = st.global.appPolicies + (pkg to raw)),
                profiles = st.profiles + (profileId to prof.copy(appPolicies = prof.appPolicies - pkg)),
            )
        }
    }

    /** Upserts a personal rule in [scope] (moves between tiers if [fromScope] differs from [scope]). */
    suspend fun upsertPersonalRule(
        profileId: String,
        rule: PersonalRule,
        scope: PolicyScope,
        fromScope: PolicyScope? = null,
        first: Boolean = false,
    ): Outcome = submit {
        val config = host.loadConfig(profileId) ?: return@submit Outcome(false, message = "配置已删除或不可读")
        val effectiveScope = if (!PolicyTargets.isGlobalAllowed(rule.target)) PolicyScope.PROFILE else scope
        validateTarget(config, rule.target, effectiveScope)?.let { return@submit Outcome(false, message = it) }

        mutateAndApply(profileId, config, false, emptySet(), "已保存${if (effectiveScope == PolicyScope.GLOBAL) "通用" else "当前配置"}规则：${rule.value}") { st ->
            var nextGlobal = st.global.personalRules
            var nextProf = st.policyFor(profileId).personalRules
            if (fromScope != null && fromScope != effectiveScope) {
                if (fromScope == PolicyScope.GLOBAL) nextGlobal = nextGlobal.filterNot { it.id == rule.id }
                else nextProf = nextProf.filterNot { it.id == rule.id }
            }
            fun upsertList(list: List<PersonalRule>): List<PersonalRule> {
                val m = list.toMutableList()
                val idx = m.indexOfFirst { it.id == rule.id }
                if (idx >= 0) m[idx] = rule else if (first) m.add(0, rule) else m += rule
                return m
            }
            if (effectiveScope == PolicyScope.GLOBAL) nextGlobal = upsertList(nextGlobal) else nextProf = upsertList(nextProf)
            st.copy(
                global = st.global.copy(personalRules = nextGlobal),
                profiles = st.profiles + (profileId to st.policyFor(profileId).copy(personalRules = nextProf)),
            )
        }
    }

    suspend fun togglePersonalRule(profileId: String, scope: PolicyScope, ruleId: String): Outcome = submit {
        val config = host.loadConfig(profileId) ?: return@submit Outcome(false, message = "配置已删除或不可读")
        mutateAndApply(profileId, config, false, emptySet(), "已切换个人规则状态") { st ->
            if (scope == PolicyScope.GLOBAL) {
                val list = st.global.personalRules.map { if (it.id == ruleId) it.copy(enabled = !it.enabled) else it }
                st.copy(global = st.global.copy(personalRules = list))
            } else {
                val prof = st.policyFor(profileId)
                val list = prof.personalRules.map { if (it.id == ruleId) it.copy(enabled = !it.enabled) else it }
                st.copy(profiles = st.profiles + (profileId to prof.copy(personalRules = list)))
            }
        }
    }

    suspend fun deletePersonalRule(profileId: String, scope: PolicyScope, ruleId: String): Outcome = submit {
        val config = host.loadConfig(profileId) ?: return@submit Outcome(false, message = "配置已删除或不可读")
        mutateAndApply(profileId, config, false, emptySet(), "已删除个人规则") { st ->
            if (scope == PolicyScope.GLOBAL) {
                st.copy(global = st.global.copy(personalRules = st.global.personalRules.filterNot { it.id == ruleId }))
            } else {
                val prof = st.policyFor(profileId)
                st.copy(profiles = st.profiles + (profileId to prof.copy(personalRules = prof.personalRules.filterNot { it.id == ruleId })))
            }
        }
    }

    /** Promotes a profile personal rule (with abstract target) to GLOBAL tier in one atomic commit. */
    suspend fun promoteRuleToGlobal(profileId: String, ruleId: String): Outcome = submit {
        val config = host.loadConfig(profileId) ?: return@submit Outcome(false, message = "配置已删除或不可读")
        val rule = policyStore.policyFor(profileId).personalRules.firstOrNull { it.id == ruleId }
            ?: return@submit Outcome(false, message = "规则不存在")
        if (!PolicyTargets.isGlobalAllowed(rule.target)) {
            return@submit Outcome(false, message = "指定节点或策略组的规则仅适用于当前配置")
        }
        mutateAndApply(profileId, config, false, emptySet(), "已将规则「${rule.value}」设为通用") { st ->
            val prof = st.policyFor(profileId)
            val nextProf = prof.personalRules.filterNot { it.id == ruleId }
            val nextGlobal = if (st.global.personalRules.any { it.id == ruleId }) {
                st.global.personalRules.map { if (it.id == ruleId) rule else it }
            } else listOf(rule) + st.global.personalRules
            st.copy(
                global = st.global.copy(personalRules = nextGlobal),
                profiles = st.profiles + (profileId to prof.copy(personalRules = nextProf)),
            )
        }
    }

    /** Commits batch rule edits (reordering, bulk enable/disable/delete/promote) in a single reload. */
    suspend fun commitRuleLists(
        profileId: String,
        nextGlobalRules: List<PersonalRule>,
        nextProfileRules: List<PersonalRule>,
    ): Outcome = submit {
        val config = host.loadConfig(profileId) ?: return@submit Outcome(false, message = "配置已删除或不可读")
        for (r in nextGlobalRules) {
            validateTarget(config, r.target, PolicyScope.GLOBAL)?.let { return@submit Outcome(false, message = it) }
        }
        for (r in nextProfileRules) {
            validateTarget(config, r.target, PolicyScope.PROFILE)?.let { return@submit Outcome(false, message = it) }
        }
        mutateAndApply(profileId, config, false, emptySet(), "已应用批量规则修改") { st ->
            val prof = st.policyFor(profileId)
            st.copy(
                global = st.global.copy(personalRules = nextGlobalRules),
                profiles = st.profiles + (profileId to prof.copy(personalRules = nextProfileRules)),
            )
        }
    }

    /** Applies a single one-tap fix suggested by [com.wisp.core.policy.PolicyAuditor]. */
    suspend fun applyAuditFix(profileId: String, issue: PolicyAuditIssue): Outcome = submit {
        val action = issue.fixAction ?: return@submit Outcome(false, message = "此项不支持自动修复")
        val config = host.loadConfig(profileId) ?: return@submit Outcome(false, message = "配置已删除或不可读")
        val affected = setOfNotNull(issue.packageName)
        mutateAndApply(profileId, config, false, affected, "已修复规则异常：${issue.title}") { st ->
            val prof = st.policyFor(profileId)
            when (action) {
                AuditFixAction.DELETE_RULE -> {
                    val rid = issue.ruleId ?: return@mutateAndApply st
                    if (issue.scope == PolicyScope.GLOBAL) {
                        st.copy(global = st.global.copy(personalRules = st.global.personalRules.filterNot { it.id == rid }))
                    } else {
                        st.copy(profiles = st.profiles + (profileId to prof.copy(personalRules = prof.personalRules.filterNot { it.id == rid })))
                    }
                }
                AuditFixAction.MOVE_ABOVE -> {
                    val rid = issue.ruleId ?: return@mutateAndApply st
                    val anchorId = issue.relatedRuleId ?: return@mutateAndApply st
                    fun moveAbove(list: List<PersonalRule>): List<PersonalRule> {
                        val m = list.toMutableList()
                        val from = m.indexOfFirst { it.id == rid }
                        val to = m.indexOfFirst { it.id == anchorId }
                        if (from < 0 || to < 0 || from <= to) return list
                        val item = m.removeAt(from)
                        m.add(to, item)
                        return m
                    }
                    if (issue.scope == PolicyScope.GLOBAL) {
                        st.copy(global = st.global.copy(personalRules = moveAbove(st.global.personalRules)))
                    } else {
                        st.copy(profiles = st.profiles + (profileId to prof.copy(personalRules = moveAbove(prof.personalRules))))
                    }
                }
                AuditFixAction.REPOINT_DEFAULT_PROXY -> {
                    val rid = issue.ruleId
                    val pkg = issue.packageName
                    when {
                        rid != null -> {
                            val nextRules = prof.personalRules.map {
                                if (it.id == rid) it.copy(target = PolicyTargets.PROXY) else it
                            }
                            st.copy(profiles = st.profiles + (profileId to prof.copy(personalRules = nextRules)))
                        }
                        pkg != null -> {
                            st.copy(profiles = st.profiles + (profileId to prof.copy(appPolicies = prof.appPolicies + (pkg to PolicyTargets.PROXY))))
                        }
                        else -> st
                    }
                }
                AuditFixAction.REMOVE_PROFILE_APP -> {
                    val pkg = issue.packageName ?: return@mutateAndApply st
                    st.copy(profiles = st.profiles + (profileId to prof.copy(appPolicies = prof.appPolicies - pkg)))
                }
            }
        }
    }

    /** Atomically updates ad-blocking toggle or custom lists (soft-reloads in live RULE mode). */
    suspend fun updateAdSettings(profileId: String?, change: (AdSettings) -> AdSettings): Outcome = submit {
        val pid = profileId ?: host.activeContext()?.profileId
        val config = pid?.let { host.loadConfig(it) }
        val old = policyStore.current()
        val next = old.copy(adSettings = change(old.adSettings))
        if (next == old) return@submit Outcome(true)

        val ctx = host.activeContext()
        if (ctx == null || !ctx.isRuleMode || pid == null || ctx.profileId != pid || config == null) {
            if (!policyStore.replaceState(old, next)) return@submit Outcome(false, message = "广告拦截保存失败")
            host.log(if (next.adSettings.enabled) "已保存广告拦截设置（开启）" else "已保存广告拦截设置（关闭）", false)
            return@submit Outcome(true)
        }
        applyLiveSwap(ctx, pid, config, false, emptySet(), old, next, "已应用广告拦截设置")
    }

    /** Clears all app overrides (in either GLOBAL or PROFILE scope) transactionally. */
    suspend fun resetAllAppPolicies(profileId: String, includeGlobal: Boolean = true): Outcome = submit {
        val config = host.loadConfig(profileId) ?: return@submit Outcome(false, message = "配置已删除或不可读")
        val old = policyStore.current()
        val affected = buildSet {
            addAll(old.policyFor(profileId).appPolicies.keys)
            if (includeGlobal) addAll(old.global.appPolicies.keys)
        }
        if (affected.isEmpty()) return@submit Outcome(true)
        mutateAndApply(profileId, config, false, affected, "已恢复 ${affected.size} 个应用跟随规则") { st ->
            val prof = st.policyFor(profileId)
            st.copy(
                global = if (includeGlobal) st.global.copy(appPolicies = emptyMap()) else st.global,
                profiles = st.profiles + (profileId to prof.copy(appPolicies = emptyMap())),
            )
        }
    }

    private suspend fun mutateAndApply(
        profileId: String,
        config: WispConfig,
        requireCurrent: Boolean,
        affectedPackages: Set<String>,
        logMessage: String,
        transform: (PolicyState) -> PolicyState,
    ): Outcome {
        val old = policyStore.current()
        val next = transform(old)
        if (next == old) return Outcome(true)

        val ctx = host.activeContext()
        if (ctx == null || !ctx.isRuleMode || ctx.profileId != profileId) {
            if (!policyStore.replaceState(old, next)) return Outcome(false, message = "策略保存失败")
            host.log("$logMessage（规则模式下生效）", false)
            return Outcome(true)
        }
        return applyLiveSwap(ctx, profileId, config, requireCurrent, affectedPackages, old, next, logMessage)
    }

    private suspend fun applyLiveSwap(
        ctx: ActiveContext,
        profileId: String,
        config: WispConfig,
        requireCurrent: Boolean,
        affectedPackages: Set<String>,
        old: PolicyState,
        next: PolicyState,
        logMessage: String,
    ): Outcome {
        var wrote = false
        val generation = runCatching {
            host.applyCandidate(ctx.epoch, profileId, affectedPackages, next) {
                check(host.activeContext() == ctx && host.loadConfig(profileId) == config)
                check(!requireCurrent || host.isCurrent(profileId))
                check(policyStore.replaceState(old, next))
                wrote = true
            }
        }.getOrNull()
        if (generation == null) {
            if (wrote && !withContext(NonCancellable) { policyStore.replaceState(next, old) }) {
                host.log("策略回滚失败，请核对当前规则", true)
                return Outcome(false, message = "恢复失败，请核对当前规则")
            }
            return Outcome(false, message = "更改未应用到内核，已保留原策略")
        }
        host.log(logMessage, false)
        return Outcome(true, appliedLive = true, appliedGeneration = generation)
    }

    private suspend fun submit(block: suspend () -> Outcome): Outcome = owner.async {
        try {
            mutex.withLock { block() }
        } catch (e: CancellationException) {
            if (!isActive) throw e
            Outcome(false, message = "连接已变化，请重试")
        } catch (_: Exception) {
            Outcome(false, message = "策略保存失败，请重试")
        }
    }.await()

    private fun validateTarget(config: WispConfig, target: String, scope: PolicyScope): String? {
        if (!PolicyTargets.isValid(target)) return "分流目标无效"
        if (scope == PolicyScope.GLOBAL && !PolicyTargets.isGlobalAllowed(target)) {
            return "通用规则仅支持直连、默认代理或拒绝"
        }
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
