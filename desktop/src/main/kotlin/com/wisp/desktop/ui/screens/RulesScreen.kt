package com.wisp.desktop.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.policy.BundledServiceCatalog
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ServicePolicy
import com.wisp.desktop.data.DesktopPolicyState
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.ui.components.DesktopButton
import com.wisp.desktop.ui.components.DesktopTextField
import com.wisp.desktop.ui.components.SlidingSegmentedControl
import com.wisp.desktop.ui.components.SoftSurface
import com.wisp.desktop.ui.components.TextActionLink
import com.wisp.desktop.ui.components.WispDesktopSwitch
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.WispDesktopType
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
fun RulesScreen(
    graph: DesktopAppGraph,
    policy: DesktopPolicyState,
) {
    val c = LocalDesktopColors.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) } // 0=个人规则, 1=常用服务, 2=Windows应用, 3=广告拦截

    var newDomain by remember { mutableStateOf("") }
    var newRuleTarget by remember { mutableStateOf(PolicyTargets.PROXY) }
    var newProcess by remember { mutableStateOf("") }
    var newProcTarget by remember { mutableStateOf(Targets.DIRECT) }
    var newAdDomain by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 24.dp, end = 24.dp, top = 2.dp, bottom = 22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SlidingSegmentedControl(
            items = listOf(
                0 to "个人规则 · ${policy.global.personalRules.size}",
                1 to "常用服务 · ${policy.servicePolicies.count { it.value.isActive }}",
                2 to "Windows 应用 · ${policy.global.appPolicies.size}",
                3 to "广告拦截",
            ),
            selected = tab,
            onSelect = { tab = it },
        )

        when (tab) {
            0 -> {
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    SoftSurface(modifier = Modifier.weight(1f).fillMaxHeight(), padding = PaddingValues(16.dp)) {
                        if (policy.global.personalRules.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("暂无自定义规则，可在右侧快速添加", style = WispDesktopType.caption, color = c.quiet)
                            }
                        } else {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                items(policy.global.personalRules, key = { it.id }) { rule ->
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
                                            scope.launch {
                                                graph.policyStore.update { cur ->
                                                    cur.copy(global = cur.global.copy(personalRules = cur.global.personalRules.filterNot { it.id == rule.id }))
                                                }
                                                graph.controller.reloadIfRunning()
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
                                    val domain = newDomain.trim().lowercase()
                                    scope.launch {
                                        graph.policyStore.update { cur ->
                                            val r = PersonalRule(
                                                id = "rule_${UUID.randomUUID().toString().replace("-", "").take(10)}",
                                                type = RuleTypes.DOMAIN_SUFFIX,
                                                value = domain,
                                                target = newRuleTarget,
                                            )
                                            cur.copy(global = cur.global.copy(personalRules = listOf(r) + cur.global.personalRules))
                                        }
                                        newDomain = ""
                                        graph.controller.reloadIfRunning()
                                    }
                                },
                            )
                        }
                    }
                }
            }

            1 -> {
                val catalog = remember { BundledServiceCatalog.data.services }
                SoftSurface(modifier = Modifier.weight(1f).fillMaxWidth(), padding = PaddingValues(16.dp)) {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(catalog, key = { it.id }) { svc ->
                            val activePol = policy.servicePolicies[svc.id]
                            val curTarget = if (activePol?.isActive == true) activePol.target else "__default__"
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
                                        "__default__" to "默认",
                                        PolicyTargets.PROXY to "代理",
                                        Targets.DIRECT to "直连",
                                        Targets.REJECT to "拦截",
                                    ),
                                    selected = curTarget,
                                    onSelect = { chosen ->
                                        scope.launch {
                                            graph.policyStore.update { cur ->
                                                if (chosen == "__default__") {
                                                    cur.copy(servicePolicies = cur.servicePolicies - svc.id)
                                                } else {
                                                    cur.copy(servicePolicies = cur.servicePolicies + (svc.id to ServicePolicy(svc.id, chosen)))
                                                }
                                            }
                                            graph.controller.reloadIfRunning()
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }

            2 -> {
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    val entries = policy.global.appPolicies.entries.toList()
                    SoftSurface(modifier = Modifier.weight(1f).fillMaxHeight(), padding = PaddingValues(16.dp)) {
                        if (entries.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("暂无 Windows 应用进程分流策略", style = WispDesktopType.caption, color = c.quiet)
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
                                            scope.launch {
                                                graph.policyStore.update { cur ->
                                                    cur.copy(global = cur.global.copy(appPolicies = cur.global.appPolicies - proc))
                                                }
                                                graph.controller.reloadIfRunning()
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
                                enabled = newProcess.trim().isNotEmpty(),
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    val proc = newProcess.trim()
                                    scope.launch {
                                        graph.policyStore.update { cur ->
                                            cur.copy(global = cur.global.copy(appPolicies = cur.global.appPolicies + (proc to newProcTarget)))
                                        }
                                        newProcess = ""
                                        graph.controller.reloadIfRunning()
                                    }
                                },
                            )
                        }
                    }
                }
            }

            3 -> {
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
                                    scope.launch {
                                        graph.policyStore.update { cur -> cur.copy(adSettings = cur.adSettings.copy(enabled = on)) }
                                        graph.controller.reloadIfRunning()
                                    }
                                },
                            )
                        }
                        Spacer(Modifier.height(18.dp))
                        Text("自定义拦截域名（${policy.adSettings.blockDomains.size}）", style = WispDesktopType.eyebrow, color = c.mid)
                        Spacer(Modifier.height(10.dp))
                        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            items(policy.adSettings.blockDomains) { dom ->
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(dom, style = WispDesktopType.mono, color = c.ink)
                                    TextActionLink("移除", color = c.red) {
                                        scope.launch {
                                            graph.policyStore.update { cur ->
                                                cur.copy(adSettings = cur.adSettings.copy(blockDomains = cur.adSettings.blockDomains - dom))
                                            }
                                            graph.controller.reloadIfRunning()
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
                                    val dom = newAdDomain.trim().lowercase()
                                    scope.launch {
                                        graph.policyStore.update { cur ->
                                            cur.copy(adSettings = cur.adSettings.copy(blockDomains = (cur.adSettings.blockDomains + dom).distinct()))
                                        }
                                        newAdDomain = ""
                                        graph.controller.reloadIfRunning()
                                    }
                                },
                            )
                        }
                    }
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
