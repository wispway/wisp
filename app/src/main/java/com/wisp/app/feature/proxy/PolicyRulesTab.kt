package com.wisp.app.feature.proxy

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppIdentity
import com.wisp.app.data.AppSettings
import com.wisp.app.data.SettingsResolver
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.RunState
import com.wisp.app.ui.AppRoute
import com.wisp.app.ui.ChoiceChip
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.IssueRow
import com.wisp.app.ui.LocalRouteNavigator
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.Pressable
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowIconBadge
import com.wisp.app.ui.SchemeSheet
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.StatusPill
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.ToggleRow
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispRowMinHeight
import com.wisp.app.ui.WispSearchField
import com.wisp.app.ui.WispToggle
import com.wisp.app.ui.WispType
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.compile.PerAppMode
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.BundledPolicyData
import com.wisp.core.policy.EffectivePolicy
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyAuditor
import com.wisp.core.policy.PolicyEngine
import com.wisp.core.policy.PolicyQuery
import com.wisp.core.policy.PolicyQueryInput
import com.wisp.core.policy.PolicyScope
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.Scheme
import kotlinx.coroutines.launch

@Composable
fun PolicyDirtyPanel(graph: AppGraph, modifier: Modifier = Modifier) {
    val c = LocalWispColors.current
    val state by graph.controller.state.collectAsStateWithLifecycle()
    Panel(padding = PaddingValues(0.dp), modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (state.nodeDirty && !state.policyDirty) "节点参数待生效"
                else "策略待生效",
                style = WispType.label,
                color = c.warn,
                modifier = Modifier.weight(1f),
            )
            RowAction("重新加载", { graph.controller.reapplySettings() })
        }
    }
}

/**
 * Rules tab (PRD §3.5 B, §3.10, CONTRACT §10 B, §15):
 * - Two-tier personal rules (PROFILE override + GLOBAL cross-profile) with instant transactional apply
 * - Silent-when-healthy [PolicyAuditor] anomaly surface with 1-tap fix sheet
 * - On-demand unified search across personal rules & app exceptions
 * - Secondary [RuleManageSheet] for bulk enable/disable/delete/promote & priority reordering
 */
@Composable
fun RulesSection(
    graph: AppGraph,
    config: WispConfig,
    profileId: String,
    state: RunState,
    settings: AppSettings,
    sheets: SheetController,
) {
    val c = LocalWispColors.current
    val nav = LocalRouteNavigator.current
    val scope = rememberCoroutineScope()
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val orch by graph.orchestration.state.collectAsStateWithLifecycle()
    val live = state.phase == ConnPhase.CONNECTED && state.runningProfileId == profileId
    val applied = state.appliedPolicy.takeIf { live }
    val scheme = Scheme.normalize(applied?.scheme ?: state.activeScheme.takeIf { live } ?: index.profiles.firstOrNull { it.id == profileId }?.scheme)
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val policy = policyState.profiles[profileId] ?: ProfilePolicy()
    val globalPolicy = policyState.global
    val apps = remember(policyState, profileId) { policyState.managedAppPolicies(profileId) }
    val context = LocalContext.current
    val ads = policyState.adSettings
    val supported = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q

    val attachedRefs = policy.attachedNodes
    val attachedRes = rememberAttachedResolution(graph, profileId, attachedRefs)
    val effectiveCustomGroups = if (live) state.activeCustomGroups
    else orch.takeIf { it.profileId == profileId }?.customGroups ?: com.wisp.core.policy.CustomGroupResolution()
    val effectiveProxyChains = if (live) state.activeProxyChains
    else orch.takeIf { it.profileId == profileId }?.proxyChains ?: com.wisp.core.policy.ProxyChainResolution()
    val auditIssues = remember(
        config, policy, globalPolicy, attachedRes, policyState.customGroups, policyState.proxyChains, effectiveProxyChains,
    ) {
        if (attachedRes == null) emptyList()
        else PolicyAuditor.audit(
            config, policy, globalPolicy, attachedRes,
            policyState.customGroups, policyState.proxyChains, effectiveProxyChains,
        )
    }
    val auditSummary = remember(auditIssues) { PolicyAuditor.summaryText(auditIssues) }

    if ((state.policyDirty || state.nodeDirty) && live) {
        PolicyDirtyPanel(graph, Modifier.padding(bottom = 10.dp))
    }

    // Silent when healthy: show a single crisp amber row only when concrete defects exist.
    val s = com.wisp.app.ui.LocalAppStrings.current
    if (auditSummary != null) {
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 10.dp)) {
            IssueRow(
                text = auditSummary,
                actionLabel = s.tr("查看", "View"),
                onAction = {
                    sheets.open(SheetSpec("policy-audit-$profileId") { ctl ->
                        PolicyAuditSheet(graph, profileId, config, ctl)
                    })
                },
            )
        }
    }

    var queryVisible by rememberSaveable(profileId) { mutableStateOf(false) }
    val effectivePolicy = applied ?: remember(
        config, scheme, policy, globalPolicy, ads, policyState.customRuleSets,
        attachedRes, effectiveCustomGroups, effectiveProxyChains, policyState.servicePolicies, policyState.profileServices, profileId,
    ) {
        val evalCfg = com.wisp.core.policy.ProxyChainResolver.injectOutbounds(
            com.wisp.core.policy.CustomGroupResolver.injectOutbounds(
                com.wisp.core.policy.AttachedNodeResolver.injectOutbounds(
                    config,
                    attachedRes ?: com.wisp.core.policy.AttachedNodeResolution(),
                ),
                effectiveCustomGroups,
            ),
            effectiveProxyChains,
        )
        PolicyEngine.build(
            config = evalCfg,
            scheme = scheme,
            policy = policy,
            adSettings = ads,
            globalPolicy = globalPolicy,
            customRuleSets = policyState.customRuleSetsFor(profileId),
            servicePolicies = policyState.activeServicePolicies(profileId),
            proxyChains = effectiveProxyChains,
        )
    }
    val autoSchemeActive = live && !state.activeSceneOverridden &&
        (state.activeSceneId != null || state.recovery.appliedOverrideScheme != null)
    Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 4.dp)) {
        WispRow(
            title = s.tr("分流方案", "Routing Scheme"),
            leading = { RowIconBadge(WispIcons.Route) },
            value = com.wisp.app.ui.AppLang.schemeLabel(scheme, s.isEnglish),
            trailing = if (autoSchemeActive) {
                {
                    Spacer(Modifier.width(6.dp))
                    StatusPill(text = s.tr("自动", "Auto"), tone = StatusTone.ACCENT)
                }
            } else null,
            onClick = {
                sheets.open(SheetSpec("proxy-scheme") { ctl ->
                    SchemeSheet(scheme, reload = live && state.activeMode == ProxyMode.RULE, onSelect = { chosen ->
                        ctl.close()
                        graph.controller.setScheme(profileId, chosen)
                    }, controller = ctl)
                })
            },
        )
        InsetDivider(56.dp)
        WispRow(
            title = s.tr("其他流量", "Fallback Traffic"),
            leading = { RowIconBadge(WispIcons.Globe, tint = c.mid, containerColor = c.neutralBg) },
            value = cleanPolicyTargetLabel(config, effectivePolicy.finalTarget),
            chevron = false,
        )
        InsetDivider(56.dp)
        WispRow(
            title = s.tr("规则详情", "Rule Breakdown"),
            leading = { RowIconBadge(WispIcons.Layers, tint = c.mid, containerColor = c.neutralBg) },
            onClick = {
                sheets.open(SheetSpec("rule-detail-$profileId") { ctl ->
                    RulesDetailSheet(
                        graph = graph,
                        config = config,
                        scheme = scheme,
                        effectivePolicy = effectivePolicy,
                        ads = ads,
                        state = state,
                        settings = settings,
                        controller = ctl,
                    )
                })
            },
        )
        InsetDivider(56.dp)
        WispRow(
            title = s.tr("查询走向", "Route Lookup"),
            leading = { RowIconBadge(WispIcons.Search, tint = c.mid, containerColor = c.neutralBg) },
            chevron = false,
            trailing = {
                Icon(
                    if (queryVisible) WispIcons.Close else WispIcons.ChevronDown,
                    contentDescription = if (queryVisible) s.tr("收起查询", "Collapse lookup") else s.tr("展开查询", "Expand lookup"),
                    tint = if (queryVisible) c.accent else c.mid,
                    modifier = Modifier.size(16.dp),
                )
            },
            onClick = { queryVisible = !queryVisible },
        )
        if (queryVisible) {
            InsetDivider(16.dp)
            PolicyQueryPanel(
                graph = graph,
                config = config,
                profileId = profileId,
                scheme = scheme,
                policy = policy,
                globalPolicy = globalPolicy,
                ads = ads,
                state = state,
                settings = settings,
                sheets = sheets,
                attachedResolution = attachedRes ?: com.wisp.core.policy.AttachedNodeResolution(),
            )
        }
    }

    // ---- temporary exceptions (after ad layer, before personal rules)
    com.wisp.app.feature.connections.TemporaryRuleListPanel(graph, profileId, config)

    // ---- unified two-tier personal rules (PROFILE overrides first, then GLOBAL cross-profile)
    val combinedRules: List<Pair<PolicyScope, PersonalRule>> = remember(policy.personalRules, globalPolicy.personalRules) {
        policy.personalRules.map { PolicyScope.PROFILE to it } +
            globalPolicy.personalRules.map { PolicyScope.GLOBAL to it }
    }
    var ruleSearchOpen by rememberSaveable(profileId) { mutableStateOf(false) }
    var ruleQuery by rememberSaveable(profileId) { mutableStateOf("") }

    val appPkgList = remember(apps) { apps.keys.sorted() }
    var appIdentities by remember { mutableStateOf<Map<String, AppIdentity>>(emptyMap()) }
    LaunchedEffect(appPkgList, ruleSearchOpen) {
        if (ruleSearchOpen && appPkgList.isNotEmpty()) {
            appIdentities = graph.appLabels.resolveIdentities(appPkgList)
        }
    }

    val filteredRules = remember(s.isEnglish, combinedRules, ruleQuery, config, policy.attachedNodes, policyState.customGroups, policyState.proxyChains) {
        val q = ruleQuery.trim()
        if (q.isEmpty()) combinedRules
        else combinedRules.filter { (_, r) ->
            r.value.contains(q, ignoreCase = true) ||
                r.displayTitle().contains(q, ignoreCase = true) ||
                personalTypeLabel(r.type).contains(q, ignoreCase = true) ||
                policyTargetLabel(config, r.target, policy.attachedNodes, policyState.customGroups, policyState.proxyChains).contains(q, ignoreCase = true)
        }
    }
    val filteredAppMatches = remember(s.isEnglish, apps, ruleQuery, appIdentities, config, policy.attachedNodes, policyState.customGroups, policyState.proxyChains) {
        val q = ruleQuery.trim()
        if (q.isEmpty()) emptyList()
        else apps.entries.filter { (pkg, target) ->
            val label = appIdentities[pkg]?.label.orEmpty()
            pkg.contains(q, ignoreCase = true) ||
                label.contains(q, ignoreCase = true) ||
                policyTargetLabel(config, target, policy.attachedNodes, policyState.customGroups).contains(q, ignoreCase = true)
        }.sortedBy { appIdentities[it.key]?.label?.lowercase() ?: it.key }
    }

    val addRule = {
        if (nav != null) {
            nav.push(AppRoute.RuleEditor(profileId))
        } else {
            sheets.open(SheetSpec("rule-new-$profileId") { ctl -> PersonalRuleSheet(graph, profileId, config, ctl) })
        }
    }
    val openManage = {
        sheets.open(SheetSpec("rule-manage-$profileId") { ctl -> RuleManageSheet(graph, profileId, config, ctl) })
    }

    if (combinedRules.isEmpty() && apps.isEmpty()) {
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(top = 12.dp)) {
            WispRow(
                title = s.tr("添加个人规则", "Add Custom Rule"),
                titleColor = c.accent,
                chevron = false,
                trailing = { Icon(WispIcons.PlusSmall, contentDescription = null, tint = c.accent, modifier = Modifier.size(18.dp)) },
                onClick = addRule,
            )
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GroupTitle(
                text = if (combinedRules.isEmpty()) s.tr("个人规则", "Custom Rules") else s.tr("个人规则 ${combinedRules.size}", "Custom Rules (${combinedRules.size})"),
                modifier = Modifier.weight(1f),
                top = 6.dp,
                bottom = 6.dp,
            )
            IconTool(
                WispIcons.Search,
                if (ruleSearchOpen) "收起规则搜索" else "搜索规则与应用策略",
                onClick = {
                    ruleSearchOpen = !ruleSearchOpen
                    if (!ruleSearchOpen) ruleQuery = ""
                },
                tint = if (ruleSearchOpen || ruleQuery.isNotBlank()) c.accent else c.mid,
            )
            if (combinedRules.isNotEmpty()) {
                RowAction("管理", onClick = openManage, modifier = Modifier.padding(horizontal = 4.dp))
            }
            IconTool(WispIcons.PlusSmall, "新增个人规则", onClick = addRule, tint = c.accent)
        }

        if (ruleSearchOpen) {
            WispSearchField(
                value = ruleQuery,
                onValueChange = { ruleQuery = it },
                placeholder = "搜索域名、关键词、应用或去向",
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }

        if (combinedRules.isEmpty() && ruleQuery.isBlank()) {
            Panel(padding = PaddingValues(0.dp)) {
                WispRow(
                    title = "添加个人规则",
                    titleColor = c.accent,
                    chevron = false,
                    trailing = { Icon(WispIcons.PlusSmall, contentDescription = null, tint = c.accent, modifier = Modifier.size(18.dp)) },
                    onClick = addRule,
                )
            }
        } else if (filteredRules.isEmpty() && filteredAppMatches.isEmpty()) {
            Panel(padding = PaddingValues(0.dp)) {
                Text(
                    "没有匹配的规则或应用分流",
                    style = WispType.label,
                    color = c.mid,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                )
            }
        } else {
            if (filteredRules.isNotEmpty()) {
                Panel(padding = PaddingValues(0.dp)) {
                    filteredRules.forEachIndexed { i, (ruleScope, rule) ->
                        if (i > 0) InsetDivider(16.dp)
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = WispRowMinHeight),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = WispRowMinHeight)
                                    .rowPressFeedback(onClick = {
                                        if (nav != null) {
                                            nav.push(AppRoute.RuleEditor(profileId, rule.id, ruleScope))
                                        } else {
                                            sheets.open(SheetSpec("rule-edit-${ruleScope.name}-${rule.id}") { ctl ->
                                                PersonalRuleSheet(
                                                    graph = graph,
                                                    profileId = profileId,
                                                    config = config,
                                                    controller = ctl,
                                                    existingId = rule.id,
                                                    existingScope = ruleScope,
                                                )
                                            })
                                        }
                                    })
                                    .padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            rule.displayTitle(),
                                            style = WispType.body,
                                            color = if (rule.enabled) c.ink else c.mid,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        StatusPill(
                                            text = if (ruleScope == PolicyScope.GLOBAL) "通用" else "当前",
                                            tone = if (ruleScope == PolicyScope.GLOBAL) StatusTone.ACCENT else StatusTone.NEUTRAL,
                                        )
                                    }
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        buildString {
                                            append(personalTypeLabel(rule.type))
                                            append("  ")
                                            append(policyTargetLabel(config, rule.target, policy.attachedNodes, policyState.customGroups, policyState.proxyChains))
                                            if (!rule.enabled) append("  已停用")
                                        },
                                        style = WispType.caption,
                                        color = if (rule.enabled) c.mid else c.quiet,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Pressable(
                                onClick = {
                                    scope.launch {
                                        val result = graph.controller.policyCoordinator.togglePersonalRule(profileId, ruleScope, rule.id)
                                        if (!result.ok) Toast.makeText(context, result.message ?: "修改失败", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                role = Role.Switch,
                                checked = rule.enabled,
                                stateDescription = if (rule.enabled) "已启用" else "已停用",
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Box(
                                    Modifier.heightIn(min = 48.dp).padding(start = 6.dp, end = 14.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    WispToggle(checked = rule.enabled)
                                }
                            }
                        }
                    }
                }
            }
            if (filteredAppMatches.isNotEmpty()) {
                GroupTitle("匹配的应用分流 ${filteredAppMatches.size}", top = 12.dp, bottom = 6.dp)
                Panel(padding = PaddingValues(0.dp)) {
                    filteredAppMatches.forEachIndexed { i, (pkg, target) ->
                        if (i > 0) InsetDivider(16.dp)
                        val (_, appScope) = policyState.effectiveAppPolicy(profileId, pkg)
                        val label = appIdentities[pkg]?.label ?: pkg
                        WispRow(
                            title = label,
                            subtitle = if (label != pkg) pkg else null,
                            value = policyTargetLabel(config, target, policy.attachedNodes, policyState.customGroups, policyState.proxyChains),
                            valueColor = c.accent,
                            trailing = if (appScope != null) {
                                {
                                    Spacer(Modifier.width(6.dp))
                                    StatusPill(
                                        text = if (appScope == PolicyScope.GLOBAL) "通用" else "当前",
                                        tone = if (appScope == PolicyScope.GLOBAL) StatusTone.ACCENT else StatusTone.NEUTRAL,
                                    )
                                }
                            } else null,
                            onClick = {
                                sheets.open(SheetSpec("app-policy-$profileId-$pkg") { ctl ->
                                    AppPolicySheet(graph, profileId, config, scheme, ctl, initialPkg = pkg)
                                })
                            },
                        )
                    }
                }
            }
        }
    }

    // ---- ad blocking & per-app routing
    Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(top = 14.dp, bottom = 4.dp)) {
        val adBuiltin = remember { BundledPolicyData.data.adDomains.size }
        ToggleRow(
            title = s.tr("广告拦截", "Ad Blocking"),
            leading = { RowIconBadge(WispIcons.Shield) },
            subtitle = if (adBuiltin == 0) s.tr("内置名单不可用", "Built-in list unavailable") else null,
            checked = ads.enabled,
            onChange = { on ->
                scope.launch {
                    val result = graph.controller.policyCoordinator.updateAdSettings(profileId) { it.copy(enabled = on) }
                    if (!result.ok) Toast.makeText(context, result.message ?: s.tr("修改失败", "Update failed"), Toast.LENGTH_SHORT).show()
                }
            },
        )
        InsetDivider(56.dp)
        WispRow(
            title = s.tr("广告名单", "Ad Block Lists"),
            leading = { RowIconBadge(WispIcons.Filter, tint = c.mid, containerColor = c.neutralBg) },
            value = (ads.blockDomains.size + ads.allowDomains.size).takeIf { it > 0 }?.let { s.tr("$it 条自定义", "$it custom") },
            onClick = {
                sheets.open(SheetSpec("ad-block") { ctl -> AdBlockSheet(graph, ctl) })
            },
        )
        val profileCustomSets = remember(policyState.customRuleSets, profileId) {
            policyState.customRuleSetsFor(profileId)
        }
        if (settings.expertMode || profileCustomSets.isNotEmpty()) {
            InsetDivider(56.dp)
            val enabledCustomSets = remember(profileCustomSets) { profileCustomSets.count { it.enabled } }
            WispRow(
                title = s.tr("外部规则集", "External Rule Sets"),
                leading = { RowIconBadge(WispIcons.CloudRules, tint = c.mid, containerColor = c.neutralBg) },
                value = when {
                    profileCustomSets.isEmpty() -> s.tr("未添加", "None")
                    enabledCustomSets == profileCustomSets.size -> s.tr("${profileCustomSets.size} 个", "${profileCustomSets.size}")
                    else -> "$enabledCustomSets / ${profileCustomSets.size}"
                },
                onClick = {
                    sheets.open(SheetSpec("custom-rulesets-$profileId") { ctl ->
                        CustomRuleSetsSheet(graph, profileId, config, ctl)
                    })
                },
            )
        } else {
            InsetDivider(56.dp)
            WispRow(
                title = s.tr("开启专家模式", "Enable Expert Mode"),
                subtitle = s.tr("解锁外部规则集与高级分流编排", "Unlock external rule sets & advanced routing"),
                leading = { RowIconBadge(WispIcons.Layers, tint = c.accent, containerColor = c.focus) },
                value = s.tr("开启", "Turn on"),
                valueColor = c.accent,
                onClick = { scope.launch { graph.settingsStore.setExpertMode(true) } },
            )
        }
        InsetDivider(56.dp)
        WispRow(
            title = s.tr("应用分流", "Per-App Routing"),
            leading = { RowIconBadge(WispIcons.AppIcon, tint = c.mid, containerColor = c.neutralBg) },
            enabled = supported,
            chevron = supported,
            value = when {
                !supported -> s.tr("需要 Android 10 及以上", "Requires Android 10+")
                apps.isEmpty() -> s.tr("跟随规则", "Follow rules")
                else -> s.tr("${apps.size} 个例外", "${apps.size} exceptions")
            },
            onClick = {
                sheets.open(SheetSpec("app-policy-$profileId") { ctl ->
                    AppPolicySheet(graph, profileId, config, scheme, ctl)
                })
            },
        )
    }
}

@Composable
private fun PolicyQueryPanel(
    graph: AppGraph,
    config: WispConfig,
    profileId: String,
    scheme: String,
    policy: ProfilePolicy,
    globalPolicy: ProfilePolicy,
    ads: AdSettings,
    state: RunState,
    settings: AppSettings,
    sheets: SheetController,
    attachedResolution: com.wisp.core.policy.AttachedNodeResolution = com.wisp.core.policy.AttachedNodeResolution(),
) {
    val c = LocalWispColors.current
    val nav = LocalRouteNavigator.current
    val orch by graph.orchestration.state.collectAsStateWithLifecycle()
    var query by rememberSaveable(profileId) { mutableStateOf("") }
    var queryApp by rememberSaveable(profileId) { mutableStateOf("") }
    var queryAppLabel by rememberSaveable(profileId) { mutableStateOf("") }
    var expanded by rememberSaveable(profileId) { mutableStateOf(false) }
    val live = state.phase == ConnPhase.CONNECTED && state.runningProfileId == profileId
    val previewFlow by graph.controller.nextLaunchPreview.collectAsStateWithLifecycle()
    val preview = previewFlow?.takeIf { !live && it.profileId == profileId }
    val evalConfig = preview?.config ?: config
    val evalMode = when {
        live -> state.activeMode ?: state.mode
        preview != null -> preview.mode
        else -> com.wisp.app.service.network.SessionRouting.launchBaseMode(settings)
    }
    val evalScheme = when {
        live -> scheme
        preview != null -> preview.scheme
        else -> scheme
    }
    val applied = if (live) state.appliedPolicy else null
    val eff = when {
        live -> state.appliedEffective ?: SettingsResolver.effectiveSettings(evalConfig, settings)
        preview != null -> preview.effectiveSettings
        else -> state.desiredEffective ?: SettingsResolver.effectiveSettings(evalConfig, settings)
    }
    val tempItems by graph.temporaryRuleStore.items.collectAsStateWithLifecycle()
    val activeTemp = remember(tempItems, profileId, graph.temporaryRuleStore.currentSessionToken()) {
        graph.temporaryRuleStore.activeFor(profileId)
    }
    val policyStateForQuery by graph.policyStore.state.collectAsStateWithLifecycle()
    val bindings = remember(profileId, policyStateForQuery, preview?.remappedNodeIds) {
        policyStateForQuery.remapNodeIds(profileId, preview?.remappedNodeIds.orEmpty())
    }
    val queryPolicy = if (preview != null) bindings.policyFor(profileId) else policy
    val customSets = bindings.customRuleSetsFor(profileId)
    val sceneAppOverrides = preview?.sceneAppOverrides.orEmpty()
    val sceneName = if (live) state.activeSceneName else preview?.sceneName
    val attachedRes = if (live) state.activeAttachedNodes else preview?.attachedNodes ?: attachedResolution
    val queryCustomGroups = if (live) state.activeCustomGroups
    else orch.takeIf { it.profileId == profileId }?.customGroups ?: com.wisp.core.policy.CustomGroupResolution()
    val queryProxyChains = if (live) state.activeProxyChains
    else orch.takeIf { it.profileId == profileId }?.proxyChains ?: com.wisp.core.policy.ProxyChainResolution()
    val activeServicePolicies = bindings.activeServicePolicies(profileId)
    val result = remember(
        evalConfig, evalScheme, evalMode, queryPolicy, globalPolicy, ads, customSets, eff, query, queryApp,
        applied, activeTemp, sceneAppOverrides, sceneName, attachedRes, queryCustomGroups, queryProxyChains, activeServicePolicies,
    ) {
        if (query.isBlank()) null
        else PolicyQuery.evaluate(
            config = evalConfig,
            mode = evalMode,
            scheme = evalScheme,
            policy = queryPolicy,
            adSettings = ads,
            settings = eff,
            input = PolicyQueryInput(query, queryApp.ifEmpty { null }),
            appliedPolicy = applied,
            temporaryRules = activeTemp,
            globalPolicy = globalPolicy,
            customRuleSets = customSets,
            sceneAppOverrides = sceneAppOverrides,
            sceneName = sceneName,
            attachedNodes = attachedRes,
            customGroups = queryCustomGroups,
            servicePolicies = activeServicePolicies,
            proxyChains = queryProxyChains,
        )
    }

    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        WispSearchField(
            value = query,
            onValueChange = { query = it; expanded = false },
            placeholder = "输入域名或 IP 查询走向",
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val appChipText = "应用 ${queryAppLabel.ifEmpty { "不指定" }}".let {
                if (it.length > 12) it.take(11) + "…" else it
            }
            ChoiceChip(
                text = appChipText,
                selected = queryApp.isNotEmpty(),
                onClick = {
                    sheets.open(SheetSpec("query-app") { ctl ->
                        AppPickerSheet(graph, ctl) { app ->
                            queryApp = app?.packageName.orEmpty()
                            queryAppLabel = app?.label.orEmpty()
                        }
                    })
                },
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.weight(1f))
            if (result != null && result.conditions.isNotEmpty()) {
                RowAction(if (expanded) "收起" else "详情", { expanded = !expanded })
            }
        }
        if (query.isNotBlank() && result != null) {
            Spacer(Modifier.height(8.dp))
            val queryError = result.error
            if (queryError != null) {
                Text(queryError, style = WispType.label, color = c.warn)
            } else {
                val contextTag = when {
                    live && !sceneName.isNullOrBlank() -> "当前  $sceneName"
                    live -> "当前预计"
                    preview != null -> preview.contextLabel
                    else -> "下次连接"
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(contextTag, style = WispType.caption, color = c.mid)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        result.targetLabel,
                        style = WispType.bodyStrong,
                        color = c.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.weight(1f))
                    RowAction(
                        text = "实测该网站",
                        onClick = {
                            val hostToTest = query.trim()
                            if (nav != null) {
                                nav.push(AppRoute.SiteDiagnosis(profileId, hostToTest, queryApp.ifEmpty { null }))
                            } else {
                                sheets.open(SheetSpec("site-diag-$profileId-$hostToTest") { ctl ->
                                    com.wisp.app.feature.settings.SiteDiagnosisSheet(
                                        graph = graph,
                                        profileId = profileId,
                                        initialHost = hostToTest,
                                        appPackage = queryApp.ifEmpty { null },
                                        controller = ctl,
                                        onSwitchNode = if (evalConfig.nodes.size > 1) {
                                            {
                                                sheets.open(SheetSpec("default-proxy") { pickCtl ->
                                                    DefaultProxyPicker(graph, profileId, pickCtl)
                                                })
                                            }
                                        } else null,
                                    )
                                })
                            }
                        },
                    )
                }
                Spacer(Modifier.height(3.dp))
                Text(if (result.conditional) "参考：${result.source}" else "命中：${result.source}", style = WispType.caption, color = c.mid)
                if (expanded) {
                    result.conditions.forEach { note ->
                        Spacer(Modifier.height(4.dp))
                        Text(note, style = WispType.caption, color = if (result.conditional) c.warn else c.mid, lineHeight = 19.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun RulesDetailSheet(
    graph: AppGraph,
    config: WispConfig,
    scheme: String,
    effectivePolicy: EffectivePolicy,
    ads: AdSettings,
    state: RunState,
    settings: AppSettings,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val dataState by graph.policyDataUpdater.state.collectAsStateWithLifecycle()
    val defaultView = com.wisp.app.data.DefaultProxyResolver.view(
        config, state.groups, settings.savedSelections[config.id].orEmpty(),
    )
    val dns = state.appliedEffective ?: state.desiredEffective
    val metadata = remember { BundledPolicyData.metadata }

    SheetHeader(title = "规则详情", subtitle = config.name, controller = controller)
    SheetPanel {
        SheetRow(title = "当前方案", value = Scheme.label(scheme))
        InsetDivider(16.dp)
        SheetRow(title = "其他流量", value = cleanPolicyTargetLabel(config, effectivePolicy.finalTarget))
        if (defaultView.selectedId != null || defaultView.groupName.isNotBlank()) {
            InsetDivider(16.dp)
            SheetRow(title = "默认代理", value = defaultView.label)
        }
        InsetDivider(16.dp)
        SheetRow(
            title = "原配置规则",
            value = when (scheme) {
                Scheme.SMART -> "${config.rules.size} 条  未启用"
                Scheme.PROXY_ONLY -> "${config.rules.size} 条  未启用"
                else -> "${config.rules.size} 条  按原顺序"
            },
        )
    }

    if (scheme == Scheme.ORIGINAL && config.rules.isNotEmpty()) {
        Text(
            "原配置规则",
            style = WispType.groupLabel,
            color = c.mid,
            modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 6.dp),
        )
        SheetPanel {
            config.rules.forEachIndexed { idx, rule ->
                if (idx > 0) InsetDivider(16.dp)
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("${idx + 1}", style = WispType.caption, color = c.quiet, modifier = Modifier.width(26.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            when (rule.type) {
                                com.wisp.core.model.RuleTypes.MATCH -> "其他流量"
                                com.wisp.core.model.RuleTypes.RULE_SET -> "规则集 ${config.ruleSets.firstOrNull { it.id == rule.value }?.name ?: rule.value.orEmpty()}"
                                else -> "${rule.type} ${rule.value.orEmpty()}"
                            },
                            style = WispType.label,
                            color = c.ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (rule.noResolve == true) {
                            Spacer(Modifier.height(2.dp))
                            Text("no-resolve", style = WispType.caption, color = c.mid)
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "→ ${policyTargetLabel(config, rule.target)}",
                        style = WispType.caption,
                        color = c.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

    if (config.ruleSets.isNotEmpty()) {
        Text(
            "规则集",
            style = WispType.groupLabel,
            color = c.mid,
            modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 6.dp),
        )
        SheetPanel {
            config.ruleSets.forEachIndexed { i, rs ->
                if (i > 0) InsetDivider(16.dp)
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Text(rs.name.ifBlank { rs.id }, style = WispType.body, color = c.ink)
                    Spacer(Modifier.height(2.dp))
                    Text("${rs.behavior}  ${rs.format}  ${rs.url.takeIf { it.isNotBlank() }?.let { com.wisp.app.data.hostOfUrl(it) ?: "已保存" } ?: "已保存"}", style = WispType.caption, color = c.mid)
                }
            }
        }
    }

    if (dns != null) {
        Text(
            if (state.appliedEffective == null) "下次连接设置" else "当前生效设置",
            style = WispType.groupLabel,
            color = c.mid,
            modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 6.dp),
        )
        SheetPanel {
            SheetRow(title = "Fake-IP", value = if (dns.fakeIp) "开启" else "关闭")
            InsetDivider(16.dp)
            SheetRow(title = "直连 DNS", value = dns.directDns)
            InsetDivider(16.dp)
            SheetRow(title = "远程 DoH", value = com.wisp.app.data.hostOfUrl(dns.remoteDoh) ?: "未设置")
            InsetDivider(16.dp)
            SheetRow(
                title = "代理范围",
                value = when (dns.perAppMode) {
                    PerAppMode.ALL -> "全部应用"
                    PerAppMode.ALLOW -> "仅选 ${dns.allowPackages.size} 个"
                    PerAppMode.DISALLOW -> "排除 ${dns.disallowPackages.size} 个"
                },
            )
            InsetDivider(16.dp)
            SheetRow(title = "日志级别", value = dns.logLevel)
        }
    }

    Text(
        "内置数据",
        style = WispType.groupLabel,
        color = c.mid,
        modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 6.dp),
    )
    SheetPanel {
        SheetRow(
            title = "数据版本",
            value = "${dataState.version}  ${if (dataState.isOverridden) "在线更新" else "随包"}",
        )
        InsetDivider(16.dp)
        SheetRow(
            title = "检查数据更新",
            subtitle = dataState.statusMessage,
            titleColor = if (dataState.checking) c.mid else c.accent,
            value = if (dataState.checking) "检查中" else null,
            valueColor = if (dataState.isError) c.warn else c.mid,
            trailing = if (dataState.checking) {
                { com.wisp.app.ui.SmallSpinner(size = 16.dp) }
            } else null,
            onClick = if (dataState.checking) null else ({
                scope.launch { graph.policyDataUpdater.checkAndUpdate() }
            }),
        )
        if (dataState.isOverridden) {
            InsetDivider(16.dp)
            SheetRow(
                title = "恢复随包数据",
                titleColor = c.mid,
                onClick = if (dataState.checking) null else ({
                    scope.launch { graph.policyDataUpdater.resetToBundled() }
                }),
            )
        }
        metadata.forEach { info ->
            InsetDivider(16.dp)
            SheetRow(
                title = when (info.file) {
                    "domestic_domains.txt" -> "国内域名"
                    "domestic_ips.txt" -> "国内 IP"
                    "ad_domains.txt" -> "广告域名"
                    else -> info.file
                },
                subtitle = info.license,
                value = when (info.file) {
                    "domestic_domains.txt" -> dataState.domesticDomainsCount
                    "domestic_ips.txt" -> dataState.domesticIpsCount
                    "ad_domains.txt" -> dataState.adDomainsCount
                    else -> 0
                }.let { if (it > 0) "$it 条" else "不可用" },
            )
        }
        InsetDivider(16.dp)
        SheetRow(
            title = "服务分流目录",
            value = "${dataState.servicesCount} 项服务",
        )
        if (state.runtimeWarnings.isNotEmpty()) {
            InsetDivider(16.dp)
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                state.runtimeWarnings.forEach { w ->
                    Text("${w.code} ${w.message}", style = WispType.caption, color = c.warn, lineHeight = 19.sp)
                }
            }
        }
        if (ads.enabled && !effectivePolicy.adBuiltinAvailable && ads.blockDomains.isEmpty()) {
            InsetDivider(16.dp)
            Text(
                "内置广告域名数据不可用，广告拦截暂未生效",
                style = WispType.caption,
                color = c.warn,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
    Spacer(Modifier.height(12.dp))
}
