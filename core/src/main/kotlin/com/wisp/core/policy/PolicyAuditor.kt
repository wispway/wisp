package com.wisp.core.policy

import com.wisp.core.model.RuleTypes
import com.wisp.core.model.WispConfig

enum class AuditIssueKind {
    INVALID_TARGET,
    DUPLICATE_RULE,
    SHADOWED_RULE,
    REDUNDANT_APP_POLICY,
}

enum class AuditFixAction {
    DELETE_RULE,
    MOVE_ABOVE,
    REPOINT_DEFAULT_PROXY,
    REMOVE_PROFILE_APP,
}

data class PolicyAuditIssue(
    val id: String,
    val kind: AuditIssueKind,
    val scope: PolicyScope,
    val ruleId: String? = null,
    val relatedRuleId: String? = null,
    val packageName: String? = null,
    val title: String,
    val reason: String,
    val fixAction: AuditFixAction? = null,
    val fixLabel: String? = null,
)

/**
 * Pure JVM static policy auditor (v0.8.0).
 * Reports only concrete, evidenced defects (invalid targets, exact duplicates, strictly shadowed
 * dead rules, and redundant profile app overrides); returns an empty list when policies are healthy.
 */
object PolicyAuditor {
    private data class ScopedRule(val scope: PolicyScope, val rule: PersonalRule, val normValue: String, val ip: IpPrefix?)

    fun audit(
        config: WispConfig,
        profilePolicy: ProfilePolicy,
        globalPolicy: ProfilePolicy,
        attachedNodes: AttachedNodeResolution = AttachedNodeResolution(),
        customGroups: List<CustomGroupDef> = emptyList(),
        proxyChains: List<ProxyChainDef> = emptyList(),
        proxyChainResolution: ProxyChainResolution? = null,
    ): List<PolicyAuditIssue> {
        val evalConfig = AttachedNodeResolver.injectOutbounds(config, attachedNodes)
        val activeCustomGroupIds = customGroups.filter { it.enabled }.mapTo(HashSet()) { it.id }
        val activeChainIds = proxyChains.filter { it.enabled }.mapTo(HashSet()) { it.id }
        val issues = mutableListOf<PolicyAuditIssue>()

        fun chainUnavailableReason(chainId: String): String? {
            if (chainId !in activeChainIds) return "链式代理已删除或停用"
            val resolved = proxyChainResolution?.byId(chainId)
            if (resolved != null && !resolved.available) {
                return resolved.unavailableReason ?: "链式代理节点或前置不可用"
            }
            return null
        }

        fun targetMissing(raw: String): Boolean = when {
            raw.startsWith("NODE:") -> evalConfig.nodes.none { it.id == raw.removePrefix("NODE:") }
            raw.startsWith("GROUP:") -> {
                val id = raw.removePrefix("GROUP:")
                evalConfig.groups.none { it.id == id } && id !in activeCustomGroupIds
            }
            raw.startsWith("CHAIN:") -> chainUnavailableReason(raw.removePrefix("CHAIN:")) != null
            else -> false
        }

        fun missingReason(raw: String, isApp: Boolean): String {
            if (raw.startsWith("CHAIN:")) {
                val cid = raw.removePrefix("CHAIN:")
                val reason = chainUnavailableReason(cid) ?: "链式代理已删除或停用"
                val chainDef = proxyChains.firstOrNull { it.id == cid }
                val tail = if (chainDef?.onMissing == AttachedMissingPolicy.REJECT) {
                    "当前已按防泄漏策略拒绝连接"
                } else {
                    "当前回退默认代理"
                }
                return if (isApp) "应用指向的链式代理不可用（$reason），$tail"
                else "指向的链式代理不可用（$reason），$tail"
            }
            val tag = raw.removePrefix("NODE:")
            val missingAttached = attachedNodes.missing.firstOrNull { it.outboundTag == tag }
            if (missingAttached != null) {
                val tail = if (missingAttached.ref.onMissing == AttachedMissingPolicy.REJECT) {
                    "当前已按防泄漏策略拒绝连接"
                } else {
                    "当前安全回退默认代理"
                }
                return "附加节点「${missingAttached.label}」已失效（${missingAttached.reason}），$tail"
            }
            return if (isApp) "应用指定的节点或策略组已不存在，当前回退默认代理"
            else "指向的节点或策略组已不存在，当前回退默认代理"
        }

        // 1. Invalid node/group/attached-node/custom-group targets in profile and global policies.
        for (rule in profilePolicy.personalRules) {
            if (targetMissing(rule.target)) {
                issues += PolicyAuditIssue(
                    id = "inv-rule-${rule.id}",
                    kind = AuditIssueKind.INVALID_TARGET,
                    scope = PolicyScope.PROFILE,
                    ruleId = rule.id,
                    title = rule.displayTitle(),
                    reason = missingReason(rule.target, isApp = false),
                    fixAction = AuditFixAction.REPOINT_DEFAULT_PROXY,
                    fixLabel = "改为默认代理",
                )
            }
        }
        for (rule in globalPolicy.personalRules) {
            if ((PolicyTargets.isCustomGroup(rule.target) || PolicyTargets.isChain(rule.target)) && targetMissing(rule.target)) {
                issues += PolicyAuditIssue(
                    id = "inv-grule-${rule.id}",
                    kind = AuditIssueKind.INVALID_TARGET,
                    scope = PolicyScope.GLOBAL,
                    ruleId = rule.id,
                    title = rule.displayTitle(),
                    reason = if (PolicyTargets.isChain(rule.target)) "指向的链式代理已删除或停用，当前回退默认代理"
                    else "指向的自定义策略组已删除或停用，当前回退默认代理",
                    fixAction = AuditFixAction.REPOINT_DEFAULT_PROXY,
                    fixLabel = "改为默认代理",
                )
            }
        }
        for ((pkg, target) in globalPolicy.appPolicies.entries.sortedBy { it.key }) {
            if ((PolicyTargets.isCustomGroup(target) || PolicyTargets.isChain(target)) && targetMissing(target)) {
                issues += PolicyAuditIssue(
                    id = "inv-gapp-$pkg",
                    kind = AuditIssueKind.INVALID_TARGET,
                    scope = PolicyScope.GLOBAL,
                    packageName = pkg,
                    title = pkg,
                    reason = if (PolicyTargets.isChain(target)) "应用指向的链式代理已删除或停用，当前回退默认代理"
                    else "应用指向的自定义策略组已删除或停用，当前回退默认代理",
                    fixAction = AuditFixAction.REPOINT_DEFAULT_PROXY,
                    fixLabel = "改为默认代理",
                )
            }
        }
        for ((pkg, target) in profilePolicy.appPolicies.entries.sortedBy { it.key }) {
            if (target == APP_FOLLOW || target.isBlank()) {
                if (pkg !in globalPolicy.appPolicies) {
                    issues += PolicyAuditIssue(
                        id = "red-app-follow-$pkg",
                        kind = AuditIssueKind.REDUNDANT_APP_POLICY,
                        scope = PolicyScope.PROFILE,
                        packageName = pkg,
                        title = pkg,
                        reason = "无需覆盖，通用策略已为跟随规则",
                        fixAction = AuditFixAction.REMOVE_PROFILE_APP,
                        fixLabel = "清理",
                    )
                }
                continue
            }
            if (targetMissing(target)) {
                issues += PolicyAuditIssue(
                    id = "inv-app-$pkg",
                    kind = AuditIssueKind.INVALID_TARGET,
                    scope = PolicyScope.PROFILE,
                    packageName = pkg,
                    title = pkg,
                    reason = missingReason(target, isApp = true),
                    fixAction = AuditFixAction.REPOINT_DEFAULT_PROXY,
                    fixLabel = "改为默认代理",
                )
            } else if (globalPolicy.appPolicies[pkg] == target) {
                issues += PolicyAuditIssue(
                    id = "red-app-$pkg",
                    kind = AuditIssueKind.REDUNDANT_APP_POLICY,
                    scope = PolicyScope.PROFILE,
                    packageName = pkg,
                    title = pkg,
                    reason = "与通用应用分流相同，可删除当前配置重复项",
                    fixAction = AuditFixAction.REMOVE_PROFILE_APP,
                    fixLabel = "清理重复",
                )
            }
        }

        // 2. Duplicate and strictly shadowed enabled personal rules in effective evaluation order.
        val ordered = buildList {
            for (r in profilePolicy.personalRules) {
                if (r.enabled && PolicyEngine.personalCondition(r) != null) add(toScoped(PolicyScope.PROFILE, r))
            }
            for (r in globalPolicy.personalRules) {
                if (r.enabled && PolicyTargets.isGlobalAllowed(r.target) && PolicyEngine.personalCondition(r) != null) {
                    add(toScoped(PolicyScope.GLOBAL, r))
                }
            }
        }
        val flaggedRuleIds = HashSet<String>()

        for (i in ordered.indices) {
            val cur = ordered[i]
            if (cur.rule.id in flaggedRuleIds) continue
            for (j in 0 until i) {
                val earlier = ordered[j]
                if (isExactDuplicate(earlier, cur)) {
                    flaggedRuleIds += cur.rule.id
                    val sameScope = earlier.scope == cur.scope
                    val redundantProfileCopy = earlier.scope == PolicyScope.PROFILE &&
                        cur.scope == PolicyScope.GLOBAL &&
                        earlier.rule.target == cur.rule.target &&
                        (j + 1 until i).none { k ->
                            val between = ordered[k]
                            between.rule.target != cur.rule.target && mayOverlap(between, cur)
                        }
                    issues += if (redundantProfileCopy) {
                        PolicyAuditIssue(
                            id = "dup-prof-${earlier.rule.id}",
                            kind = AuditIssueKind.DUPLICATE_RULE,
                            scope = PolicyScope.PROFILE,
                            ruleId = earlier.rule.id,
                            relatedRuleId = cur.rule.id,
                            title = earlier.rule.value,
                            reason = "与通用规则完全相同，可清理当前配置重复项",
                            fixAction = AuditFixAction.DELETE_RULE,
                            fixLabel = "清理重复",
                        )
                    } else {
                        PolicyAuditIssue(
                            id = "dup-${cur.rule.id}",
                            kind = AuditIssueKind.DUPLICATE_RULE,
                            scope = cur.scope,
                            ruleId = cur.rule.id,
                            relatedRuleId = earlier.rule.id,
                            title = cur.rule.value,
                            reason = when {
                                !sameScope -> "此配置优先使用当前规则，其他配置仍可使用通用规则"
                                earlier.rule.target != cur.rule.target -> "匹配条件相同但去向不同，优先使用上方规则"
                                else -> "与上方规则完全重复，永远不会命中"
                            },
                            fixAction = if (sameScope) AuditFixAction.DELETE_RULE else null,
                            fixLabel = if (sameScope) "删除重复" else null,
                        )
                    }
                    break
                }
                if (strictlySubsumes(earlier, cur)) {
                    flaggedRuleIds += cur.rule.id
                    val sameScope = earlier.scope == cur.scope
                    val sameTarget = earlier.rule.target == cur.rule.target
                    val (fix, label) = when {
                        sameScope && sameTarget -> AuditFixAction.DELETE_RULE to "删除冗余"
                        sameScope && !sameTarget -> AuditFixAction.MOVE_ABOVE to "移至上方"
                        else -> null to null
                    }
                    issues += PolicyAuditIssue(
                        id = "shd-${cur.rule.id}",
                        kind = AuditIssueKind.SHADOWED_RULE,
                        scope = cur.scope,
                        ruleId = cur.rule.id,
                        relatedRuleId = earlier.rule.id,
                        title = cur.rule.value,
                        reason = if (sameScope) "被上方「${earlier.rule.value}」完全遮蔽，不会生效"
                        else "在当前配置中被「${earlier.rule.value}」优先覆盖",
                        fixAction = fix,
                        fixLabel = label,
                    )
                    break
                }
            }
        }
        return issues
    }

    fun summaryText(issues: List<PolicyAuditIssue>): String? {
        if (issues.isEmpty()) return null
        val invalid = issues.count { it.kind == AuditIssueKind.INVALID_TARGET }
        val dup = issues.count { it.kind == AuditIssueKind.DUPLICATE_RULE || it.kind == AuditIssueKind.REDUNDANT_APP_POLICY }
        val shadowed = issues.count { it.kind == AuditIssueKind.SHADOWED_RULE }
        val parts = buildList {
            if (invalid > 0) add("$invalid 失效")
            if (dup > 0) add("$dup 重复")
            if (shadowed > 0) add("$shadowed 被遮蔽")
        }
        return "发现 ${issues.size} 项规则异常（${parts.joinToString(" · ")}）"
    }

    private fun toScoped(scope: PolicyScope, rule: PersonalRule): ScopedRule {
        val norm = when (rule.type) {
            RuleTypes.DOMAIN, RuleTypes.DOMAIN_SUFFIX -> normalizeDomain(rule.value)
            RuleTypes.DOMAIN_KEYWORD -> rule.value.trim().lowercase()
            RuleTypes.IP_CIDR, RuleTypes.IP_CIDR6 -> IpPrefix.parse(rule.value)?.text ?: rule.value.trim().lowercase()
            RuleTypes.COMPOSITE -> rule.composite?.let { CompositeRuleHelper.normalize(it) }
                ?.let { CompositeRuleHelper.canonicalSignature(it) } ?: rule.value.trim().lowercase()
            else -> rule.value.trim().lowercase()
        }
        val ip = if (rule.type == RuleTypes.IP_CIDR || rule.type == RuleTypes.IP_CIDR6) IpPrefix.parse(rule.value) else null
        return ScopedRule(scope, rule, norm, ip)
    }

    private fun isExactDuplicate(a: ScopedRule, b: ScopedRule): Boolean {
        val typeA = if (a.rule.type == RuleTypes.IP_CIDR6) RuleTypes.IP_CIDR else a.rule.type
        val typeB = if (b.rule.type == RuleTypes.IP_CIDR6) RuleTypes.IP_CIDR else b.rule.type
        return typeA == typeB && a.normValue == b.normValue
    }

    // Removing the higher-priority copy is safe only when no intervening rule can redirect it.
    // A resolved domain can also match an IP rule; two partial keywords may coexist in a host.
    private fun mayOverlap(a: ScopedRule, b: ScopedRule): Boolean = when {
        a.rule.type == RuleTypes.COMPOSITE || b.rule.type == RuleTypes.COMPOSITE -> true
        a.ip != null && b.ip != null -> a.ip.subsumes(b.ip) || b.ip.subsumes(a.ip)
        a.ip != null || b.ip != null -> true
        a.rule.type == RuleTypes.DOMAIN -> isExactDuplicate(a, b) || strictlySubsumes(b, a)
        b.rule.type == RuleTypes.DOMAIN -> strictlySubsumes(a, b)
        a.rule.type == RuleTypes.DOMAIN_KEYWORD || b.rule.type == RuleTypes.DOMAIN_KEYWORD -> true
        else -> isExactDuplicate(a, b) || strictlySubsumes(a, b) || strictlySubsumes(b, a)
    }

    private fun strictlySubsumes(earlier: ScopedRule, later: ScopedRule): Boolean {
        if (earlier.rule.type == RuleTypes.COMPOSITE || later.rule.type == RuleTypes.COMPOSITE) return false
        return when (earlier.rule.type) {
            RuleTypes.DOMAIN_SUFFIX -> when (later.rule.type) {
                RuleTypes.DOMAIN -> later.normValue == earlier.normValue || later.normValue.endsWith(".${earlier.normValue}")
                RuleTypes.DOMAIN_SUFFIX -> later.normValue.endsWith(".${earlier.normValue}")
                else -> false
            }
            RuleTypes.DOMAIN_KEYWORD -> when (later.rule.type) {
                RuleTypes.DOMAIN, RuleTypes.DOMAIN_SUFFIX, RuleTypes.DOMAIN_KEYWORD ->
                    earlier.normValue.isNotEmpty() && later.normValue.contains(earlier.normValue)
                else -> false
            }
            RuleTypes.IP_CIDR, RuleTypes.IP_CIDR6 ->
                earlier.ip != null && later.ip != null && earlier.ip.subsumes(later.ip)
            else -> false
        }
    }
}
