package com.wisp.desktop.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wisp.core.compile.ProxyMode
import com.wisp.core.policy.NodeRegion
import com.wisp.desktop.data.DesktopProfileState
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.data.EnginePhase
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.ui.components.HairlineH
import com.wisp.desktop.ui.components.HairlineV
import com.wisp.desktop.ui.components.TextActionLink
import com.wisp.desktop.ui.components.TrafficSparkline
import com.wisp.desktop.ui.components.UnderlineTab
import com.wisp.desktop.ui.components.WispBloomSealButton
import com.wisp.desktop.ui.components.WispDesktopSwitch
import com.wisp.desktop.ui.theme.DesktopFormat
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.WispDesktopType
import kotlinx.coroutines.delay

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
        ?: activeProfile?.config?.nodes?.firstOrNull()
    val nodeRegion: String = activeNode?.let { DesktopFormat.regionCode(it.name) } ?: runtime.egress.countryCode
    val cleanNodeTitle = activeNode?.let { DesktopFormat.cleanNodeName(it.name, nodeRegion.ifBlank { null }) }
        ?: if (activeProfile == null) "尚未导入配置" else activeProfile.meta.name
    val activeDelay = activeNode?.let { runtime.nodeDelays[it.id] }?.takeIf { it > 0 }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        // 1. Top Full-Width Command Strip (Naked Wisp Bloom Seal + Node Hero + Animated Live Curve)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    if (runtime.isRunning) {
                        drawRect(
                            brush = Brush.radialGradient(
                                colors = listOf(c.glowPrimary, c.glowSecondary, Color.Transparent),
                                center = Offset(size.width * 0.10f, size.height * 0.5f),
                                radius = size.width * 0.42f,
                            ),
                        )
                    }
                }
                .padding(horizontal = 32.dp, vertical = 26.dp),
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
                        else graph.controller.toggleStartStop()
                    },
                    size = 62.dp,
                )

                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        val statusColor = if (runtime.lastError != null) c.red else when (runtime.phase) {
                            EnginePhase.RUNNING -> c.success
                            EnginePhase.STARTING, EnginePhase.STOPPING -> c.accent
                            EnginePhase.ERROR -> c.red
                            EnginePhase.STOPPED -> c.quiet
                        }
                        Box(Modifier.size(6.5.dp).clip(CircleShape).background(statusColor))
                        val statusText = runtime.lastError ?: when (runtime.phase) {
                            EnginePhase.RUNNING -> "运行中"
                            EnginePhase.STARTING -> "正在连接…"
                            EnginePhase.STOPPING -> "正在断开…"
                            EnginePhase.ERROR -> "连接异常"
                            EnginePhase.STOPPED -> if (activeProfile == null) "待导入订阅" else "已就绪"
                        }
                        Text(
                            text = statusText,
                            style = WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold),
                            color = statusColor,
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
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (nodeRegion.isNotBlank()) {
                            Text(nodeRegion, style = WispDesktopType.monoStrong, color = c.ink)
                            Text("·", style = WispDesktopType.caption, color = c.quiet)
                        }
                        if (activeDelay != null) {
                            Text("${activeDelay} ms", style = WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold), color = c.success)
                            Text("·", style = WispDesktopType.caption, color = c.quiet)
                        }
                        val egressLabel = listOfNotNull(
                            runtime.egress.org.takeIf { it.isNotBlank() },
                            runtime.egress.ip.takeIf { it.isNotBlank() },
                        ).joinToString(" · ")
                        if (egressLabel.isNotBlank()) {
                            Text(egressLabel, style = WispDesktopType.caption, color = c.mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        } else if (activeNode != null) {
                            Text(
                                "${activeNode.type.uppercase()} · ${activeProfile?.meta?.nodeCount ?: 0} 个节点",
                                style = WispDesktopType.caption,
                                color = c.mid,
                            )
                        } else {
                            TextActionLink("导入订阅或节点链接 →", onClick = onOpenImportProfile)
                        }
                    }
                }
            }

            // Smoothly reveal live sparkline & rates ONLY when connected (quiet when idle!)
            AnimatedVisibility(
                visible = runtime.isRunning,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    TrafficSparkline(
                        samples = runtime.trafficHistory,
                        modifier = Modifier.width(248.dp).height(82.dp),
                    )
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.width(140.dp),
                    ) {
                        val (downV, downU) = DesktopFormat.rateParts(runtime.downBps)
                        val (upV, upU) = DesktopFormat.rateParts(runtime.upBps)
                        RateReadout("↓ 下载", downV, downU, c.accent)
                        RateReadout("↑ 上传", upV, upU, c.amber)
                    }
                }
            }
        }

        HairlineH()

        // 2. Middle 3-Column Pure Hairline Split (ZERO outer boxes, ZERO nested tiles)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
        ) {
            // Column 1: 代理与接管
            Column(
                modifier = Modifier.weight(1.12f).padding(horizontal = 32.dp, vertical = 22.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("代理与接管", style = WispDesktopType.eyebrow, color = c.quiet)
                    Text("127.0.0.1:${settings.mixedPort}", style = WispDesktopType.mono, color = c.quiet)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                    UnderlineTab("智能", settings.mode == ProxyMode.RULE, { graph.controller.setMode(ProxyMode.RULE) }, verticalPadding = 8.dp)
                    UnderlineTab("全局", settings.mode == ProxyMode.GLOBAL, { graph.controller.setMode(ProxyMode.GLOBAL) }, verticalPadding = 8.dp)
                    UnderlineTab("直连", settings.mode == ProxyMode.DIRECT, { graph.controller.setMode(ProxyMode.DIRECT) }, verticalPadding = 8.dp)
                }
                HairlineH(soft = true)
                Spacer(Modifier.height(6.dp))

                SwitchRowClean(
                    label = "系统代理",
                    checked = settings.systemProxy,
                    onCheckedChange = { graph.controller.setSystemProxy(it) },
                )
                HairlineH(soft = true)
                SwitchRowClean(
                    label = "TUN 虚拟网卡",
                    checked = settings.tunEnabled,
                    onCheckedChange = { graph.controller.setTunEnabled(it) },
                )
                HairlineH(soft = true)

                val nodeHover = remember { MutableInteractionSource() }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .pointerHoverIcon(PointerIcon.Hand)
                        .hoverable(nodeHover)
                        .clickable(interactionSource = nodeHover, indication = null, onClick = onOpenProxies)
                        .padding(vertical = 11.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("默认节点", style = WispDesktopType.body, color = c.mid)
                    Text(
                        text = "$cleanNodeTitle  ›",
                        style = WispDesktopType.bodyStrong,
                        color = c.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            HairlineV()

            // Column 2: 连通性
            Column(
                modifier = Modifier.weight(1f).padding(horizontal = 32.dp, vertical = 22.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("连通性", style = WispDesktopType.eyebrow, color = c.quiet)
                    TextActionLink("一键测速", onClick = { graph.controller.runConnectivityProbes() })
                }

                runtime.probes.forEachIndexed { idx, p ->
                    if (idx > 0) HairlineH(soft = true)
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 11.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(p.name, style = WispDesktopType.bodyMedium, color = c.ink)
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
                        Text(valText, style = WispDesktopType.bodyStrong, color = valColor)
                    }
                }
            }

            HairlineV()

            // Column 3: 今日用量
            Column(
                modifier = Modifier.weight(1f).padding(horizontal = 32.dp, vertical = 22.dp),
            ) {
                val totalBytes = (runtime.totalDownloadBytes + runtime.totalUploadBytes).coerceAtLeast(0L)
                val proxyShare = if (runtime.proxyBytes + runtime.directBytes > 0L) {
                    ((runtime.proxyBytes * 100L) / (runtime.proxyBytes + runtime.directBytes)).toInt()
                } else 0
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("今日用量", style = WispDesktopType.eyebrow, color = c.quiet)
                    if (runtime.coreMemoryBytes > 0L) {
                        Text("内存 ${DesktopFormat.bytes(runtime.coreMemoryBytes)}", style = WispDesktopType.small, color = c.quiet)
                    }
                }

                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(DesktopFormat.bytes(totalBytes), style = WispDesktopType.metric, color = c.ink)
                    if (proxyShare > 0) {
                        Text("代理 $proxyShare%", style = WispDesktopType.caption, color = c.mid, modifier = Modifier.padding(bottom = 3.dp))
                    }
                }

                // Ultra-crisp 5dp dual-tone proportion bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 14.dp, bottom = 16.dp)
                        .height(5.dp)
                        .clip(CircleShape)
                        .background(c.track),
                ) {
                    val pFrac = (proxyShare / 100f).coerceIn(0f, 1f)
                    if (pFrac > 0f) {
                        Box(Modifier.fillMaxHeight().weight(pFrac).background(c.accent))
                    }
                    val dFrac = (1f - pFrac).coerceAtLeast(0.001f)
                    Box(Modifier.fillMaxHeight().weight(dFrac).background(c.quiet.copy(alpha = 0.25f)))
                }

                UsageKvRow("代理流量", DesktopFormat.bytes(runtime.proxyBytes))
                HairlineH(soft = true)
                UsageKvRow("直连流量", DesktopFormat.bytes(runtime.directBytes))
                HairlineH(soft = true)
                UsageKvRow("广告拦截", "${runtime.blockedCount} 次")
            }
        }

        HairlineH()

        // 3. Bottom Seamless Recent Connections Strip
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 32.dp, vertical = 20.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (runtime.connections.isNotEmpty()) "最近连接 · ${runtime.connections.size} 个活跃" else "最近连接",
                    style = WispDesktopType.eyebrow,
                    color = c.quiet,
                )
                TextActionLink("查看全部 →", onClick = onOpenActivity)
            }

            val rows = (if (runtime.connections.isNotEmpty()) runtime.connections else runtime.recentHistory).take(6)
            if (rows.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (runtime.isRunning) "暂无活跃连接" else "启动代理后将在此实时显示连接",
                        style = WispDesktopType.caption,
                        color = c.quiet,
                    )
                }
            } else {
                rows.forEachIndexed { idx, conn ->
                    if (idx > 0) HairlineH(soft = true)
                    val hoverSrc = remember { MutableInteractionSource() }
                    val hovered by hoverSrc.collectIsHoveredAsState()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (hovered) c.hover else Color.Transparent)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .hoverable(hoverSrc)
                            .clickable(interactionSource = hoverSrc, indication = null, onClick = onOpenActivity)
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(
                            text = conn.process,
                            style = WispDesktopType.monoStrong,
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.width(120.dp),
                        )
                        Text(
                            text = conn.host,
                            style = WispDesktopType.body,
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1.4f),
                        )
                        Text(
                            text = conn.rule.ifBlank { "默认" },
                            style = WispDesktopType.caption,
                            color = c.quiet,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.width(105.dp),
                        )
                        val outColor = when {
                            conn.isReject -> c.red
                            conn.isDirect -> c.mid
                            else -> c.accent
                        }
                        val outLabel = when {
                            conn.isReject -> "拦截"
                            conn.isDirect -> "直连"
                            else -> conn.outbound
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
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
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
        modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = WispDesktopType.caption, color = c.mid)
        Text(value, style = WispDesktopType.bodyStrong, color = c.ink)
    }
}
