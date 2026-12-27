package com.wisp.desktop.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wisp.core.model.Node
import com.wisp.core.parse.ShareLinkEncoder
import com.wisp.core.policy.NodeRegion
import com.wisp.desktop.data.DesktopProfileState
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.ui.components.DesktopButton
import com.wisp.desktop.ui.components.DesktopTextField
import com.wisp.desktop.ui.components.HairlineH
import com.wisp.desktop.ui.components.HairlineV
import com.wisp.desktop.ui.components.TextActionLink
import com.wisp.desktop.ui.components.UnderlineTab
import com.wisp.desktop.ui.theme.DesktopFormat
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.WispDesktopType

@Composable
fun ProxiesScreen(
    graph: DesktopAppGraph,
    profileState: DesktopProfileState,
    runtime: DesktopRuntimeState,
    onOpenImportProfile: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val clipboard = LocalClipboardManager.current
    val activeProfile = profileState.activeProfile

    if (activeProfile == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("尚未导入节点配置", style = WispDesktopType.heading, color = c.ink)
                DesktopButton("导入订阅或链接", onClick = onOpenImportProfile, primary = true)
            }
        }
        return
    }

    val config = activeProfile.config
    val groups = config.groups
    var activeGroupId by remember(activeProfile.meta.id) {
        mutableStateOf(groups.firstOrNull { it.id == config.defaultProxy }?.id ?: groups.firstOrNull()?.id ?: "__all__")
    }
    var search by remember { mutableStateOf("") }
    var sortByLatency by remember { mutableStateOf(false) }
    var inspectedNodeId by remember(activeProfile.meta.id) { mutableStateOf<String?>(null) }
    var copiedNotice by remember { mutableStateOf(false) }

    val currentGroup = groups.firstOrNull { it.id == activeGroupId }
    val nodesById = remember(config.nodes) { config.nodes.associateBy { it.id } }
    val groupNodes: List<Node> = remember(currentGroup, config.nodes, search, sortByLatency, runtime.nodeDelays) {
        val base = if (currentGroup != null) {
            currentGroup.members.mapNotNull { nodesById[it] }
        } else {
            config.nodes
        }
        val filtered = if (search.isBlank()) base else {
            val q = search.trim()
            base.filter {
                it.name.contains(q, ignoreCase = true) ||
                    it.type.contains(q, ignoreCase = true) ||
                    it.server.contains(q, ignoreCase = true)
            }
        }
        if (sortByLatency) {
            filtered.sortedBy { n ->
                val d = runtime.nodeDelays[n.id]
                if (d != null && d > 0) d else Int.MAX_VALUE
            }
        } else {
            filtered
        }
    }

    val selectedTarget = currentGroup?.let {
        activeProfile.meta.selections[it.id] ?: it.members.firstOrNull()
    } ?: config.defaultProxy
    val inspectedNode = inspectedNodeId?.let { nodesById[it] }
        ?: nodesById[selectedTarget]
        ?: groupNodes.firstOrNull()

    Column(Modifier.fillMaxSize()) {
        // Subbar: Clean underline group tabs + search + sort + batch test
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(22.dp),
                modifier = Modifier.weight(1f),
            ) {
                if (groups.isEmpty()) {
                    UnderlineTab("全部节点", true, {}, count = config.nodes.size.toString())
                } else {
                    groups.take(6).forEach { g ->
                        val count = g.members.count { it in nodesById }.takeIf { it > 0 }?.toString()
                        UnderlineTab(
                            label = g.name,
                            selected = g.id == activeGroupId,
                            onClick = { activeGroupId = g.id },
                            count = count,
                        )
                    }
                }
            }

            DesktopTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = "搜索节点或协议",
                modifier = Modifier.width(206.dp),
                leading = { Icon(Icons.Rounded.Search, contentDescription = null, tint = c.quiet, modifier = Modifier.size(15.dp)) },
            )

            TextActionLink(
                text = if (sortByLatency) "延迟排序" else "默认排序",
                color = if (sortByLatency) c.accent else c.mid,
                onClick = { sortByLatency = !sortByLatency },
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(
                        enabled = !runtime.testingNodes,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        graph.controller.batchTestNodes(groupNodes.map { it.id })
                    },
            ) {
                Icon(Icons.Rounded.Bolt, contentDescription = null, tint = c.accent, modifier = Modifier.size(15.dp))
                Text(
                    text = if (runtime.testingNodes) "测速中…" else "批量测速",
                    style = WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = c.accent,
                )
            }
        }

        // Subtle sweeping accent progress line during batch speed-testing
        if (runtime.testingNodes) {
            LinearProgressIndicator(
                progress = { runtime.testProgress.coerceIn(0.05f, 1f) },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = c.accent.copy(alpha = 0.72f),
                trackColor = c.hairline,
            )
        } else {
            HairlineH()
        }

        // Seamless Split: Left 1-Layer Node Grid + 1px Vertical Hairline + Right Node Inspector
        Row(Modifier.weight(1f).fillMaxWidth()) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 232.dp),
                contentPadding = PaddingValues(horizontal = 28.dp, vertical = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f).fillMaxHeight(),
            ) {
                items(groupNodes, key = { it.id }) { node ->
                    val isSelected = node.id == selectedTarget
                    val isInspected = node.id == inspectedNode?.id
                    val delayMs = runtime.nodeDelays[node.id]
                    val cc = DesktopFormat.regionCode(node.name)
                    NodeTileClean(
                        regionCode = cc,
                        name = DesktopFormat.cleanNodeName(node.name, cc),
                        protocol = node.type.uppercase(),
                        delayMs = delayMs,
                        selected = isSelected,
                        inspected = isInspected,
                        onClick = {
                            inspectedNodeId = node.id
                            copiedNotice = false
                            if (currentGroup != null) {
                                graph.controller.selectNode(currentGroup.id, node.id)
                            }
                        },
                    )
                }
            }

            HairlineV()

            // Right Seamless Inspector Pane (NO outer card box!)
            Column(
                modifier = Modifier
                    .width(296.dp)
                    .fillMaxHeight()
                    .padding(horizontal = 24.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                if (inspectedNode != null) {
                    val cc = DesktopFormat.regionCode(inspectedNode.name)
                    val isSelected = inspectedNode.id == selectedTarget
                    val delayMs = runtime.nodeDelays[inspectedNode.id]

                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(bottom = 6.dp),
                        ) {
                            Box(
                                Modifier.size(6.dp).clip(CircleShape)
                                    .background(if (isSelected) c.success else c.quiet),
                            )
                            Text(
                                text = listOfNotNull(
                                    if (isSelected) "当前出站" else "备选节点",
                                    cc,
                                ).joinToString(" · "),
                                style = WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold),
                                color = if (isSelected) c.success else c.mid,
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

                    HairlineH(soft = true)

                    Column {
                        InspectorKv("协议", inspectedNode.type.uppercase())
                        HairlineH(soft = true)
                        InspectorKv("服务器", "${inspectedNode.server}:${inspectedNode.port}", mono = true)
                        HairlineH(soft = true)
                        val delayLabel = when {
                            delayMs == null -> "未测速"
                            delayMs < 0 -> "超时"
                            else -> "$delayMs ms"
                        }
                        val delayColor = when {
                            delayMs == null || delayMs < 0 -> c.quiet
                            delayMs < 120 -> c.success
                            delayMs < 260 -> c.amber
                            else -> c.red
                        }
                        InspectorKv("延迟", delayLabel, valueColor = delayColor)
                        HairlineH(soft = true)
                        InspectorKv("TLS", if (inspectedNode.tls?.enabled == true) "已启用" else "无")
                    }

                    Spacer(Modifier.weight(1f))

                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        DesktopButton(
                            text = "独立测速",
                            onClick = { graph.controller.testSingleNode(inspectedNode.id) },
                            primary = true,
                            enabled = runtime.isRunning,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            TextActionLink(
                                text = if (copiedNotice) "已复制" else "复制分享链接",
                                color = if (copiedNotice) c.success else c.mid,
                                onClick = {
                                    ShareLinkEncoder.encode(inspectedNode)?.let { link ->
                                        clipboard.setText(AnnotatedString(link))
                                        copiedNotice = true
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

/** Strictly 1-layer node card: ZERO inner pills or nested boxes, smooth hover feedback. */
@Composable
private fun NodeTileClean(
    regionCode: String?,
    name: String,
    protocol: String,
    delayMs: Int?,
    selected: Boolean,
    inspected: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()

    val bg by animateColorAsState(
        when {
            selected -> c.cardSelected
            hovered -> c.hover
            else -> c.cardBg
        },
        tween(120),
    )
    val borderCol by animateColorAsState(
        when {
            selected -> c.accent
            inspected || hovered -> c.hairline.copy(alpha = if (c.dark) 0.24f else 0.16f)
            else -> c.hairline
        },
        tween(120),
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .border(if (selected) 1.5.dp else 1.dp, borderCol, RoundedCornerShape(12.dp))
            .pointerHoverIcon(PointerIcon.Hand)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp),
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
                    delayMs < 120 -> c.success
                    delayMs < 260 -> c.amber
                    else -> c.red
                }
            }
            Text(latText, style = WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold), color = latColor)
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
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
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
