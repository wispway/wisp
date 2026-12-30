package com.wisp.desktop.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.TlsConfig
import com.wisp.core.parse.ShareLinkEncoder
import com.wisp.desktop.data.DesktopProfileState
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.runtime.DesktopUnlockChecker
import com.wisp.desktop.runtime.NodeUnlockReport
import com.wisp.desktop.runtime.UnlockStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.wisp.desktop.ui.components.DesktopButton
import com.wisp.desktop.ui.components.DesktopCometSpinner
import com.wisp.desktop.ui.components.DesktopTextField
import com.wisp.desktop.ui.components.LocalDesktopToast
import com.wisp.desktop.ui.components.SlidingSegmentedControl
import com.wisp.desktop.ui.components.SoftSurface
import com.wisp.desktop.ui.components.TextActionLink
import com.wisp.desktop.ui.theme.DesktopFormat
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.LocalDesktopStrings
import com.wisp.desktop.ui.theme.WispDesktopType

// Mirror Compiler.compileGroup: urltest has no static selection; only a
// selector can fall back to its first member.
internal fun Group.selectedMember(selections: Map<String, String>): String? =
    if (type == GroupType.URL_TEST) null else selections[id]?.takeIf { it in members } ?: members.firstOrNull()

internal fun proxyGroupTabs(groups: List<Group>, nodes: Set<String>): List<Pair<String, String>> =
    if (groups.isEmpty()) {
        listOf("__all__" to "全部节点 ${nodes.size}")
    } else {
        groups.map { group ->
            val count = group.members.count { it in nodes }
            group.id to if (count > 0) "${group.name} $count" else group.name
        }
    }

@Composable
internal fun rememberRegionFilter(profileId: String, groupId: String, regions: List<String>) =
    remember(profileId, groupId, regions) { mutableStateOf<String?>(null) }

internal class NodeEditDraft(private val node: Node) {
    var name by mutableStateOf(node.name)
    var server by mutableStateOf(node.server)
    var port by mutableStateOf(node.port.toString())
    var sni by mutableStateOf(node.tls?.sni.orEmpty())
    var fingerprint by mutableStateOf(node.tls?.fingerprint.orEmpty())
    var insecure by mutableStateOf(node.tls?.insecure == true)
    val canEditTls = node.type !in setOf(NodeTypes.SHADOWSOCKS, NodeTypes.SOCKS, NodeTypes.WIREGUARD)
    val portHopping = node.type == NodeTypes.HYSTERIA2 && !node.params.serverPorts.isNullOrEmpty()

    fun build(): Node? {
        val number = port.trim().toIntOrNull() ?: return null
        if (number !in 1..65535 || name.isBlank() || server.isBlank()) return null
        val tls = node.tls
        val nextSni = sni.trim().ifEmpty { null }
        val nextFingerprint = fingerprint.trim().ifEmpty { null }
        val tlsChanged = nextSni != tls?.sni || nextFingerprint != tls?.fingerprint || insecure != (tls?.insecure == true)
        val nextTls = if (!canEditTls || !tlsChanged) tls else (tls ?: TlsConfig()).copy(
            enabled = tls?.enabled == true || nextSni != null || nextFingerprint != null || insecure,
            sni = nextSni,
            fingerprint = nextFingerprint,
            insecure = insecure,
        )
        return node.copy(name = name.trim(), server = server.trim(), port = number, tls = nextTls)
    }
}

@Composable
fun ProxiesScreen(
    graph: DesktopAppGraph,
    profileState: DesktopProfileState,
    runtime: DesktopRuntimeState,
    initialGroupId: String? = null,
    onOpenImportProfile: () -> Unit,
    onShareNode: (Node, String) -> Unit = { _, _ -> },
) {
    val c = LocalDesktopColors.current
    val s = LocalDesktopStrings.current
    val toast = LocalDesktopToast.current
    val clipboard = LocalClipboardManager.current
    val activeProfile = profileState.activeProfile

    if (activeProfile == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("尚未导入节点配置", style = WispDesktopType.heading, color = c.ink)
                DesktopButton("导入订阅或链接", primary = true, onClick = onOpenImportProfile)
            }
        }
        return
    }

    val config = activeProfile.config
    val groups = config.groups
    var activeGroupId by remember(activeProfile.meta.id, groups, config.defaultProxy, initialGroupId) {
        mutableStateOf(
            groups.firstOrNull { it.id == initialGroupId }?.id
                ?: groups.firstOrNull { it.id == config.defaultProxy }?.id
                ?: groups.firstOrNull()?.id
                ?: "__all__",
        )
    }
    var search by remember { mutableStateOf("") }
    var sortByLatency by remember { mutableStateOf(false) }
    var hideTimeout by remember { mutableStateOf(false) }
    var inspectedNodeId by remember(activeProfile.meta.id, activeGroupId, activeProfile.meta.configVersion) { mutableStateOf<String?>(null) }
    var unlockCheckingNodeId by remember(activeProfile.meta.id, activeProfile.meta.configVersion) { mutableStateOf<String?>(null) }
    var unlockJob by remember(activeProfile.meta.id, activeProfile.meta.configVersion) { mutableStateOf<Job?>(null) }
    var unlockRunSeq by remember(activeProfile.meta.id, activeProfile.meta.configVersion) { mutableStateOf(0L) }
    var unlockReports by remember(activeProfile.meta.id, activeProfile.meta.configVersion) { mutableStateOf<Map<String, NodeUnlockReport>>(emptyMap()) }
    val settings by graph.settingsStore.state.collectAsState()
    val policyState by graph.policyStore.state.collectAsState()
    var onlyFavorites by remember { mutableStateOf(false) }
    var editingNodeId by remember(activeProfile.meta.id, activeProfile.meta.configVersion) { mutableStateOf<String?>(null) }
    val profileProgress by graph.profileOperations.progress.collectAsState()
    // Publishing an edit changes configVersion before the reload finishes.
    val editScope = rememberCoroutineScope()
    val scope = androidx.compose.runtime.key(activeProfile.meta.id, activeProfile.meta.configVersion) { rememberCoroutineScope() }

    val currentGroup = groups.firstOrNull { it.id == activeGroupId }
    val nodesById = remember(config.nodes) { config.nodes.associateBy { it.id } }
    val rawGroupNodes: List<Node> = remember(currentGroup, config.nodes) {
        if (currentGroup != null) currentGroup.members.mapNotNull { nodesById[it] } else config.nodes
    }
    val availableRegions: List<String> = remember(rawGroupNodes) {
        val codes = linkedSetOf<String>()
        var hasOther = false
        for (n in rawGroupNodes) {
            val cc = DesktopFormat.regionCode(n.name)
            if (cc != null) codes += cc else hasOther = true
        }
        val list = codes.toMutableList()
        if (hasOther && list.isNotEmpty()) list += "__OTHER__"
        list
    }
    var selectedRegion by rememberRegionFilter(activeProfile.meta.id, activeGroupId, availableRegions)
    val groupNodes: List<Node> = remember(rawGroupNodes, search, sortByLatency, hideTimeout, selectedRegion, onlyFavorites, policyState.favoriteNodes, runtime.nodeDelays) {
        var filtered = rawGroupNodes
        if (onlyFavorites) {
            filtered = filtered.filter { n ->
                com.wisp.core.sync.NodeFavoriteKey.forNode(n.type, n.server, n.port) in policyState.favoriteNodes
            }
        }
        if (selectedRegion != null) {
            filtered = if (selectedRegion == "__OTHER__") {
                filtered.filter { DesktopFormat.regionCode(it.name) == null }
            } else {
                filtered.filter { DesktopFormat.regionCode(it.name) == selectedRegion }
            }
        }
        if (hideTimeout) {
            filtered = filtered.filter { n ->
                val d = runtime.nodeDelays[n.id]
                d == null || d > 0
            }
        }
        if (search.isNotBlank()) {
            val q = search.trim()
            filtered = filtered.filter {
                it.name.contains(q, ignoreCase = true) ||
                    it.type.contains(q, ignoreCase = true) ||
                    it.server.contains(q, ignoreCase = true)
            }
        }
        val favs = policyState.favoriteNodes
        val baseSorted = if (sortByLatency) {
            filtered.sortedBy { n ->
                val d = runtime.nodeDelays[n.id]
                if (d != null && d > 0) d else Int.MAX_VALUE
            }
        } else {
            filtered
        }
        if (favs.isEmpty()) baseSorted
        else baseSorted.sortedBy { n ->
            if (com.wisp.core.sync.NodeFavoriteKey.forNode(n.type, n.server, n.port) in favs) 0 else 1
        }
    }

    val selectedTarget = if (currentGroup == null) config.defaultProxy else currentGroup.selectedMember(activeProfile.meta.selections)
    val inspectedNode = groupNodes.firstOrNull { it.id == inspectedNodeId }
        ?: groupNodes.firstOrNull { it.id == selectedTarget }
        ?: groupNodes.firstOrNull()
    val tabItems = remember(groups, nodesById) { proxyGroupTabs(groups, nodesById.keys) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 24.dp, end = 24.dp, top = 2.dp, bottom = 22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Toolbar: macOS Sliding Group Tabs + Soft Search + Sort + Batch Speed Test
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                SlidingSegmentedControl(
                    items = tabItems,
                    selected = activeGroupId,
                    onSelect = { activeGroupId = it },
                )
            }

            DesktopTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = s.searchNodesPlaceholder,
                modifier = Modifier.width(192.dp),
                leading = { Icon(Icons.Rounded.Search, contentDescription = null, tint = c.quiet, modifier = Modifier.size(15.dp)) },
            )

            DesktopButton(
                text = if (sortByLatency) s.sortLatency else s.sortDefault,
                accentSoft = sortByLatency,
                leading = {
                    Icon(
                        Icons.AutoMirrored.Rounded.Sort,
                        contentDescription = null,
                        tint = if (sortByLatency) c.accent else c.mid,
                        modifier = Modifier.size(15.dp),
                    )
                },
                onClick = { sortByLatency = !sortByLatency },
            )

            DesktopButton(
                text = if (runtime.testingNodes) s.testing else s.testAll,
                accentSoft = true,
                enabled = !runtime.testingNodes,
                leading = {
                    if (runtime.testingNodes) {
                        DesktopCometSpinner(size = 14.dp, color = c.accent, strokeWidth = 1.8.dp)
                    } else {
                        Icon(Icons.Rounded.Bolt, contentDescription = null, tint = c.accent, modifier = Modifier.size(15.dp))
                    }
                },
                onClick = { graph.controller.batchTestNodes(groupNodes.map { it.id }) },
            )
        }

        val hasStarredInGroup = remember(rawGroupNodes, policyState.favoriteNodes) {
            rawGroupNodes.any { com.wisp.core.sync.NodeFavoriteKey.forNode(it.type, it.server, it.port) in policyState.favoriteNodes }
        }
        val showTimeoutFilter = hideTimeout || runtime.nodeDelays.values.any { it < 0 }
        if (availableRegions.size > 1 || showTimeoutFilter || hasStarredInGroup || onlyFavorites) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (availableRegions.size > 1 || hasStarredInGroup || onlyFavorites) {
                    Row(
                        modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val chipShape = RoundedCornerShape(9.dp)
                        if (hasStarredInGroup || onlyFavorites) {
                            Text(
                                text = s.tr("★ 已收藏", "★ Starred"),
                                style = if (onlyFavorites) WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold) else WispDesktopType.caption,
                                color = if (onlyFavorites) c.amber else c.mid,
                                modifier = Modifier
                                    .clip(chipShape)
                                    .background(if (onlyFavorites) c.amber.copy(alpha = 0.14f) else c.surface)
                                    .border(0.75.dp, if (onlyFavorites) c.amber.copy(alpha = 0.45f) else c.surfaceBorder, chipShape)
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable { onlyFavorites = !onlyFavorites }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                        @Composable
                        fun RegionChip(code: String?, label: String) {
                            val active = selectedRegion == code
                            Text(
                                text = label,
                                style = if (active) WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold) else WispDesktopType.caption,
                                color = if (active) c.accent else c.mid,
                                modifier = Modifier
                                    .clip(chipShape)
                                    .background(if (active) c.accentSoft else c.surface)
                                    .border(0.75.dp, if (active) c.accent.copy(alpha = 0.45f) else c.surfaceBorder, chipShape)
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable { selectedRegion = code }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                        RegionChip(null, s.allRegions)
                        availableRegions.forEach { code ->
                            RegionChip(code, if (code == "__OTHER__") s.regionOther else code)
                        }
                    }
                } else {
                    Spacer(Modifier.weight(1f))
                }
                if (showTimeoutFilter) {
                    DesktopButton(
                        text = s.hideTimeout,
                        accentSoft = hideTimeout,
                        onClick = { hideTimeout = !hideTimeout },
                    )
                }
            }
        }

        // Split: Left 1-Layer Node Grid + Right Floating Rounded Inspector (ZERO vertical black line!)
        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 224.dp),
                horizontalArrangement = Arrangement.spacedBy(11.dp),
                verticalArrangement = Arrangement.spacedBy(11.dp),
                contentPadding = PaddingValues(bottom = 8.dp),
                modifier = Modifier.weight(1f).fillMaxHeight(),
            ) {
                items(groupNodes, key = { it.id }) { node ->
                    val isSelected = node.id == selectedTarget
                    val isInspected = node.id == inspectedNode?.id
                    val delayMs = runtime.nodeDelays[node.id]
                    val isTestingNode = node.id in runtime.testingNodeIds
                    val favKey = com.wisp.core.sync.NodeFavoriteKey.forNode(node.type, node.server, node.port)
                    val isStarred = favKey in policyState.favoriteNodes
                    val cc = DesktopFormat.regionCode(node.name)
                    NodeTileClean(
                        regionCode = cc,
                        name = DesktopFormat.cleanNodeName(node.name, cc),
                        protocol = node.type.uppercase(),
                        delayMs = delayMs,
                        testing = isTestingNode,
                        starred = isStarred,
                        selected = isSelected,
                        inspected = isInspected,
                        onToggleStar = {
                            val res = graph.toggleFavorite(favKey)
                            scope.launch {
                                if (!res.await()) toast.error(s.tr("未能更新收藏状态", "Failed to update favorite"))
                            }
                        },
                        onClick = {
                            inspectedNodeId = node.id
                            if (currentGroup != null && currentGroup.type != GroupType.URL_TEST) {
                                graph.controller.selectNode(activeProfile.meta, currentGroup.id, node.id)
                            }
                        },
                    )
                }
            }

            // Right Floating Rounded Soft Inspector
            SoftSurface(
                modifier = Modifier.width(286.dp).fillMaxHeight(),
                padding = PaddingValues(20.dp),
            ) {
                if (inspectedNode != null) {
                    val cc = DesktopFormat.regionCode(inspectedNode.name)
                    val isSelected = inspectedNode.id == selectedTarget
                    val delayMs = runtime.nodeDelays[inspectedNode.id]
                    val inspectedFavKey = com.wisp.core.sync.NodeFavoriteKey.forNode(inspectedNode.type, inspectedNode.server, inspectedNode.port)
                    val inspectedStarred = inspectedFavKey in policyState.favoriteNodes

                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    Modifier.size(6.dp).clip(CircleShape)
                                        .background(if (isSelected) c.success else c.quiet),
                                )
                                Text(
                                    text = listOfNotNull(
                                        if (isSelected) s.tr("当前出站", "Active") else s.tr("备选节点", "Standby"),
                                        cc,
                                    ).joinToString(" · "),
                                    style = WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (isSelected) c.success else c.mid,
                                )
                            }
                            Icon(
                                imageVector = if (inspectedStarred) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                contentDescription = s.tr("收藏节点", "Star node"),
                                tint = if (inspectedStarred) c.amber else c.quiet,
                                modifier = Modifier
                                    .size(18.dp)
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                                        val res = graph.toggleFavorite(inspectedFavKey)
                                        scope.launch {
                                            if (!res.await()) toast.error(s.tr("未能更新收藏状态", "Failed to update favorite"))
                                        }
                                    },
                            )
                        }
                        Text(
                            text = DesktopFormat.cleanNodeName(inspectedNode.name, cc),
                            style = WispDesktopType.heading,
                            color = c.ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(activeProfile.meta.name, style = WispDesktopType.caption, color = c.quiet)
                    }

                    Spacer(Modifier.height(20.dp))

                    Column(verticalArrangement = Arrangement.spacedBy(13.dp)) {
                        InspectorKv(s.tr("协议", "Protocol"), inspectedNode.type.uppercase())
                        InspectorKv(s.tr("服务器", "Server"), "${inspectedNode.server}:${inspectedNode.port}", mono = true)
                        val delayLabel = when {
                            delayMs == null -> s.tr("未测速", "Untested")
                            delayMs < 0 -> s.tr("超时", "Timeout")
                            else -> "$delayMs ms"
                        }
                        val delayColor = when {
                            delayMs == null || delayMs < 0 -> c.quiet
                            delayMs < 180 -> c.success
                            delayMs < 420 -> c.amber
                            else -> c.red
                        }
                        InspectorKv(s.tr("当前延迟", "Latency"), delayLabel, valueColor = delayColor)
                        InspectorKv(s.tr("传输加密", "TLS"), if (inspectedNode.tls?.enabled == true) s.tr("TLS 已启用", "Enabled") else s.tr("无", "None"))
                    }

                    val editing = settings.expertMode && editingNodeId == inspectedNode.id
                    if (editing) {
                        val draft = remember(inspectedNode) { NodeEditDraft(inspectedNode) }
                        Spacer(Modifier.height(14.dp))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth().weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(c.surfaceSubtle)
                                .border(0.75.dp, c.surfaceBorder, RoundedCornerShape(12.dp))
                                .verticalScroll(rememberScrollState())
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(s.tr("编辑节点参数", "Edit Node Parameters"), style = WispDesktopType.small.copy(fontWeight = FontWeight.SemiBold), color = c.ink)
                            DesktopTextField(draft.name, { draft.name = it }, s.tr("节点名称", "Node name"), modifier = Modifier.fillMaxWidth())
                            DesktopTextField(draft.server, { draft.server = it }, s.tr("服务器地址", "Server host"), modifier = Modifier.fillMaxWidth())
                            if (draft.portHopping) {
                                Text(s.tr("已启用端口跳跃", "Port hopping active"), style = WispDesktopType.small, color = c.mid)
                            } else {
                                DesktopTextField(draft.port, { draft.port = it }, s.tr("端口 (1–65535)", "Port (1–65535)"), modifier = Modifier.fillMaxWidth())
                            }
                            if (draft.canEditTls) {
                                DesktopTextField(draft.sni, { draft.sni = it }, s.tr("TLS SNI（选填）", "TLS SNI (optional)"), modifier = Modifier.fillMaxWidth())
                                DesktopTextField(draft.fingerprint, { draft.fingerprint = it }, s.tr("uTLS 指纹（如 chrome / firefox）", "uTLS fingerprint (e.g. chrome)"), modifier = Modifier.fillMaxWidth())
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(s.tr("跳过证书校验", "Skip cert verify"), style = WispDesktopType.small, color = c.mid)
                                    com.wisp.desktop.ui.components.WispDesktopSwitch(checked = draft.insecure, onCheckedChange = { draft.insecure = it })
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            ) {
                                DesktopButton(s.cancel) { editingNodeId = null }
                                DesktopButton(s.tr("保存", "Save"), primary = true, enabled = profileProgress == null) {
                                    val updatedNode = draft.build()
                                    if (updatedNode == null) {
                                        toast.warning("请填写有效的名称、服务器与端口")
                                        return@DesktopButton
                                    }
                                    val pending = graph.profileOperations.submit {
                                        graph.profileStore.updateNode(activeProfile.meta.id, updatedNode, activeProfile.meta)
                                            .onSuccess { graph.controller.reloadIfRunning() }
                                    } ?: return@DesktopButton
                                    editScope.launch {
                                        pending.await().onSuccess {
                                            toast.success("节点参数已保存")
                                        }.onFailure { err ->
                                            toast.error(err.message ?: "保存节点参数失败")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(16.dp))

                    val unlockReport = unlockReports[inspectedNode.id]
                    val checkingUnlock = unlockCheckingNodeId == inspectedNode.id
                    val testingSingle = inspectedNode.id in runtime.testingNodeIds
                    // Keep the cancel action reachable when the report expands in short windows.
                    if (!editing) Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        AnimatedVisibility(
                            visible = unlockReport != null,
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut(),
                        ) {
                            val rep = unlockReport ?: return@AnimatedVisibility
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(Modifier.fillMaxWidth().height(0.75.dp).background(c.surfaceBorder))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("流媒体与 AI 解锁", style = WispDesktopType.small, color = c.quiet)
                                    if (rep.inProgress) {
                                        DesktopCometSpinner(size = 11.dp, color = c.accent, strokeWidth = 1.5.dp)
                                    }
                                }
                                if (rep.error != null) {
                                    Text(rep.error, style = WispDesktopType.caption, color = c.red)
                                } else {
                                    rep.results.forEach { item ->
                                        if (item.status == UnlockStatus.PENDING) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(item.service, style = WispDesktopType.caption, color = c.mid)
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    DesktopCometSpinner(size = 10.dp, color = c.accent.copy(alpha = 0.75f), strokeWidth = 1.4.dp)
                                                    Text("检测中", style = WispDesktopType.small, color = c.quiet)
                                                }
                                            }
                                        } else {
                                            val col = when (item.status) {
                                                UnlockStatus.UNLOCKED -> c.success
                                                UnlockStatus.PARTIAL -> c.amber
                                                UnlockStatus.BLOCKED -> c.red
                                                UnlockStatus.FAILED, UnlockStatus.PENDING -> c.quiet
                                            }
                                            InspectorKv(item.service, item.detail, valueColor = col)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            DesktopButton(
                                text = if (testingSingle) "测速中" else "独立测速",
                                primary = true,
                                enabled = runtime.isRunning && !testingSingle,
                                leading = if (testingSingle) {
                                    { DesktopCometSpinner(size = 13.dp, color = c.accent, strokeWidth = 1.7.dp) }
                                } else null,
                                modifier = Modifier.weight(1f),
                                onClick = { graph.controller.testSingleNode(inspectedNode.id) },
                            )
                            DesktopButton(
                                text = if (checkingUnlock) "取消检测" else "检测解锁",
                                accentSoft = true,
                                enabled = checkingUnlock || unlockCheckingNodeId == null,
                                leading = if (checkingUnlock) {
                                    { DesktopCometSpinner(size = 13.dp, color = c.accent, strokeWidth = 1.7.dp) }
                                } else null,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    if (checkingUnlock) {
                                        unlockRunSeq += 1L
                                        unlockJob?.cancel()
                                        unlockJob = null
                                        unlockCheckingNodeId = null
                                        if (unlockReports[inspectedNode.id]?.inProgress == true) {
                                            unlockReports = unlockReports - inspectedNode.id
                                        }
                                        return@DesktopButton
                                    }
                                    val target = inspectedNode
                                    val bin = graph.processManager.findBinary(graph.settingsStore.current().singBoxPath)
                                    if (bin == null) {
                                        toast.warning("未找到 sing-box 内核")
                                        return@DesktopButton
                                    }
                                    val runId = unlockRunSeq + 1L
                                    unlockRunSeq = runId
                                    unlockCheckingNodeId = target.id
                                    unlockReports = unlockReports + (target.id to DesktopUnlockChecker.pendingReport(target.id))
                                    val job = scope.launch {
                                        try {
                                            val res = DesktopUnlockChecker.probeNode(
                                                node = target,
                                                binary = bin,
                                                settings = graph.settingsStore.current(),
                                                onProgress = { partial ->
                                                    withContext(Dispatchers.Main) {
                                                        if (unlockRunSeq == runId && unlockCheckingNodeId == target.id) {
                                                            unlockReports = unlockReports + (target.id to partial)
                                                        }
                                                    }
                                                },
                                            )
                                            withContext(Dispatchers.Main) {
                                                if (unlockRunSeq == runId) {
                                                    unlockReports = unlockReports + (target.id to res)
                                                }
                                            }
                                        } finally {
                                            withContext(NonCancellable + Dispatchers.Main) {
                                                if (unlockRunSeq == runId && unlockCheckingNodeId == target.id) {
                                                    unlockCheckingNodeId = null
                                                    unlockJob = null
                                                }
                                            }
                                        }
                                    }
                                    unlockJob = job
                                },
                            )
                        }
                        val shareLink = remember(inspectedNode) { ShareLinkEncoder.encode(inspectedNode) }
                        if (settings.expertMode) {
                            TextActionLink(
                                text = if (editing) "收起编辑" else "编辑参数",
                                color = c.accent,
                                onClick = { editingNodeId = if (editing) null else inspectedNode.id },
                            )
                        }
                        if (shareLink != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextActionLink(
                                    text = "二维码分享",
                                    color = c.accent,
                                    onClick = { onShareNode(inspectedNode, shareLink) },
                                )
                                TextActionLink(
                                    text = "复制链接",
                                    color = c.mid,
                                    onClick = {
                                        try {
                                            clipboard.setText(AnnotatedString(shareLink))
                                            toast.success("已复制分享链接")
                                        } catch (_: IllegalStateException) {
                                            toast.warning("剪贴板暂不可用")
                                        }
                                    },
                                )
                            }
                        } else {
                            Text("该协议暂不支持分享", style = WispDesktopType.small, color = c.quiet)
                        }
                    }
                }
            }
        }
    }
}

/** Strictly 1-layer sculpted node card (zero nested boxes or pill soup). */
@Composable
private fun NodeTileClean(
    regionCode: String?,
    name: String,
    protocol: String,
    delayMs: Int?,
    testing: Boolean = false,
    starred: Boolean = false,
    selected: Boolean,
    inspected: Boolean,
    onToggleStar: () -> Unit = {},
    onClick: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.975f else 1f, spring(dampingRatio = 0.65f, stiffness = 520f))
    val shape = RoundedCornerShape(14.dp)

    val borderCol by animateColorAsState(
        when {
            selected -> c.nodeSelRing
            inspected || hovered -> c.accent.copy(alpha = 0.28f)
            else -> c.surfaceBorder
        },
        tween(140),
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .scale(scale)
            .then(
                if (selected) {
                    Modifier.shadow(
                        elevation = if (c.dark) 6.dp else 5.dp,
                        shape = shape,
                        ambientColor = c.accent.copy(alpha = 0.16f),
                        spotColor = c.accent.copy(alpha = 0.16f),
                    )
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .then(
                if (selected) {
                    Modifier.background(Brush.linearGradient(listOf(c.nodeSelStart, c.nodeSelEnd)))
                } else {
                    Modifier.background(if (hovered) c.surfaceHover else c.nodeBg)
                },
            )
            .border(if (selected) 1.5.dp else 1.dp, borderCol, shape)
            .padding(horizontal = 15.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            if (!regionCode.isNullOrBlank()) {
                Text(
                    text = regionCode,
                    style = WispDesktopType.monoStrong,
                    color = if (selected) c.accent else c.quiet,
                )
            }
            Text(
                text = name,
                style = WispDesktopType.bodyStrong,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (starred || hovered) {
                Icon(
                    imageVector = if (starred) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    contentDescription = null,
                    tint = if (starred) c.amber else c.quiet.copy(alpha = 0.7f),
                    modifier = Modifier
                        .size(15.dp)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onToggleStar),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(protocol, style = WispDesktopType.caption, color = c.quiet)
            val (latText, latColor) = when {
                delayMs == null -> "—" to c.quiet
                delayMs < 0 -> "超时" to c.quiet
                else -> "$delayMs ms" to when {
                    delayMs < 180 -> c.success
                    delayMs < 420 -> c.amber
                    else -> c.red
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (testing) {
                    DesktopCometSpinner(
                        size = 12.dp, color = c.accent, strokeWidth = 1.6.dp,
                        modifier = Modifier.semantics { stateDescription = "测速中" },
                    )
                } else {
                    if (delayMs != null && delayMs > 0) {
                        Box(Modifier.size(5.5.dp).clip(CircleShape).background(latColor))
                    }
                    Text(latText, style = WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold), color = latColor)
                }
            }
        }
    }
}

@Composable
private fun InspectorKv(
    label: String,
    value: String,
    mono: Boolean = false,
    valueColor: Color? = null,
) {
    val c = LocalDesktopColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = WispDesktopType.caption, color = c.mid)
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            style = if (mono) WispDesktopType.monoStrong else WispDesktopType.bodyStrong,
            color = valueColor ?: c.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
