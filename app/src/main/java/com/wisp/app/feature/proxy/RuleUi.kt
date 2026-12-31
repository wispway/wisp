package com.wisp.app.feature.proxy

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.ToggleRow
import com.wisp.app.ui.WispAlert
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.WispTextField
import com.wisp.app.ui.WispType
import com.wisp.app.ui.nodeProtocolLabel
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.APP_FOLLOW
import com.wisp.core.policy.AttachedNodeRef
import com.wisp.core.policy.AttachedNodeResolution
import com.wisp.core.policy.AttachedNodeResolver
import com.wisp.core.policy.IpPrefix
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyEngine
import com.wisp.core.policy.PolicyQuery
import com.wisp.core.policy.PolicyScope
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.parseIpAddress
import java.util.UUID
import kotlinx.coroutines.launch

// --------------------------------------------------------------------------- helpers

/** Extracts the host (no port) from a connection destination such as `example.com:443` or `[2001:db8::1]:443`. */
fun hostFromDestination(destination: String): String? {
    var s = destination.trim()
    if (s.isEmpty() || s == "未知") return null
    if (s.contains("://")) {
        s = runCatching { java.net.URI(s).host }.getOrNull()?.trim().orEmpty()
        return s.takeIf { it.isNotEmpty() }
    }
    if (s.startsWith("[")) {
        val end = s.indexOf(']')
        if (end <= 1) return null
        return s.substring(1, end).takeIf { parseIpAddress(it) != null }
    }
    val colons = s.count { it == ':' }
    if (colons == 1) {
        val host = s.substringBefore(':')
        val port = s.substringAfter(':')
        if (host.isNotEmpty() && (port.isEmpty() || port.all { it.isDigit() })) s = host
    }
    s = s.trimEnd('.')
    if (parseIpAddress(s) != null) return s
    return PolicyQuery.normalizeQueryHost(s)
}

data class RuleDraft(val type: String, val value: String)

/** Default prefill for a connection target: exact domain, or a single-address IP prefix. */
fun ruleDraftForDestination(destination: String): RuleDraft? {
    val host = hostFromDestination(destination) ?: return null
    val ip = parseIpAddress(host)
    return if (ip != null) {
        if (PolicyQuery.isFakeIp(ip)) return null
        RuleDraft(RuleTypes.IP_CIDR, if (ip.size == 4) "$host/32" else "$host/128")
    } else {
        RuleDraft(RuleTypes.DOMAIN, host.lowercase())
    }
}

fun personalTypeLabel(type: String): String = when (type) {
    RuleTypes.DOMAIN -> com.wisp.app.ui.AppLang.tr("域名", "Domain")
    RuleTypes.DOMAIN_SUFFIX -> com.wisp.app.ui.AppLang.tr("域名及子域名", "Domain Suffix")
    RuleTypes.DOMAIN_KEYWORD -> com.wisp.app.ui.AppLang.tr("关键词", "Keyword")
    RuleTypes.IP_CIDR, RuleTypes.IP_CIDR6 -> com.wisp.app.ui.AppLang.tr("IP / 网段", "IP / CIDR")
    RuleTypes.COMPOSITE -> com.wisp.app.ui.AppLang.tr("组合条件", "Composite")
    else -> type
}

fun ruleValueHint(type: String): String = when (type) {
    RuleTypes.DOMAIN -> "example.com"
    RuleTypes.DOMAIN_SUFFIX -> com.wisp.app.ui.AppLang.tr("example.com（含子域名）", "example.com (incl. subdomains)")
    RuleTypes.DOMAIN_KEYWORD -> com.wisp.app.ui.AppLang.tr("域名包含的关键词", "Keyword in domain")
    RuleTypes.IP_CIDR, RuleTypes.IP_CIDR6 -> com.wisp.app.ui.AppLang.tr("1.2.3.4 或 10.0.0.0/8", "1.2.3.4 or 10.0.0.0/8")
    else -> ""
}

private val DOMAIN_RE = Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$")

/** Returns normalized value or null when invalid. */
fun normalizeRuleValue(type: String, raw: String): String? {
    val value = raw.trim()
    if (value.isEmpty()) return null
    return when (type) {
        RuleTypes.DOMAIN, RuleTypes.DOMAIN_SUFFIX -> {
            val lower = value.lowercase().removePrefix("*.").trimEnd('.')
            if (!DOMAIN_RE.matches(lower)) null else lower
        }
        RuleTypes.DOMAIN_KEYWORD -> {
            val lower = value.lowercase()
            if (lower.any { it.isWhitespace() }) null else lower
        }
        RuleTypes.IP_CIDR, RuleTypes.IP_CIDR6 -> {
            if (value.contains('/')) {
                IpPrefix.parse(value)?.text
            } else {
                val addr = parseIpAddress(value) ?: return null
                val bits = if (addr.size == 4) 32 else 128
                IpPrefix.parse("$value/$bits")?.text
            }
        }
        else -> null
    }
}

/** null means still loading, not that every attached target is broken. */
@Composable
internal fun rememberAttachedResolution(
    graph: AppGraph,
    profileId: String,
    refs: List<AttachedNodeRef>,
): AttachedNodeResolution? {
    if (refs.isEmpty()) return AttachedNodeResolution()
    val index by graph.repository.index.collectAsStateWithLifecycle()
    var resolution by remember(profileId, refs, index) { mutableStateOf<AttachedNodeResolution?>(null) }
    LaunchedEffect(profileId, refs, index) {
        resolution = graph.repository.resolveAttachedNodes(profileId, refs)
    }
    return resolution
}

/**
 * Clean UI target label without redundant `"默认代理 · "` concatenation (v2.2.2):
 * For [PolicyTargetKind.DEFAULT_PROXY], displays the actual default group/node name (e.g. `"节点选择"`),
 * falling back to `"默认代理"` only when no named default target exists.
 */
fun cleanPolicyTargetLabel(config: WispConfig?, target: com.wisp.core.policy.PolicyTarget): String =
    when (target.kind) {
        com.wisp.core.policy.PolicyTargetKind.DEFAULT_PROXY -> {
            val actual = config?.let { c ->
                c.groups.firstOrNull { it.id == c.defaultProxy }?.name
                    ?: c.nodes.firstOrNull { it.id == c.defaultProxy }?.name
            }?.trim()
            actual?.takeIf { it.isNotEmpty() } ?: com.wisp.app.ui.AppLang.tr("默认代理", "Default Proxy")
        }
        com.wisp.core.policy.PolicyTargetKind.DIRECT -> com.wisp.app.ui.AppLang.tr("直连", "Direct")
        com.wisp.core.policy.PolicyTargetKind.REJECT -> com.wisp.app.ui.AppLang.tr("拒绝", "Reject")
        else -> PolicyEngine.targetLabel(config, target)
    }

fun policyTargetLabel(
    config: WispConfig?,
    raw: String,
    attachedNodes: List<AttachedNodeRef> = emptyList(),
    customGroups: List<com.wisp.core.policy.CustomGroupDef> = emptyList(),
    proxyChains: List<com.wisp.core.policy.ProxyChainDef> = emptyList(),
): String {
    if (raw == APP_FOLLOW || raw == com.wisp.core.policy.SERVICE_FOLLOW) return com.wisp.app.ui.AppLang.tr("跟随规则", "Follow rules")
    if (PolicyTargets.isChain(raw)) {
        val id = raw.removePrefix("CHAIN:")
        proxyChains.firstOrNull { it.id == id }?.let { return it.name }
        config?.groups?.firstOrNull { it.id == id }?.let { return it.name }
        config?.nodes?.firstOrNull { it.id == id }?.let { return it.name }
    }
    if (PolicyTargets.isCustomGroup(raw)) {
        val id = raw.removePrefix("GROUP:")
        customGroups.firstOrNull { it.id == id }?.let { return it.name }
        config?.groups?.firstOrNull { it.id == id }?.let { return it.name }
    }
    if (raw.startsWith("NODE:${AttachedNodeResolver.OUTBOUND_PREFIX}")) {
        val tag = raw.removePrefix("NODE:")
        config?.nodes?.firstOrNull { it.id == tag }?.let { return it.name }
        val refId = AttachedNodeResolver.refIdOfOutboundTag(tag)
        val ref = attachedNodes.firstOrNull { it.id == refId }
        if (ref != null) {
            val base = ref.cachedNodeName.ifBlank { ref.sourceNodeId }
            return if (ref.cachedSourceName.isNotBlank()) "$base · ${ref.cachedSourceName}" else base
        }
    }
    if (config == null) {
        return when {
            raw == "DIRECT" -> com.wisp.app.ui.AppLang.tr("直连", "Direct")
            raw == "REJECT" -> com.wisp.app.ui.AppLang.tr("拒绝", "Reject")
            raw == PolicyTargets.PROXY || raw.isBlank() -> com.wisp.app.ui.AppLang.tr("默认代理", "Default Proxy")
            raw.startsWith("NODE:") -> raw.removePrefix("NODE:")
            raw.startsWith("GROUP:") -> raw.removePrefix("GROUP:")
            else -> raw
        }
    }
    return cleanPolicyTargetLabel(config, PolicyEngine.targetForRaw(config, raw))
}

data class TargetOption(val raw: String, val label: String, val sub: String? = null)

fun policyTargetOptions(
    config: WispConfig?,
    includeFollow: Boolean,
    includeReject: Boolean,
    attachedNodes: AttachedNodeResolution = AttachedNodeResolution(),
    customGroups: List<com.wisp.core.policy.CustomGroupDef> = emptyList(),
    proxyChains: List<com.wisp.core.policy.ProxyChainDef> = emptyList(),
): List<TargetOption> {
    val out = mutableListOf<TargetOption>()
    if (includeFollow) out += TargetOption("FOLLOW", com.wisp.app.ui.AppLang.tr("跟随规则", "Follow rules"), com.wisp.app.ui.AppLang.tr("按方案与其他规则决定", "Decided by scheme & other rules"))
    out += TargetOption(PolicyTargets.PROXY, com.wisp.app.ui.AppLang.tr("默认代理", "Default Proxy"), config?.let { c ->
        c.groups.firstOrNull { it.id == c.defaultProxy }?.name ?: c.nodes.firstOrNull { it.id == c.defaultProxy }?.name
    })
    out += TargetOption("DIRECT", com.wisp.app.ui.AppLang.tr("直连", "Direct"))
    if (includeReject) out += TargetOption("REJECT", com.wisp.app.ui.AppLang.tr("拒绝", "Reject"))
    proxyChains.filter { it.enabled }.sortedWith(compareBy({ it.order }, { it.name })).forEach { ch ->
        out += TargetOption(
            raw = ch.policyTarget,
            label = ch.name,
            sub = "${com.wisp.app.ui.AppLang.tr("链式代理", "Chain")}  ${ch.front.cachedLabel.ifBlank { com.wisp.app.ui.AppLang.tr("前置", "Entry") }} → ${ch.exit.cachedLabel.ifBlank { com.wisp.app.ui.AppLang.tr("落地", "Exit") }}",
        )
    }
    customGroups.filter { it.enabled }.sortedWith(compareBy({ it.order }, { it.name })).forEach { cg ->
        out += TargetOption(
            raw = cg.policyTarget,
            label = cg.name,
            sub = "${com.wisp.app.ui.AppLang.tr("自建策略组", "Custom Group")}  ${com.wisp.core.policy.CustomGroupStrategy.label(cg.strategy)}",
        )
    }
    attachedNodes.resolved.forEach { item ->
        out += TargetOption(
            raw = item.ref.policyTarget,
            label = item.sourceNodeName,
            sub = "${com.wisp.app.ui.AppLang.tr("附加", "Attached")}  ${item.sourceProfileName}",
        )
    }
    config?.nodes?.forEach { node ->
        // A connection detail may already carry the injected display view.
        if (!AttachedNodeResolver.isAttachedOutboundTag(node.id) &&
            !com.wisp.core.policy.CustomGroupResolver.isCrossNodeTag(node.id) &&
            !com.wisp.core.policy.ProxyChainResolver.isChainId(node.id) &&
            !node.id.startsWith(com.wisp.core.policy.ProxyChainResolver.CHAIN_EXIT_NODE_PREFIX) &&
            !node.id.startsWith(com.wisp.core.policy.ProxyChainResolver.CHAIN_FRONT_NODE_PREFIX)
        ) {
            out += TargetOption(PolicyTargets.node(node.id), node.name, nodeProtocolLabel(node))
        }
    }
    config?.groups?.forEach { group ->
        if (!com.wisp.core.policy.CustomGroupResolver.isCustomGroupId(group.id) &&
            !com.wisp.core.policy.ProxyChainResolver.isChainId(group.id)
        ) {
            out += TargetOption(PolicyTargets.group(group.id), group.name, "策略组")
        }
    }
    return out
}

// --------------------------------------------------------------------------- rule editor

/**
 * Two-tier personal rule editor (PRD §3.5 B, §3.10):
 * Defaults new abstract rules to GLOBAL (shared across profiles), automatically narrows
 * node/group bindings to PROFILE, and commits transactionally via [PolicyTransactionCoordinator].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PersonalRuleSheet(
    graph: AppGraph,
    profileId: String,
    config: WispConfig?,
    controller: SheetController,
    existingId: String? = null,
    existingScope: PolicyScope? = null,
    prefill: RuleDraft? = null,
    fromConnection: Boolean = false,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val resolvedOriginScope = existingScope ?: if (existingId != null && policyState.global.personalRules.any { it.id == existingId }) {
        PolicyScope.GLOBAL
    } else if (existingId != null) {
        PolicyScope.PROFILE
    } else null
    val existing = existingId?.let { id ->
        if (resolvedOriginScope == PolicyScope.GLOBAL) {
            policyState.global.personalRules.firstOrNull { it.id == id }
        } else {
            policyState.profiles[profileId]?.personalRules?.firstOrNull { it.id == id }
        }
    }
    val editing = existing != null

    var ruleScope by rememberSaveable(profileId, existingId, resolvedOriginScope) {
        mutableStateOf(resolvedOriginScope ?: PolicyScope.GLOBAL)
    }
    var type by rememberSaveable(profileId, existingId, prefill?.type, prefill?.value) {
        mutableStateOf(existing?.type ?: prefill?.type ?: RuleTypes.DOMAIN)
    }
    var value by rememberSaveable(profileId, existingId, prefill?.type, prefill?.value) {
        mutableStateOf(existing?.value ?: prefill?.value.orEmpty())
    }
    var compositeName by rememberSaveable(profileId, existingId) {
        mutableStateOf(existing?.name.orEmpty())
    }
    var compositeGroup by remember(profileId, existingId) {
        mutableStateOf(existing?.composite ?: com.wisp.core.policy.RuleConditionGroup())
    }
    var target by rememberSaveable(profileId, existingId) { mutableStateOf(existing?.target ?: PolicyTargets.PROXY) }
    var enabled by rememberSaveable(profileId, existingId) { mutableStateOf(existing?.enabled ?: true) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var typePicking by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    val attachedRefs = policyState.policyFor(profileId).attachedNodes
    val attachedRes = rememberAttachedResolution(graph, profileId, attachedRefs) ?: AttachedNodeResolution()
    val options = remember(com.wisp.app.ui.LocalAppStrings.current.isEnglish, config, attachedRes, policyState.customGroups, policyState.proxyChains) {
        policyTargetOptions(
            config, includeFollow = false, includeReject = true,
            attachedNodes = attachedRes, customGroups = policyState.customGroups,
            proxyChains = policyState.proxyChains,
        )
    }
    val availableRuleSets = remember(policyState.customRuleSets, profileId, ruleScope) {
        policyState.customRuleSets.filter {
            it.enabled && (if (ruleScope == PolicyScope.GLOBAL) it.profileId == null else (it.profileId == null || it.profileId == profileId))
        }
    }
    val targetRequiresProfile = !PolicyTargets.isGlobalAllowed(target)
    val effectiveScope = if (targetRequiresProfile) PolicyScope.PROFILE else ruleScope

    val state by graph.controller.state.collectAsStateWithLifecycle()
    val liveRuleConnected = state.phase == com.wisp.app.service.ConnPhase.CONNECTED &&
        state.runningProfileId == profileId &&
        (state.activeMode ?: state.mode) == com.wisp.core.compile.ProxyMode.RULE
    val isDomainRule = type == RuleTypes.DOMAIN || type == RuleTypes.DOMAIN_SUFFIX

    fun saveRule(destination: PolicyScope, promote: Boolean = false, diagnoseAfter: Boolean = false) {
        if (busy) return
        val rule: PersonalRule
        var normalizedDomainForWatch: String? = null
        if (type == RuleTypes.COMPOSITE) {
            val validationErr = com.wisp.core.policy.CompositeRuleHelper.validate(compositeGroup)
            if (validationErr != null) {
                error = validationErr
                return
            }
            val normComp = com.wisp.core.policy.CompositeRuleHelper.normalize(compositeGroup) ?: run {
                error = "组合条件无效"
                return
            }
            val rsNames = availableRuleSets.associate { it.id to it.name }
            val cleanName = compositeName.trim().takeIf { it.isNotEmpty() }
            val summary = cleanName ?: com.wisp.core.policy.CompositeRuleHelper.summarize(normComp, ruleSetName = { rsNames[it] ?: it })
            rule = PersonalRule(
                id = existing?.id ?: ("pr_" + UUID.randomUUID().toString().replace("-", "").take(10)),
                type = RuleTypes.COMPOSITE,
                value = summary,
                target = target,
                enabled = enabled,
                name = cleanName,
                composite = normComp,
            )
        } else {
            val normalized = normalizeRuleValue(type, value)
            if (normalized == null) {
                error = when (type) {
                    RuleTypes.IP_CIDR, RuleTypes.IP_CIDR6 -> "请输入有效 IP 或 CIDR 网段，如 1.2.3.4 或 10.0.0.0/8"
                    RuleTypes.DOMAIN_KEYWORD -> "关键词不能为空或包含空格"
                    else -> "请输入有效域名，如 example.com"
                }
                return
            }
            normalizedDomainForWatch = normalized
            rule = PersonalRule(
                id = existing?.id ?: ("pr_" + UUID.randomUUID().toString().replace("-", "").take(10)),
                type = type,
                value = normalized,
                target = target,
                enabled = enabled,
            )
        }
        if (!PolicyTargets.isValid(target)) return
        busy = true
        scope.launch {
            val res = graph.controller.policyCoordinator.upsertPersonalRule(
                profileId = profileId,
                rule = rule,
                scope = destination,
                fromScope = resolvedOriginScope,
                first = promote,
            )
            busy = false
            if (res.ok) {
                val appliedGen = res.appliedGeneration
                if (appliedGen != null && enabled && isDomainRule && normalizedDomainForWatch != null) {
                    graph.controller.verificationTracker.watchDomain(
                        profileId = profileId,
                        domain = normalizedDomainForWatch,
                        ruleType = rule.type,
                        expectedRawTarget = target,
                        expectedLabel = policyTargetLabel(config, target, attachedRefs, policyState.customGroups, policyState.proxyChains),
                        appliedGen = appliedGen,
                    )
                }
                if (diagnoseAfter && enabled && isDomainRule && normalizedDomainForWatch != null) {
                    controller.replace(SheetSpec("site-diag-after-rule-$normalizedDomainForWatch") { ctl ->
                        com.wisp.app.feature.settings.SiteDiagnosisSheet(
                            graph = graph,
                            profileId = profileId,
                            initialHost = normalizedDomainForWatch,
                            appPackage = null,
                            controller = ctl,
                        )
                    })
                } else {
                    controller.close()
                }
            } else {
                error = res.message ?: "保存失败，请重试"
            }
        }
    }

    SheetHeader(
        title = if (editing) "编辑个人规则" else "新建个人规则",
        subtitle = if (fromConnection && !editing) "已按连接目标预填" else null,
        controller = controller,
    )

    WispSegment(
        options = listOf("通用", "仅当前配置"),
        selectedIndex = if (effectiveScope == PolicyScope.GLOBAL) 0 else 1,
        onSelect = { idx ->
            val next = if (idx == 0) PolicyScope.GLOBAL else PolicyScope.PROFILE
            if (next == PolicyScope.GLOBAL && targetRequiresProfile) {
                error = "指定节点或策略组仅在当前配置生效，切换通用请先改去向"
            } else {
                ruleScope = next
                error = null
            }
        },
        modifier = Modifier.padding(bottom = 12.dp),
    )

    SheetPanel {
        val ruleTypes = listOf(
            RuleTypes.DOMAIN to "域名",
            RuleTypes.DOMAIN_SUFFIX to "域名及子域名",
            RuleTypes.DOMAIN_KEYWORD to "关键词",
            RuleTypes.IP_CIDR to "IP / 网段",
            RuleTypes.COMPOSITE to "高级组合条件",
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 50.dp)
                .rowPressFeedback(role = Role.Button, onClick = { typePicking = !typePicking })
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("匹配类型", style = WispType.body, color = c.ink, modifier = Modifier.weight(1f))
            Text(
                ruleTypes.firstOrNull { it.first == type }?.second ?: "域名",
                style = WispType.value,
                color = c.accent,
                maxLines = 1,
            )
            Spacer(Modifier.width(6.dp))
            Icon(
                if (typePicking) WispIcons.ChevronUp else WispIcons.ChevronDown,
                contentDescription = if (typePicking) "收起匹配类型" else "选择匹配类型",
                tint = c.mid,
                modifier = Modifier.size(16.dp),
            )
        }
        if (typePicking) {
            ruleTypes.forEach { (t, label) ->
                InsetDivider(16.dp)
                SheetRow(
                    title = label,
                    checked = type == t,
                    onClick = {
                        type = t
                        error = null
                        typePicking = false
                    },
                )
            }
        }
        InsetDivider(16.dp)
        if (type == RuleTypes.COMPOSITE) {
            CompositeRuleBuilderSection(
                ruleName = compositeName,
                onRuleNameChange = { compositeName = it },
                group = compositeGroup,
                onGroupChange = { compositeGroup = it },
                availableRuleSets = availableRuleSets,
                error = error,
                onClearError = { error = null },
            )
        } else {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                WispTextField(
                    value = value,
                    onValueChange = { value = it; error = null },
                    label = when (type) {
                        RuleTypes.DOMAIN -> "精确域名"
                        RuleTypes.DOMAIN_SUFFIX -> "域名与其子域名"
                        RuleTypes.DOMAIN_KEYWORD -> "域名关键词"
                        else -> "IP 或 CIDR 网段"
                    },
                    placeholder = ruleValueHint(type),
                )
                error?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, style = WispType.caption, color = c.red)
                }
            }
        }
        InsetDivider(16.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 50.dp)
                .rowPressFeedback(role = Role.Button, onClick = { picking = !picking })
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("去向", style = WispType.body, color = c.ink, modifier = Modifier.weight(1f))
            Text(
                policyTargetLabel(config, target, attachedRefs, policyState.customGroups, policyState.proxyChains),
                style = WispType.value,
                color = c.accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(6.dp))
            Icon(
                if (picking) WispIcons.ChevronUp else WispIcons.ChevronDown,
                contentDescription = if (picking) "收起去向" else "选择去向",
                tint = c.mid,
                modifier = Modifier.size(16.dp),
            )
        }
        if (picking) {
            options.forEach { option ->
                InsetDivider(16.dp)
                val profileOnly = !PolicyTargets.isGlobalAllowed(option.raw)
                val sub = if (profileOnly) listOfNotNull(option.sub, "仅当前配置").joinToString(" · ") else option.sub
                SheetRow(
                    title = option.label,
                    subtitle = sub,
                    checked = option.raw == target,
                    onClick = {
                        target = option.raw
                        if (profileOnly) ruleScope = PolicyScope.PROFILE
                        error = null
                        picking = false
                    },
                )
            }
        }
    }

    if (editing) {
        Spacer(Modifier.height(10.dp))
        SheetPanel {
            ToggleRow(
                title = "启用此规则",
                checked = enabled,
                onChange = { enabled = it },
            )
            InsetDivider(16.dp)
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (resolvedOriginScope == PolicyScope.PROFILE && PolicyTargets.isGlobalAllowed(target)) {
                    RowAction(
                        text = "设为通用",
                        enabled = !busy,
                        onClick = { saveRule(PolicyScope.GLOBAL, promote = true) },
                    )
                } else {
                    Spacer(Modifier.width(1.dp))
                }
                RowAction("删除规则", onClick = { confirmDelete = true }, color = c.red, enabled = !busy)
            }
        }
    }

    PrimaryButton(
        text = if (editing) "保存修改" else "保存规则",
        busy = busy,
        modifier = Modifier.padding(top = 14.dp),
        onClick = {
            saveRule(effectiveScope)
        },
    )
    if (liveRuleConnected && isDomainRule && enabled) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.Center,
        ) {
            RowAction(
                text = "保存并实测该网站",
                enabled = !busy,
                onClick = { saveRule(effectiveScope, diagnoseAfter = true) },
            )
        }
    }

    if (confirmDelete) {
        WispAlert(
            title = "删除个人规则",
            message = "删除「${existing?.value.orEmpty()}」后将恢复按分流方案处理",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                confirmDelete = false
                val delScope = resolvedOriginScope ?: PolicyScope.PROFILE
                scope.launch {
                    val res = graph.controller.policyCoordinator.deletePersonalRule(profileId, delScope, existingId ?: return@launch)
                    if (res.ok) controller.close() else error = res.message ?: "删除失败"
                }
            },
            onDismiss = { confirmDelete = false },
        )
    }
}
