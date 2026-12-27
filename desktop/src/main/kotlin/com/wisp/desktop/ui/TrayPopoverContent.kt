package com.wisp.desktop.ui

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Group
import com.wisp.core.model.WispConfig
import com.wisp.desktop.data.DesktopProfileState
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.data.TrayStyle
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.ui.components.SlidingSegmentedControl
import com.wisp.desktop.ui.components.TextActionLink
import com.wisp.desktop.ui.components.WispBloomSealButton
import com.wisp.desktop.ui.components.WispDesktopSwitch
import com.wisp.desktop.ui.theme.DesktopFormat
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.WispDesktopType
import java.awt.Point
import java.awt.Rectangle

internal fun trayPopoverSize(style: TrayStyle): DpSize = when (style) {
    TrayStyle.PANEL -> DpSize(332.dp, 464.dp)
    TrayStyle.MENU -> DpSize(228.dp, 326.dp)
}

/**
 * Computes a clean taskbar-aware screen position for the floating Compose tray window,
 * anchored horizontally around the tray icon click and seated cleanly above the taskbar.
 */
internal fun computeTrayPopoverLocation(
    anchor: Point,
    widthPx: Int,
    heightPx: Int,
    workArea: Rectangle,
): Point {
    val marginX = ((workArea.width - widthPx) / 2).coerceIn(0, 10)
    val marginY = ((workArea.height - heightPx) / 2).coerceIn(0, 10)
    val desiredX = anchor.x - widthPx / 2
    val minX = workArea.x + marginX
    val maxX = (workArea.x + workArea.width - widthPx - marginX).coerceAtLeast(minX)
    val x = desiredX.coerceIn(minX, maxX)

    val aboveY = anchor.y - heightPx - 12
    val minY = workArea.y + marginY
    val maxY = (workArea.y + workArea.height - heightPx - marginY).coerceAtLeast(minY)
    val y = if (aboveY >= minY) aboveY.coerceAtMost(maxY) else (anchor.y + 12).coerceIn(minY, maxY)
    return Point(x, y)
}

internal data class TrayTarget(val id: String, val name: String, val isNode: Boolean)

// Selectors can contain other selectors or URL-test groups. Those are valid
// choices, but aren't individual nodes for latency tests or region labels.
internal fun trayTargets(config: WispConfig, group: Group): List<TrayTarget> {
    val names = config.nodes.associate { it.id to it.name }
    val groups = config.groups.associate { it.id to it.name }
    return group.members.mapNotNull { id ->
        names[id]?.let { TrayTarget(id, it, true) } ?: groups[id]?.let { TrayTarget(id, it, false) }
    }
}

/**
 * Wisp Original Tray Panel (`托盘样式 = 面板`):
 * Sculpted rounded floating popover with Control & Quick Node Switcher tabs.
 */
@Composable
fun WispTrayPanelContent(
    graph: DesktopAppGraph,
    settings: DesktopSettings,
    profileState: DesktopProfileState,
    runtime: DesktopRuntimeState,
    onOpenMain: () -> Unit,
    onOpenSettings: () -> Unit,
    onQuit: () -> Unit,
) {
    val c = LocalDesktopColors.current
    var tab by remember { mutableIntStateOf(0) } // 0=控制, 1=节点
    val shape = RoundedCornerShape(16.dp)
    val outerRim = if (c.dark) Color(0x28FFFFFF) else Color(0x1E0F172A)

    val activeProfile = profileState.activeProfile
    val activeGroup = activeProfile?.config?.groups?.firstOrNull { it.id == activeProfile.config.defaultProxy }
        ?: activeProfile?.config?.groups?.firstOrNull()
    val choices = remember(activeProfile?.config, activeGroup) {
        if (activeProfile == null || activeGroup == null) emptyList() else trayTargets(activeProfile.config, activeGroup)
    }
    val selectedId = activeGroup?.let { activeProfile?.meta?.selections?.get(it.id) ?: it.members.firstOrNull() }
    val activeTarget = choices.firstOrNull { it.id == selectedId }
    val activeNode = activeTarget?.takeIf { it.isNode }
    val nodeRegion = activeNode?.let { DesktopFormat.regionCode(it.name) } ?: runtime.egress.countryCode
    val cleanNodeTitle = activeNode?.let { DesktopFormat.cleanNodeName(it.name, nodeRegion.ifBlank { null }) }
        ?: activeTarget?.name ?: activeProfile?.meta?.name ?: "尚未导入配置"
    val activeDelay = activeNode?.let { runtime.nodeDelays[it.id] }?.takeIf { it > 0 }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .clip(shape)
            .background(c.canvas)
            .border(1.dp, outerRim, shape),
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(
                            Brush.linearGradient(listOf(Color(0xFF4EA8FF), Color(0xFF0066FF), Color(0xFF0046B8))),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("W", style = WispDesktopType.small.copy(fontWeight = FontWeight.ExtraBold), color = Color.White)
                }
                Text("Wisp", style = WispDesktopType.topbar, color = c.ink)
                Box(
                    Modifier.size(6.dp).clip(CircleShape)
                        .background(if (runtime.isRunning) c.success else c.quiet.copy(alpha = 0.6f)),
                )
            }

            val gearHover = remember { MutableInteractionSource() }
            val gearHovered by gearHover.collectIsHoveredAsState()
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (gearHovered) c.rowHover else Color.Transparent)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .hoverable(gearHover)
                    .clickable(interactionSource = gearHover, indication = null, onClick = onOpenSettings),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Settings, contentDescription = "设置", tint = if (gearHovered) c.ink else c.mid, modifier = Modifier.size(16.dp))
            }
        }

        // Mode Tabs (控制 / 节点)
        Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp)) {
            SlidingSegmentedControl(
                items = listOf(0 to "控制", 1 to "节点"),
                selected = tab,
                onSelect = { tab = it },
                fillWidth = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(Modifier.height(10.dp))

        // Main Body
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 14.dp)) {
            if (tab == 0) {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // Mini Ceramic Hero Start/Stop
                    val heroShape = RoundedCornerShape(14.dp)
                    val heroBrush = if (runtime.isRunning) {
                        Brush.linearGradient(listOf(c.heroRunningStart, c.heroRunningMid, c.heroRunningEnd))
                    } else {
                        Brush.linearGradient(listOf(c.heroIdleStart, c.heroIdleEnd))
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(heroShape)
                            .background(heroBrush)
                            .border(1.dp, if (runtime.isRunning) c.heroBorder else c.surfaceBorder, heroShape)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        WispBloomSealButton(
                            running = runtime.isRunning,
                            busy = runtime.isBusy,
                            onClick = {
                                if (activeProfile == null) onOpenMain()
                                else graph.controller.setRunning(!runtime.isRunning)
                            },
                            size = 46.dp,
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = cleanNodeTitle,
                                style = WispDesktopType.bodyStrong,
                                color = c.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = buildList {
                                add(if (runtime.isRunning) "运行中" else "已就绪")
                                if (nodeRegion.isNotBlank()) add(nodeRegion)
                                if (activeDelay != null) add("${activeDelay} ms")
                            }.joinToString(" · ")
                            Text(
                                text = runtime.lastError ?: sub,
                                style = WispDesktopType.small,
                                color = if (runtime.lastError != null) c.red else if (runtime.isRunning) c.success else c.mid,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    // Mode Segmented Control
                    SlidingSegmentedControl(
                        items = listOf(
                            ProxyMode.RULE to "智能",
                            ProxyMode.GLOBAL to "全局",
                            ProxyMode.DIRECT to "直连",
                        ),
                        selected = settings.mode,
                        onSelect = { graph.controller.setMode(it) },
                        fillWidth = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    // 2x2 Metric & Quick Switch Grid
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TrayStatTile(
                            label = "↓ 下载",
                            value = DesktopFormat.rateCompact(if (runtime.isRunning) runtime.downBps else 0L),
                            accent = c.accent,
                            modifier = Modifier.weight(1f),
                        )
                        TrayStatTile(
                            label = "↑ 上传",
                            value = DesktopFormat.rateCompact(if (runtime.isRunning) runtime.upBps else 0L),
                            accent = c.amber,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TraySwitchTile(
                            label = "系统代理",
                            checked = settings.systemProxy,
                            onCheckedChange = { graph.controller.setSystemProxy(it) },
                            modifier = Modifier.weight(1f),
                        )
                        TraySwitchTile(
                            label = "TUN 网卡",
                            checked = settings.tunEnabled,
                            onCheckedChange = { graph.controller.setTunEnabled(it) },
                            modifier = Modifier.weight(1f),
                        )
                    }

                    // Session summary strip
                    val totalBytes = (runtime.totalDownloadBytes + runtime.totalUploadBytes).coerceAtLeast(0L)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(c.surface)
                            .border(1.dp, c.surfaceBorder, RoundedCornerShape(12.dp))
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("会话用量", style = WispDesktopType.small, color = c.quiet)
                            Text(DesktopFormat.bytes(totalBytes), style = WispDesktopType.bodyStrong, color = c.ink)
                        }
                        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("活跃连接", style = WispDesktopType.small, color = c.quiet)
                            Text("${runtime.connections.size}", style = WispDesktopType.bodyStrong, color = c.ink)
                        }
                    }
                }
            } else {
                // Quick Node Switcher Tab
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = activeGroup?.name ?: "全部节点",
                            style = WispDesktopType.small,
                            color = c.mid,
                        )
                        if (choices.any { it.isNode }) {
                            TextActionLink(if (runtime.testingNodes) "测速中…" else "测速") {
                                if (!runtime.testingNodes) {
                                    graph.controller.batchTestNodes(choices.filter { it.isNode }.map { it.id })
                                }
                            }
                        }
                    }

                    if (choices.isEmpty()) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text("尚未导入节点配置", style = WispDesktopType.caption, color = c.quiet)
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(13.dp))
                                .background(c.surface)
                                .border(1.dp, c.surfaceBorder, RoundedCornerShape(13.dp)),
                            contentPadding = PaddingValues(6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            items(choices, key = { it.id }) { node ->
                                val isSel = node.id == selectedId
                                val cc = if (node.isNode) DesktopFormat.regionCode(node.name) else null
                                val delayMs = runtime.nodeDelays[node.id]
                                val hover = remember { MutableInteractionSource() }
                                val hovered by hover.collectIsHoveredAsState()
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(if (isSel) c.rowActive else if (hovered) c.rowHover else Color.Transparent)
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .hoverable(hover)
                                        .clickable(interactionSource = hover, indication = null) {
                                            if (activeGroup != null && activeProfile != null) {
                                                graph.controller.selectNode(activeProfile.meta, activeGroup.id, node.id)
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (!cc.isNullOrBlank()) {
                                        Text(cc, style = WispDesktopType.monoStrong, color = if (isSel) c.accent else c.quiet)
                                    }
                                    Text(
                                        text = if (node.isNode) DesktopFormat.cleanNodeName(node.name, cc) else "组 · ${node.name}",
                                        style = if (isSel) WispDesktopType.bodyStrong else WispDesktopType.caption,
                                        color = if (isSel) c.accent else c.ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (delayMs != null) {
                                        val (lbl, col) = if (delayMs < 0) "超时" to c.quiet else "$delayMs ms" to when {
                                            delayMs < 120 -> c.success
                                            delayMs < 260 -> c.amber
                                            else -> c.red
                                        }
                                        Text(lbl, style = WispDesktopType.small, color = col)
                                    }
                                    if (isSel) {
                                        Icon(Icons.Rounded.Check, contentDescription = null, tint = c.accent, modifier = Modifier.size(14.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Clean Footer (打开主窗口 / 退出)
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.surfaceBorder))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TrayFooterButton(
                icon = Icons.AutoMirrored.Outlined.OpenInNew,
                label = "打开主窗口",
                onClick = onOpenMain,
            )
            TrayFooterButton(
                icon = Icons.Outlined.PowerSettingsNew,
                label = "退出",
                danger = true,
                onClick = onQuit,
            )
        }
    }
}

/**
 * Crisp Compose Tray Menu (`托盘样式 = 菜单`):
 * Zero Swing Win95 gutter, zero tofu boxes, pixel-aligned vector checkmarks, full Light/Dark theme.
 */
@Composable
fun WispTrayMenuContent(
    graph: DesktopAppGraph,
    settings: DesktopSettings,
    runtime: DesktopRuntimeState,
    onOpenMain: () -> Unit,
    onDismiss: () -> Unit,
    onQuit: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val shape = RoundedCornerShape(14.dp)
    val outerRim = if (c.dark) Color(0x28FFFFFF) else Color(0x1E0F172A)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .clip(shape)
            .background(c.canvas)
            .border(1.dp, outerRim, shape)
            .padding(6.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        TrayMenuRow(label = "打开 Wisp", bold = true) {
            onDismiss()
            onOpenMain()
        }
        TrayMenuDivider()
        TrayMenuRow(
            label = if (runtime.isRunning) "停止代理" else "启动代理",
            dotColor = if (runtime.isRunning) c.success else c.quiet,
        ) {
            graph.controller.setRunning(!runtime.isRunning)
            onDismiss()
        }
        TrayMenuRow(label = "智能分流", checked = settings.mode == ProxyMode.RULE) {
            graph.controller.setMode(ProxyMode.RULE)
            onDismiss()
        }
        TrayMenuRow(label = "全局代理", checked = settings.mode == ProxyMode.GLOBAL) {
            graph.controller.setMode(ProxyMode.GLOBAL)
            onDismiss()
        }
        TrayMenuRow(label = "直连模式", checked = settings.mode == ProxyMode.DIRECT) {
            graph.controller.setMode(ProxyMode.DIRECT)
            onDismiss()
        }
        TrayMenuDivider()
        TrayMenuRow(label = "系统代理", checked = settings.systemProxy) {
            graph.controller.setSystemProxy(!settings.systemProxy)
            onDismiss()
        }
        TrayMenuRow(label = "TUN 虚拟网卡", checked = settings.tunEnabled) {
            graph.controller.setTunEnabled(!settings.tunEnabled)
            onDismiss()
        }
        TrayMenuDivider()
        TrayMenuRow(label = "退出 Wisp", danger = true) {
            onDismiss()
            onQuit()
        }
    }
}

@Composable
private fun TrayStatTile(label: String, value: String, accent: Color, modifier: Modifier = Modifier) {
    val c = LocalDesktopColors.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(c.surface)
            .border(1.dp, c.surfaceBorder, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(label, style = WispDesktopType.small.copy(fontWeight = FontWeight.SemiBold), color = accent)
        Text(value, style = WispDesktopType.bodyStrong, color = c.ink, maxLines = 1)
    }
}

@Composable
private fun TraySwitchTile(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalDesktopColors.current
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(c.surface)
            .border(1.dp, c.surfaceBorder, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = WispDesktopType.caption.copy(fontWeight = FontWeight.Medium), color = c.ink, maxLines = 1)
        WispDesktopSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun TrayFooterButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val tint = when {
        danger && hovered -> c.red
        hovered -> c.ink
        else -> c.mid
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (hovered) (if (danger) c.red.copy(alpha = 0.10f) else c.rowHover) else Color.Transparent)
            .pointerHoverIcon(PointerIcon.Hand)
            .hoverable(hover)
            .clickable(interactionSource = hover, indication = null, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(15.dp))
        Text(label, style = WispDesktopType.caption.copy(fontWeight = FontWeight.Medium), color = tint)
    }
}

@Composable
private fun TrayMenuRow(
    label: String,
    bold: Boolean = false,
    checked: Boolean = false,
    danger: Boolean = false,
    dotColor: Color? = null,
    onClick: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val bg = when {
        hovered && danger -> c.red.copy(alpha = 0.11f)
        hovered -> c.rowHover
        else -> Color.Transparent
    }
    val fg = when {
        danger && hovered -> c.red
        danger -> c.ink
        checked -> c.accent
        else -> c.ink
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .pointerHoverIcon(PointerIcon.Hand)
            .hoverable(hover)
            .clickable(interactionSource = hover, indication = null, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f),
        ) {
            if (dotColor != null) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(dotColor))
            }
            Text(
                text = label,
                style = if (bold || checked) WispDesktopType.bodyStrong else WispDesktopType.bodyMedium,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (checked) {
            Icon(Icons.Rounded.Check, contentDescription = null, tint = c.accent, modifier = Modifier.size(15.dp))
        }
    }
}

@Composable
private fun TrayMenuDivider() {
    val c = LocalDesktopColors.current
    Box(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 3.dp).height(1.dp).background(c.surfaceBorder))
}
