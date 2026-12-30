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
internal fun androidx.compose.foundation.layout.ColumnScope.RulesCustomGroupsTab(
    policy: DesktopPolicyState,
    cleanQuery: String,
    drafts: RulesDrafts,
    save: RuleSaver,
) {
    val c = LocalDesktopColors.current
    val toast = LocalDesktopToast.current
    var newGroupName by drafts.newGroupName
    var newGroupStrategy by drafts.newGroupStrategy
    var newGroupKeywords by drafts.newGroupKeywords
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

@Composable
internal fun androidx.compose.foundation.layout.ColumnScope.RulesProxyChainsTab(
    graph: DesktopAppGraph,
    policy: DesktopPolicyState,
    profileState: DesktopProfileState,
    cleanQuery: String,
    drafts: RulesDrafts,
    save: RuleSaver,
) {
    val c = LocalDesktopColors.current
    val s = LocalDesktopStrings.current
    val toast = LocalDesktopToast.current
    var newChainName by drafts.newChainName
    var allConfigs by remember(profileState.profiles) { mutableStateOf<Map<String, WispConfig>>(emptyMap()) }
    LaunchedEffect(profileState.profiles) {
        allConfigs = graph.profileStore.loadAllConfigs()
    }
    val allEntries = remember(profileState.profiles, allConfigs, profileState.activeProfile) {
        val merged = buildMap {
            putAll(allConfigs)
            profileState.activeProfile?.let { put(it.meta.id, it.config) }
        }
        profileState.profiles.flatMap { meta ->
            merged[meta.id]?.nodes.orEmpty().map { node -> CrossNodeChoice(meta, node) }
        }
    }
    var selectedFrontKey by remember(allEntries) { mutableStateOf(allEntries.firstOrNull()?.key) }
    var selectedExitKey by remember(allEntries) { mutableStateOf(allEntries.getOrNull(1)?.key ?: allEntries.firstOrNull()?.key) }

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
                        if (cleanQuery.isEmpty()) s.tr("暂无链式代理，支持同订阅或跨订阅组合「前置中转 → 落地出口」", "No proxy chains yet. Combine nodes across any imported profile.")
                        else s.tr("未找到匹配的链式代理", "No matching proxy chains"),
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
                                val frontSrc = chain.front.cachedSourceName.takeIf { it.isNotBlank() }?.let { " [$it]" }.orEmpty()
                                val exitSrc = chain.exit.cachedSourceName.takeIf { it.isNotBlank() }?.let { " [$it]" }.orEmpty()
                                Text("$frontLbl$frontSrc  →  $exitLbl$exitSrc", style = WispDesktopType.small, color = c.accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            WispDesktopSwitch(
                                checked = chain.enabled,
                                onCheckedChange = { on ->
                                    save({}) { cur ->
                                        cur.copy(proxyChains = cur.proxyChains.map { if (it.id == chain.id) it.copy(enabled = on) else it })
                                    }
                                },
                            )
                            TextActionLink(s.tr("删除", "Delete"), color = c.red) {
                                save({}) { cur -> cur.withoutChain(chain.id) }
                            }
                        }
                    }
                }
            }
        }

        SoftSurface(modifier = Modifier.width(340.dp).fillMaxHeight(), padding = PaddingValues(20.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(s.tr("新建链式代理（支持跨订阅）", "New Proxy Chain (Cross-Profile)"), style = WispDesktopType.eyebrow, color = c.mid)
                if (allEntries.size < 2) {
                    Text(s.tr("至少需要 2 个可用节点才能创建链式代理", "At least 2 nodes are required"), style = WispDesktopType.caption, color = c.quiet)
                } else {
                    DesktopTextField(
                        value = newChainName,
                        onValueChange = { newChainName = it },
                        placeholder = s.tr("链式名称（如：香港中转 → 美国住宅）", "Chain name (e.g. HK Relay → US Home)"),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    CrossProfileNodePickerList(
                        title = s.tr("前置中转节点", "Relay (Front) Node"),
                        entries = allEntries,
                        selectedKey = selectedFrontKey,
                        onSelect = { selectedFrontKey = it },
                        modifier = Modifier.weight(1f),
                    )
                    CrossProfileNodePickerList(
                        title = s.tr("落地出口节点", "Exit Node"),
                        entries = allEntries,
                        selectedKey = selectedExitKey,
                        onSelect = { selectedExitKey = it },
                        modifier = Modifier.weight(1f),
                    )
                    val canCreateChain = newChainName.trim().isNotEmpty() &&
                        selectedFrontKey != null &&
                        selectedExitKey != null &&
                        selectedFrontKey != selectedExitKey
                    DesktopButton(
                        text = s.tr("创建链式代理", "Create Chain"),
                        primary = true,
                        enabled = canCreateChain,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val front = allEntries.firstOrNull { it.key == selectedFrontKey } ?: return@DesktopButton
                            val exit = allEntries.firstOrNull { it.key == selectedExitKey } ?: return@DesktopButton
                            if (front.key == exit.key) {
                                toast.warning(s.tr("前置节点与落地节点不能相同", "Front and exit nodes must differ"))
                                return@DesktopButton
                            }
                            val chainNameInput = newChainName
                            save({
                                if (newChainName == chainNameInput) newChainName = ""
                                toast.success(s.tr("已创建链式代理「${chainNameInput.trim()}」", "Created chain ${chainNameInput.trim()}"))
                            }) { cur ->
                                val def = ProxyChainDef(
                                    id = "pc_${UUID.randomUUID().toString().replace("-", "").take(10)}",
                                    name = chainNameInput.trim(),
                                    front = chainHop(front.profile, front.node),
                                    exit = chainHop(exit.profile, exit.node),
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

@Composable
internal fun androidx.compose.foundation.layout.ColumnScope.RulesCompositeTab(
    policy: DesktopPolicyState,
    cleanQuery: String,
    drafts: RulesDrafts,
    save: RuleSaver,
) {
    val c = LocalDesktopColors.current
    val s = LocalDesktopStrings.current
    val toast = LocalDesktopToast.current
    var compName by drafts.compName
    var compMode by drafts.compMode
    var compTarget by drafts.compTarget
    var predKind by drafts.predKind
    var predValue by drafts.predValue
    var predInvert by drafts.predInvert
    var draftPredicates by drafts.compPredicates

    val compositeRules = remember(policy.global.personalRules, cleanQuery) {
        policy.global.personalRules
            .filter { it.isComposite }
            .filter {
                cleanQuery.isEmpty() ||
                    it.displayTitle().contains(cleanQuery, ignoreCase = true) ||
                    targetDisplay(it.target).contains(cleanQuery, ignoreCase = true)
            }
    }

    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        SoftSurface(modifier = Modifier.weight(1f).fillMaxHeight(), padding = PaddingValues(16.dp)) {
            if (compositeRules.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        s.tr("暂无组合规则，可用 AND / OR 组合域名、端口、协议或进程条件", "No composite rules yet. Combine domain, port, protocol, or app predicates."),
                        style = WispDesktopType.caption,
                        color = c.quiet,
                    )
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(compositeRules, key = { it.id }) { rule ->
                        val hover = remember(rule.id) { MutableInteractionSource() }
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
                                Text(rule.displayTitle(), style = WispDesktopType.bodyStrong, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                rule.composite?.let { group ->
                                    Text(
                                        text = CompositeRuleHelper.summarize(group),
                                        style = WispDesktopType.small,
                                        color = c.mid,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Text(
                                text = targetDisplay(rule.target),
                                style = WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold),
                                color = targetColor(rule.target),
                            )
                            WispDesktopSwitch(
                                checked = rule.enabled,
                                onCheckedChange = { on ->
                                    save({}) { cur ->
                                        cur.copy(
                                            global = cur.global.copy(
                                                personalRules = cur.global.personalRules.map {
                                                    if (it.id == rule.id) it.copy(enabled = on) else it
                                                },
                                            ),
                                        )
                                    }
                                },
                            )
                            TextActionLink(s.tr("删除", "Delete"), color = c.red) {
                                save({}) { cur ->
                                    cur.copy(global = cur.global.copy(personalRules = cur.global.personalRules.filterNot { it.id == rule.id }))
                                }
                            }
                        }
                    }
                }
            }
        }

        SoftSurface(modifier = Modifier.width(348.dp).fillMaxHeight(), padding = PaddingValues(20.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
                Text(s.tr("新建组合规则", "New Composite Rule"), style = WispDesktopType.eyebrow, color = c.mid)
                DesktopTextField(
                    value = compName,
                    onValueChange = { compName = it },
                    placeholder = s.tr("规则名称（选填，如：开发终端走代理）", "Rule name (optional)"),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(s.tr("逻辑组合", "Logic"), style = WispDesktopType.caption, color = c.mid)
                    SlidingSegmentedControl(
                        items = listOf(LogicalMode.AND to "AND（全部满足）", LogicalMode.OR to "OR（任一满足）"),
                        selected = compMode,
                        onSelect = { compMode = it },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(s.tr("匹配去向", "Action"), style = WispDesktopType.caption, color = c.mid)
                    SlidingSegmentedControl(
                        items = listOf(PolicyTargets.PROXY to s.tr("代理", "Proxy"), Targets.DIRECT to s.tr("直连", "Direct"), Targets.REJECT to s.tr("拦截", "Reject")),
                        selected = compTarget,
                        onSelect = { compTarget = it },
                    )
                }
                Box(Modifier.fillMaxWidth().height(0.75.dp).background(c.surfaceBorder))
                Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    SlidingSegmentedControl(
                        items = listOf(
                            RulePredicateKind.DOMAIN_SUFFIX to s.tr("域名后缀", "Domain"),
                            RulePredicateKind.IP_CIDR to "IP",
                            RulePredicateKind.PORT to s.tr("端口", "Port"),
                            RulePredicateKind.NETWORK to "TCP/UDP",
                            RulePredicateKind.PACKAGE_NAME to s.tr("进程", "Process"),
                        ),
                        selected = predKind,
                        onSelect = { predKind = it },
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    DesktopTextField(
                        value = predValue,
                        onValueChange = { predValue = it },
                        placeholder = when (predKind) {
                            RulePredicateKind.DOMAIN_SUFFIX -> "example.com"
                            RulePredicateKind.IP_CIDR -> "10.0.0.0/8"
                            RulePredicateKind.PORT -> "443 / 8000:8080"
                            RulePredicateKind.NETWORK -> "tcp / udp"
                            else -> "chrome.exe"
                        },
                        modifier = Modifier.weight(1f),
                    )
                    DesktopButton(
                        text = if (predInvert) "NOT" else "+",
                        accentSoft = true,
                        onClick = {
                            val raw = predValue.trim()
                            if (raw.isEmpty()) return@DesktopButton
                            val pred = RulePredicate(kind = predKind, value = raw, invert = predInvert)
                            val normalized = CompositeRuleHelper.normalizePredicate(pred)
                            if (normalized == null) {
                                toast.warning(s.tr("条件格式不正确，请检查输入", "Invalid predicate value"))
                                return@DesktopButton
                            }
                            draftPredicates = draftPredicates + normalized
                            predValue = ""
                            predInvert = false
                        },
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WispDesktopSwitch(checked = predInvert, onCheckedChange = { predInvert = it })
                    Text(s.tr("对当前条件取反 (NOT)", "Invert predicate (NOT)"), style = WispDesktopType.small, color = c.mid)
                }

                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(draftPredicates.indices.toList(), key = { it }) { idx ->
                        val p = draftPredicates[idx]
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(c.surfaceSubtle)
                                .border(0.75.dp, c.surfaceBorder, RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = (if (p.invert) "NOT " else "") + "${RulePredicateKind.label(p.kind)}: ${p.value}",
                                style = WispDesktopType.small,
                                color = c.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            TextActionLink(s.tr("移除", "Remove"), color = c.red) {
                                draftPredicates = draftPredicates.filterIndexed { i, _ -> i != idx }
                            }
                        }
                    }
                }

                DesktopButton(
                    text = s.tr("保存组合规则", "Save Composite Rule"),
                    primary = true,
                    enabled = draftPredicates.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val group = RuleConditionGroup(mode = compMode, predicates = draftPredicates)
                        val err = CompositeRuleHelper.validate(group)
                        if (err != null) {
                            toast.warning(err)
                            return@DesktopButton
                        }
                        val ruleName = compName.trim().takeIf { it.isNotEmpty() }
                        val target = compTarget
                        save({
                            compName = ""
                            draftPredicates = emptyList()
                            toast.success(s.tr("已添加组合规则", "Composite rule added"))
                        }) { cur ->
                            val item = PersonalRule(
                                id = "cr_${UUID.randomUUID().toString().replace("-", "").take(10)}",
                                type = RuleTypes.COMPOSITE,
                                value = CompositeRuleHelper.summarize(group),
                                target = target,
                                name = ruleName,
                                composite = group,
                            )
                            cur.copy(global = cur.global.copy(personalRules = listOf(item) + cur.global.personalRules))
                        }
                    },
                )
            }
        }
    }
}

@Composable
internal fun androidx.compose.foundation.layout.ColumnScope.RulesRuleSetsTab(
    graph: DesktopAppGraph,
    policy: DesktopPolicyState,
    cleanQuery: String,
    drafts: RulesDrafts,
    scope: kotlinx.coroutines.CoroutineScope,
    save: RuleSaver,
) {
    val c = LocalDesktopColors.current
    val toast = LocalDesktopToast.current
    var newRsName by drafts.newRsName
    var newRsUrl by drafts.newRsUrl
    var newRsFormat by drafts.newRsFormat
    var newRsBehavior by drafts.newRsBehavior
    var newRsTarget by drafts.newRsTarget
    var refreshingRsId by drafts.refreshingRsId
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

@Composable
internal fun androidx.compose.foundation.layout.ColumnScope.RulesHitTesterTab(
    graph: DesktopAppGraph,
    policy: DesktopPolicyState,
    profileState: DesktopProfileState,
    settings: com.wisp.desktop.data.DesktopSettings,
    drafts: RulesDrafts,
) {
    val c = LocalDesktopColors.current
    val activeProfile = profileState.activeProfile
    var testHost by drafts.testHost
    var testProcess by drafts.testProcess
    var allConfigs by remember(profileState.profiles) { mutableStateOf<Map<String, WispConfig>>(emptyMap()) }
    LaunchedEffect(profileState.profiles) {
        allConfigs = graph.profileStore.loadAllConfigs()
    }
// Rule Match Inspector — directly backed by :core PolicyQuery
val evalResult = remember(testHost, testProcess, activeProfile, allConfigs, policy, settings.mode, settings.fakeIp) {
    val hostTrim = testHost.trim()
    if (hostTrim.isEmpty()) null
    else {
        val cfg = activeProfile?.config
        val sourceConfigs = if (cfg != null) allConfigs + (cfg.id to cfg) else allConfigs
        val effectiveSettings = EffectiveSettings(
            fakeIp = settings.fakeIp,
            appRoutingSupported = true,
        )
        val groupsRes = if (cfg != null) {
            CustomGroupResolver.resolve(
                hostProfileId = cfg.id,
                hostConfig = cfg,
                customGroups = policy.customGroups,
                sourceConfigs = sourceConfigs,
            )
        } else com.wisp.core.policy.CustomGroupResolution()
        val chainsRes = if (cfg != null) {
            ProxyChainResolver.resolve(
                hostProfileId = cfg.id,
                hostConfig = cfg,
                chains = policy.proxyChains,
                customGroups = groupsRes,
                sourceConfigs = sourceConfigs,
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
