package com.wisp.app.service.policy

import com.wisp.app.data.CustomRuleSetService
import com.wisp.app.data.PolicyState
import com.wisp.app.data.PolicyStore
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.APP_FOLLOW
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.AttachedNodeRef
import com.wisp.core.policy.AttachedNodeResolution
import com.wisp.core.policy.CustomRuleSet
import com.wisp.core.policy.PolicyAuditor
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyAuditIssue
import com.wisp.core.policy.PolicyImportDecisions
import com.wisp.core.policy.PolicyImportPlan
import com.wisp.core.policy.PolicyImportSummary
import com.wisp.core.policy.PolicyScope
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.PolicyTransfer
import com.wisp.core.policy.ProfilePolicy
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
    private val ruleCache: CustomRuleSetService? = null,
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

    data class ImportOutcome(
        val ok: Boolean,
        val appliedLive: Boolean = false,
        val summary: PolicyImportSummary? = null,
        val message: String? = null,
    )

    interface Host {
        fun activeContext(): ActiveContext?
        fun canAssignApp(packageName: String): Boolean
        fun isCurrent(profileId: String): Boolean
        suspend fun loadConfig(profileId: String): WispConfig?
        suspend fun resolveAttached(
            profileId: String,
            refs: List<AttachedNodeRef>,
        ): AttachedNodeResolution = AttachedNodeResolution()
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
            val attached = host.resolveAttached(profileId, policyStore.attachedNodesFor(profileId))
            validateTarget(config, target, effectiveScope, attached)?.let { return@submit Outcome(false, message = it) }
        }

        val logText = when (effectiveScope) {
            PolicyScope.GLOBAL -> if (target == null) "已恢复通用应用分流：$pkg → 跟随规则" else "已设置通用应用分流：$pkg → $target"
            PolicyScope.PROFILE -> if (target == null) "已设置仅当前配置：$pkg → 跟随规则" else "已设置当前配置应用分流：$pkg → $target"
        }
        mutateAndApply(profileId, config, requireCurrent, setOf(pkg), logText, assignApp = pkg.takeIf { target != null }) { old ->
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
        if (!host.canAssignApp(pkg)) return@submit Outcome(false, message = "应用已不可用")
        mutateAndApply(profileId, config, false, setOf(pkg), "已将 $pkg 应用分流设为通用", old, pkg) { st ->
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
        val old = policyStore.current()
        val previous = when (fromScope) {
            PolicyScope.GLOBAL -> old.global.personalRules
            PolicyScope.PROFILE -> old.policyFor(profileId).personalRules
            null -> emptyList()
        }.firstOrNull { it.id == rule.id }
        if (fromScope != null && previous == null) return@submit Outcome(false, message = "规则已变化，请重新打开")
        if (rule.type == com.wisp.core.model.RuleTypes.COMPOSITE) {
            val comp = rule.composite ?: return@submit Outcome(false, message = "组合规则缺少匹配条件")
            com.wisp.core.policy.CompositeRuleHelper.validate(comp)?.let { return@submit Outcome(false, message = it) }
        }
        if (effectiveScope != PolicyScope.PROFILE || rule.enabled || previous?.target != rule.target) {
            val attached = host.resolveAttached(profileId, old.policyFor(profileId).attachedNodes)
            validateTarget(config, rule.target, effectiveScope, attached)?.let { return@submit Outcome(false, message = it) }
        }

        mutateAndApply(profileId, config, false, emptySet(), "已保存${if (effectiveScope == PolicyScope.GLOBAL) "通用" else "当前配置"}规则：${rule.value}", old) { st ->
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

    /** Commits batch rule edits (reordering, bulk enable/disable/delete/promote) in a single reload. */
    suspend fun commitRuleLists(
        profileId: String,
        nextGlobalRules: List<PersonalRule>,
        nextProfileRules: List<PersonalRule>,
        original: PolicyState = policyStore.current(),
    ): Outcome = submit {
        val config = host.loadConfig(profileId) ?: return@submit Outcome(false, message = "配置已删除或不可读")
        val old = policyStore.current()
        val previous = old.policyFor(profileId).personalRules
        if (original.global.personalRules != old.global.personalRules || original.policyFor(profileId).personalRules != previous) {
            return@submit Outcome(false, message = "规则已变化，请重新打开管理页")
        }
        for (r in nextGlobalRules) {
            validateTarget(config, r.target, PolicyScope.GLOBAL)?.let { return@submit Outcome(false, message = it) }
        }
        // A subscription refresh may have removed a target. It must not block unrelated edits or disabling it.
        val attached = host.resolveAttached(profileId, old.policyFor(profileId).attachedNodes)
        val byId = previous.associateBy { it.id }
        for (r in nextProfileRules) {
            val prev = byId[r.id]
            if (prev == r || (prev?.target == r.target && !r.enabled)) continue
            validateTarget(config, r.target, PolicyScope.PROFILE, attached)?.let { return@submit Outcome(false, message = it) }
        }
        mutateAndApply(profileId, config, false, emptySet(), "已应用批量规则修改", old) { st ->
            val prof = st.policyFor(profileId)
            st.copy(
                global = st.global.copy(personalRules = nextGlobalRules),
                profiles = st.profiles + (profileId to prof.copy(personalRules = nextProfileRules)),
            )
        }
    }

    suspend fun applyAuditFix(profileId: String, issue: PolicyAuditIssue): Outcome =
        repair(profileId, listOf(issue), all = false)

    suspend fun applyAllAuditFixes(profileId: String, displayed: List<PolicyAuditIssue>): Outcome =
        repair(profileId, displayed, all = true)

    private suspend fun repair(profileId: String, displayed: List<PolicyAuditIssue>, all: Boolean): Outcome = submit {
        val config = host.loadConfig(profileId) ?: return@submit Outcome(false, message = "配置已删除或不可读")
        val old = policyStore.current()
        val profile = old.policyFor(profileId)
        val attached = host.resolveAttached(profileId, profile.attachedNodes)
        val next = withContext(Dispatchers.Default) {
            val current = PolicyAuditor.audit(config, profile, old.global, attached, old.customGroups, old.proxyChains)
            if (all && current != displayed) return@withContext null
            if (all) old.repairAll(config, current, attached)
            else displayed.single().takeIf { it in current && it.fixAction != null }?.let { old.repairOne(profileId, it) }
        } ?: return@submit Outcome(false, message = "规则已变化，请重新检查")
        val affected = displayed.mapNotNull { it.packageName }.toSet()
        mutateAndApply(profileId, config, false, affected, "已修复规则异常", old) { next }
    }

    /** Check the displayed snapshot under the same gate as subscription refreshes and deletes. */
    suspend fun setAttachedNodes(
        profileId: String,
        refs: List<AttachedNodeRef>,
        original: List<AttachedNodeRef> = policyStore.attachedNodesFor(profileId),
    ): Outcome = submit {
        val config = host.loadConfig(profileId) ?: return@submit Outcome(false, message = "配置已删除或不可读")
        val old = policyStore.current()
        if (old.policyFor(profileId).attachedNodes != original) {
            return@submit Outcome(false, message = "附加节点已变化，请重新选择")
        }
        val added = refs - original.toSet()
        val resolved = host.resolveAttached(profileId, added)
        if (resolved.resolved.size != added.size || resolved.resolved.any { item ->
                val shown = added.first { it.id == item.ref.id }
                shown.paramHash.isNotBlank() && shown.paramHash != item.ref.paramHash
            }
        ) return@submit Outcome(false, message = "来源节点已变化，请重新选择")
        val next = refs.map { resolved.updatedRefs[it.id] ?: it }
        if (next.distinctBy { it.id }.size != next.size || next.distinctBy { it.sourceProfileId to it.sourceNodeId }.size != next.size) {
            return@submit Outcome(false, message = "该节点已附加")
        }
        mutateAndApply(profileId, config, false, emptySet(), "已更新附加节点（${next.size} 个）", old) { st ->
            st.copy(profiles = st.profiles + (profileId to st.policyFor(profileId).copy(attachedNodes = next)))
        }
    }

    /**
     * Atomically repoints an existing attached node reference [refId] to [newNode] in [newSourceProfileId]
     * while preserving its stable `id` (`ext:<refId>`) and `onMissing` policy — zero rules or apps need rewriting (v1.7.0).
     */
    suspend fun rebindAttachedNode(
        profileId: String,
        refId: String,
        newSourceProfileId: String,
        newNode: com.wisp.core.model.Node,
        newSourceName: String,
        expectedRef: AttachedNodeRef,
    ): Outcome = submit {
        val config = host.loadConfig(profileId) ?: return@submit Outcome(false, message = "配置已删除或不可读")
        val old = policyStore.current()
        val currentRefs = old.policyFor(profileId).attachedNodes
        val currentRef = currentRefs.firstOrNull { it.id == refId }
            ?: return@submit Outcome(false, message = "附加节点已移除，请刷新后重试")
        if (currentRef != expectedRef) {
            return@submit Outcome(false, message = "附加节点已变化，请重新选择")
        }
        val rebound = com.wisp.core.policy.AttachedNodeLifecycle.rebind(
            ref = currentRef,
            newSourceProfileId = newSourceProfileId,
            newNode = newNode,
            newSourceName = newSourceName,
        )
        val duplicateOther = currentRefs.any {
            it.id != refId && it.sourceProfileId == rebound.sourceProfileId && it.sourceNodeId == rebound.sourceNodeId
        }
        if (duplicateOther) return@submit Outcome(false, message = "该节点已作为其他附加节点存在")
        val resolved = host.resolveAttached(profileId, listOf(rebound))
        if (resolved.resolved.size != 1 || resolved.resolved.single().ref.paramHash != rebound.paramHash) {
            return@submit Outcome(false, message = "目标来源节点已变化，请重新选择")
        }
        val finalRef = resolved.updatedRefs[refId] ?: rebound
        val nextRefs = currentRefs.map { if (it.id == refId) finalRef else it }
        mutateAndApply(profileId, config, false, emptySet(), "已将附加节点指向「${finalRef.cachedNodeName}」", old) { st ->
            st.copy(profiles = st.profiles + (profileId to st.policyFor(profileId).copy(attachedNodes = nextRefs)))
        }
    }

    /** Atomically updates an attached node's fail-closed / fallback behavior when missing (v1.7.0). */
    suspend fun setAttachedMissingPolicy(
        profileId: String,
        refId: String,
        policy: com.wisp.core.policy.AttachedMissingPolicy,
        expectedRef: AttachedNodeRef,
    ): Outcome = submit {
        val config = host.loadConfig(profileId) ?: return@submit Outcome(false, message = "配置已删除或不可读")
        val old = policyStore.current()
        val currentRefs = old.policyFor(profileId).attachedNodes
        val currentRef = currentRefs.firstOrNull { it.id == refId }
            ?: return@submit Outcome(false, message = "附加节点已移除")
        if (currentRef != expectedRef) return@submit Outcome(false, message = "附加节点已变化，请重试")
        if (currentRef.onMissing == policy) return@submit Outcome(true)
        val nextRefs = currentRefs.map { if (it.id == refId) it.copy(onMissing = policy) else it }
        val desc = if (policy == com.wisp.core.policy.AttachedMissingPolicy.REJECT) "失效时拒绝连接" else "失效时回退默认代理"
        mutateAndApply(profileId, config, false, emptySet(), "已更新附加节点策略：$desc", old) { st ->
            st.copy(profiles = st.profiles + (profileId to st.policyFor(profileId).copy(attachedNodes = nextRefs)))
        }
    }

    /**
     * Removes attached reference [refId] and atomically repoints every rule and app policy referencing
     * `NODE:ext:<refId>` to [replacementTarget] (e.g. a host node/group or `PROXY`/`DIRECT`).
     */
    suspend fun migrateAndRemoveAttachedNode(
        profileId: String,
        refId: String,
        replacementTarget: String,
        expectedRef: AttachedNodeRef,
    ): Outcome = submit {
        val config = host.loadConfig(profileId) ?: return@submit Outcome(false, message = "配置已删除或不可读")
        val old = policyStore.current()
        val prof = old.policyFor(profileId)
        val currentRef = prof.attachedNodes.firstOrNull { it.id == refId }
            ?: return@submit Outcome(false, message = "附加节点已移除")
        if (currentRef != expectedRef) return@submit Outcome(false, message = "附加节点已变化，请重试")
        val remainingRefs = prof.attachedNodes.filterNot { it.id == refId }
        val attached = host.resolveAttached(profileId, remainingRefs)
        validateTarget(config, replacementTarget, PolicyScope.PROFILE, attached)?.let {
            return@submit Outcome(false, message = it)
        }
        val oldTarget = currentRef.policyTarget
        val affectedApps = prof.appPolicies.filterValues { it == oldTarget }.keys
        mutateAndApply(profileId, config, false, affectedApps, "已迁移并移除附加节点", old) { st ->
            val p = st.policyFor(profileId)
            val nextRules = p.personalRules.map { r -> if (r.target == oldTarget) r.copy(target = replacementTarget) else r }
            val nextApps = p.appPolicies.mapValues { (_, t) -> if (t == oldTarget) replacementTarget else t }
            st.copy(
                profiles = st.profiles + (profileId to p.copy(
                    attachedNodes = p.attachedNodes.filterNot { it.id == refId },
                    personalRules = nextRules,
                    appPolicies = nextApps,
                )),
            )
        }
    }

    /** Atomically updates ad-blocking toggle or custom lists (soft-reloads in live RULE mode). */
    suspend fun updateAdSettings(profileId: String?, change: (AdSettings) -> AdSettings): Outcome = submit {
        val old = policyStore.current()
        val next = old.copy(adSettings = change(old.adSettings))
        if (next == old) return@submit Outcome(true)
        val ctx = host.activeContext()
        if (ctx == null || !ctx.isRuleMode) {
            if (!policyStore.replaceState(old, next)) return@submit Outcome(false, message = "广告拦截保存失败")
            host.log("已保存广告拦截设置", false)
            return@submit Outcome(true)
        }
        // Ad settings are shared, even if the sheet was opened on another profile.
        val running = host.loadConfig(ctx.profileId) ?: return@submit Outcome(false, message = "运行配置不可读")
        applyLiveSwap(ctx, ctx.profileId, running, false, emptySet(), old, next, "已应用广告拦截设置", null)
    }

    /** Atomically upserts an independent remote rule-set (soft-reloads in live RULE mode when active). */
    suspend fun upsertCustomRuleSet(
        profileId: String?,
        ruleSet: CustomRuleSet,
        expected: CustomRuleSet? = null,
    ): Outcome = submit {
        val old = policyStore.current()
        val previous = old.customRuleSets.firstOrNull { it.id == ruleSet.id }
        if (previous != expected) return@submit Outcome(false, message = "规则集已变更，请重新打开")
        val effectiveScope = if (!PolicyTargets.isGlobalAllowed(ruleSet.target)) PolicyScope.PROFILE else ruleSet.scope
        val normalized = if (effectiveScope == PolicyScope.PROFILE && ruleSet.profileId == null && profileId != null) {
            ruleSet.copy(profileId = profileId)
        } else if (effectiveScope == PolicyScope.GLOBAL) {
            ruleSet.copy(profileId = null)
        } else ruleSet

        val boundId = normalized.profileId ?: profileId
        if (boundId != null) {
            val config = host.loadConfig(boundId)
            if (config != null) {
                validateTarget(config, normalized.target, effectiveScope)?.let { return@submit Outcome(false, message = it) }
            }
        } else if (!PolicyTargets.isGlobalAllowed(normalized.target)) {
            return@submit Outcome(false, message = "通用规则集仅支持直连、默认代理或拒绝")
        }

        val list = old.customRuleSets.toMutableList()
        val idx = list.indexOfFirst { it.id == normalized.id }
        if (idx >= 0) list[idx] = normalized else list += normalized
        val next = old.copy(customRuleSets = list)
        if (next == old) return@submit Outcome(true)
        val outcome = applyCustomRuleSetChange(old, next, "已保存外部规则集：${normalized.name}")
        if (outcome.ok && previous != null && previous.sha256 != normalized.sha256) {
            ruleCache?.discardReplacedCache(previous)
        }
        outcome
    }

    suspend fun toggleCustomRuleSet(ruleSetId: String): Outcome = submit {
        val old = policyStore.current()
        val existing = old.customRuleSets.firstOrNull { it.id == ruleSetId }
            ?: return@submit Outcome(false, message = "规则集不存在")
        val nextList = old.customRuleSets.map { if (it.id == ruleSetId) it.copy(enabled = !it.enabled) else it }
        val next = old.copy(customRuleSets = nextList)
        applyCustomRuleSetChange(old, next, "已切换外部规则集状态：${existing.name}")
    }

    suspend fun deleteCustomRuleSet(ruleSetId: String): Outcome = submit {
        val old = policyStore.current()
        val existing = old.customRuleSets.firstOrNull { it.id == ruleSetId } ?: return@submit Outcome(true)
        val next = old.copy(customRuleSets = old.customRuleSets.filterNot { it.id == ruleSetId })
        applyCustomRuleSetChange(old, next, "已删除外部规则集：${existing.name}")
    }

    private suspend fun applyCustomRuleSetChange(
        old: PolicyState,
        next: PolicyState,
        logMessage: String,
    ): Outcome {
        val ctx = host.activeContext()
        // Compare both scopes: moving a global set to a different profile can remove live rules.
        fun activeRules(state: PolicyState, profileId: String) = state.customRuleSets
            .filter { it.enabled && (it.profileId == null || it.profileId == profileId) }
            .map { it.copy(updatedAtMs = 0L, lastError = null, autoUpdate = false) }
        val affectsLive = ctx != null && ctx.isRuleMode && activeRules(old, ctx.profileId) != activeRules(next, ctx.profileId)
        if (!affectsLive) {
            if (!policyStore.replaceState(old, next)) return@applyCustomRuleSetChange Outcome(false, message = "规则集保存失败")
            host.log(logMessage, false)
            return Outcome(true)
        }
        val liveCtx = requireNotNull(ctx)
        val running = host.loadConfig(liveCtx.profileId) ?: return Outcome(false, message = "运行配置不可读")
        return applyLiveSwap(liveCtx, liveCtx.profileId, running, false, emptySet(), old, next, logMessage, null)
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

    /**
     * Atomically applies a reviewed [PolicyImportPlan] with [decisions] in a single transaction (v0.9.0):
     * - Verifies CAS snapshot [original] and target profile config [shownConfig] so concurrent edits cannot be clobbered.
     * - Re-validates every resolved node/group target and newly assigned installed app package inside the mutex.
     * - Performs at most ONE live soft reload in RULE mode; rolls back completely if the kernel rejects.
     */
    suspend fun importPolicy(
        plan: PolicyImportPlan,
        decisions: PolicyImportDecisions,
        original: PolicyState,
        shownConfig: WispConfig? = null,
    ): ImportOutcome = owner.async {
        try {
            mutex.withLock {
                val old = policyStore.current()
                if (old != original) {
                    return@withLock ImportOutcome(false, message = "策略在预览期间已变化，请重新导入确认")
                }
                if (plan.unsafeReplacement) {
                    return@withLock ImportOutcome(false, message = "备份有无效条目，请改用合并导入")
                }
                val targetProfileId = plan.targetProfileId
                val applyProfile = decisions.includeProfileSection && targetProfileId != null && plan.backup.profileSection != null
                val targetConfig = if (applyProfile) {
                    val fresh = host.loadConfig(targetProfileId!!)
                        ?: return@withLock ImportOutcome(false, message = "目标配置已删除或不可读，请重新检查")
                    if (fresh != shownConfig) {
                        return@withLock ImportOutcome(false, message = "当前配置在预览期间已更新，请重新导入确认")
                    }
                    fresh
                } else null

                val applied = PolicyTransfer.applyPlan(
                    plan = plan,
                    currentGlobal = old.global,
                    currentProfile = targetProfileId?.let { old.policyFor(it) },
                    currentAdSettings = old.adSettings,
                    decisions = decisions,
                    currentCustomGroups = old.customGroups,
                    currentServicePolicies = old.servicePolicies,
                    currentProxyChains = old.proxyChains,
                    idFactory = { "pr_" + UUID.randomUUID().toString().replace("-", "").take(10) },
                )

                val candidateGroupIds = (applied.nextCustomGroups ?: old.customGroups)
                    .filter { it.enabled }.mapTo(HashSet()) { it.id }
                val candidateChainIds = (applied.nextProxyChains ?: old.proxyChains)
                    .filter { it.enabled }.mapTo(HashSet()) { it.id }

                // Re-validate every global & profile target defensively before committing.
                for (r in applied.nextGlobal.personalRules) {
                    if (!PolicyTargets.isGlobalAllowed(r.target)) {
                        return@withLock ImportOutcome(false, message = "通用规则「${r.value}」目标无效")
                    }
                }
                for ((pkg, tgt) in applied.nextGlobal.appPolicies) {
                    if (!PolicyTargets.isGlobalAllowed(tgt)) {
                        return@withLock ImportOutcome(false, message = "通用应用分流「$pkg」目标无效")
                    }
                }
                val nextProf = applied.nextProfile
                if (nextProf != null && targetConfig != null) {
                    val attached = host.resolveAttached(targetConfig.id, nextProf.attachedNodes)
                    val prevRulesById = old.policyFor(targetConfig.id).personalRules.associateBy { it.id }
                    for (r in nextProf.personalRules) {
                        val prev = prevRulesById[r.id]
                        if (prev == r) continue
                        validateTarget(targetConfig, r.target, PolicyScope.PROFILE, attached, candidateGroupIds, candidateChainIds)?.let {
                            return@withLock ImportOutcome(false, message = "规则「${r.value}」：$it")
                        }
                    }
                    val prevApps = old.policyFor(targetConfig.id).appPolicies
                    for ((pkg, tgt) in nextProf.appPolicies) {
                        if (tgt == APP_FOLLOW || prevApps[pkg] == tgt) continue
                        validateTarget(targetConfig, tgt, PolicyScope.PROFILE, attached, candidateGroupIds, candidateChainIds)?.let {
                            return@withLock ImportOutcome(false, message = "应用分流「$pkg」：$it")
                        }
                    }
                }
                for (pkg in applied.newlyAssignedInstalledPackages) {
                    if (!host.canAssignApp(pkg)) {
                        return@withLock ImportOutcome(false, message = "应用「$pkg」已不可用，请重新导入确认")
                    }
                }

                val nextProfiles = if (nextProf != null && targetProfileId != null && nextProf != old.policyFor(targetProfileId)) {
                    old.profiles + (targetProfileId to nextProf)
                } else old.profiles
                val nextState = old.copy(
                    global = applied.nextGlobal,
                    profiles = nextProfiles,
                    adSettings = applied.nextAdSettings,
                    customGroups = applied.nextCustomGroups ?: old.customGroups,
                    servicePolicies = applied.nextServicePolicies ?: old.servicePolicies,
                    proxyChains = applied.nextProxyChains ?: old.proxyChains,
                )
                if (nextState == old) {
                    return@withLock ImportOutcome(true, appliedLive = false, summary = applied.summary)
                }

                val ctx = host.activeContext()
                val affectsRunning = ctx != null && ctx.isRuleMode && (
                    nextState.global != old.global ||
                        nextState.adSettings != old.adSettings ||
                        nextState.customGroups != old.customGroups ||
                        nextState.servicePolicies != old.servicePolicies ||
                        nextState.proxyChains != old.proxyChains ||
                        nextState.policyFor(ctx.profileId) != old.policyFor(ctx.profileId)
                    )
                if (!affectsRunning) {
                    if (!policyStore.replaceState(old, nextState)) {
                        return@withLock ImportOutcome(false, message = "策略保存失败，请重试")
                    }
                    host.log("已导入个人策略（${applied.summary.totalApplied} 项，规则模式下生效）", false)
                    return@withLock ImportOutcome(true, appliedLive = false, summary = applied.summary)
                }

                val liveCtx = requireNotNull(ctx)
                val runningConfig = host.loadConfig(liveCtx.profileId)
                    ?: return@withLock ImportOutcome(false, message = "运行配置不可读")
                var wrote = false
                val generation = runCatching {
                    host.applyCandidate(liveCtx.epoch, liveCtx.profileId, applied.affectedPackages, nextState) {
                        check(host.activeContext() == liveCtx && host.loadConfig(liveCtx.profileId) == runningConfig)
                        if (targetProfileId != null && targetConfig != null) {
                            check(host.loadConfig(targetProfileId) == targetConfig)
                        }
                        for (pkg in applied.newlyAssignedInstalledPackages) check(host.canAssignApp(pkg))
                        check(policyStore.replaceState(old, nextState))
                        wrote = true
                    }
                }.getOrNull()
                if (generation == null) {
                    if (wrote && !withContext(NonCancellable) { policyStore.replaceState(nextState, old) }) {
                        host.log("策略导入回滚失败，请核对当前规则", true)
                        return@withLock ImportOutcome(false, message = "恢复失败，请核对当前规则")
                    }
                    return@withLock ImportOutcome(false, message = "导入未应用到内核，已保留原策略")
                }
                host.log("已导入并应用个人策略（${applied.summary.totalApplied} 项）", false)
                ImportOutcome(true, appliedLive = true, summary = applied.summary)
            }
        } catch (e: CancellationException) {
            if (!isActive) throw e
            ImportOutcome(false, message = "连接已变化，请重试")
        } catch (_: Exception) {
            ImportOutcome(false, message = "策略导入失败，请重试")
        }
    }.await()

    private suspend fun mutateAndApply(
        profileId: String,
        config: WispConfig,
        requireCurrent: Boolean,
        affectedPackages: Set<String>,
        logMessage: String,
        old: PolicyState = policyStore.current(),
        assignApp: String? = null,
        transform: (PolicyState) -> PolicyState,
    ): Outcome {
        val next = transform(old)
        if (next == old) return Outcome(true)

        val ctx = host.activeContext()
        if (ctx == null || !ctx.isRuleMode || (ctx.profileId != profileId && old.global == next.global)) {
            if (!policyStore.replaceState(old, next)) return Outcome(false, message = "策略保存失败")
            host.log("$logMessage（规则模式下生效）", false)
            return Outcome(true)
        }
        return applyLiveSwap(ctx, profileId, config, requireCurrent, affectedPackages, old, next, logMessage, assignApp)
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
        assignApp: String?,
    ): Outcome {
        val running = if (ctx.profileId == profileId) config else host.loadConfig(ctx.profileId)
            ?: return Outcome(false, message = "运行配置不可读")
        var wrote = false
        val generation = runCatching {
            host.applyCandidate(ctx.epoch, ctx.profileId, affectedPackages, next) {
                check(host.activeContext() == ctx && host.loadConfig(profileId) == config)
                check(ctx.profileId == profileId || host.loadConfig(ctx.profileId) == running)
                check(!requireCurrent || host.isCurrent(profileId))
                check(assignApp == null || host.canAssignApp(assignApp))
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

    private fun validateTarget(
        config: WispConfig,
        target: String,
        scope: PolicyScope,
        attached: AttachedNodeResolution = AttachedNodeResolution(),
        activeCustomGroupIds: Set<String>? = null,
        activeChainIds: Set<String>? = null,
    ): String? {
        if (!PolicyTargets.isValid(target)) return "分流目标无效"
        if (scope == PolicyScope.GLOBAL && !PolicyTargets.isGlobalAllowed(target)) {
            return "通用规则仅支持直连、默认代理、拒绝、自建策略组或链式代理"
        }
        return when {
            target == Targets.DIRECT || target == Targets.REJECT || target == PolicyTargets.PROXY -> null
            target.startsWith("NODE:") -> {
                val id = target.removePrefix("NODE:")
                val valid = config.nodes.any { it.id == id } || attached.resolved.any { it.outboundTag == id }
                if (valid) null else "所选节点已不存在，请重新选择"
            }
            target.startsWith("GROUP:") -> {
                val id = target.removePrefix("GROUP:")
                val valid = config.groups.any { it.id == id } ||
                    (activeCustomGroupIds?.contains(id) ?: policyStore.customGroups().any { it.enabled && it.id == id })
                if (valid) null else "所选策略组已不存在，请重新选择"
            }
            target.startsWith("CHAIN:") -> {
                val id = target.removePrefix("CHAIN:")
                val valid = activeChainIds?.contains(id) ?: policyStore.proxyChains().any { it.enabled && it.id == id }
                if (valid) null else "所选链式代理已不存在，请重新选择"
            }
            else -> "分流目标无效"
        }
    }
}
