package com.wisp.desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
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
import com.wisp.desktop.ui.components.HairlineH
import com.wisp.desktop.ui.components.HairlineV
import com.wisp.desktop.ui.components.TextActionLink
import com.wisp.desktop.ui.components.UnderlineTab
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

    // Inline add form state
    var newDomain by remember { mutableStateOf("") }
    var newRuleTarget by remember { mutableStateOf(PolicyTargets.PROXY) }
    var newProcess by remember { mutableStateOf("") }
    var newProcTarget by remember { mutableStateOf(Targets.DIRECT) }
    var newAdDomain by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize()) {
        // Subbar: Clean underline tabs
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 28.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            UnderlineTab("个人规则", tab == 0, { tab = 0 }, count = policy.global.personalRules.size.toString())
            UnderlineTab("常用服务", tab == 1, { tab = 1 }, count = policy.servicePolicies.count { it.value.isActive }.toString())
            UnderlineTab("Windows 应用", tab == 2, { tab = 2 }, count = policy.global.appPolicies.size.toString())
            UnderlineTab("广告拦截", tab == 3, { tab = 3 })
        }
        HairlineH()

        when (tab) {
            0 -> {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    // Left: Rules list
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        contentPadding = PaddingValues(horizontal = 28.dp, vertical = 14.dp),
                    ) {
                        if (policy.global.personalRules.isEmpty()) {
                            item {
                                Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                                    Text("暂无自定义规则，可在右侧快速添加", style = WispDesktopType.caption, color = c.quiet)
                                }
                            }
                        } else {
                            items(policy.global.personalRules, key = { it.id }) { rule ->
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    Text(
                                        text = rule.type.replace("_", " ").lowercase(),
                                        style = WispDesktopType.mono,
                                        color = c.quiet,
                                        modifier = Modifier.width(108.dp),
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
                                        modifier = Modifier.width(72.dp),
                                    )
                                    TextActionLink(
                                        text = "删除",
                                        color = c.red,
                                        onClick = {
                                            scope.launch {
                                                graph.policyStore.update { cur ->
                                                    cur.copy(global = cur.global.copy(personalRules = cur.global.personalRules.filterNot { it.id == rule.id }))
                                                }
                                                graph.controller.reloadIfRunning()
                                            }
                                        },
                                    )
                                }
                                HairlineH(soft = true)
                            }
                        }
                    }

                    HairlineV()

                    // Right: Seamless Add Rule panel
                    Column(
                        modifier = Modifier.width(310.dp).fillMaxHeight().padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text("添加域名规则", style = WispDesktopType.eyebrow, color = c.quiet)
                        DesktopTextField(
                            value = newDomain,
                            onValueChange = { newDomain = it },
                            placeholder = "例：openai.com 或 github.com",
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                            TargetChoice("代理", newRuleTarget == PolicyTargets.PROXY) { newRuleTarget = PolicyTargets.PROXY }
                            TargetChoice("直连", newRuleTarget == Targets.DIRECT) { newRuleTarget = Targets.DIRECT }
                            TargetChoice("拦截", newRuleTarget == Targets.REJECT) { newRuleTarget = Targets.REJECT }
                        }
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

            1 -> {
                val catalog = remember { BundledServiceCatalog.data.services }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 28.dp, vertical = 14.dp),
                ) {
                    items(catalog, key = { it.id }) { svc ->
                        val activePol = policy.servicePolicies[svc.id]
                        val curTarget = if (activePol?.isActive == true) activePol.target else null
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(svc.name, style = WispDesktopType.bodyStrong, color = c.ink)
                                Text(svc.category, style = WispDesktopType.caption, color = c.quiet)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                TargetChoice("默认", curTarget == null) {
                                    scope.launch {
                                        graph.policyStore.update { cur ->
                                            cur.copy(servicePolicies = cur.servicePolicies - svc.id)
                                        }
                                        graph.controller.reloadIfRunning()
                                    }
                                }
                                TargetChoice("代理", curTarget == PolicyTargets.PROXY) {
                                    scope.launch {
                                        graph.policyStore.update { cur ->
                                            cur.copy(servicePolicies = cur.servicePolicies + (svc.id to ServicePolicy(svc.id, PolicyTargets.PROXY)))
                                        }
                                        graph.controller.reloadIfRunning()
                                    }
                                }
                                TargetChoice("直连", curTarget == Targets.DIRECT) {
                                    scope.launch {
                                        graph.policyStore.update { cur ->
                                            cur.copy(servicePolicies = cur.servicePolicies + (svc.id to ServicePolicy(svc.id, Targets.DIRECT)))
                                        }
                                        graph.controller.reloadIfRunning()
                                    }
                                }
                                TargetChoice("拦截", curTarget == Targets.REJECT) {
                                    scope.launch {
                                        graph.policyStore.update { cur ->
                                            cur.copy(servicePolicies = cur.servicePolicies + (svc.id to ServicePolicy(svc.id, Targets.REJECT)))
                                        }
                                        graph.controller.reloadIfRunning()
                                    }
                                }
                            }
                        }
                        HairlineH(soft = true)
                    }
                }
            }

            2 -> {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    val entries = policy.global.appPolicies.entries.toList()
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        contentPadding = PaddingValues(horizontal = 28.dp, vertical = 14.dp),
                    ) {
                        if (entries.isEmpty()) {
                            item {
                                Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                                    Text("暂无 Windows 应用进程分流策略（与云端 windowsAppPolicies 自动同步）", style = WispDesktopType.caption, color = c.quiet)
                                }
                            }
                        } else {
                            items(entries, key = { it.key }) { (proc, target) ->
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    Text(proc, style = WispDesktopType.monoStrong, color = c.ink, modifier = Modifier.weight(1f))
                                    Text(targetDisplay(target), style = WispDesktopType.bodyStrong, color = targetColor(target), modifier = Modifier.width(72.dp))
                                    TextActionLink("移除", color = c.red) {
                                        scope.launch {
                                            graph.policyStore.update { cur ->
                                                cur.copy(global = cur.global.copy(appPolicies = cur.global.appPolicies - proc))
                                            }
                                            graph.controller.reloadIfRunning()
                                        }
                                    }
                                }
                                HairlineH(soft = true)
                            }
                        }
                    }

                    HairlineV()

                    Column(
                        modifier = Modifier.width(310.dp).fillMaxHeight().padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text("按进程名分流", style = WispDesktopType.eyebrow, color = c.quiet)
                        DesktopTextField(
                            value = newProcess,
                            onValueChange = { newProcess = it },
                            placeholder = "例：steam.exe 或 Cursor.exe",
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                            TargetChoice("直连", newProcTarget == Targets.DIRECT) { newProcTarget = Targets.DIRECT }
                            TargetChoice("代理", newProcTarget == PolicyTargets.PROXY) { newProcTarget = PolicyTargets.PROXY }
                            TargetChoice("拦截", newProcTarget == Targets.REJECT) { newProcTarget = Targets.REJECT }
                        }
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

            3 -> {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    Column(
                        modifier = Modifier.weight(1f).fillMaxHeight().padding(horizontal = 28.dp, vertical = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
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
                        HairlineH(soft = true)
                        Text("自定义拦截域名（${policy.adSettings.blockDomains.size}）", style = WispDesktopType.eyebrow, color = c.quiet)
                        LazyColumn(Modifier.weight(1f)) {
                            items(policy.adSettings.blockDomains) { dom ->
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 9.dp),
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
                                HairlineH(soft = true)
                            }
                        }
                    }

                    HairlineV()

                    Column(
                        modifier = Modifier.width(310.dp).fillMaxHeight().padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text("新增拦截域名", style = WispDesktopType.eyebrow, color = c.quiet)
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

@Composable
private fun TargetChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = LocalDesktopColors.current
    Text(
        text = label,
        style = if (selected) WispDesktopType.bodyStrong else WispDesktopType.body,
        color = if (selected) c.accent else c.mid,
        modifier = Modifier
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(vertical = 4.dp),
    )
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
