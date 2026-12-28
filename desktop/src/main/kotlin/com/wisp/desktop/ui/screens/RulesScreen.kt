package com.wisp.desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.PolicyTarget
import com.wisp.core.model.Node
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.policy.AttachedNodeResolver
import com.wisp.core.policy.BundledServiceCatalog
import com.wisp.core.policy.ChainHop
import com.wisp.core.policy.ChainHopKind
import com.wisp.core.policy.CustomGroupDef
import com.wisp.core.policy.CustomGroupResolver
import com.wisp.core.policy.CustomGroupStrategy
import com.wisp.core.policy.CustomNodeFilter
import com.wisp.core.policy.CustomNodeRef
import com.wisp.core.policy.CustomRuleSet
import com.wisp.core.policy.PersonalRule
import com.wisp.core.util.NetUtil
import com.wisp.core.policy.PolicyQuery
import com.wisp.core.policy.PolicyQueryInput
import com.wisp.core.policy.PolicyTargetKind
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.ProxyChainDef
import com.wisp.core.policy.ProxyChainResolver
import com.wisp.core.policy.SERVICE_FOLLOW
import com.wisp.desktop.data.DesktopProfileMeta
import com.wisp.desktop.data.DesktopPolicyState
import com.wisp.desktop.data.DesktopProfileState
import com.wisp.desktop.data.windowsProcessName
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.ui.components.DesktopButton
import com.wisp.desktop.ui.components.DesktopTextField
import com.wisp.desktop.ui.components.LocalDesktopToast
import com.wisp.desktop.ui.components.SlidingSegmentedControl
import com.wisp.desktop.ui.components.SoftSurface
import com.wisp.desktop.ui.components.TextActionLink
import com.wisp.desktop.ui.components.WispDesktopSwitch
import com.wisp.desktop.ui.theme.DesktopFormat
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.WispDesktopType
import kotlinx.coroutines.launch
import java.util.UUID

internal fun resolveStaticExit(cfg: WispConfig, target: PolicyTarget, selections: Map<String, String>): Node? {
    var id = when (target.kind) {
        PolicyTargetKind.DEFAULT_PROXY -> cfg.defaultProxy
        PolicyTargetKind.NODE, PolicyTargetKind.GROUP -> target.tag ?: return null
        else -> return null
    }
    val visited = mutableSetOf<String>()
    while (visited.add(id)) {
        cfg.nodes.firstOrNull { it.id == id }?.let { return it }
        id = cfg.groups.firstOrNull { it.id == id }?.selectedMember(selections) ?: return null
    }
    return null
}

@Composable
fun RulesScreen(
    graph: DesktopAppGraph,
    policy: DesktopPolicyState,
    profileState: DesktopProfileState = DesktopProfileState(),
) {
    val c = LocalDesktopColors.current
    val toast = LocalDesktopToast.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) } // 0=个人规则, 1=常用服务, 2=Windows应用, 3=广告拦截, 4=策略组, 5=链式代理, 6=命中测试
    var query by remember { mutableStateOf("") }
    var testHost by remember { mutableStateOf("") }
    var testProcess by remember { mutableStateOf("") }
    val settings by graph.settingsStore.state.collectAsState()

    var newDomain by remember { mutableStateOf("") }
    var newRuleTarget by remember { mutableStateOf(PolicyTargets.PROXY) }
    var newProcess by remember { mutableStateOf("") }
    var newProcTarget by remember { mutableStateOf(Targets.DIRECT) }
    var newAdDomain by remember { mutableStateOf("") }

    // Custom group form state
    var newGroupName by remember { mutableStateOf("") }
    var newGroupStrategy by remember { mutableStateOf(CustomGroupStrategy.SMART) }
    var newGroupKeywords by remember { mutableStateOf("") }

    // Custom rule set form state
    var newRsName by remember { mutableStateOf("") }
    var newRsUrl by remember { mutableStateOf("") }
    var newRsFormat by remember { mutableStateOf("srs") }
    var newRsBehavior by remember { mutableStateOf("classical") }
    var newRsTarget by remember { mutableStateOf(PolicyTargets.PROXY) }
    var refreshingRsId by remember { mutableStateOf<String?>(null) }

    // Proxy chain form state
    var newChainName by remember { mutableStateOf("") }
    val activeProfile = profileState.activeProfile
    val availableNodes = remember(activeProfile?.config?.nodes) { activeProfile?.config?.nodes.orEmpty() }
    var selectedFrontNodeId by remember(activeProfile?.meta?.id, availableNodes) {
        mutableStateOf(availableNodes.firstOrNull()?.id)
    }
    var selectedExitNodeId by remember(activeProfile?.meta?.id, availableNodes) {
        mutableStateOf(availableNodes.getOrNull(1)?.id ?: availableNodes.firstOrNull()?.id)
    }

    fun save(onSaved: () -> Unit = {}, edit: (DesktopPolicyState) -> DesktopPolicyState) {
        val result = graph.controller.updatePolicy(edit)
        scope.launch {
            if (result.await()) {
                onSaved()
            } else {
                toast.error("保存规则失败")
            }
        }
    }

    val cleanQuery = query.trim()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 24.dp, end = 24.dp, top = 2.dp, bottom = 22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                SlidingSegmentedControl(
                    items = listOf(
                        0 to "个人规则 ${policy.global.personalRules.size}",
                        1 to "常用服务 ${policy.servicePolicies.count { it.value.isActive }}",
                        2 to "应用分流 ${policy.global.appPolicies.size}",
                        3 to "广告拦截",
                        4 to "策略组 ${policy.customGroups.size}",
                        5 to "链式代理 ${policy.proxyChains.size}",
                        6 to "规则集 ${policy.customRuleSets.size}",
                        7 to "命中测试",
                    ),
                    selected = tab,
                    onSelect = { tab = it },
                )
            }
            DesktopTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = "搜索规则、服务或策略",
                modifier = Modifier.width(210.dp),
                leading = { Icon(Icons.Rounded.Search, contentDescription = null, tint = c.quiet, modifier = Modifier.size(14.dp)) },
            )
        }

        when (tab) {
            0 -> {
                val filteredRules = remember(policy.global.personalRules, cleanQuery) {
                    if (cleanQuery.isEmpty()) policy.global.personalRules
                    else policy.global.personalRules.filter {
                        it.value.contains(cleanQuery, ignoreCase = true) ||
                            it.type.contains(cleanQuery, ignoreCase = true) ||
                            targetDisplay(it.target).contains(cleanQuery, ignoreCase = true)
                    }
                }
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    SoftSurface(modifier = Modifier.weight(1f).fillMaxHeight(), padding = PaddingValues(16.dp)) {
                        if (filteredRules.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    if (cleanQuery.isEmpty()) "暂无自定义规则，可在右侧快速添加" else "未找到匹配规则",
                                    style = WispDesktopType.caption,
                                    color = c.quiet,
                                )
                            }
                        } else {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                items(filteredRules, key = { it.id }) { rule ->
                                    val hover = remember { MutableInteractionSource() }
                                    val hovered by hover.collectIsHoveredAsState()
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (hovered) c.rowHover else Color.Transparent)
                                            .hoverable(hover)
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    ) {
                                        Text(
                                            text = rule.type.replace("_", " ").lowercase(),
                                            style = WispDesktopType.mono,
                                            color = c.quiet,
                                            modifier = Modifier.width(106.dp),
                                        )
                                        Text(
                                            text = rule.value,
                                            style = WispDesktopType.bodyStrong,
                                            color = c.ink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(
                                            text = targetDisplay(rule.target),
                                            style = WispDesktopType.bodyStrong,
                                            color = targetColor(rule.target),
                                            modifier = Modifier.width(68.dp),
                                        )
                                        TextActionLink("删除", color = c.red) {
                                            save { cur ->
                                                cur.copy(global = cur.global.copy(personalRules = cur.global.personalRules.filterNot { it.id == rule.id }))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    SoftSurface(modifier = Modifier.width(304.dp).fillMaxHeight(), padding = PaddingValues(20.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Text("添加域名规则", style = WispDesktopType.eyebrow, color = c.mid)
                            DesktopTextField(
                                value = newDomain,
                                onValueChange = { newDomain = it },
                                placeholder = "例：openai.com 或 github.com",
                                modifier = Modifier.fillMaxWidth(),
                            )
                            SlidingSegmentedControl(
                                items = listOf(
                                    PolicyTargets.PROXY to "代理",
                                    Targets.DIRECT to "直连",
                                    Targets.REJECT to "拦截",
                                ),
                                selected = newRuleTarget,
                                onSelect = { newRuleTarget = it },
                                fillWidth = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            DesktopButton(
                                text = "添加并应用",
                                primary = true,
                                enabled = newDomain.trim().isNotEmpty(),
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    val input = newDomain
                                    val domain = input.trim().lowercase()
                                    val target = newRuleTarget
                                    save(onSaved = { if (newDomain == input) newDomain = "" }) { cur ->
                                        val r = PersonalRule(
                                            id = "rule_${UUID.randomUUID().toString().replace("-", "").take(10)}",
                                            type = RuleTypes.DOMAIN_SUFFIX,
                                            value = domain,
                                            target = target,
                                        )
                                        cur.copy(global = cur.global.copy(personalRules = listOf(r) + cur.global.personalRules))
                                    }
                                },
                            )
                        }
                    }
                }
            }

            1 -> {
                val catalog = remember(cleanQuery) {
                    val all = BundledServiceCatalog.data.services
                    if (cleanQuery.isEmpty()) all
                    else all.filter {
                        it.name.contains(cleanQuery, ignoreCase = true) ||
                            it.category.contains(cleanQuery, ignoreCase = true) ||
                            it.id.contains(cleanQuery, ignoreCase = true)
                    }
                }
                SoftSurface(modifier = Modifier.weight(1f).fillMaxWidth(), padding = PaddingValues(16.dp)) {
                    if (catalog.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("未找到匹配的常用服务", style = WispDesktopType.caption, color = c.quiet)
                        }
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            items(catalog, key = { it.id }) { svc ->
                                val activePol = policy.servicePolicies[svc.id]
                                val curTarget = if (activePol?.isActive == true) activePol.target else SERVICE_FOLLOW
                                val hover = remember { MutableInteractionSource() }
                                val hovered by hover.collectIsHoveredAsState()
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (hovered) c.rowHover else Color.Transparent)
                                        .hoverable(hover)
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(svc.name, style = WispDesktopType.bodyStrong, color = c.ink)
                                        Text(svc.category, style = WispDesktopType.caption, color = c.quiet)
                                    }
                                    SlidingSegmentedControl(
                                        items = listOf(
                                            SERVICE_FOLLOW to "默认",
                                            PolicyTargets.PROXY to "代理",
                                            Targets.DIRECT to "直连",
                                            Targets.REJECT to "拦截",
                                        ),
                                        selected = curTarget,
                                        onSelect = { chosen ->
                                            save { cur -> cur.withServiceTarget(svc.id, chosen) }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            2 -> {
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    val entries = remember(policy.global.appPolicies, cleanQuery) {
                        policy.global.appPolicies.entries.filter { (proc, target) ->
                            cleanQuery.isEmpty() ||
                                proc.contains(cleanQuery, ignoreCase = true) ||
                                targetDisplay(target).contains(cleanQuery, ignoreCase = true)
                        }
                    }
                    SoftSurface(modifier = Modifier.weight(1f).fillMaxHeight(), padding = PaddingValues(16.dp)) {
                        if (entries.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    if (cleanQuery.isEmpty()) "暂无 Windows 应用进程分流策略" else "未找到匹配的应用策略",
                                    style = WispDesktopType.caption,
                                    color = c.quiet,
                                )
                            }
                        } else {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                items(entries, key = { it.key }) { (proc, target) ->
                                    val hover = remember { MutableInteractionSource() }
                                    val hovered by hover.collectIsHoveredAsState()
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (hovered) c.rowHover else Color.Transparent)
                                            .hoverable(hover)
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    ) {
                                        Text(proc, style = WispDesktopType.monoStrong, color = c.ink, modifier = Modifier.weight(1f))
                                        Text(targetDisplay(target), style = WispDesktopType.bodyStrong, color = targetColor(target), modifier = Modifier.width(68.dp))
                                        TextActionLink("移除", color = c.red) {
                                            save { cur ->
                                                cur.copy(global = cur.global.copy(appPolicies = cur.global.appPolicies - proc))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    SoftSurface(modifier = Modifier.width(304.dp).fillMaxHeight(), padding = PaddingValues(20.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Text("按进程名分流", style = WispDesktopType.eyebrow, color = c.mid)
                            DesktopTextField(
                                value = newProcess,
                                onValueChange = { newProcess = it },
                                placeholder = "例：steam.exe 或 Cursor.exe",
                                modifier = Modifier.fillMaxWidth(),
                            )
                            SlidingSegmentedControl(
                                items = listOf(
                                    Targets.DIRECT to "直连",
                                    PolicyTargets.PROXY to "代理",
                                    Targets.REJECT to "拦截",
                                ),
                                selected = newProcTarget,
                                onSelect = { newProcTarget = it },
                                fillWidth = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            DesktopButton(
                                text = "添加应用策略",
                                primary = true,
                                enabled = windowsProcessName(newProcess) != null,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    val input = newProcess
                                    val result = graph.controller.addQuickProcessRule(input, newProcTarget)
                                    scope.launch {
                                        if (!result.await()) toast.error("保存规则失败")
                                        else if (newProcess == input) newProcess = ""
                                    }
                                },
                            )
                        }
                    }
                }
            }

            3 -> {
                val filteredAds = remember(policy.adSettings.blockDomains, cleanQuery) {
                    if (cleanQuery.isEmpty()) policy.adSettings.blockDomains
                    else policy.adSettings.blockDomains.filter { it.contains(cleanQuery, ignoreCase = true) }
                }
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    SoftSurface(modifier = Modifier.weight(1f).fillMaxHeight(), padding = PaddingValues(20.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("内置广告与追踪域名拦截", style = WispDesktopType.bodyStrong, color = c.ink)
                            WispDesktopSwitch(
                                checked = policy.adSettings.enabled,
                                onCheckedChange = { on ->
                                    save { cur -> cur.copy(adSettings = cur.adSettings.copy(enabled = on)) }
                                },
                            )
                        }
                        Spacer(Modifier.height(18.dp))
                        Text("自定义拦截域名（${policy.adSettings.blockDomains.size}）", style = WispDesktopType.eyebrow, color = c.mid)
                        Spacer(Modifier.height(10.dp))
                        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            items(filteredAds) { dom ->
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(dom, style = WispDesktopType.mono, color = c.ink)
                                    TextActionLink("移除", color = c.red) {
                                        save { cur ->
                                            cur.copy(adSettings = cur.adSettings.copy(blockDomains = cur.adSettings.blockDomains - dom))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    SoftSurface(modifier = Modifier.width(304.dp).fillMaxHeight(), padding = PaddingValues(20.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Text("新增拦截域名", style = WispDesktopType.eyebrow, color = c.mid)
                            DesktopTextField(
                                value = newAdDomain,
                                onValueChange = { newAdDomain = it },
                                placeholder = "例：doubleclick.net",
                                modifier = Modifier.fillMaxWidth(),
                            )
                            DesktopButton(
                                text = "加入黑名单",
                                primary = true,
                                enabled = newAdDomain.trim().isNotEmpty(),
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    val input = newAdDomain
                                    val dom = input.trim().lowercase()
                                    save(onSaved = { if (newAdDomain == input) newAdDomain = "" }) { cur ->
                                        cur.copy(adSettings = cur.adSettings.copy(blockDomains = (cur.adSettings.blockDomains + dom).distinct()))
                                    }
                                },
                            )
                        }
                    }
                }
            }

            4 -> {
                val filteredGroups = remember(policy.customGroups, cleanQuery) {
                    if (cleanQuery.isEmpty()) policy.customGroups
                    else policy.customGroups.filter {
                        it.name.contains(cleanQuery, ignoreCase = true) ||
                            it.filter.includeKeywords.any { k -> k.contains(cleanQuery, ignoreCase = true) }
                    }
                }
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    SoftSurface(modifier = Modifier.weight(1f).fillMaxHeight(), padding = PaddingValues(16.dp)) {
                        if (filteredGroups.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    if (cleanQuery.isEmpty()) "暂无自定义策略组，创建后支持跨端云同步" else "未找到匹配的策略组",
                                    style = WispDesktopType.caption,
                                    color = c.quiet,
                                )
                            }
                        } else {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(filteredGroups, key = { it.id }) { grp ->
                                    val hover = remember(grp.id) { MutableInteractionSource() }
                                    val hovered by hover.collectIsHoveredAsState()
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (hovered) c.rowHover else c.surfaceSubtle)
                                            .border(0.75.dp, c.surfaceBorder, RoundedCornerShape(10.dp))
                                            .hoverable(hover)
                                            .padding(horizontal = 14.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text(grp.name, style = WispDesktopType.bodyStrong, color = c.ink)
                                            val strat = CustomGroupStrategy.label(grp.strategy)
                                            val kws = grp.filter.includeKeywords.joinToString("、")
                                            val detail = if (kws.isNotBlank()) "$strat  关键词：$kws" else strat
                                            Text(detail, style = WispDesktopType.small, color = c.mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        TextActionLink("删除", color = c.red) {
                                            save { cur -> cur.withoutGroup(grp.id) }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    SoftSurface(modifier = Modifier.width(304.dp).fillMaxHeight(), padding = PaddingValues(20.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Text("新建自定义策略组", style = WispDesktopType.eyebrow, color = c.mid)
                            DesktopTextField(
                                value = newGroupName,
                                onValueChange = { newGroupName = it },
                                placeholder = "策略组名称（如：AI 专用）",
                                modifier = Modifier.fillMaxWidth(),
                            )
                            SlidingSegmentedControl(
                                items = listOf(
                                    CustomGroupStrategy.SMART to "智能",
                                    CustomGroupStrategy.LATENCY to "延迟",
                                    CustomGroupStrategy.FALLBACK to "故障转移",
                                    CustomGroupStrategy.MANUAL to "手动",
                                ),
                                selected = newGroupStrategy,
                                onSelect = { newGroupStrategy = it },
                                fillWidth = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            DesktopTextField(
                                value = newGroupKeywords,
                                onValueChange = { newGroupKeywords = it },
                                placeholder = "节点筛选关键词（逗号分隔，选填）",
                                modifier = Modifier.fillMaxWidth(),
                            )
                            DesktopButton(
                                text = "创建策略组",
                                primary = true,
                                enabled = newGroupName.trim().isNotEmpty(),
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    val nameInput = newGroupName
                                    val kwInput = newGroupKeywords
                                    val keywords = kwInput.split(',', '，', ' ')
                                        .map { it.trim() }
                                        .filter { it.isNotEmpty() }
                                        .distinct()
                                    val strat = newGroupStrategy
                                    save(onSaved = {
                                        if (newGroupName == nameInput) newGroupName = ""
                                        if (newGroupKeywords == kwInput) newGroupKeywords = ""
                                        toast.success("已创建策略组「${nameInput.trim()}」")
                                    }) { cur ->
                                        val def = CustomGroupDef(
                                            id = "cg_${UUID.randomUUID().toString().replace("-", "").take(10)}",
                                            name = nameInput.trim(),
                                            strategy = strat,
                                            order = cur.customGroups.size,
                                            dynamicEnabled = true,
                                            filter = CustomNodeFilter(includeKeywords = keywords),
                                        )
                                        cur.copy(customGroups = cur.customGroups + def)
                                    }
                                },
                            )
                        }
                    }
                }
            }

            5 -> {
                val filteredChains = remember(policy.proxyChains, cleanQuery) {
                    if (cleanQuery.isEmpty()) policy.proxyChains
                    else policy.proxyChains.filter {
                        it.name.contains(cleanQuery, ignoreCase = true) ||
                            it.front.cachedLabel.contains(cleanQuery, ignoreCase = true) ||
                            it.exit.cachedLabel.contains(cleanQuery, ignoreCase = true)
                    }
                }
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    SoftSurface(modifier = Modifier.weight(1f).fillMaxHeight(), padding = PaddingValues(16.dp)) {
                        if (filteredChains.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    if (cleanQuery.isEmpty()) "暂无链式代理，可组合「前置中转 → 落地出口」" else "未找到匹配的链式代理",
                                    style = WispDesktopType.caption,
                                    color = c.quiet,
                                )
                            }
                        } else {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(filteredChains, key = { it.id }) { chain ->
                                    val hover = remember(chain.id) { MutableInteractionSource() }
                                    val hovered by hover.collectIsHoveredAsState()
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (hovered) c.rowHover else c.surfaceSubtle)
                                            .border(0.75.dp, c.surfaceBorder, RoundedCornerShape(10.dp))
                                            .hoverable(hover)
                                            .padding(horizontal = 14.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text(chain.name, style = WispDesktopType.bodyStrong, color = c.ink)
                                            val frontLbl = chain.front.cachedLabel.ifBlank { chain.front.node?.cachedNodeName ?: "前置节点" }
                                            val exitLbl = chain.exit.cachedLabel.ifBlank { chain.exit.node?.cachedNodeName ?: "落地节点" }
                                            Text("$frontLbl  →  $exitLbl", style = WispDesktopType.small, color = c.accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        WispDesktopSwitch(
                                            checked = chain.enabled,
                                            onCheckedChange = { on ->
                                                save { cur ->
                                                    cur.copy(proxyChains = cur.proxyChains.map { if (it.id == chain.id) it.copy(enabled = on) else it })
                                                }
                                            },
                                        )
                                        TextActionLink("删除", color = c.red) {
                                            save { cur -> cur.withoutChain(chain.id) }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    SoftSurface(modifier = Modifier.width(324.dp).fillMaxHeight(), padding = PaddingValues(20.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("新建链式代理", style = WispDesktopType.eyebrow, color = c.mid)
                            if (activeProfile == null || availableNodes.size < 2) {
                                Text("当前配置至少需要 2 个节点才能创建前置链式代理", style = WispDesktopType.caption, color = c.quiet)
                            } else {
                                DesktopTextField(
                                    value = newChainName,
                                    onValueChange = { newChainName = it },
                                    placeholder = "链式名称（如：香港中转 → 美国住宅）",
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                NodePickerList(
                                    title = "前置中转节点",
                                    nodes = availableNodes,
                                    selectedId = selectedFrontNodeId,
                                    onSelect = { selectedFrontNodeId = it },
                                    modifier = Modifier.weight(1f),
                                )
                                NodePickerList(
                                    title = "落地出口节点",
                                    nodes = availableNodes,
                                    selectedId = selectedExitNodeId,
                                    onSelect = { selectedExitNodeId = it },
                                    modifier = Modifier.weight(1f),
                                )
                                val canCreateChain = newChainName.trim().isNotEmpty() &&
                                    selectedFrontNodeId != null &&
                                    selectedExitNodeId != null &&
                                    selectedFrontNodeId != selectedExitNodeId
                                DesktopButton(
                                    text = "创建链式代理",
                                    primary = true,
                                    enabled = canCreateChain,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        val frontNode = availableNodes.firstOrNull { it.id == selectedFrontNodeId } ?: return@DesktopButton
                                        val exitNode = availableNodes.firstOrNull { it.id == selectedExitNodeId } ?: return@DesktopButton
                                        if (frontNode.id == exitNode.id) {
                                            toast.warning("前置节点与落地节点不能相同")
                                            return@DesktopButton
                                        }
                                        val chainNameInput = newChainName
                                        save(onSaved = {
                                            if (newChainName == chainNameInput) newChainName = ""
                                            toast.success("已创建链式代理「${chainNameInput.trim()}」")
                                        }) { cur ->
                                            val def = ProxyChainDef(
                                                id = "pc_${UUID.randomUUID().toString().replace("-", "").take(10)}",
                                                name = chainNameInput.trim(),
                                                front = chainHop(activeProfile.meta, frontNode),
                                                exit = chainHop(activeProfile.meta, exitNode),
                                                order = cur.proxyChains.size,
                                            )
                                            cur.copy(proxyChains = cur.proxyChains + def)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }

            6 -> {
                val filteredSets = remember(policy.customRuleSets, cleanQuery) {
                    if (cleanQuery.isEmpty()) policy.customRuleSets
                    else policy.customRuleSets.filter {
                        it.name.contains(cleanQuery, ignoreCase = true) ||
                            it.url.contains(cleanQuery, ignoreCase = true)
                    }
                }
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    SoftSurface(modifier = Modifier.weight(1f).fillMaxHeight(), padding = PaddingValues(16.dp)) {
                        if (filteredSets.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    if (cleanQuery.isEmpty()) "暂无外部规则集，支持 .srs / Clash YAML / 文本列表并支持云同步" else "未找到匹配的规则集",
                                    style = WispDesktopType.caption,
                                    color = c.quiet,
                                )
                            }
                        } else {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(filteredSets, key = { it.id }) { rs ->
                                    val hover = remember(rs.id) { MutableInteractionSource() }
                                    val hovered by hover.collectIsHoveredAsState()
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (hovered) c.rowHover else c.surfaceSubtle)
                                            .border(0.75.dp, c.surfaceBorder, RoundedCornerShape(10.dp))
                                            .hoverable(hover)
                                            .padding(horizontal = 14.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text(rs.name, style = WispDesktopType.bodyStrong, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            val statusText = when {
                                                !rs.lastError.isNullOrBlank() -> "拉取异常：${rs.lastError}"
                                                rs.hasCache && rs.entryCount > 0 -> "${rs.format.uppercase()}  ${rs.entryCount} 条  ${DesktopFormat.bytes(rs.sizeBytes)}  → ${targetDisplay(rs.target)}"
                                                rs.hasCache -> "${rs.format.uppercase()}  ${DesktopFormat.bytes(rs.sizeBytes)}  → ${targetDisplay(rs.target)}"
                                                else -> "${rs.format.uppercase()}  未缓存  → ${targetDisplay(rs.target)}"
                                            }
                                            Text(
                                                text = statusText,
                                                style = WispDesktopType.small,
                                                color = if (!rs.lastError.isNullOrBlank()) c.red else c.mid,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        TextActionLink(
                                            text = if (refreshingRsId == rs.id) "更新中…" else "更新",
                                            color = c.accent,
                                        ) {
                                            if (refreshingRsId != null) return@TextActionLink
                                            refreshingRsId = rs.id
                                            scope.launch {
                                                graph.ruleSetManager.refresh(rs.id)
                                                    .onSuccess {
                                                        graph.controller.reloadIfRunning()
                                                        toast.success("已更新规则集「${it.name}」")
                                                    }
                                                    .onFailure { err ->
                                                        toast.error(err.message ?: "更新规则集失败")
                                                    }
                                                refreshingRsId = null
                                            }
                                        }
                                        WispDesktopSwitch(
                                            checked = rs.enabled,
                                            onCheckedChange = { on ->
                                                save { cur ->
                                                    cur.copy(customRuleSets = cur.customRuleSets.map { if (it.id == rs.id) it.copy(enabled = on) else it })
                                                }
                                            },
                                        )
                                        TextActionLink("删除", color = c.red) {
                                            save(onSaved = { graph.ruleSetManager.deleteCache(rs) }) { cur ->
                                                cur.copy(customRuleSets = cur.customRuleSets.filterNot { it.id == rs.id })
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    SoftSurface(modifier = Modifier.width(316.dp).fillMaxHeight(), padding = PaddingValues(20.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("添加外部规则集", style = WispDesktopType.eyebrow, color = c.mid)
                            DesktopTextField(newRsName, { newRsName = it }, "名称（如 OpenAI / Telegram）", modifier = Modifier.fillMaxWidth())
                            DesktopTextField(newRsUrl, { newRsUrl = it }, "HTTPS 规则集链接", modifier = Modifier.fillMaxWidth())
                            SlidingSegmentedControl(
                                items = listOf("srs" to ".srs", "yaml" to "YAML", "text" to "文本"),
                                selected = newRsFormat,
                                onSelect = { newRsFormat = it },
                                fillWidth = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (newRsFormat != "srs") {
                                SlidingSegmentedControl(
                                    items = listOf("classical" to "Classical", "domain" to "Domain", "ipcidr" to "IP-CIDR"),
                                    selected = newRsBehavior,
                                    onSelect = { newRsBehavior = it },
                                    fillWidth = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            SlidingSegmentedControl(
                                items = listOf(PolicyTargets.PROXY to "代理", Targets.DIRECT to "直连", Targets.REJECT to "拦截"),
                                selected = newRsTarget,
                                onSelect = { newRsTarget = it },
                                fillWidth = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            DesktopButton(
                                text = "添加并拉取",
                                primary = true,
                                enabled = newRsName.trim().isNotEmpty() && NetUtil.isValidHttpsUrl(newRsUrl.trim()),
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    val nameTrim = newRsName.trim()
                                    val urlTrim = newRsUrl.trim()
                                    val fmt = newRsFormat
                                    val beh = if (fmt == "srs") "" else newRsBehavior
                                    val tgt = newRsTarget
                                    val id = "rs_${UUID.randomUUID().toString().replace("-", "").take(10)}"
                                    val item = CustomRuleSet(
                                        id = id,
                                        name = nameTrim,
                                        url = urlTrim,
                                        format = fmt,
                                        behavior = beh,
                                        target = tgt,
                                    )
                                    save(onSaved = {
                                        newRsName = ""
                                        newRsUrl = ""
                                        scope.launch {
                                            refreshingRsId = id
                                            graph.ruleSetManager.refresh(id)
                                                .onSuccess {
                                                    graph.controller.reloadIfRunning()
                                                    toast.success("已添加并缓存「$nameTrim」")
                                                }
                                                .onFailure { err ->
                                                    toast.warning("已添加规则集，但拉取失败：${err.message}")
                                                }
                                            refreshingRsId = null
                                        }
                                    }) { cur ->
                                        cur.copy(customRuleSets = cur.customRuleSets + item)
                                    }
                                },
                            )
                        }
                    }
                }
            }

            else -> {
                // Rule Match Inspector — directly backed by :core PolicyQuery
                val evalResult = remember(testHost, testProcess, activeProfile, policy, settings.mode, settings.fakeIp) {
                    val hostTrim = testHost.trim()
                    if (hostTrim.isEmpty()) null
                    else {
                        val cfg = activeProfile?.config
                        val effectiveSettings = EffectiveSettings(
                            fakeIp = settings.fakeIp,
                            appRoutingSupported = true,
                        )
                        val groupsRes = if (cfg != null) {
                            CustomGroupResolver.resolve(
                                hostProfileId = cfg.id,
                                hostConfig = cfg,
                                customGroups = policy.customGroups,
                                sourceConfigs = mapOf(cfg.id to cfg),
                            )
                        } else com.wisp.core.policy.CustomGroupResolution()
                        val chainsRes = if (cfg != null) {
                            ProxyChainResolver.resolve(
                                hostProfileId = cfg.id,
                                hostConfig = cfg,
                                chains = policy.proxyChains,
                                customGroups = groupsRes,
                                sourceConfigs = mapOf(cfg.id to cfg),
                            )
                        } else com.wisp.core.policy.ProxyChainResolution()
                        PolicyQuery.evaluate(
                            config = cfg,
                            mode = settings.mode,
                            scheme = com.wisp.core.policy.Scheme.normalize(settings.routingScheme),
                            policy = ProfilePolicy(),
                            adSettings = policy.adSettings,
                            settings = effectiveSettings,
                            input = PolicyQueryInput(
                                host = hostTrim,
                                appPackage = testProcess.trim().takeIf { it.isNotEmpty() },
                            ),
                            globalPolicy = policy.global,
                            customRuleSets = policy.customRuleSets,
                            customGroups = groupsRes,
                            servicePolicies = policy.servicePolicies.values.toList(),
                            proxyChains = chainsRes,
                        )
                    }
                }

                // Resolve active exit node when target is proxy / custom group
                val resolvedExitNode = remember(evalResult, activeProfile) {
                    val cfg = activeProfile?.config ?: return@remember null
                    val target = evalResult?.target ?: return@remember null
                    resolveStaticExit(cfg, target, activeProfile.meta.selections)?.let { n ->
                        DesktopFormat.cleanNodeName(n.name, DesktopFormat.regionCode(n.name)?.ifBlank { null })
                    }
                }

                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    SoftSurface(modifier = Modifier.width(340.dp).fillMaxHeight(), padding = PaddingValues(18.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("规则命中测试", style = WispDesktopType.bodyStrong, color = c.ink)
                            DesktopTextField(
                                value = testHost,
                                onValueChange = { testHost = it },
                                placeholder = "输入域名或 IP（如 openai.com / 1.1.1.1）",
                                modifier = Modifier.fillMaxWidth(),
                            )
                            DesktopTextField(
                                value = testProcess,
                                onValueChange = { testProcess = it },
                                placeholder = "进程名（选填，如 chrome.exe / Code.exe）",
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf("openai.com", "github.com", "bilibili.com").forEach { sample ->
                                    TextActionLink(sample, color = c.mid) { testHost = sample }
                                }
                            }
                        }
                    }

                    SoftSurface(modifier = Modifier.weight(1f).fillMaxHeight(), padding = PaddingValues(20.dp)) {
                        if (evalResult == null) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("在左侧输入域名、IP 或进程名，即时查看规则命中路径", style = WispDesktopType.caption, color = c.quiet)
                            }
                        } else if (!evalResult.ok) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(evalResult.error ?: "无法评估", style = WispDesktopType.bodyMedium, color = c.red)
                            }
                        } else {
                            val badgeColor = when (evalResult.target?.kind) {
                                PolicyTargetKind.DIRECT -> c.mid
                                PolicyTargetKind.REJECT -> c.red
                                else -> c.accent
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text("匹配去向", style = WispDesktopType.caption, color = c.mid)
                                    Text(
                                        text = evalResult.targetLabel.ifBlank { "代理" },
                                        style = WispDesktopType.bodyStrong,
                                        color = badgeColor,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(badgeColor.copy(alpha = 0.12f))
                                            .padding(horizontal = 10.dp, vertical = 4.dp),
                                    )
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("命中规则", style = WispDesktopType.caption, color = c.mid)
                                    Text(evalResult.source.ifBlank { "默认路由" }, style = WispDesktopType.bodyMedium, color = c.ink)
                                }
                                if (!resolvedExitNode.isNullOrBlank()) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("当前出口节点", style = WispDesktopType.caption, color = c.mid)
                                        Text(resolvedExitNode, style = WispDesktopType.bodyStrong, color = c.accent)
                                    }
                                }
                                if (evalResult.conditions.isNotEmpty()) {
                                    Box(Modifier.fillMaxWidth().height(0.8.dp).background(c.surfaceBorder))
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        evalResult.conditions.forEach { note ->
                                            Text("• $note", style = WispDesktopType.small, color = c.quiet)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun chainHop(profile: DesktopProfileMeta, node: Node) = ChainHop(
    kind = ChainHopKind.NODE,
    node = CustomNodeRef(
        sourceProfileId = profile.id,
        sourceNodeId = node.id,
        paramHash = AttachedNodeResolver.nodeParamHash(node),
        cachedNodeName = node.name,
        cachedSourceName = profile.name,
    ),
    cachedLabel = DesktopFormat.cleanNodeName(node.name, DesktopFormat.regionCode(node.name)),
    cachedSourceName = profile.name,
)

@Composable
private fun NodePickerList(
    title: String,
    nodes: List<com.wisp.core.model.Node>,
    selectedId: String?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalDesktopColors.current
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = WispDesktopType.small, color = c.mid)
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .heightIn(min = 76.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(c.surfaceSubtle)
                .border(0.75.dp, c.surfaceBorder, RoundedCornerShape(10.dp))
                .padding(4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items(nodes, key = { it.id }) { node ->
                val sel = node.id == selectedId
                val cc = DesktopFormat.regionCode(node.name)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (sel) c.rowActive else Color.Transparent)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onSelect(node.id) }
                        .padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (!cc.isNullOrBlank()) {
                        Text(cc, style = WispDesktopType.monoStrong, color = if (sel) c.accent else c.quiet)
                    }
                    Text(
                        text = DesktopFormat.cleanNodeName(node.name, cc),
                        style = if (sel) WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold) else WispDesktopType.caption,
                        color = if (sel) c.accent else c.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

private fun targetDisplay(target: String): String = when (target) {
    Targets.DIRECT -> "直连"
    Targets.REJECT -> "拦截"
    PolicyTargets.PROXY -> "代理"
    else -> target
}

@Composable
private fun targetColor(target: String) = when (target) {
    Targets.DIRECT -> LocalDesktopColors.current.mid
    Targets.REJECT -> LocalDesktopColors.current.red
    else -> LocalDesktopColors.current.accent
}
