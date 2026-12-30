package com.wisp.desktop.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import com.wisp.core.compile.PerAppMode
import com.wisp.core.policy.Scheme
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.data.LoadedDesktopProfile
import com.wisp.desktop.runtime.resolveRouting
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

internal data class CrossNodeChoice(
    val profile: DesktopProfileMeta,
    val node: Node,
) {
    val key: String get() = "${profile.id}::${node.id}"
}

internal class RulesDrafts(
    val newDomain: MutableState<String>,
    val newRuleTarget: MutableState<String>,
    val newProcess: MutableState<String>,
    val newProcTarget: MutableState<String>,
    val newAdDomain: MutableState<String>,
    val newGroupName: MutableState<String>,
    val newGroupStrategy: MutableState<String>,
    val newGroupKeywords: MutableState<String>,
    val newChainName: MutableState<String>,
    val chainFront: MutableState<CustomNodeRef?>,
    val chainExit: MutableState<CustomNodeRef?>,
    val newRsName: MutableState<String>,
    val newRsUrl: MutableState<String>,
    val newRsFormat: MutableState<String>,
    val newRsBehavior: MutableState<String>,
    val newRsTarget: MutableState<String>,
    val refreshingRsId: MutableState<String?>,
    val testHost: MutableState<String>,
    val testProcess: MutableState<String>,
    val compName: MutableState<String>,
    val compMode: MutableState<LogicalMode>,
    val compTarget: MutableState<String>,
    val predKind: MutableState<String>,
    val predValue: MutableState<String>,
    val predInvert: MutableState<Boolean>,
    val compPredicates: MutableState<List<RulePredicate>>,
)

@Composable
internal fun rememberRulesDrafts(): RulesDrafts = RulesDrafts(
    newDomain = remember { mutableStateOf("") },
    newRuleTarget = remember { mutableStateOf(PolicyTargets.PROXY) },
    newProcess = remember { mutableStateOf("") },
    newProcTarget = remember { mutableStateOf(Targets.DIRECT) },
    newAdDomain = remember { mutableStateOf("") },
    newGroupName = remember { mutableStateOf("") },
    newGroupStrategy = remember { mutableStateOf(CustomGroupStrategy.SMART) },
    newGroupKeywords = remember { mutableStateOf("") },
    newChainName = remember { mutableStateOf("") },
    chainFront = remember { mutableStateOf(null) },
    chainExit = remember { mutableStateOf(null) },
    newRsName = remember { mutableStateOf("") },
    newRsUrl = remember { mutableStateOf("") },
    newRsFormat = remember { mutableStateOf("srs") },
    newRsBehavior = remember { mutableStateOf("classical") },
    newRsTarget = remember { mutableStateOf(PolicyTargets.PROXY) },
    refreshingRsId = remember { mutableStateOf<String?>(null) },
    testHost = remember { mutableStateOf("") },
    testProcess = remember { mutableStateOf("") },
    compName = remember { mutableStateOf("") },
    compMode = remember { mutableStateOf(LogicalMode.AND) },
    compTarget = remember { mutableStateOf(PolicyTargets.PROXY) },
    predKind = remember { mutableStateOf(RulePredicateKind.DOMAIN_SUFFIX) },
    predValue = remember { mutableStateOf("") },
    predInvert = remember { mutableStateOf(false) },
    compPredicates = remember { mutableStateOf(emptyList()) },
)

internal class RuleSaver(
    private val run: (() -> Unit, (DesktopPolicyState) -> DesktopPolicyState) -> Unit,
) {
    operator fun invoke(onSaved: () -> Unit = {}, edit: (DesktopPolicyState) -> DesktopPolicyState) = run(onSaved, edit)
}

internal fun resolveStaticExit(cfg: WispConfig, target: PolicyTarget, selections: Map<String, String>): Node? {
    var id = when (target.kind) {
        PolicyTargetKind.DEFAULT_PROXY -> cfg.defaultProxy
        PolicyTargetKind.NODE, PolicyTargetKind.GROUP, PolicyTargetKind.CHAIN -> target.tag ?: return null
        else -> return null
    }
    val visited = mutableSetOf<String>()
    while (visited.add(id)) {
        cfg.nodes.firstOrNull { it.id == id }?.let { return it }
        id = cfg.groups.firstOrNull { it.id == id }?.selectedMember(selections) ?: return null
    }
    return null
}

internal class DesktopRulePreview(
    active: LoadedDesktopProfile?,
    private val policy: DesktopPolicyState,
    sources: Map<String, WispConfig>,
) {
    private val config = active?.config
    private val routing = active?.let { policy.resolveRouting(it.meta.id, it.config, sources) }
    private val groups = routing?.first ?: com.wisp.core.policy.CustomGroupResolution()
    private val chains = routing?.second ?: com.wisp.core.policy.ProxyChainResolution()
    private val effective = config?.let {
        ProxyChainResolver.injectOutbounds(CustomGroupResolver.injectOutbounds(it, groups), chains)
    }
    private val selections = CustomGroupResolver.defaultSelections(groups) + active?.meta?.selections.orEmpty()

    fun exit(target: PolicyTarget): Node? = effective?.let { resolveStaticExit(it, target, selections) }

    fun evaluate(settings: DesktopSettings, host: String, process: String?) = PolicyQuery.evaluate(
        config = config,
        mode = settings.mode,
        scheme = Scheme.normalize(settings.routingScheme),
        policy = ProfilePolicy(),
        adSettings = policy.adSettings,
        settings = EffectiveSettings(
            fakeIp = settings.fakeIp && settings.tunEnabled,
            fakeIpInet4Range = settings.fakeIpInet4Range,
            appRoutingSupported = true,
            perAppMode = settings.processProxyMode,
            allowPackages = settings.processScope(PerAppMode.ALLOW),
            disallowPackages = settings.processScope(PerAppMode.DISALLOW),
        ),
        input = PolicyQueryInput(host = host, appPackage = process),
        globalPolicy = policy.global,
        customRuleSets = policy.customRuleSets,
        customGroups = groups,
        servicePolicies = policy.servicePolicies.values.toList(),
        proxyChains = chains,
    )
}

@Composable
internal fun rememberRoutingSources(
    graph: DesktopAppGraph,
    profileState: DesktopProfileState,
): Map<String, WispConfig>? {
    val keys = remember(profileState.profiles) { profileState.profiles.map { it.id to it.configVersion } }
    var loaded by remember(keys) { mutableStateOf<Map<String, WispConfig>?>(null) }
    LaunchedEffect(keys) {
        loaded = graph.profileStore.loadAllConfigs()
    }
    return loaded
}

internal fun visibleRulesTab(requested: Int, expert: Boolean): Int =
    if (expert || requested in 0..3) requested else 0

@Composable
fun RulesScreen(
    graph: DesktopAppGraph,
    policy: DesktopPolicyState,
    profileState: DesktopProfileState = DesktopProfileState(),
) {
    val c = LocalDesktopColors.current
    val s = LocalDesktopStrings.current
    val toast = LocalDesktopToast.current
    val scope = rememberCoroutineScope()
    val settings by graph.settingsStore.state.collectAsState()
    var requestedTab by remember { mutableIntStateOf(0) }
    val tab = visibleRulesTab(requestedTab, settings.expertMode)
    var query by remember { mutableStateOf("") }
    val drafts = rememberRulesDrafts()

    LaunchedEffect(settings.expertMode) {
        if (!settings.expertMode) requestedTab = visibleRulesTab(requestedTab, expert = false)
    }

    val save = RuleSaver { onSaved, edit ->
        val result = graph.controller.updatePolicy(edit)
        scope.launch {
            if (result.await()) {
                onSaved()
            } else {
                toast.error(s.tr("保存规则失败", "Failed to save rule"))
            }
        }
    }

    val cleanQuery = query.trim()
    val compositeCount = remember(policy.global.personalRules) { policy.global.personalRules.count { it.isComposite } }
    val basicTabs = listOf(
        0 to "${s.tr("个人规则", "Rules")} ${policy.global.personalRules.size}",
        1 to "${s.tr("常用服务", "Services")} ${policy.servicePolicies.count { it.value.isActive }}",
        2 to "${s.tr("应用分流", "Apps")} ${policy.global.appPolicies.size}",
        3 to s.tr("广告拦截", "Ad Block"),
    )
    val expertTabs = if (settings.expertMode) {
        listOf(
            4 to "${s.tr("策略组", "Groups")} ${policy.customGroups.size}",
            5 to "${s.tr("链式代理", "Chains")} ${policy.proxyChains.size}",
            6 to "${s.tr("组合规则", "Composite")} $compositeCount",
            7 to "${s.tr("规则集", "Rule Sets")} ${policy.customRuleSets.size}",
            8 to s.tr("命中测试", "Tester"),
        )
    } else emptyList()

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
            Row(
                modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()).animateContentSize(tween(220)),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SlidingSegmentedControl(
                    items = basicTabs + expertTabs,
                    selected = tab,
                    onSelect = { requestedTab = it },
                )
                AnimatedVisibility(
                    visible = !settings.expertMode,
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(120)),
                ) {
                    TextActionLink(
                        text = s.tr("+ 专家", "+ Expert"),
                        color = c.mid,
                        onClick = {
                            if (settings.expertMode) return@TextActionLink
                            val result = graph.changeExpertMode(true)
                            scope.launch {
                                if (result.await() == true) {
                                    requestedTab = 4
                                    toast.info(s.tr("已开启专家模式", "Expert Mode enabled"))
                                } else {
                                    toast.error(s.tr("未能切换专家模式", "Failed to switch mode"))
                                }
                            }
                        },
                    )
                }
            }
            DesktopTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = s.tr("搜索规则、服务或策略", "Search rules, services, or policies"),
                modifier = Modifier.width(210.dp),
                leading = { Icon(Icons.Rounded.Search, contentDescription = null, tint = c.quiet, modifier = Modifier.size(14.dp)) },
            )
        }

        when (tab) {
            0 -> RulesPersonalTab(policy, cleanQuery, drafts, save)
            1 -> RulesServicesTab(policy, cleanQuery, save)
            2 -> RulesAppsTab(graph, policy, cleanQuery, drafts, scope, save)
            3 -> RulesAdBlockTab(policy, cleanQuery, drafts, save)
            4 -> RulesCustomGroupsTab(policy, cleanQuery, drafts, save)
            5 -> RulesProxyChainsTab(graph, policy, profileState, cleanQuery, drafts, save)
            6 -> RulesCompositeTab(policy, cleanQuery, drafts, save)
            7 -> RulesRuleSetsTab(graph, policy, cleanQuery, drafts, scope, save)
            else -> RulesHitTesterTab(graph, policy, profileState, settings, drafts)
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
internal fun CrossProfileNodePickerList(
    title: String,
    entries: List<CrossNodeChoice>,
    selectedKey: String?,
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
            items(entries, key = { it.key }) { entry ->
                val sel = entry.key == selectedKey
                val cc = DesktopFormat.regionCode(entry.node.name)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (sel) c.rowActive else Color.Transparent)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onSelect(entry.key) }
                        .padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (!cc.isNullOrBlank()) {
                        Text(cc, style = WispDesktopType.monoStrong, color = if (sel) c.accent else c.quiet)
                    }
                    Text(
                        text = DesktopFormat.cleanNodeName(entry.node.name, cc),
                        style = if (sel) WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold) else WispDesktopType.caption,
                        color = if (sel) c.accent else c.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = entry.profile.name,
                        style = WispDesktopType.small,
                        color = c.quiet,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

internal fun targetDisplay(target: String): String = when (target) {
    Targets.DIRECT -> "直连"
    Targets.REJECT -> "拦截"
    PolicyTargets.PROXY -> "代理"
    else -> target
}

@Composable
internal fun targetColor(target: String) = when (target) {
    Targets.DIRECT -> LocalDesktopColors.current.mid
    Targets.REJECT -> LocalDesktopColors.current.red
    else -> LocalDesktopColors.current.accent
}
