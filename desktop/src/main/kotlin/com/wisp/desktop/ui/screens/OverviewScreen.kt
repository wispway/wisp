package com.wisp.desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wisp.core.compile.ProxyMode
import com.wisp.desktop.data.DesktopProfileState
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.data.EnginePhase
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.ui.components.SlidingSegmentedControl
import com.wisp.desktop.ui.components.SoftSurface
import com.wisp.desktop.ui.components.TextActionLink
import com.wisp.desktop.ui.components.TrafficSparkline
import com.wisp.desktop.ui.components.WispBloomSealButton
import com.wisp.desktop.ui.components.WispDesktopSwitch
import com.wisp.desktop.ui.theme.DesktopFormat
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.WispDesktopType
import kotlinx.coroutines.delay

// The split covers the runtime's recent connection sample, not the daily total.
internal fun recentProxyPercent(proxyBytes: Long, directBytes: Long): Int? {
    val proxy = proxyBytes.coerceAtLeast(0L).toDouble()
    val total = proxy + directBytes.coerceAtLeast(0L)
    return if (total == 0.0) null else (100.0 * proxy / total).toInt()
}

@Composable
fun OverviewScreen(
    graph: DesktopAppGraph,
    settings: DesktopSettings,
    profileState: DesktopProfileState,
    runtime: DesktopRuntimeState,
    onOpenProxies: () -> Unit,
    onOpenActivity: () -> Unit,
    onOpenImportProfile: () -> Unit,
) {
    val c = LocalDesktopColors.current
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(runtime.isRunning) {
        while (runtime.isRunning) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }

    val activeProfile = profileState.activeProfile
    val activeGroup = activeProfile?.config?.groups?.firstOrNull { it.id == activeProfile.config.defaultProxy }
        ?: activeProfile?.config?.groups?.firstOrNull()
    val selectedId = if (activeProfile != null && activeGroup != null) {
        activeProfile.meta.selections[activeGroup.id] ?: activeGroup.members.firstOrNull()
    } else {
        activeProfile?.config?.nodes?.firstOrNull()?.id
    }
    val activeNode = activeProfile?.config?.nodes?.firstOrNull { it.id == selectedId }
    val activeSubgroup = activeProfile?.config?.groups?.firstOrNull { it.id == selectedId }
    val nodeRegion: String = activeNode?.let { DesktopFormat.regionCode(it.name) } ?: runtime.egress.countryCode
    val cleanNodeTitle = activeNode?.let { DesktopFormat.cleanNodeName(it.name, nodeRegion.ifBlank { null }) }
        ?: activeSubgroup?.name ?: activeProfile?.meta?.name ?: "尚未导入配置"
    val activeDelay = activeNode?.let { runtime.nodeDelays[it.id] }?.takeIf { it > 0 }

    val heroShape = RoundedCornerShape(18.dp)
    val heroBrush = if (runtime.isRunning) {
        Brush.linearGradient(listOf(c.heroRunningStart, c.heroRunningMid, c.heroRunningEnd))
    } else {
        Brush.linearGradient(listOf(c.heroIdleStart, c.heroIdleEnd))
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, top = 2.dp, bottom = 22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. Sculpted Ceramic-Silk Hero Stage
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(heroShape)
                .background(heroBrush)
                .border(1.dp, if (runtime.isRunning) c.heroBorder else c.surfaceBorder, heroShape)
                .padding(horizontal = 26.dp, vertical = 22.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                modifier = Modifier.weight(1f),
            ) {
                WispBloomSealButton(
                    running = runtime.isRunning,
                    busy = runtime.isBusy,
                    onClick = {
                        if (activeProfile == null) onOpenImportProfile()
                        else graph.controller.setRunning(!runtime.isRunning)
                    },
                    size = 70.dp,
                )

                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        val statusColor = when (runtime.phase) {
                            EnginePhase.RUNNING -> c.success
                            EnginePhase.STARTING, EnginePhase.STOPPING -> c.accent
                            EnginePhase.ERROR -> c.red
                            EnginePhase.STOPPED -> c.quiet
                        }
                        Box(Modifier.size(6.5.dp).clip(CircleShape).background(statusColor))
                        val statusText = when (runtime.phase) {
                            EnginePhase.RUNNING -> "运行中"
                            EnginePhase.STARTING -> "正在连接…"
                            EnginePhase.STOPPING -> "正在断开…"
                            EnginePhase.ERROR -> "连接异常"
                            EnginePhase.STOPPED -> if (activeProfile == null) "待导入订阅" else "已就绪 · 点击启动"
                        }
                        Text(
                            text = statusText,
                            style = WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold),
                            color = if (runtime.phase == EnginePhase.STOPPED) c.mid else statusColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (runtime.isRunning && runtime.startedAtMs > 0L) {
                            Text(
                                text = DesktopFormat.duration(nowMs - runtime.startedAtMs),
                                style = WispDesktopType.caption,
                                color = c.quiet,
                            )
                        }
                    }

                    Text(
                        text = cleanNodeTitle,
                        style = WispDesktopType.hero,
                        color = c.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        if (nodeRegion.isNotBlank()) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(c.glassTileBg)
                                    .border(
                                        width = 0.8.dp,
                                        brush = Brush.verticalGradient(listOf(c.glassSpecularTop, c.glassSpecularBot)),
                                        shape = RoundedCornerShape(6.dp),
                                    )
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            ) {
                                Text(nodeRegion, style = WispDesktopType.monoStrong, color = c.ink)
                            }
                        }
                        if (activeDelay != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Box(Modifier.size(5.5.dp).clip(CircleShape).background(c.success))
                                Text("${activeDelay} ms", style = WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold), color = c.success)
                            }
                        }
                        val isp = runtime.egress.org.takeIf { it.isNotBlank() }
                        val ip = runtime.egress.ip.takeIf { it.isNotBlank() }
                        if (isp != null || ip != null) {
                            if (isp != null) {
                                Text(isp, style = WispDesktopType.caption.copy(fontWeight = FontWeight.Medium), color = c.ink.copy(alpha = 0.85f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (ip != null) {
                                Text(ip, style = WispDesktopType.mono, color = c.mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        } else if (activeNode != null) {
                            Text(
                                activeNode.type.uppercase(),
                                style = WispDesktopType.mono,
                                color = c.mid,
                            )
                            Text(
                                "${activeProfile?.meta?.name.orEmpty()} · ${activeProfile?.meta?.nodeCount ?: 0} 节点",
                                style = WispDesktopType.caption,
                                color = c.quiet,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            TextActionLink("导入订阅或节点链接 ›", onClick = onOpenImportProfile)
                        }
                    }
                }
            }

            Spacer(Modifier.width(18.dp))

            // Right side: Cohesive Liquid-Glass Telemetry Capsule (Running) or Balanced 3-Row Vertical Summary (Idle)
            val rightCapsuleShape = RoundedCornerShape(14.dp)
            if (runtime.isRunning) {
                Row(
                    modifier = Modifier
                        .clip(rightCapsuleShape)
                        .background(c.glassTileBg)
                        .border(
                            width = 0.85.dp,
                            brush = Brush.verticalGradient(listOf(c.glassSpecularTop, c.glassSpecularBot)),
                            shape = rightCapsuleShape,
                        )
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    TrafficSparkline(
                        samples = runtime.trafficHistory,
                        modifier = Modifier.width(204.dp).height(62.dp),
                    )
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.width(126.dp),
                    ) {
                        val (downV, downU) = DesktopFormat.rateParts(runtime.downBps)
                        val (upV, upU) = DesktopFormat.rateParts(runtime.upBps)
                        RateReadout("↓ 下载", downV, downU, c.accent)
                        RateReadout("↑ 上传", upV, upU, c.amber)
                    }
                }
            } else {
                val takeover = when {
                    settings.tunEnabled && settings.systemProxy -> "TUN + 系统代理"
                    settings.tunEnabled -> "TUN 网卡"
                    settings.systemProxy -> "系统代理"
                    else -> "仅本地端口"
                }
                val modeName = when (settings.mode) {
                    ProxyMode.RULE -> "智能分流"
                    ProxyMode.GLOBAL -> "全局代理"
                    ProxyMode.DIRECT -> "直连模式"
                }
                Column(
                    modifier = Modifier
                        .width(224.dp)
                        .clip(rightCapsuleShape)
                        .background(c.glassTileBg)
                        .border(
                            width = 0.85.dp,
                            brush = Brush.verticalGradient(listOf(c.glassSpecularTop, c.glassSpecularBot)),
                            shape = rightCapsuleShape,
                        )
                        .padding(horizontal = 15.dp, vertical = 11.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    HeroIdleRow("本地端口", "127.0.0.1:${settings.mixedPort}", mono = true)
                    HeroIdleRow("接管方式", takeover)
                    HeroIdleRow("分流模式", modeName)
                }
            }
        }

        // 2. Middle 3-Column Soft Bento Row (Strictly 1 layer, zero horizontal/vertical gridlines)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Card 1: 代理与接管
            SoftSurface(modifier = Modifier.weight(1.12f).fillMaxHeight()) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("代理与接管", style = WispDesktopType.eyebrow, color = c.mid)
                    Text(settings.mixedPort.toString(), style = WispDesktopType.mono, color = c.quiet)
                }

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

                Spacer(Modifier.height(12.dp))

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SwitchRowClean(
                        label = "系统代理",
                        checked = settings.systemProxy,
                        onCheckedChange = { graph.controller.setSystemProxy(it) },
                    )
                    SwitchRowClean(
                        label = "TUN 虚拟网卡",
                        checked = settings.tunEnabled,
                        onCheckedChange = { graph.controller.setTunEnabled(it) },
                    )

                    val nodeHover = remember { MutableInteractionSource() }
                    val nodeHovered by nodeHover.collectIsHoveredAsState()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (nodeHovered) c.rowHover else Color.Transparent)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .hoverable(nodeHover)
                            .clickable(interactionSource = nodeHover, indication = null, onClick = onOpenProxies)
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("默认节点", style = WispDesktopType.body, color = c.mid)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "$cleanNodeTitle  ›",
                            style = WispDesktopType.bodyStrong,
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // Card 2: 连通性测试
            SoftSurface(modifier = Modifier.weight(1f).fillMaxHeight()) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("连通性测试", style = WispDesktopType.eyebrow, color = c.mid)
                    TextActionLink("一键测速", onClick = { graph.controller.runConnectivityProbes() })
                }

                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    runtime.probes.forEach { p ->
                        val (valText, valColor) = when {
                            p.testing -> "检测中…" to c.accent
                            p.failed -> "超时" to c.quiet
                            p.latencyMs != null -> "${p.latencyMs} ms" to when {
                                p.latencyMs < 120 -> c.success
                                p.latencyMs < 260 -> c.amber
                                else -> c.red
                            }
                            else -> "—" to c.quiet
                        }
                        val dotColor = when {
                            p.testing -> c.accent
                            p.failed -> c.red
                            p.latencyMs != null -> valColor
                            else -> c.quiet.copy(alpha = 0.55f)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(9.dp),
                            ) {
                                Box(Modifier.size(6.dp).clip(CircleShape).background(dotColor))
                                Text(p.name, style = WispDesktopType.bodyMedium, color = c.ink)
                            }
                            Text(valText, style = WispDesktopType.bodyStrong, color = valColor)
                        }
                    }
                }
            }

            // Card 3: session total and recent connection breakdown
            SoftSurface(modifier = Modifier.weight(1f).fillMaxHeight()) {
                val totalBytes = (runtime.totalDownloadBytes + runtime.totalUploadBytes).coerceAtLeast(0L)
                val proxyShare = recentProxyPercent(runtime.proxyBytes, runtime.directBytes)

                Row(
                    Modifier.fillMaxWidth().padding(bottom = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("会话用量", style = WispDesktopType.eyebrow, color = c.mid)
                    Text(
                        text = if (runtime.coreMemoryBytes > 0L) "内存 ${DesktopFormat.bytes(runtime.coreMemoryBytes)}" else if (runtime.isRunning) "运行中" else "未运行",
                        style = WispDesktopType.small,
                        color = c.quiet,
                    )
                }

                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Text(DesktopFormat.bytes(totalBytes), style = WispDesktopType.metric, color = c.ink)
                    Text(
                        text = if (proxyShare != null) "近期代理 $proxyShare%" else if (runtime.isRunning) "统计中" else "待连接",
                        style = WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = if (proxyShare != null || runtime.isRunning) c.accent else c.quiet,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }

                // Lush 8dp rounded gradient bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 14.dp, bottom = 16.dp)
                        .height(8.dp)
                        .clip(CircleShape)
                        .background(c.track),
                ) {
                    val pFrac = ((proxyShare ?: 0) / 100f).coerceIn(0f, 1f)
                    if (pFrac > 0f) {
                        Box(
                            Modifier
                                .fillMaxHeight()
                                .weight(pFrac)
                                .clip(CircleShape)
                                .background(Brush.horizontalGradient(listOf(c.accentTop, c.accentBot))),
                        )
                    }
                    val dFrac = (1f - pFrac).coerceAtLeast(0.001f)
                    Box(Modifier.fillMaxHeight().weight(dFrac))
                }

                Spacer(Modifier.weight(1f))

                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    UsageKvRow("近期代理流量", DesktopFormat.bytes(runtime.proxyBytes))
                    UsageKvRow("近期直连流量", DesktopFormat.bytes(runtime.directBytes))
                    UsageKvRow("近期拦截", "${runtime.blockedCount} 次")
                }
            }
        }

        // 3. Bottom Recent Connections Soft Surface (Zero Excel gridlines!)
        SoftSurface(
            modifier = Modifier.fillMaxWidth(),
            padding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (runtime.connections.isNotEmpty()) "最近连接 · ${runtime.connections.size} 个活跃" else "最近连接",
                    style = WispDesktopType.eyebrow,
                    color = c.mid,
                )
                TextActionLink("查看全部 ›", onClick = onOpenActivity)
            }

            val rows = (if (runtime.connections.isNotEmpty()) runtime.connections else runtime.recentHistory).take(6)
            if (rows.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(vertical = 38.dp), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (runtime.isRunning) "暂无活跃连接" else "点击左上角启动代理后，此处将实时呈现连接活动",
                        style = WispDesktopType.caption,
                        color = c.quiet,
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    rows.forEach { conn ->
                        val hoverSrc = remember { MutableInteractionSource() }
                        val hovered by hoverSrc.collectIsHoveredAsState()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (hovered) c.rowHover else Color.Transparent)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .hoverable(hoverSrc)
                                .clickable(interactionSource = hoverSrc, indication = null, onClick = onOpenActivity)
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = conn.process,
                                style = WispDesktopType.monoStrong,
                                color = c.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.width(124.dp),
                            )
                            Text(
                                text = conn.host,
                                style = WispDesktopType.body,
                                color = c.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1.5f),
                            )
                            Text(
                                text = DesktopFormat.formatRuleLabel(conn.rule, conn.rulePayload),
                                style = WispDesktopType.caption,
                                color = c.quiet,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.width(104.dp),
                            )
                            val outColor = when {
                                conn.isReject -> c.red
                                conn.isDirect -> c.mid
                                else -> c.accent
                            }
                            val outLabel = when {
                                conn.isReject -> "拦截"
                                conn.isDirect -> "直连"
                                else -> conn.displayOutbound
                            }
                            Text(
                                text = outLabel,
                                style = if (conn.isDirect) WispDesktopType.body else WispDesktopType.bodyStrong,
                                color = outColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.width(120.dp),
                            )
                            Text(
                                text = DesktopFormat.bytes(conn.downloadBytes + conn.uploadBytes),
                                style = WispDesktopType.bodyStrong,
                                color = if (conn.isReject) c.quiet else c.ink,
                                textAlign = TextAlign.End,
                                modifier = Modifier.width(84.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroIdleRow(label: String, value: String, mono: Boolean = false) {
    val c = LocalDesktopColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = WispDesktopType.small, color = c.quiet)
        Text(value, style = if (mono) WispDesktopType.monoStrong else WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold), color = c.ink)
    }
}

@Composable
private fun RateReadout(label: String, value: String, unit: String, tint: Color) {
    val c = LocalDesktopColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(label, style = WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold), color = tint)
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(value, style = WispDesktopType.rate, color = c.ink)
            Text(unit, style = WispDesktopType.small, color = c.mid, modifier = Modifier.padding(bottom = 2.dp))
        }
    }
}

@Composable
private fun SwitchRowClean(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val c = LocalDesktopColors.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = WispDesktopType.bodyMedium, color = c.ink)
        WispDesktopSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun UsageKvRow(label: String, value: String) {
    val c = LocalDesktopColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = WispDesktopType.caption, color = c.mid)
        Text(value, style = WispDesktopType.bodyStrong, color = c.ink)
    }
}
