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

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import com.wisp.core.policy.CompositeRuleHelper
import com.wisp.core.policy.LogicalMode
import com.wisp.core.policy.RuleConditionGroup
import com.wisp.core.policy.RulePredicate
import com.wisp.core.policy.RulePredicateKind
import com.wisp.desktop.ui.theme.LocalDesktopStrings

@Composable
internal fun androidx.compose.foundation.layout.ColumnScope.RulesPersonalTab(
    policy: DesktopPolicyState,
    cleanQuery: String,
    drafts: RulesDrafts,
    save: RuleSaver,
) {
    val c = LocalDesktopColors.current
    val toast = LocalDesktopToast.current
    var newDomain by drafts.newDomain
    var newRuleTarget by drafts.newRuleTarget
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

@Composable
internal fun androidx.compose.foundation.layout.ColumnScope.RulesServicesTab(
    policy: DesktopPolicyState,
    cleanQuery: String,
    save: RuleSaver,
) {
    val c = LocalDesktopColors.current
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

@Composable
internal fun androidx.compose.foundation.layout.ColumnScope.RulesAppsTab(
    graph: DesktopAppGraph,
    policy: DesktopPolicyState,
    cleanQuery: String,
    drafts: RulesDrafts,
    scope: kotlinx.coroutines.CoroutineScope,
    save: RuleSaver,
) {
    val c = LocalDesktopColors.current
    val toast = LocalDesktopToast.current
    var newProcess by drafts.newProcess
    var newProcTarget by drafts.newProcTarget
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

@Composable
internal fun androidx.compose.foundation.layout.ColumnScope.RulesAdBlockTab(
    policy: DesktopPolicyState,
    cleanQuery: String,
    drafts: RulesDrafts,
    save: RuleSaver,
) {
    val c = LocalDesktopColors.current
    val toast = LocalDesktopToast.current
    var newAdDomain by drafts.newAdDomain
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
