package com.wisp.core.convert

import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.DnsConfig
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.ProfileSource
import com.wisp.core.model.Reserved
import com.wisp.core.model.ResourceKind
import com.wisp.core.model.ResourceNeed
import com.wisp.core.model.ResourceUrls
import com.wisp.core.model.Rule
import com.wisp.core.model.RuleSet
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.parse.ImportContext
import com.wisp.core.model.ParseOutcome
import com.wisp.core.validate.Validator

/**
 * Shared completion for Clash and share-link imports (CONTRACT §3.3):
 * auto default group, auto g_auto, MATCH fallback and validation.
 */
object Normalizer {

    fun complete(
        ctx: ImportContext,
        rawNodes: List<com.wisp.core.model.Node>,
        inputGroups: List<Group>,
        inputRules: List<Rule>,
        ruleSets: List<RuleSet>,
        dns: DnsConfig,
        inputWarnings: List<Diagnostic>,
        inlineMeta: com.wisp.core.parse.SubscriptionInlineMeta? = null,
    ): ParseOutcome {
        val warnings = inputWarnings.toMutableList()
        val filtered = com.wisp.core.parse.SubscriptionIntelligence.extractPlaceholderNodesAndFilter(
            nodes = rawNodes,
            groups = inputGroups,
            sourceUrl = ctx.source.url,
            excludeKeywords = ctx.excludeKeywords,
            stripInfoNodes = ctx.stripInfoNodes,
            excludeRegex = ctx.excludeRegex,
            renameRules = ctx.renameRules,
        )
        val inlineNotices = buildList {
            addAll(filtered.notices)
            com.wisp.core.parse.SubscriptionIntelligence.noticesFromInlineMeta(inlineMeta).forEach { n ->
                if (none { it.text.equals(n.text, ignoreCase = true) }) add(n)
            }
        }
        val nodes = filtered.nodes
        if (nodes.isEmpty()) {
            val diag = when {
                filtered.placeholderNodesRemoved > 0 && filtered.keywordFilteredCount == 0 -> {
                    val firstNotice = inlineNotices.firstOrNull()?.text
                    val msg = if (!firstNotice.isNullOrBlank()) "订阅暂无可用节点  $firstNotice" else "订阅未包含可用节点"
                    Diagnostic(Codes.E_SUB_EMPTY_NODES, "subscription", msg, Diagnostic.SEV_ERROR)
                }
                filtered.keywordFilteredCount > 0 ->
                    Diagnostic(Codes.E_SUB_FILTERED, "nodes", "全部节点已被过滤关键词排除，请调整过滤条件", Diagnostic.SEV_ERROR)
                else ->
                    Diagnostic(Codes.E_SUB_EMPTY_NODES, "nodes", "订阅未包含可用节点", Diagnostic.SEV_ERROR)
            }
            return ParseOutcome.fail(
                listOf(diag),
                warnings,
                notices = inlineNotices,
                inlineMeta = inlineMeta,
                validFormatEmptyNodes = true,
            )
        }
        val groups = filtered.groups.toMutableList()
        val rules = inputRules.toMutableList()
        val nodeIds = nodes.map { it.id }.toSet()
        val ruleSetRefs = ruleSets.map { it.id }.toSet()

        // Clean group references iteratively until stable.
        var changed = true
        while (changed) {
            changed = false
            val existingGroupIds = groups.map { it.id }.toSet()
            val it = groups.iterator()
            while (it.hasNext()) {
                val g = it.next()
                val valid = g.members.filter { m ->
                    when (m) {
                        Targets.DIRECT -> g.type == GroupType.SELECT
                        Targets.REJECT -> false
                        else -> m in nodeIds || m in existingGroupIds
                    }
                }
                if (valid.size != g.members.size) {
                    settledMissing(g, g.members - valid.toSet(), warnings)
                    val cleaned = g.copy(members = valid.distinct())
                    if (cleaned.members.isEmpty()) {
                        warnings += Diagnostic(Codes.W_IMPORT_GROUP_EMPTY, "groups.${g.name}", "策略组「${g.name}」没有有效成员，已移除")
                        it.remove()
                        changed = true
                    } else {
                        val idx = groups.indexOf(g)
                        groups[idx] = cleaned
                        changed = true
                    }
                }
            }
            // Remove rules pointing to removed groups.
            val nowGroups = groups.map { it.id }.toSet()
            val rit = rules.iterator()
            while (rit.hasNext()) {
                val r = rit.next()
                if (r.type == RuleTypes.MATCH) continue
                val ok = when (r.target) {
                    Targets.DIRECT, Targets.REJECT -> true
                    else -> r.target in nodeIds || r.target in nowGroups
                }
                if (!ok) {
                    warnings += Diagnostic(Codes.W_IMPORT_TARGET_MISSING, "rules.${r.type}", "规则目标不存在，已跳过")
                    rit.remove()
                    changed = true
                }
            }
            // Rules referring to missing rule sets.
            val rrit = rules.iterator()
            while (rrit.hasNext()) {
                val r = rrit.next()
                if (r.type == RuleTypes.RULE_SET && (r.value ?: "") !in ruleSetRefs) {
                    warnings += Diagnostic(Codes.W_IMPORT_RULE_SOURCE_MISSING, "rules.${r.type}", "规则集引用不存在，已跳过")
                    rrit.remove()
                    changed = true
                }
            }
            // Drop invalid MATCH rules (only a single MATCH allowed and must be last).
            val matchIndexes = rules.withIndex().filter { it.value.type == RuleTypes.MATCH }.map { it.index }
            if (matchIndexes.isNotEmpty()) {
                val last = matchIndexes.last()
                val keep = rules.getOrNull(last)
                if (keep != null) {
                    val target = keep.target
                    val targetOk = target in nodeIds || target in nowGroups || target == Targets.DIRECT || target == Targets.REJECT
                    if (!targetOk) {
                        warnings += Diagnostic(Codes.W_IMPORT_TARGET_MISSING, "rules.MATCH", "兜底规则目标不存在，已丢弃并重新补齐")
                        rules.removeAt(last)
                        changed = true
                        continue
                    }
                    // Remove all rules after the first MATCH; the MATCH itself stays last.
                    if (last != rules.lastIndex) {
                        rules.subList(last + 1, rules.size).clear()
                        changed = true
                    }
                    if (matchIndexes.size > 1) {
                        val first = matchIndexes.first()
                        if (first != last) {
                            warnings += Diagnostic(Codes.W_IMPORT_AFTER_MATCH, "rules[${first + 1}]", "MATCH 之后的规则已忽略")
                            rules.subList(first + 1, rules.size).clear()
                            changed = true
                        }
                    }
                }
            }
        }

        // Step 2: default proxy selection / auto group creation.
        val nodeIdSet = nodes.map { it.id }.toSet()
        fun isPureProxy(id: String): Boolean {
            val g = groups.firstOrNull { it.id == id } ?: return false
            if (g.members.isEmpty()) return false
            return pureProxy(g.id, groups, nodeIdSet, mutableSetOf()) && !hasCycle(g.id, groups, mutableSetOf())
        }

        val matchIdx = rules.indexOfLast { it.type == RuleTypes.MATCH }
        var matchTarget: String? = rules.getOrNull(matchIdx)?.target
        if (matchTarget != null) {
            val ok = matchTarget in nodeIdSet || matchTarget == Targets.DIRECT || matchTarget == Targets.REJECT ||
                (matchTarget in groups.map { it.id } && groups.first { it.id == matchTarget }.let { !hasCycle(it.id, groups, mutableSetOf()) })
            if (!ok) matchTarget = null
        }

        var defaultProxy: String? = null
        if (matchTarget != null) {
            val g = groups.firstOrNull { it.id == matchTarget }
            if (g != null && g.type == GroupType.SELECT && isPureProxy(g.id)) defaultProxy = g.id
        }
        if (defaultProxy == null) {
            val originalGroupCount = groups.size
            val members = LinkedHashSet<String>()
            val preferred = matchTarget?.takeIf { t ->
                t in nodeIdSet || (t in groups.map { it.id } && t != Reserved.DEFAULT_GROUP && t != Reserved.AUTO_GROUP && isPureProxy(t))
            }
            if (preferred != null) members += preferred
            nodes.forEach { members += it.id }
            groups.filter { it.id != Reserved.DEFAULT_GROUP && it.id != Reserved.AUTO_GROUP && isPureProxy(it.id) }
                .forEach { members += it.id }
            if (originalGroupCount == 0 && nodes.size >= 2) {
                val auto = Group(
                    id = Reserved.AUTO_GROUP, name = "自动选择", type = GroupType.URL_TEST,
                    members = nodes.map { it.id }, intervalSec = 300, toleranceMs = 50,
                )
                groups += auto
                warnings += Diagnostic(Codes.W_IMPORT_GROUP_ADDED, "groups", "已自动补齐策略组「自动选择」")
                members += auto.id
            }
            val gDefault = Group(
                id = Reserved.DEFAULT_GROUP, name = "节点选择", type = GroupType.SELECT,
                members = members.toList(),
            )
            groups.add(0, gDefault)
            warnings += Diagnostic(Codes.W_IMPORT_GROUP_ADDED, "groups", "已自动补齐策略组「节点选择」")
            defaultProxy = gDefault.id
        }

        // Step 3: MATCH fallback only when missing. Record whether the input itself had a valid MATCH.
        val userMatch = rules.any { it.type == RuleTypes.MATCH }
        if (!userMatch) {
            rules += Rule(type = RuleTypes.MATCH, target = defaultProxy)
            warnings += Diagnostic(Codes.W_IMPORT_MATCH_ADDED, "rules", "缺少兜底规则，已补 MATCH → 默认代理")
        }

        // Renumber rule IDs sequentially.
        val finalRules = rules.mapIndexed { i, r ->
            r.copy(id = "r_" + (i + 1).toString().padStart(3, '0'))
        }

        // Deduplicate rule set IDs and group IDs already handled by caller; ensure rules reference valid targets.
        val config = WispConfig(
            irVersion = 1,
            id = ctx.profileId,
            name = ctx.name,
            updatedAt = ctx.updatedAt,
            source = ctx.source,
            nodes = nodes,
            groups = groups,
            defaultProxy = defaultProxy!!,
            ruleSets = ruleSets,
            rules = finalRules,
            dns = dns,
        )
        val errors = Validator.validate(config)
        if (errors.isNotEmpty()) {
            return ParseOutcome.fail(errors, warnings, notices = inlineNotices, inlineMeta = inlineMeta)
        }
        val needs = buildResourceNeeds(config)
        return ParseOutcome.success(
            config,
            warnings.distinctBy { it.code to it.where },
            needs,
            explicitMatch = userMatch,
            notices = inlineNotices,
            inlineMeta = inlineMeta,
        )
    }

    fun buildResourceNeeds(config: WispConfig): List<ResourceNeed> {
        val needs = LinkedHashMap<String, ResourceNeed>()
        // geosite-cn is always a DNS dependency in rule mode.
        needs["geosite:cn"] = ResourceNeed(
            kind = ResourceKind.GEOSITE, key = "cn",
            url = ResourceUrls.geosite("cn"),
        )
        val byId = config.ruleSets.associateBy { it.id }
        fun addRuleSet(id: String) {
            val rs = byId[id] ?: return
            needs["ruleset:$id"] = ResourceNeed(
                kind = ResourceKind.RULE_SET, key = rs.id, url = rs.url,
                format = rs.format, behavior = rs.behavior, ruleSetId = rs.id, displayName = rs.name.ifBlank { null },
            )
        }
        for (r in config.rules) {
            when (r.type) {
                RuleTypes.GEOIP -> {
                    val code = r.value ?: continue
                    needs["geoip:$code"] = ResourceNeed(
                        kind = ResourceKind.GEOIP, key = code, url = ResourceUrls.geoip(code),
                    )
                }
                RuleTypes.GEOSITE -> {
                    val code = r.value ?: continue
                    needs["geosite:$code"] = ResourceNeed(
                        kind = ResourceKind.GEOSITE, key = code, url = ResourceUrls.geosite(code),
                    )
                }
                RuleTypes.RULE_SET -> r.value?.let(::addRuleSet)
                RuleTypes.COMPOSITE -> r.composite?.let {
                    com.wisp.core.policy.CompositeRuleHelper.referencedRuleSetIds(it).forEach(::addRuleSet)
                }
            }
        }
        // Rule sets not referenced by any rule still need no download; include referenced only.
        return needs.values.toList()
    }

    private fun settledMissing(g: Group, removed: List<String>, warnings: MutableList<Diagnostic>) {
        for (m in removed) {
            val code = if (m == Targets.REJECT) Codes.W_IMPORT_MEMBER_INCOMPATIBLE else Codes.W_IMPORT_MEMBER_MISSING
            warnings += Diagnostic(code, "groups.${g.name}", "策略组「${g.name}」的成员「$m」不可用，已移除")
        }
    }

    fun pureProxy(start: String, groups: List<Group>, nodeIds: Set<String>, seen: MutableSet<String>): Boolean {
        val g = groups.firstOrNull { it.id == start } ?: return false
        if (!seen.add(start)) return false
        if (g.members.isEmpty()) return false
        for (m in g.members) {
            when {
                m == Targets.DIRECT || m == Targets.REJECT -> return false
                m in nodeIds -> continue
                else -> if (!pureProxy(m, groups, nodeIds, seen)) return false
            }
        }
        return true
    }

    fun hasCycle(start: String, groups: List<Group>, stack: MutableSet<String>): Boolean {
        val g = groups.firstOrNull { it.id == start } ?: return false
        if (!stack.add(start)) return true
        for (m in g.members) {
            if (groups.any { it.id == m } && hasCycle(m, groups, stack)) return true
        }
        stack.remove(start)
        return false
    }

    fun profileSource(kind: String, url: String?): ProfileSource = ProfileSource(kind, url)
}
