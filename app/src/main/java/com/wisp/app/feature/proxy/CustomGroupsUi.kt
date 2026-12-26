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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.SpeedState
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.RunState
import com.wisp.app.ui.AppRoute
import com.wisp.app.ui.ChoiceChip
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LaterButton
import com.wisp.app.ui.LocalRouteNavigator
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.Pressable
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
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.WispTextField
import com.wisp.app.ui.WispType
import com.wisp.app.ui.nodeProtocolLabel
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.BundledServiceCatalog
import com.wisp.core.policy.CustomGroupDef
import com.wisp.core.policy.CustomGroupIcon
import com.wisp.core.policy.CustomGroupResolution
import com.wisp.core.policy.CustomGroupResolver
import com.wisp.core.policy.CustomGroupStrategy
import com.wisp.core.policy.CustomNodeFilter
import com.wisp.core.policy.NodeRegion
import com.wisp.core.policy.ProxyChainDef
import com.wisp.core.policy.ResolvedCustomGroup
import com.wisp.core.policy.ServiceProbeStatus
import com.wisp.core.policy.SmartNodeScorer
import com.wisp.core.policy.SmartPreference
import kotlinx.coroutines.launch

/** Maps curated monochrome icon IDs to Wisp's unified 24dp vector icon family. */
internal fun customGroupIconVector(iconId: String): ImageVector = when (iconId) {
    CustomGroupIcon.SPARK -> WispIcons.Star
    CustomGroupIcon.PLAY -> WispIcons.Play
    CustomGroupIcon.CHAT -> WispIcons.NodesOutline
    CustomGroupIcon.CODE -> WispIcons.SettingsOutline
    CustomGroupIcon.SHIELD -> WispIcons.Shield
    CustomGroupIcon.BOLT -> WispIcons.Bolt
    CustomGroupIcon.BRIEFCASE -> WispIcons.FolderOutline
    CustomGroupIcon.COMPASS -> WispIcons.Route
    CustomGroupIcon.LAYERS -> WispIcons.Layers
    else -> WispIcons.Globe
}

internal fun customGroupIconLabel(iconId: String): String = when (iconId) {
    CustomGroupIcon.SPARK -> "优选"
    CustomGroupIcon.PLAY -> "影音"
    CustomGroupIcon.CHAT -> "通讯"
    CustomGroupIcon.CODE -> "开发"
    CustomGroupIcon.SHIELD -> "安全"
    CustomGroupIcon.BOLT -> "高速"
    CustomGroupIcon.BRIEFCASE -> "办公"
    CustomGroupIcon.COMPASS -> "探索"
    CustomGroupIcon.LAYERS -> "聚合"
    else -> "全球"
}

/**
 * Autonomous cross-subscription strategy groups section rendered at the top of `代理 → 策略组`.
 */
@Composable
internal fun CustomGroupsSection(
    graph: AppGraph,
    config: WispConfig,
    state: RunState,
    sheets: SheetController,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val nav = LocalRouteNavigator.current
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val orch by graph.orchestration.state.collectAsStateWithLifecycle()
    val testState by graph.nodeTestStore.state.collectAsStateWithLifecycle()
    val connectivity by graph.connectivityTester.ui.collectAsStateWithLifecycle()
    val defs = remember(policyState.customGroups) {
        policyState.customGroups.sortedWith(compareBy<CustomGroupDef> { it.order }.thenBy { it.name })
    }
    val connected = state.phase == ConnPhase.CONNECTED && state.runningProfileId == config.id
    val resolution = if (connected) state.activeCustomGroups
    else orch.takeIf { it.profileId == config.id }?.customGroups ?: CustomGroupResolution()
    var expandedId by rememberSaveable(config.id) { mutableStateOf<String?>(null) }
    var probingGroupId by remember { mutableStateOf<String?>(null) }
    val offsets = remember(config.id) { mutableMapOf<String, Int>() }
    var feedback by remember(expandedId, connected) { mutableStateOf<String?>(null) }

    fun openEditor(def: CustomGroupDef?) {
        if (nav != null) {
            nav.push(AppRoute.CustomGroupEditor(def?.id))
        } else {
            sheets.open(SheetSpec(if (def == null) "custom-group-new" else "custom-group-edit-${def.id}") { ctl ->
                CustomGroupEditorSheet(graph = graph, hostConfig = config, existing = def, controller = ctl)
            })
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GroupTitle("自定义策略组", Modifier.weight(1f), top = 0.dp, bottom = 0.dp)
        RowAction("新建", onClick = { openEditor(null) })
    }

    if (defs.isEmpty()) {
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 14.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .rowPressFeedback(onClick = { openEditor(null) })
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(WispIcons.Layers, contentDescription = null, tint = c.accent, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("跨订阅自由组网", style = WispType.bodyStrong, color = c.ink)
                    Spacer(Modifier.height(2.dp))
                    Text("按地区、协议或关键词聚合多个订阅节点", style = WispType.caption, color = c.mid)
                }
                Icon(WispIcons.Plus, contentDescription = "新建策略组", tint = c.accent, modifier = Modifier.size(18.dp))
            }
        }
        return
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.padding(bottom = 16.dp),
    ) {
        val resolvedList = resolution.groups
        resolvedList.forEach { rg ->
            val def = defs.firstOrNull { it.id == rg.def.id } ?: rg.def
            val isExpanded = expandedId == def.id
            val kernelGroup = state.groups.firstOrNull { it.tag == def.id }
            val activeTag = if (connected) kernelGroup?.selected else rg.recommendedTag
            val activeMemberName = rg.members.firstOrNull { it.outboundTag == activeTag }?.node?.name
                ?: policyState.proxyChains.firstOrNull { it.id == activeTag }?.name
                ?: resolvedList.firstOrNull { it.def.id == activeTag }?.def?.name
                ?: if (rg.emptyFallback) "默认代理" else "未选择"

            if (!isExpanded) {
                Panel(padding = PaddingValues(0.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .rowPressFeedback(onClick = { expandedId = def.id })
                            .padding(horizontal = 14.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(c.focus),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                customGroupIconVector(def.icon),
                                contentDescription = null,
                                tint = c.accent,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    def.name,
                                    style = WispType.bodyStrong,
                                    color = c.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Spacer(Modifier.width(6.dp))
                                StatusPill(CustomGroupStrategy.label(def.strategy), StatusTone.ACCENT)
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                if (rg.emptyFallback) "暂无匹配节点  已回退默认代理"
                                else "${rg.effectiveNodeCount} 个节点  当前 $activeMemberName",
                                style = WispType.caption,
                                color = if (rg.emptyFallback) c.warn else c.mid,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconTool(WispIcons.More, "编辑 ${def.name}", onClick = {
                            openEditor(def)
                        }, tint = c.mid)
                    }
                }
            } else {
                ExpandedCustomGroupCard(
                    graph = graph,
                    resolved = rg,
                    allResolved = resolvedList,
                    proxyChains = policyState.proxyChains,
                    activeTag = activeTag,
                    connected = connected,
                    probing = probingGroupId == def.id,
                    connectivity = connectivity,
                    testSnapshots = remember(testState) { graph.nodeTestStore.allSnapshots() },
                    onCollapse = { expandedId = null },
                    onEdit = { openEditor(def) },
                    onPingGroup = {
                        if (connectivity.running) graph.connectivityTester.cancel()
                        else graph.connectivityTester.testTargets(
                            rg.members.mapTo(LinkedHashSet()) { it.sourceProfileId to it.sourceNodeId },
                        )
                    },
                    onSelectMember = { tag ->
                        feedback = null
                        if (!connected && def.strategy != CustomGroupStrategy.MANUAL) {
                            feedback = "连接后可临时切换，长期固定请使用手动策略"
                        } else scope.launch {
                            if (!graph.controller.customRouting.selectCustomGroupMember(rg, tag)) {
                                feedback = "未能切换，请检查当前线路后重试"
                            }
                        }
                    },
                    onBatchProbe = {
                        if (!connected || probingGroupId != null || rg.members.isEmpty()) return@ExpandedCustomGroupCard
                        probingGroupId = def.id
                        scope.launch {
                            try {
                                val svcList = listOfNotNull(def.probeServiceId ?: def.filter.requireServiceId)
                                val epoch = graph.controller.activeRoutingContext()?.epoch ?: return@launch
                                fun stillActive(): Boolean {
                                    val current = graph.controller.state.value
                                    return current.runningProfileId == config.id && current.activeCustomGroups.byId(def.id) == rg &&
                                        graph.controller.activeRoutingContext()?.epoch == epoch
                                }
                                val start = offsets[def.id] ?: 0
                                for (i in 0 until minOf(12, rg.members.size)) {
                                    if (!stillActive()) return@launch
                                    val idx = (start + i) % rg.members.size
                                    val m = rg.members[idx]
                                    offsets[def.id] = idx + 1
                                    graph.nodeDiagnosticsEngine.runLightweightProbe(
                                        profileId = m.sourceProfileId,
                                        nodeId = m.sourceNodeId,
                                        outboundTag = m.outboundTag,
                                        serviceIds = svcList,
                                        checkExitAndStack = false,
                                        stillCurrent = ::stillActive,
                                    )
                                }
                                if (stillActive()) graph.controller.groupSelectionCoordinator?.triggerImmediateCheck()
                            } finally {
                                probingGroupId = null
                            }
                        }
                    },
                )
                feedback?.let { Text(it, style = WispType.caption, color = c.warn) }
            }
        }
    }
}

@Composable
private fun ExpandedCustomGroupCard(
    graph: AppGraph,
    resolved: ResolvedCustomGroup,
    allResolved: List<ResolvedCustomGroup>,
    proxyChains: List<ProxyChainDef>,
    activeTag: String?,
    connected: Boolean,
    probing: Boolean,
    connectivity: com.wisp.app.data.ConnectivityUiState,
    testSnapshots: Map<String, com.wisp.core.policy.NodePerformanceSnapshot>,
    onCollapse: () -> Unit,
    onEdit: () -> Unit,
    onPingGroup: () -> Unit,
    onSelectMember: (String) -> Unit,
    onBatchProbe: () -> Unit,
) {
    val c = LocalWispColors.current
    val def = resolved.def
    val svcId = def.probeServiceId ?: def.filter.requireServiceId
    val isSmartThroughput = CustomGroupStrategy.normalize(def.strategy) == CustomGroupStrategy.SMART &&
        SmartPreference.normalize(def.smartPreference) == SmartPreference.THROUGHPUT
    val missingThroughput = isSmartThroughput && resolved.members.isNotEmpty() &&
        !SmartNodeScorer.hasThroughputData(resolved.members, testSnapshots)

    Panel(padding = PaddingValues(0.dp)) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(customGroupIconVector(def.icon), contentDescription = null, tint = c.accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            def.name,
                            style = WispType.bodyStrong.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(6.dp))
                        StatusPill(CustomGroupStrategy.label(def.strategy), StatusTone.ACCENT)
                    }
                    Spacer(Modifier.height(2.dp))
                    val isAutoKernel = resolved.compiledGroup.type == com.wisp.core.model.GroupType.URL_TEST
                    val prefTag = if (CustomGroupStrategy.normalize(def.strategy) == CustomGroupStrategy.SMART &&
                        SmartPreference.normalize(def.smartPreference) != SmartPreference.BALANCED
                    ) "  ${SmartPreference.label(def.smartPreference)}" else ""
                    val chainTag = if (resolved.chainMemberIds.isNotEmpty()) "  含 ${resolved.chainMemberIds.size} 条链路" else ""
                    Text(
                        if (isAutoKernel) "${resolved.effectiveNodeCount} 个节点  内核自动测速择优"
                        else "${resolved.effectiveNodeCount} 个节点$chainTag$prefTag",
                        style = WispType.caption,
                        color = c.mid,
                    )
                }
                if (resolved.members.isNotEmpty()) {
                    IconTool(
                        WispIcons.Gauge,
                        if (connectivity.running) "取消测速" else "测速本组",
                        onClick = onPingGroup,
                        tint = if (connectivity.running) c.accent else c.mid,
                    )
                }
                if (connected && resolved.members.isNotEmpty()) {
                    if (probing) {
                        Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                            SmallSpinner(color = c.accent, size = 16.dp)
                        }
                    } else {
                        RowAction("优选检测", onClick = onBatchProbe)
                    }
                }
                IconTool(WispIcons.Edit, "编辑 ${def.name}", onClick = onEdit, tint = c.mid)
                IconTool(WispIcons.ChevronUp, "收起策略组", onClick = onCollapse, tint = c.mid)
            }

            if (missingThroughput) {
                Spacer(Modifier.height(8.dp))
                Text("暂无下载测速数据，当前按延迟与稳定性排序", style = WispType.caption, color = c.mid)
            }
            if (resolved.emptyFallback) {
                Spacer(Modifier.height(10.dp))
                Text("当前筛选条件未匹配到节点，已安全回退默认代理", style = WispType.caption, color = c.warn)
            } else {
                Spacer(Modifier.height(12.dp))
                var limit by remember(def.id) { mutableIntStateOf(24) }
                val chainItems = resolved.chainMemberIds.mapNotNull { cid -> proxyChains.firstOrNull { it.id == cid } }
                val nestedItems = resolved.nestedGroupIds.mapNotNull { nid -> allResolved.firstOrNull { it.def.id == nid } }
                val memberTiles = resolved.members.take(limit)
                val rows = memberTiles.chunked(2)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (chainItems.isNotEmpty()) {
                        chainItems.chunked(2).forEach { pair ->
                            Row(
                                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                pair.forEach { ch ->
                                    SurgeNodeTile(
                                        name = ch.name,
                                        tag = "链式代理",
                                        selected = activeTag == ch.id,
                                        nested = true,
                                        onClick = { onSelectMember(ch.id) },
                                        modifier = Modifier.weight(1f).fillMaxHeight(),
                                    )
                                }
                                if (pair.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                    if (nestedItems.isNotEmpty()) {
                        nestedItems.chunked(2).forEach { pair ->
                            Row(
                                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                pair.forEach { child ->
                                    SurgeNodeTile(
                                        name = child.def.name,
                                        tag = "子策略组",
                                        selected = activeTag == child.def.id,
                                        nested = true,
                                        onClick = { onSelectMember(child.def.id) },
                                        modifier = Modifier.weight(1f).fillMaxHeight(),
                                    )
                                }
                                if (pair.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                    rows.forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            pair.forEach { m ->
                                val snap = testSnapshots["${m.sourceProfileId}|${m.sourceNodeId}"]
                                val pingKey = connectivity.catalog.keyFor(m.sourceProfileId, m.node)
                                val pingState = connectivity.results[pingKey]
                                val svcHint = svcId?.let { sid ->
                                    when (snap?.serviceResults?.get(sid)) {
                                        ServiceProbeStatus.REACHABLE -> "可用"
                                        ServiceProbeStatus.RESTRICTED -> "受限"
                                        ServiceProbeStatus.UNREACHABLE -> "不可达"
                                        null -> null
                                    }
                                }
                                val subtitleTag = buildString {
                                    append(nodeProtocolLabel(m.node).uppercase())
                                    if (!m.fromHostProfile && m.sourceProfileName.isNotBlank()) {
                                        append("  ").append(m.sourceProfileName)
                                    }
                                    if (!svcHint.isNullOrBlank()) append("  ").append(svcHint)
                                }
                                val isAutoKernel = resolved.compiledGroup.type == com.wisp.core.model.GroupType.URL_TEST
                                val liveDelay = (pingState as? SpeedState.Success)?.delayMs ?: snap?.avgLatencyMs
                                val isDown = pingState is SpeedState.Failed ||
                                    (pingState == null && snap != null && snap.avgLatencyMs == null && snap.lossPercent >= 100)
                                SurgeNodeTile(
                                    name = m.node.name,
                                    tag = subtitleTag,
                                    selected = activeTag == m.outboundTag,
                                    delayMs = liveDelay,
                                    down = isDown,
                                    testing = pingState is SpeedState.Testing,
                                    nested = true,
                                    onClick = { if (!isAutoKernel) onSelectMember(m.outboundTag) },
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                )
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                    if (limit < resolved.members.size) {
                        RowAction("展开更多（余 ${resolved.members.size - limit}）", onClick = { limit += 24 })
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CustomGroupEditorSheet(
    graph: AppGraph,
    hostConfig: WispConfig,
    existing: CustomGroupDef?,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val testState by graph.nodeTestStore.state.collectAsStateWithLifecycle()

    var name by rememberSaveable(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
    var icon by rememberSaveable(existing?.id) { mutableStateOf(existing?.icon ?: CustomGroupIcon.GLOBE) }
    var strategy by rememberSaveable(existing?.id) { mutableStateOf(existing?.strategy ?: CustomGroupStrategy.SMART) }
    var smartPreference by rememberSaveable(existing?.id) {
        mutableStateOf(SmartPreference.normalize(existing?.smartPreference))
    }
    var userPickedPref by rememberSaveable(existing?.id) { mutableStateOf(existing != null) }
    var dynamic by remember(existing?.id) { mutableStateOf(existing?.dynamicEnabled ?: true) }
    var selectedSources by remember(existing?.id) { mutableStateOf(existing?.filter?.sourceProfileIds.orEmpty()) }
    var selectedRegions by remember(existing?.id) { mutableStateOf(existing?.filter?.regions.orEmpty()) }
    var selectedProtocols by remember(existing?.id) { mutableStateOf(existing?.filter?.protocols.orEmpty()) }
    var includeText by rememberSaveable(existing?.id) { mutableStateOf(existing?.filter?.includeKeywords.orEmpty().joinToString(", ")) }
    var excludeText by rememberSaveable(existing?.id) { mutableStateOf(existing?.filter?.excludeKeywords.orEmpty().joinToString(", ")) }
    var regexText by rememberSaveable(existing?.id) { mutableStateOf(existing?.filter?.nameRegex.orEmpty()) }
    var probeServiceId by rememberSaveable(existing?.id) { mutableStateOf(existing?.probeServiceId ?: existing?.filter?.requireServiceId.orEmpty()) }
    var nestedIds by remember(existing?.id) { mutableStateOf(existing?.nestedGroupIds.orEmpty()) }
    var chainIds by remember(existing?.id) { mutableStateOf(existing?.chainIds.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    var allSources by remember { mutableStateOf<Pair<Map<String, WispConfig>, Map<String, String>>>(emptyMap<String, WispConfig>() to emptyMap()) }
    LaunchedEffect(index) {
        allSources = graph.repository.loadAllSourceConfigs()
    }

    fun parseCsv(raw: String): List<String> =
        raw.split('\n', ',', '，', ';', '；').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    val draftDef = remember(
        existing, name, icon, strategy, smartPreference, dynamic, selectedSources, selectedRegions, selectedProtocols,
        includeText, excludeText, regexText, probeServiceId, nestedIds, chainIds,
    ) {
        val cleanSvc = probeServiceId.trim().takeIf { it.isNotEmpty() }
        CustomGroupDef(
            id = existing?.id ?: "cg_preview",
            name = name.trim().ifBlank { "未命名策略组" },
            icon = icon,
            strategy = strategy,
            smartPreference = smartPreference,
            order = existing?.order ?: policyState.customGroups.size,
            dynamicEnabled = dynamic,
            filter = CustomNodeFilter(
                sourceProfileIds = selectedSources,
                regions = selectedRegions,
                protocols = selectedProtocols,
                includeKeywords = parseCsv(includeText),
                excludeKeywords = parseCsv(excludeText),
                nameRegex = regexText.trim().takeIf { it.isNotEmpty() },
                requireServiceId = cleanSvc,
            ),
            manualMembers = existing?.manualMembers.orEmpty(),
            nestedGroupIds = nestedIds,
            chainIds = chainIds,
            selectedMemberTag = existing?.selectedMemberTag,
            selectedNode = existing?.selectedNode,
            probeServiceId = cleanSvc,
        )
    }

    val snapshots = remember(testState) { graph.nodeTestStore.allSnapshots() }
    val previewMatches = remember(draftDef, allSources, snapshots) {
        if (allSources.first.isEmpty()) emptyList()
        else CustomGroupResolver.previewMatches(hostConfig.id, draftDef, allSources.first, allSources.second, snapshots)
    }
    val previewSourceCount = remember(previewMatches) { previewMatches.map { it.sourceProfileId }.distinct().size }
    val regexInvalid = remember(regexText) {
        val r = regexText.trim()
        r.isNotEmpty() && runCatching { Regex(r) }.isFailure
    }

    SheetHeader(
        title = if (existing != null) "编辑策略组" else "新建策略组",
        subtitle = "实时匹配 ${previewMatches.size} 个节点" + if (previewSourceCount > 1) "（来自 $previewSourceCount 个订阅）" else "",
        controller = controller,
    )

    Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp)) {
        WispTextField(
            value = name,
            onValueChange = { name = it; error = null },
            label = "名称",
            placeholder = "例如 香港优选、AI 专线、影音娱乐",
        )
    }

    Spacer(Modifier.height(12.dp))
    GroupTitle("选择策略", top = 0.dp, bottom = 6.dp)
    val strategies = CustomGroupStrategy.ALL
    WispSegment(
        options = strategies.map(CustomGroupStrategy::label),
        selectedIndex = strategies.indexOf(strategy).coerceAtLeast(0),
        onSelect = { strategy = strategies[it] },
    )

    if (CustomGroupStrategy.normalize(strategy) == CustomGroupStrategy.SMART) {
        Spacer(Modifier.height(10.dp))
        GroupTitle("选路侧重", top = 0.dp, bottom = 6.dp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SmartPreference.ALL.forEach { pref ->
                ChoiceChip(
                    text = SmartPreference.label(pref),
                    selected = smartPreference == pref,
                    onClick = { smartPreference = pref; userPickedPref = true },
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(SmartPreference.shortHint(smartPreference), style = WispType.caption, color = c.mid)
    }

    Spacer(Modifier.height(12.dp))
    GroupTitle("图标", top = 0.dp, bottom = 6.dp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CustomGroupIcon.ALL.forEach { ic ->
            val picked = icon == ic
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (picked) c.focus else c.tile)
                    .border(if (picked) 1.dp else 0.5.dp, if (picked) c.accent else c.cardBorder, RoundedCornerShape(10.dp))
                    .rowPressFeedback(onClick = { icon = ic })
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(customGroupIconVector(ic), contentDescription = null, tint = if (picked) c.accent else c.mid, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(customGroupIconLabel(ic), style = WispType.caption, color = if (picked) c.accent else c.mid)
                }
            }
        }
    }

    if (index.profiles.size > 1 || !dynamic || existing?.dynamicEnabled == false) {
        Spacer(Modifier.height(12.dp))
        GroupTitle("节点来源", top = 0.dp, bottom = 6.dp)
        if (!dynamic) Text("未选择订阅，暂不自动添加节点", style = WispType.caption, color = c.mid)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceChip(
                text = "全部订阅",
                selected = dynamic && selectedSources.isEmpty(),
                onClick = { dynamic = true; selectedSources = emptyList() },
            )
            index.profiles.forEach { p ->
                val on = p.id in selectedSources
                ChoiceChip(
                    text = p.name,
                    selected = on,
                    onClick = {
                        dynamic = true
                        selectedSources = if (on) selectedSources - p.id else selectedSources + p.id
                    },
                )
            }
        }
    }

    Spacer(Modifier.height(12.dp))
    GroupTitle("地区筛选", top = 0.dp, bottom = 6.dp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChoiceChip(text = "全部地区", selected = selectedRegions.isEmpty(), onClick = { selectedRegions = emptyList() })
        NodeRegion.NAMED_REGIONS.forEach { reg ->
            val on = reg in selectedRegions
            ChoiceChip(
                text = reg,
                selected = on,
                onClick = { selectedRegions = if (on) selectedRegions - reg else selectedRegions + reg },
            )
        }
    }

    Spacer(Modifier.height(12.dp))
    GroupTitle("协议筛选", top = 0.dp, bottom = 6.dp)
    val protoList = listOf(
        NodeTypes.VLESS to "VLESS",
        NodeTypes.TROJAN to "Trojan",
        NodeTypes.SHADOWSOCKS to "SS",
        NodeTypes.VMESS to "VMess",
        NodeTypes.HYSTERIA2 to "Hysteria2",
        NodeTypes.TUIC to "TUIC",
        NodeTypes.WIREGUARD to "WireGuard",
        NodeTypes.ANYTLS to "AnyTLS",
        NodeTypes.SOCKS to "SOCKS5",
        NodeTypes.HTTP to "HTTP",
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChoiceChip(text = "全部协议", selected = selectedProtocols.isEmpty(), onClick = { selectedProtocols = emptyList() })
        protoList.forEach { (code, label) ->
            val on = code in selectedProtocols
            ChoiceChip(
                text = label,
                selected = on,
                onClick = { selectedProtocols = if (on) selectedProtocols - code else selectedProtocols + code },
            )
        }
    }

    Spacer(Modifier.height(12.dp))
    GroupTitle("关键词与正则", top = 0.dp, bottom = 6.dp)
    Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        WispTextField(
            value = includeText,
            onValueChange = { includeText = it },
            label = "包含关键词",
            placeholder = "可选，逗号分隔，如 IEPL, 专线, 家宽",
        )
        WispTextField(
            value = excludeText,
            onValueChange = { excludeText = it },
            label = "排除关键词",
            placeholder = "可选，逗号分隔，如 高倍率, 维护",
        )
        WispTextField(
            value = regexText,
            onValueChange = { regexText = it },
            label = "正则表达式",
            placeholder = "可选，例如 ^(HK|JP).*0[1-3]$",
        )
        if (regexInvalid) {
            Text("正则表达式语法无效", style = WispType.caption, color = c.warn)
        }
    }

    Spacer(Modifier.height(12.dp))
    GroupTitle("优先可达服务", top = 0.dp, bottom = 6.dp)
    val featuredServices = remember {
        BundledServiceCatalog.data.services.filter {
            it.id in setOf("chatgpt", "claude", "gemini", "youtube", "netflix", "disney", "github", "telegram")
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChoiceChip(text = "不限", selected = probeServiceId.isBlank(), onClick = { probeServiceId = "" })
        featuredServices.forEach { svc ->
            ChoiceChip(
                text = svc.name,
                selected = probeServiceId == svc.id,
                onClick = {
                    val nextId = if (probeServiceId == svc.id) "" else svc.id
                    probeServiceId = nextId
                    if (nextId.isNotEmpty() && !userPickedPref) {
                        smartPreference = svc.recommendedSmartPreference()
                    }
                },
            )
        }
    }

    val activeChains = remember(policyState.proxyChains) {
        policyState.proxyChains.filter { it.enabled }
    }
    if (activeChains.isNotEmpty()) {
        Spacer(Modifier.height(12.dp))
        GroupTitle("包含链式代理", top = 0.dp, bottom = 6.dp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            activeChains.forEach { ch ->
                val on = ch.id in chainIds
                ChoiceChip(
                    text = ch.name,
                    selected = on,
                    onClick = { chainIds = if (on) chainIds - ch.id else chainIds + ch.id },
                )
            }
        }
    }

    val otherGroups = remember(policyState.customGroups, existing?.id) {
        policyState.customGroups.filter { it.id != existing?.id && it.enabled }
    }
    if (otherGroups.isNotEmpty()) {
        Spacer(Modifier.height(12.dp))
        GroupTitle("嵌套其他策略组", top = 0.dp, bottom = 6.dp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            otherGroups.forEach { og ->
                val on = og.id in nestedIds
                ChoiceChip(
                    text = og.name,
                    selected = on,
                    onClick = { nestedIds = if (on) nestedIds - og.id else nestedIds + og.id },
                )
            }
        }
    }

    if (error != null) {
        Spacer(Modifier.height(8.dp))
        Text(error!!, style = WispType.caption, color = c.warn)
    }

    PrimaryButton(
        text = if (busy) "正在保存…" else "保存策略组",
        enabled = !busy && name.isNotBlank() && !regexInvalid,
        onClick = {
            busy = true
            error = null
            scope.launch {
                val id = existing?.id ?: CustomGroupResolver.newGroupId(
                    name.trim(),
                    policyState.customGroups.mapTo(HashSet()) { it.id },
                )
                val finalDef = draftDef.copy(id = id, name = name.trim())
                val ok = graph.controller.customRouting.saveCustomGroup(finalDef)
                busy = false
                if (ok) controller.close() else error = "保存失败，请重试"
            }
        },
        modifier = Modifier.padding(top = 16.dp),
    )

    if (existing != null) {
        LaterButton(
            text = "删除此策略组",
            onClick = { if (!busy) confirmDelete = true },
            modifier = Modifier.padding(top = 4.dp),
        )
    }
    SheetHint("订阅增删节点时将自动动态同步，绝不复制订阅凭据")

    if (confirmDelete && existing != null) {
        WispAlert(
            title = "删除策略组",
            message = "删除「${existing.name}」后，引用该策略组的服务将恢复跟随规则，相关规则将回退默认代理",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                confirmDelete = false
                busy = true
                scope.launch {
                    val ok = graph.controller.customRouting.deleteCustomGroup(existing.id)
                    busy = false
                    if (ok) controller.close() else error = "删除失败，请重试"
                }
            },
            onDismiss = { confirmDelete = false },
        )
    }
}
