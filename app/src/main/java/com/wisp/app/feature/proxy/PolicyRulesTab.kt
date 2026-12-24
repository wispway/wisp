package com.wisp.app.feature.proxy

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppSettings
import com.wisp.app.data.SettingsResolver
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.RunState
import com.wisp.app.ui.ChoiceChip
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.Pressable
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.SchemeSheet
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.ToggleRow
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispToggle
import com.wisp.app.ui.WispType
import com.wisp.core.compile.PerAppMode
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.BundledPolicyData
import com.wisp.core.policy.EffectivePolicy
import com.wisp.core.policy.PolicyEngine
import com.wisp.core.policy.PolicyQuery
import com.wisp.core.policy.PolicyQueryInput
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.Scheme
import kotlinx.coroutines.launch

@Composable
fun PolicyDirtyPanel(graph: AppGraph, modifier: Modifier = Modifier) {
    val c = LocalWispColors.current
    val state by graph.controller.state.collectAsStateWithLifecycle()
    Panel(padding = PaddingValues(0.dp), modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 20.dp, end = 8.dp),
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
 * Rules tab: scheme query, personal rules, ad blocking, per-app policy and "其他流量"
 * (PRD §3.5 B, CONTRACT §10 B). Uses the same [PolicyQuery]/[PolicyEngine] plan as compilation.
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
    val scope = rememberCoroutineScope()
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val live = state.phase == ConnPhase.CONNECTED && state.runningProfileId == profileId
    val applied = state.appliedPolicy.takeIf { live }
    val scheme = Scheme.normalize(applied?.scheme ?: index.profiles.firstOrNull { it.id == profileId }?.scheme)
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val policy = policyState.profiles[profileId] ?: ProfilePolicy()
    val ads = policyState.adSettings
    val supported = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q

    if ((state.policyDirty || state.nodeDirty) && live) {
        PolicyDirtyPanel(graph, Modifier.padding(bottom = 12.dp))
    }

    var queryVisible by rememberSaveable(profileId) { mutableStateOf(false) }
    val effectivePolicy = applied ?: remember(config, scheme, policy, ads) {
        PolicyEngine.build(config, scheme, policy, ads)
    }
    Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 4.dp)) {
        WispRow(
            title = "分流方案",
            value = Scheme.label(scheme) + if (live && state.recovery.appliedOverrideScheme != null) " · 自动" else "",
            onClick = {
                sheets.open(SheetSpec("proxy-scheme") { ctl ->
                    SchemeSheet(scheme, reload = live && state.activeMode == ProxyMode.RULE, onSelect = { chosen ->
                        ctl.close()
                        graph.controller.setScheme(profileId, chosen)
                    }, controller = ctl)
                })
            },
        )
        RowDivider(Modifier.padding(horizontal = 20.dp))
        WispRow(
            title = "其他流量",
            value = PolicyEngine.targetLabel(config, effectivePolicy.finalTarget),
            chevron = false,
        )
        RowDivider(Modifier.padding(horizontal = 20.dp))
        WispRow(
            title = "规则详情",
            onClick = {
                sheets.open(SheetSpec("rule-detail-$profileId") { ctl ->
                    RulesDetailSheet(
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
        RowDivider(Modifier.padding(horizontal = 20.dp))
        WispRow(
            title = "查询走向", chevron = false,
            trailing = {
                androidx.compose.material3.Icon(if (queryVisible) WispIcons.Close else WispIcons.Search,
                    contentDescription = if (queryVisible) "收起查询" else null, tint = c.accent)
            },
            onClick = { queryVisible = !queryVisible },
        )
        if (queryVisible) {
            PolicyQueryPanel(
                graph = graph,
                config = config,
                profileId = profileId,
                scheme = scheme,
                policy = policy,
                ads = ads,
                state = state,
                settings = settings,
                sheets = sheets,
            )
        }
    }

    // ---- temporary exceptions (after ad layer, before personal rules)
    com.wisp.app.feature.connections.TemporaryRuleListPanel(graph, profileId, config)

    val addRule = {
        sheets.open(SheetSpec("rule-new-$profileId") { ctl -> PersonalRuleSheet(graph, profileId, config, ctl) })
    }
    if (policy.personalRules.isEmpty()) {
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(top = 12.dp)) {
            WispRow(
                title = "添加个人规则", titleColor = c.accent, chevron = false,
                trailing = { androidx.compose.material3.Icon(WispIcons.PlusSmall, contentDescription = null, tint = c.accent) },
                onClick = addRule,
            )
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            GroupTitle("个人规则 · ${policy.personalRules.size}", Modifier.weight(1f))
            IconTool(WispIcons.PlusSmall, "新增个人规则", onClick = addRule, tint = c.accent)
        }
        Panel(padding = PaddingValues(0.dp)) {
            policy.personalRules.forEachIndexed { i, rule ->
                if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 57.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Pressable(
                        onClick = {
                            sheets.open(SheetSpec("rule-edit-${rule.id}") { ctl ->
                                PersonalRuleSheet(graph, profileId, config, ctl, existingId = rule.id)
                            })
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 57.dp).padding(start = 20.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    rule.value,
                                    style = WispType.body,
                                    color = if (rule.enabled) c.ink else c.mid,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    buildString {
                                        append(personalTypeLabel(rule.type))
                                        append(" · ")
                                        append(policyTargetLabel(config, rule.target))
                                        if (!rule.enabled) append(" · 已停用")
                                    },
                                    style = WispType.caption,
                                    color = if (rule.enabled) c.mid else c.quiet,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    Pressable(
                        onClick = {
                            scope.launch {
                                if (graph.policyStore.upsertPersonalRule(profileId, rule.copy(enabled = !rule.enabled))) {
                                    graph.controller.markPolicyChanged()
                                }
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

    // ---- ad blocking
    Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(top = 16.dp, bottom = 4.dp)) {
        val adBuiltin = remember { BundledPolicyData.data.adDomains.size }
        ToggleRow(
            title = "广告拦截",
            subtitle = if (adBuiltin == 0) "内置名单不可用" else null,
            checked = ads.enabled,
            onChange = { on ->
                scope.launch {
                    if (graph.policyStore.setAdEnabled(on)) graph.controller.markPolicyChanged()
                }
            },
        )
        RowDivider(Modifier.padding(horizontal = 20.dp))
        WispRow(
            title = "广告名单",
            value = (ads.blockDomains.size + ads.allowDomains.size).takeIf { it > 0 }?.let { "$it 条自定义" },
            onClick = {
                sheets.open(SheetSpec("ad-block") { ctl -> AdBlockSheet(graph, ctl) })
            },
        )
        RowDivider(Modifier.padding(horizontal = 20.dp))
        WispRow(
            title = "分应用策略",
            enabled = supported,
            chevron = supported,
            value = when {
                !supported -> "需要 Android 10 及以上"
                policy.appPolicies.isEmpty() -> "跟随规则"
                else -> "${policy.appPolicies.size} 个例外"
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
    ads: AdSettings,
    state: RunState,
    settings: AppSettings,
    sheets: SheetController,
) {
    val c = LocalWispColors.current
    var query by rememberSaveable(profileId) { mutableStateOf("") }
    var queryApp by rememberSaveable(profileId) { mutableStateOf("") }
    var queryAppLabel by rememberSaveable(profileId) { mutableStateOf("") }
    var expanded by rememberSaveable(profileId) { mutableStateOf(false) }
    val live = state.phase == ConnPhase.CONNECTED && state.runningProfileId == profileId
    val mode = if (live) state.activeMode ?: state.mode else state.mode
    val applied = if (live) state.appliedPolicy else null
    val eff = (if (live) state.appliedEffective else state.desiredEffective) ?: remember(config, settings) {
        SettingsResolver.effectiveSettings(config, settings)
    }
    val tempItems by graph.temporaryRuleStore.items.collectAsStateWithLifecycle()
    val activeTemp = remember(tempItems, profileId, graph.temporaryRuleStore.currentSessionToken()) {
        graph.temporaryRuleStore.activeFor(profileId)
    }
    val result = remember(config, scheme, mode, policy, ads, eff, query, queryApp, applied, activeTemp) {
        if (query.isBlank()) null
        else PolicyQuery.evaluate(
            config = config,
            mode = mode,
            scheme = scheme,
            policy = policy,
            adSettings = ads,
            settings = eff,
            input = PolicyQueryInput(query, queryApp.ifEmpty { null }),
            appliedPolicy = applied,
            temporaryRules = activeTemp,
        )
    }

    Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it; expanded = false },
            placeholder = { Text("域名或 IP", style = WispType.label, color = c.quiet) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = ruleFieldColors(),
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val appChipText = "应用：${queryAppLabel.ifEmpty { "不指定" }}".let {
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (live) "当前预计" else if (mode == ProxyMode.DIRECT) "当前模式" else "下次连接", style = WispType.caption, color = c.mid)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        result.targetLabel,
                        style = WispType.bodyStrong,
                        color = c.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                Spacer(Modifier.height(3.dp))
                Text(if (result.conditional) "参考：${result.source}" else "命中：${result.source}", style = WispType.caption, color = c.mid)
                if (expanded) {
                    result.conditions.forEach { note ->
                        Spacer(Modifier.height(4.dp))
                        Text("· $note", style = WispType.caption, color = if (result.conditional) c.warn else c.mid, lineHeight = 19.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun RulesDetailSheet(
    config: WispConfig,
    scheme: String,
    effectivePolicy: EffectivePolicy,
    ads: AdSettings,
    state: RunState,
    settings: AppSettings,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val defaultName = com.wisp.app.data.DefaultProxyResolver.view(
        config, state.groups, settings.savedSelections[config.id].orEmpty(),
    ).label
    val dns = state.appliedEffective ?: state.desiredEffective
    val metadata = remember { BundledPolicyData.metadata }

    SheetHeader(title = "规则详情", subtitle = config.name, controller = controller)
    SheetPanel {
        SheetRow(title = "当前方案", value = Scheme.label(scheme))
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(title = "其他流量", value = PolicyEngine.targetLabel(config, effectivePolicy.finalTarget))
        if (defaultName != "默认代理") {
            RowDivider(Modifier.padding(horizontal = 20.dp))
            SheetRow(title = "默认代理", value = defaultName)
        }
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(
            title = "原配置规则",
            value = when (scheme) {
                Scheme.SMART -> "${config.rules.size} 条 · 未启用"
                Scheme.PROXY_ONLY -> "${config.rules.size} 条 · 未启用"
                else -> "${config.rules.size} 条 · 按原顺序"
            },
        )
    }

    if (scheme == Scheme.ORIGINAL && config.rules.isNotEmpty()) {
        Text(
            "原配置规则",
            style = WispType.groupLabel,
            color = c.mid,
            modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 8.dp),
        )
        SheetPanel {
            config.rules.forEachIndexed { idx, rule ->
                if (idx > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(horizontal = 20.dp, vertical = 8.dp),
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
            modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 8.dp),
        )
        SheetPanel {
            config.ruleSets.forEachIndexed { i, rs ->
                if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
                    Text(rs.name.ifBlank { rs.id }, style = WispType.body, color = c.ink)
                    Spacer(Modifier.height(2.dp))
                    Text("${rs.behavior} · ${rs.format} · ${rs.url.takeIf { it.isNotBlank() }?.let { com.wisp.app.data.hostOfUrl(it) ?: "已保存" } ?: "已保存"}", style = WispType.caption, color = c.mid)
                }
            }
        }
    }

    if (dns != null) {
        Text(
            if (state.appliedEffective == null) "下次连接设置" else "当前生效设置",
            style = WispType.groupLabel,
            color = c.mid,
            modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 8.dp),
        )
        SheetPanel {
            SheetRow(title = "Fake-IP", value = if (dns.fakeIp) "开启" else "关闭")
            RowDivider(Modifier.padding(horizontal = 20.dp))
            SheetRow(title = "直连 DNS", value = dns.directDns)
            RowDivider(Modifier.padding(horizontal = 20.dp))
            SheetRow(title = "远程 DoH", value = com.wisp.app.data.hostOfUrl(dns.remoteDoh) ?: "未设置")
            RowDivider(Modifier.padding(horizontal = 20.dp))
            SheetRow(
                title = "接管范围",
                value = when (dns.perAppMode) {
                    PerAppMode.ALL -> "全部应用"
                    PerAppMode.ALLOW -> "仅代理所选（${dns.allowPackages.size}）"
                    PerAppMode.DISALLOW -> "排除所选（${dns.disallowPackages.size}）"
                },
            )
            RowDivider(Modifier.padding(horizontal = 20.dp))
            SheetRow(title = "日志级别", value = dns.logLevel)
        }
    }

    Text(
        "内置数据",
        style = WispType.groupLabel,
        color = c.mid,
        modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 8.dp),
    )
    SheetPanel {
        SheetRow(title = "数据版本", value = "${BundledPolicyData.VERSION} · 随包")
        metadata.forEach { info ->
            RowDivider(Modifier.padding(horizontal = 20.dp))
            SheetRow(
                title = when (info.file) {
                    "domestic_domains.txt" -> "国内域名"
                    "domestic_ips.txt" -> "国内 IP"
                    "ad_domains.txt" -> "广告域名"
                    else -> info.file
                },
                subtitle = info.license,
                value = when (info.file) {
                    "domestic_domains.txt" -> BundledPolicyData.data.domesticDomains.size
                    "domestic_ips.txt" -> BundledPolicyData.data.domesticIps.size
                    "ad_domains.txt" -> BundledPolicyData.data.adDomains.size
                    else -> 0
                }.let { if (it > 0) "$it 条" else "不可用" },
            )
        }
        if (state.runtimeWarnings.isNotEmpty()) {
            RowDivider(Modifier.padding(horizontal = 20.dp))
            Column(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
                state.runtimeWarnings.forEach { w ->
                    Text("${w.code} ${w.message}", style = WispType.caption, color = c.warn, lineHeight = 19.sp)
                }
            }
        }
        if (ads.enabled && !effectivePolicy.adBuiltinAvailable && ads.blockDomains.isEmpty()) {
            RowDivider(Modifier.padding(horizontal = 20.dp))
            Text(
                "内置广告域名数据不可用，广告拦截未生效。",
                style = WispType.caption,
                color = c.warn,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            )
        }
    }
    Spacer(Modifier.height(12.dp))
}
