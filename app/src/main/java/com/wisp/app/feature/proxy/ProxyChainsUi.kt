package com.wisp.app.feature.proxy

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.RunState
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LaterButton
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.StatusPill
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.ToggleRow
import com.wisp.app.ui.WispAlert
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispSearchField
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.WispTextField
import com.wisp.app.ui.WispType
import com.wisp.app.ui.nodeProtocolLabel
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.AttachedMissingPolicy
import com.wisp.core.policy.AttachedNodeResolver
import com.wisp.core.policy.ChainCompatSeverity
import com.wisp.core.policy.ChainCompatibility
import com.wisp.core.policy.ChainHop
import com.wisp.core.policy.ChainHopKind
import com.wisp.core.policy.CustomGroupResolution
import com.wisp.core.policy.CustomNodeRef
import com.wisp.core.policy.PolicyTarget
import com.wisp.core.policy.ProxyChainDef
import com.wisp.core.policy.ProxyChainResolution
import com.wisp.core.policy.ProxyChainResolver
import com.wisp.core.policy.ResolvedProxyChain
import com.wisp.core.policy.RouteTopologyResolver
import kotlinx.coroutines.launch

/**
 * Two-hop visual proxy chains section inside `代理 → 策略组` (v1.11.0).
 * Hidden for single-node single-subscription users so simple setups stay uncluttered.
 */
@Composable
internal fun ProxyChainsSection(
    graph: AppGraph,
    config: WispConfig,
    state: RunState,
    sheets: SheetController,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val testState by graph.nodeTestStore.state.collectAsStateWithLifecycle()

    val chainDefs = remember(policyState.proxyChains) {
        policyState.proxyChains.sortedWith(compareBy<ProxyChainDef> { it.order }.thenBy { it.name })
    }
    val totalNodes = remember(index.profiles, config.nodes.size) {
        maxOf(config.nodes.size, index.profiles.sumOf { it.nodes })
    }
    if (chainDefs.isEmpty() && totalNodes < 2 && policyState.customGroups.isEmpty()) return

    val connected = state.phase == ConnPhase.CONNECTED && state.runningProfileId == config.id
    var previewOrch by remember(config.id) {
        mutableStateOf(CustomGroupResolution() to ProxyChainResolution())
    }
    LaunchedEffect(config, policyState.customGroups, chainDefs, index, testState, connected) {
        if (!connected) {
            previewOrch = graph.repository.resolveOrchestration(config.id, config, policyState.customGroups, chainDefs)
        }
    }
    val customGroupsRes = if (connected) state.activeCustomGroups else previewOrch.first
    val chainsRes = if (connected) state.activeProxyChains else previewOrch.second
    val kernelSelected = remember(state.groups) { state.groups.associate { it.tag to it.selected } }
    var expandedId by rememberSaveable(config.id) { mutableStateOf<String?>(null) }
    var probingChainId by remember { mutableStateOf<String?>(null) }
    var probeFeedback by remember(config.id, connected) { mutableStateOf<Map<String, String>>(emptyMap()) }

    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        GroupTitle("链式代理", top = 0.dp, bottom = 0.dp)
        RowAction(
            text = "新建链路",
            onClick = {
                sheets.open(SheetSpec("proxy-chain-new") { ctl ->
                    ProxyChainEditorSheet(graph = graph, hostConfig = config, existing = null, controller = ctl)
                })
            },
        )
    }

    if (chainDefs.isEmpty()) {
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 14.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .rowPressFeedback(onClick = {
                        sheets.open(SheetSpec("proxy-chain-new") { ctl ->
                            ProxyChainEditorSheet(graph = graph, hostConfig = config, existing = null, controller = ctl)
                        })
                    })
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(WispIcons.Route, contentDescription = null, tint = c.accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("组合入口中转与落地出口", style = WispType.bodyStrong, color = c.ink)
                    Spacer(Modifier.height(2.dp))
                    Text("支持策略组作为前置自动优选", style = WispType.caption, color = c.mid)
                }
                Icon(WispIcons.Plus, contentDescription = "新建链路", tint = c.accent, modifier = Modifier.size(16.dp))
            }
        }
        return
    }

    Column(
        modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        chainDefs.forEach { def ->
            val resolved = chainsRes.byId(def.id)
            val isExpanded = expandedId == def.id
            val topology = remember(config, def, customGroupsRes, chainsRes, kernelSelected, connected) {
                RouteTopologyResolver.resolve(
                    config = config,
                    target = PolicyTarget.chain(def.id),
                    customGroups = customGroupsRes,
                    proxyChains = chainsRes,
                    kernelSelected = if (connected) kernelSelected else emptyMap(),
                    requireLive = connected,
                )
            }
            val warnCount = resolved?.compatIssues?.count { it.severity == ChainCompatSeverity.WARN } ?: 0

            Panel(padding = PaddingValues(0.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .rowPressFeedback(onClick = { expandedId = if (isExpanded) null else def.id })
                        .padding(14.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            WispIcons.Route,
                            contentDescription = null,
                            tint = if (resolved?.available == false || !def.enabled) c.warn else c.accent,
                            modifier = Modifier.size(17.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            def.name,
                            style = WispType.bodyStrong.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(6.dp))
                        when {
                            !def.enabled -> StatusPill("已停用", StatusTone.NEUTRAL)
                            resolved?.available == false -> StatusPill("不可用", StatusTone.WARN)
                            warnCount > 0 -> StatusPill("注意", StatusTone.WARN)
                            else -> StatusPill("双跳", StatusTone.ACCENT)
                        }
                        IconTool(
                            WispIcons.Edit,
                            "编辑 ${def.name}",
                            onClick = {
                                sheets.open(SheetSpec("proxy-chain-edit-${def.id}") { ctl ->
                                    ProxyChainEditorSheet(graph = graph, hostConfig = config, existing = def, controller = ctl)
                                })
                            },
                            tint = c.mid,
                        )
                    }

                    Spacer(Modifier.height(8.dp))
                    TopologyTrail(topology = topology, showHeader = true)

                    probeFeedback[def.id]?.let { msg ->
                        Spacer(Modifier.height(6.dp))
                        Text(msg, style = WispType.caption, color = c.accent)
                    }

                    if (resolved?.available == false && !resolved.unavailableReason.isNullOrBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(resolved.unavailableReason!!, style = WispType.caption, color = c.warn)
                    }

                    if (isExpanded) {
                        Spacer(Modifier.height(10.dp))
                        InsetDivider(0.dp)
                        Spacer(Modifier.height(10.dp))

                        // If landing is a SELECT group, expose crisp in-place member switching!
                        if (resolved != null && resolved.available && resolved.exitIsGroup && resolved.exitNodes.isNotEmpty()) {
                            val activeExit = if (connected) kernelSelected[def.id] else resolved.exitNodes.firstOrNull()?.outboundTag
                            val isAutoExit = resolved.exitGroup?.type == GroupType.URL_TEST
                            Text(
                                if (isAutoExit) "落地策略组 ${resolved.exitNodes.size} 个节点  自动择优"
                                else "落地成员 ${resolved.exitNodes.size} 个节点",
                                style = WispType.caption,
                                color = c.mid,
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                resolved.exitNodes.chunked(2).forEach { pair ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        pair.forEach { ex ->
                                            SurgeNodeTile(
                                                name = ex.node.name,
                                                tag = nodeProtocolLabel(ex.node).uppercase(),
                                                selected = activeExit == ex.outboundTag,
                                                nested = true,
                                                onClick = {
                                                    if (connected && !isAutoExit) {
                                                        scope.launch {
                                                            graph.controller.customRouting.selectChainExitMember(resolved, ex.outboundTag)
                                                        }
                                                    }
                                                },
                                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                            )
                                        }
                                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            val missText = if (def.onMissing == AttachedMissingPolicy.REJECT) "失效时拒绝连接" else "失效时回退默认代理"
                            Text(missText, style = WispType.caption, color = c.mid)
                            if (connected && resolved?.available == true) {
                                if (probingChainId == def.id) {
                                    SmallSpinner(color = c.accent, size = 16.dp)
                                } else {
                                    RowAction(
                                        text = "端到端实测",
                                        onClick = {
                                            probingChainId = def.id
                                            scope.launch {
                                                val tag = resolved.outboundTag
                                                val ms = runCatching {
                                                    graph.nodeProbe.testNode(tag, com.wisp.app.data.NodeProbe.SPEED_TARGETS, 5_000L)
                                                }.getOrNull()
                                                probeFeedback = probeFeedback + (
                                                    def.id to if (ms != null) "链路实测连通  $ms ms" else "链路当前无响应，请检查前置与落地"
                                                    )
                                                probingChainId = null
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
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProxyChainEditorSheet(
    graph: AppGraph,
    hostConfig: WispConfig,
    existing: ProxyChainDef?,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val testState by graph.nodeTestStore.state.collectAsStateWithLifecycle()

    var allSources by remember { mutableStateOf<Pair<Map<String, WispConfig>, Map<String, String>>>(emptyMap<String, WispConfig>() to emptyMap()) }
    LaunchedEffect(hostConfig.id) { allSources = graph.repository.loadAllSourceConfigs() }

    var name by rememberSaveable(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
    var frontHop by remember(existing?.id) { mutableStateOf(existing?.front) }
    var exitHop by remember(existing?.id) { mutableStateOf(existing?.exit) }
    var failClosed by rememberSaveable(existing?.id) {
        mutableStateOf(existing?.onMissing == AttachedMissingPolicy.REJECT)
    }
    var enabled by rememberSaveable(existing?.id) { mutableStateOf(existing?.enabled ?: true) }
    var pickingRole by rememberSaveable { mutableStateOf<String?>(null) } // "front" | "exit"
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }

    val customGroupsRes = remember(hostConfig, policyState.customGroups, allSources) {
        if (allSources.first.isEmpty()) CustomGroupResolution()
        else com.wisp.core.policy.CustomGroupResolver.resolve(
            hostConfig.id, hostConfig, policyState.customGroups, allSources.first, allSources.second,
        )
    }
    val snapshots = remember(testState) { graph.nodeTestStore.allSnapshots() }

    fun resolveNodesForHop(hop: ChainHop?): Pair<List<Node>, Pair<String, String>?> {
        if (hop == null) return emptyList<Node>() to null
        val srcMap = allSources.first + (hostConfig.id to hostConfig)
        return when (hop.kind) {
            ChainHopKind.NODE -> {
                val ref = hop.node ?: return emptyList<Node>() to null
                val n = ProxyChainResolver.resolveNodeRef(ref, srcMap)
                listOfNotNull(n) to (ref.sourceProfileId to (n?.id ?: ref.sourceNodeId))
            }
            ChainHopKind.CUSTOM_GROUP -> {
                val cg = customGroupsRes.byId(hop.groupId.orEmpty())
                cg?.members.orEmpty().map { it.node } to null
            }
            ChainHopKind.PROFILE_GROUP -> {
                val pg = if (hop.profileId == hostConfig.id) hostConfig.groups.firstOrNull { it.id == hop.groupId } else null
                val nodes = pg?.members.orEmpty().mapNotNull { mid -> hostConfig.nodes.firstOrNull { it.id == mid } }
                nodes to null
            }
            else -> emptyList<Node>() to null
        }
    }

    val (frontNodes, frontKey) = remember(frontHop, allSources, customGroupsRes) { resolveNodesForHop(frontHop) }
    val (exitNodes, exitKey) = remember(exitHop, allSources, customGroupsRes) { resolveNodesForHop(exitHop) }
    val frontUdp = remember(frontHop, customGroupsRes, snapshots, hostConfig) {
        buildMap<String, Boolean?> {
            when (frontHop?.kind) {
                ChainHopKind.NODE -> frontHop?.node?.let { ref ->
                    put("${ref.sourceProfileId}|${ref.sourceNodeId}", snapshots["${ref.sourceProfileId}|${ref.sourceNodeId}"]?.udpSupported)
                }
                ChainHopKind.CUSTOM_GROUP -> customGroupsRes.byId(frontHop?.groupId.orEmpty())?.members?.forEach { m ->
                    put("${m.sourceProfileId}|${m.sourceNodeId}", snapshots["${m.sourceProfileId}|${m.sourceNodeId}"]?.udpSupported)
                }
                ChainHopKind.PROFILE_GROUP -> hostConfig.groups.firstOrNull { it.id == frontHop?.groupId }?.members?.forEach { mid ->
                    put("${hostConfig.id}|$mid", snapshots["${hostConfig.id}|$mid"]?.udpSupported)
                }
                else -> Unit
            }
        }
    }
    val compatIssues = remember(frontNodes, exitNodes, frontKey, exitKey, frontUdp) {
        ChainCompatibility.evaluate(frontNodes, exitNodes, frontKey, exitKey, frontUdp)
    }
    val hasBlock = compatIssues.any { it.severity == ChainCompatSeverity.BLOCK }

    val draftDef = remember(existing, name, frontHop, exitHop, failClosed, enabled) {
        val f = frontHop ?: return@remember null
        val e = exitHop ?: return@remember null
        ProxyChainDef(
            id = existing?.id ?: "pc_preview",
            name = name.trim().ifBlank { "新建链路" },
            front = f,
            exit = e,
            onMissing = if (failClosed) AttachedMissingPolicy.REJECT else AttachedMissingPolicy.FALLBACK_DEFAULT,
            enabled = enabled,
            order = existing?.order ?: policyState.proxyChains.size,
        )
    }
    val previewTopo = remember(draftDef, allSources, customGroupsRes, hostConfig) {
        if (draftDef == null) null
        else {
            val res = ProxyChainResolver.resolve(
                hostConfig.id, hostConfig, listOf(draftDef), customGroupsRes, allSources.first, allSources.second, snapshots,
            )
            RouteTopologyResolver.resolve(
                config = hostConfig,
                target = PolicyTarget.chain(draftDef.id),
                customGroups = customGroupsRes,
                proxyChains = res,
                requireLive = false,
            )
        }
    }

    if (pickingRole != null) {
        val isFront = pickingRole == "front"
        ChainHopPickerContent(
            title = if (isFront) "选择前置中转" else "选择最终落地",
            allowProfileGroup = isFront,
            hostConfig = hostConfig,
            allSources = allSources,
            customGroups = policyState.customGroups.filter { it.enabled },
            selected = if (isFront) frontHop else exitHop,
            onPick = { picked ->
                if (isFront) frontHop = picked else exitHop = picked
                pickingRole = null
                error = null
            },
            onBack = { pickingRole = null },
        )
        return
    }

    SheetHeader(
        title = if (existing != null) "编辑链式代理" else "新建链式代理",
        subtitle = "本机 → 前置中转 → 最终落地",
        controller = controller,
    )

    Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp)) {
        WispTextField(
            value = name,
            onValueChange = { name = it; error = null },
            label = "链路名称",
            placeholder = "例如 港美家宽、日本转美国 AI",
        )
    }

    Spacer(Modifier.height(12.dp))
    SheetPanel {
        SheetRow(
            title = "前置中转",
            subtitle = hopKindCaption(frontHop),
            value = frontHop?.cachedLabel?.ifBlank { "已选择" } ?: "请选择",
            trailing = { com.wisp.app.ui.Chevron() },
            onClick = { pickingRole = "front" },
        )
        InsetDivider(16.dp)
        SheetRow(
            title = "最终落地",
            subtitle = hopKindCaption(exitHop),
            value = exitHop?.cachedLabel?.ifBlank { "已选择" } ?: "请选择",
            trailing = { com.wisp.app.ui.Chevron() },
            onClick = { pickingRole = "exit" },
        )
    }

    if (previewTopo != null && previewTopo.hops.isNotEmpty()) {
        Spacer(Modifier.height(10.dp))
        SheetPanel {
            Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
                TopologyTrail(topology = previewTopo, showHeader = true)
            }
        }
    }

    if (compatIssues.isNotEmpty()) {
        Spacer(Modifier.height(10.dp))
        SheetPanel {
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                compatIssues.forEach { issue ->
                    val color = if (issue.severity == ChainCompatSeverity.BLOCK) c.red else c.warn
                    Text(
                        (if (issue.severity == ChainCompatSeverity.BLOCK) "不兼容  " else "提示  ") + issue.message,
                        style = WispType.caption,
                        color = color,
                    )
                }
            }
        }
    }

    Spacer(Modifier.height(10.dp))
    SheetPanel {
        ToggleRow(
            title = "失效时拒绝连接",
            subtitle = if (failClosed) "前置或落地不可用时拦截流量，防止回退泄漏" else "不可用时安全回退默认代理",
            checked = failClosed,
            onChange = { failClosed = it },
        )
        if (existing != null) {
            InsetDivider(16.dp)
            ToggleRow(
                title = "启用此链式代理",
                checked = enabled,
                onChange = { enabled = it },
            )
        }
    }

    error?.let {
        Spacer(Modifier.height(8.dp))
        Text(it, style = WispType.caption, color = c.red)
    }

    PrimaryButton(
        text = if (busy) "正在保存…" else "保存链式代理",
        enabled = !busy && name.isNotBlank() && frontHop != null && exitHop != null && !hasBlock,
        modifier = Modifier.padding(top = 14.dp),
        onClick = {
            val f = frontHop ?: return@PrimaryButton
            val e = exitHop ?: return@PrimaryButton
            busy = true
            error = null
            scope.launch {
                val id = existing?.id ?: ProxyChainResolver.newChainId(
                    name.trim(),
                    policyState.proxyChains.mapTo(HashSet()) { it.id },
                )
                val finalDef = ProxyChainDef(
                    id = id,
                    name = name.trim(),
                    front = f,
                    exit = e,
                    onMissing = if (failClosed) AttachedMissingPolicy.REJECT else AttachedMissingPolicy.FALLBACK_DEFAULT,
                    enabled = enabled,
                    order = existing?.order ?: policyState.proxyChains.size,
                )
                val ok = graph.controller.customRouting.saveProxyChain(finalDef)
                busy = false
                if (ok) controller.close() else error = "保存失败，请重试"
            }
        },
    )

    if (existing != null) {
        LaterButton(
            text = "删除此链路",
            onClick = { if (!busy) confirmDelete = true },
            modifier = Modifier.padding(top = 4.dp),
        )
    }

    if (confirmDelete && existing != null) {
        WispAlert(
            title = "删除链式代理",
            message = "删除「${existing.name}」后，引用该链路的服务将恢复跟随规则，策略组与规则将自动清理",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                confirmDelete = false
                busy = true
                scope.launch {
                    val ok = graph.controller.customRouting.deleteProxyChain(existing.id)
                    busy = false
                    if (ok) controller.close() else error = "删除失败，请重试"
                }
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

private fun hopKindCaption(hop: ChainHop?): String? = when (hop?.kind) {
    ChainHopKind.NODE -> hop.cachedSourceName.takeIf { it.isNotBlank() }?.let { "节点  $it" } ?: "单个节点"
    ChainHopKind.CUSTOM_GROUP -> "自定义策略组"
    ChainHopKind.PROFILE_GROUP -> "当前配置策略组"
    else -> null
}

@Composable
private fun ChainHopPickerContent(
    title: String,
    allowProfileGroup: Boolean,
    hostConfig: WispConfig,
    allSources: Pair<Map<String, WispConfig>, Map<String, String>>,
    customGroups: List<com.wisp.core.policy.CustomGroupDef>,
    selected: ChainHop?,
    onPick: (ChainHop) -> Unit,
    onBack: () -> Unit,
) {
    val c = LocalWispColors.current
    var tab by rememberSaveable { mutableIntStateOf(if (selected?.kind == ChainHopKind.CUSTOM_GROUP || selected?.kind == ChainHopKind.PROFILE_GROUP) 1 else 0) }
    var query by rememberSaveable { mutableStateOf("") }

    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconTool(WispIcons.Back, "返回", onClick = onBack, tint = c.ink)
        Spacer(Modifier.width(4.dp))
        Text(title, style = WispType.sheetTitle, color = c.ink, modifier = Modifier.weight(1f))
    }

    WispSegment(
        options = listOf("选择节点", "选择策略组"),
        selectedIndex = tab,
        onSelect = { tab = it },
        modifier = Modifier.padding(bottom = 10.dp),
    )

    if (tab == 1) {
        if (!allowProfileGroup) {
            SheetHint("落地选择策略组时最多编译前 ${ProxyChainResolver.MAX_EXIT_GROUP_MEMBERS} 个节点，避免出站膨胀", top = 0)
        }
        SheetPanel {
            var count = 0
            customGroups.forEach { cg ->
                if (count++ > 0) InsetDivider(16.dp)
                SheetRow(
                    title = cg.name,
                    subtitle = "自建策略组  ${com.wisp.core.policy.CustomGroupStrategy.label(cg.strategy)}",
                    checked = selected?.kind == ChainHopKind.CUSTOM_GROUP && selected.groupId == cg.id,
                    onClick = {
                        onPick(ChainHop(kind = ChainHopKind.CUSTOM_GROUP, groupId = cg.id, cachedLabel = cg.name))
                    },
                )
            }
            if (allowProfileGroup) {
                hostConfig.groups.filterNot { com.wisp.core.policy.CustomGroupResolver.isCustomGroupId(it.id) }.forEach { pg ->
                    if (count++ > 0) InsetDivider(16.dp)
                    SheetRow(
                        title = pg.name,
                        subtitle = "当前配置策略组  ${pg.members.size} 项",
                        checked = selected?.kind == ChainHopKind.PROFILE_GROUP && selected.groupId == pg.id && selected.profileId == hostConfig.id,
                        onClick = {
                            onPick(
                                ChainHop(
                                    kind = ChainHopKind.PROFILE_GROUP,
                                    groupId = pg.id,
                                    profileId = hostConfig.id,
                                    cachedLabel = pg.name,
                                    cachedSourceName = hostConfig.name,
                                ),
                            )
                        },
                    )
                }
            }
            if (count == 0) {
                SheetRow(title = "暂无可用策略组", subtitle = "可先在策略组页新建自定义策略组")
            }
        }
        return
    }

    WispSearchField(
        value = query,
        onValueChange = { query = it },
        placeholder = "搜索节点或订阅名称",
        modifier = Modifier.padding(bottom = 10.dp),
    )

    val allNodeEntries = remember(hostConfig, allSources, query) {
        val q = query.trim()
        val sources = LinkedHashMap<String, WispConfig>().apply {
            put(hostConfig.id, hostConfig)
            allSources.first.forEach { (k, v) -> if (k !in this) put(k, v) }
        }
        val names = allSources.second + (hostConfig.id to hostConfig.name)
        buildList {
            sources.forEach { (pid, cfg) ->
                val sName = names[pid].orEmpty().ifBlank { cfg.name }
                cfg.nodes.forEach { n ->
                    if (q.isEmpty() || n.name.contains(q, true) || sName.contains(q, true) || n.type.contains(q, true)) {
                        add(Triple(pid, sName, n))
                    }
                }
            }
        }.take(60)
    }

    SheetPanel {
        if (allNodeEntries.isEmpty()) {
            SheetRow(title = "没有匹配的节点")
        } else {
            allNodeEntries.forEachIndexed { idx, (pid, sName, node) ->
                if (idx > 0) InsetDivider(16.dp)
                val checked = selected?.kind == ChainHopKind.NODE &&
                    selected.node?.sourceProfileId == pid && selected.node?.sourceNodeId == node.id
                SheetRow(
                    title = node.name,
                    subtitle = "${nodeProtocolLabel(node).uppercase()}  $sName",
                    checked = checked,
                    onClick = {
                        val ref = CustomNodeRef(
                            sourceProfileId = pid,
                            sourceNodeId = node.id,
                            paramHash = AttachedNodeResolver.nodeParamHash(node),
                            cachedNodeName = node.name,
                            cachedSourceName = sName,
                        )
                        onPick(
                            ChainHop(
                                kind = ChainHopKind.NODE,
                                node = ref,
                                cachedLabel = node.name,
                                cachedSourceName = sName,
                            ),
                        )
                    },
                )
            }
        }
    }
}
