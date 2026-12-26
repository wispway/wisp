package com.wisp.app.service.policy

import com.wisp.app.data.PolicyState
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.AttachedNodeResolution
import com.wisp.core.policy.AuditFixAction
import com.wisp.core.policy.PolicyAuditIssue
import com.wisp.core.policy.PolicyAuditor
import com.wisp.core.policy.PolicyScope
import com.wisp.core.policy.PolicyTargets

/** Re-check after each order change, but never persist or reload an intermediate draft. */
internal fun PolicyState.repairAll(
    config: WispConfig,
    initial: List<PolicyAuditIssue>,
    attached: AttachedNodeResolution,
): PolicyState {
    var draft = this
    var issues = initial
    while (true) {
        val issue = issues.firstOrNull { it.fixAction != null } ?: return draft
        val next = draft.repairOne(config.id, issue)
        check(next != draft)
        draft = next
        issues = PolicyAuditor.audit(config, draft.policyFor(config.id), draft.global, attached, draft.customGroups, draft.proxyChains)
    }
}

internal fun PolicyState.repairOne(profileId: String, issue: PolicyAuditIssue): PolicyState {
    val shared = issue.scope == PolicyScope.GLOBAL
    val tier = if (shared) global else policyFor(profileId)
    val rules = tier.personalRules
    val fixed = when (requireNotNull(issue.fixAction)) {
        AuditFixAction.DELETE_RULE -> tier.copy(personalRules = rules.filterNot { it.id == issue.ruleId })
        AuditFixAction.MOVE_ABOVE -> {
            val from = rules.indexOfFirst { it.id == issue.ruleId }
            val to = rules.indexOfFirst { it.id == issue.relatedRuleId }
            check(to in 0 until from)
            tier.copy(personalRules = rules.toMutableList().apply { add(to, removeAt(from)) })
        }
        AuditFixAction.REPOINT_DEFAULT_PROXY -> {
            val pkg = issue.packageName
            if (pkg != null) tier.copy(appPolicies = tier.appPolicies + (pkg to PolicyTargets.PROXY))
            else tier.copy(personalRules = rules.map {
                if (it.id == issue.ruleId) it.copy(target = PolicyTargets.PROXY) else it
            })
        }
        AuditFixAction.REMOVE_PROFILE_APP -> tier.copy(appPolicies = tier.appPolicies - requireNotNull(issue.packageName))
    }
    return if (shared) copy(global = fixed) else copy(profiles = profiles + (profileId to fixed))
}
