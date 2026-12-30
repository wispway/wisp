package com.wisp.desktop.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wisp.core.compile.LocalNetworkOptions
import com.wisp.core.model.Targets
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.TemporaryRules
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.LiveConnection
import com.wisp.desktop.data.windowsProcessName
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.ui.components.DesktopButton
import com.wisp.desktop.ui.components.DesktopTextField
import com.wisp.desktop.ui.components.LocalDesktopToast
import com.wisp.desktop.ui.components.SlidingSegmentedControl
import com.wisp.desktop.ui.components.SoftSurface
import com.wisp.desktop.ui.components.TextActionLink
import com.wisp.desktop.ui.components.WindowsAppBadge
import com.wisp.desktop.ui.theme.DesktopFormat
import com.wisp.desktop.ui.theme.LocalDesktopColors
import com.wisp.desktop.ui.theme.LocalDesktopStrings
import com.wisp.desktop.ui.theme.WispDesktopType
import kotlinx.coroutines.launch

internal fun LiveConnection.matchesQuery(query: String): Boolean =
    query.isEmpty() || host.contains(query, ignoreCase = true) || process.contains(query, ignoreCase = true) ||
        rule.contains(query, ignoreCase = true) || outbound.contains(query, ignoreCase = true) ||
        displayChains.any { it.contains(query, ignoreCase = true) } ||
        DesktopFormat.formatRuleLabel(rule, rulePayload).contains(query, ignoreCase = true)

internal fun activityClockNeeded(tab: Int, hasRows: Boolean, hasTimedRules: Boolean): Boolean =
    tab in 0..1 && (hasRows || hasTimedRules)

@Composable
fun ActivityScreen(
    graph: DesktopAppGraph,
    runtime: DesktopRuntimeState,
) {
    val c = LocalDesktopColors.current
    val s = LocalDesktopStrings.current
    val toast = LocalDesktopToast.current
    var tab by remember { mutableIntStateOf(0) } // 0=实时连接, 1=历史记录, 2=DNS, 3=排行, 4=日志
    var rankByHost by remember { mutableStateOf(false) }
    var filter by remember { mutableIntStateOf(0) } // 0=全部, 1=代理, 2=直连, 3=拦截
    var groupByApp by remember { mutableStateOf(false) }
    var expandedApps by remember { mutableStateOf<Set<String>>(emptySet()) }
    var quickRuleDurationMin by remember { mutableIntStateOf(0) } // 0=永久, 15=15分钟, 60=1小时
    var query by remember { mutableStateOf("") }
    var selectedConnId by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val sourceList = if (tab == 0) runtime.connections else runtime.recentHistory
    val filtered = remember(sourceList, filter, query) {
        val q = query.trim()
        sourceList.filter { conn ->
            val passFilter = when (filter) {
                1 -> !conn.isDirect && !conn.isReject
                2 -> conn.isDirect
                3 -> conn.isReject
                else -> true
            }
            passFilter && conn.matchesQuery(q)
        }
    }
    val groupedByProcess = remember(filtered, groupByApp) {
        if (!groupByApp) emptyList()
        else filtered.groupBy { it.process.ifBlank { "未知进程" } }.entries
            .sortedByDescending { (_, list) -> list.sumOf { it.downloadBytes + it.uploadBytes } }
            .map { (proc, list) -> proc to list }
    }
    val selectedConn = filtered.firstOrNull { it.id == selectedConnId } ?: filtered.firstOrNull()
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val ticking = activityClockNeeded(tab, filtered.isNotEmpty(), runtime.temporaryRules.any { it.expiresAtMs != null })
    LaunchedEffect(ticking) {
        while (ticking) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }

    fun addRule(host: String, target: String, label: String) {
        val dur = quickRuleDurationMin
        val result = if (dur > 0) {
            graph.controller.addTemporaryDomainRule(host, target, dur)
        } else {
            graph.controller.addQuickDomainRule(host, target)
        }
        val suffix = if (dur > 0) "（临时 ${if (dur == 60) "1 小时" else "$dur 分钟"}）" else ""
        scope.launch {
            if (result.await()) {
                toast.success("已将 $host 设为$label$suffix")
            } else {
                toast.error("未能保存分流规则")
            }
        }
    }

    fun addProcessRule(process: String, target: String, label: String) {
        val dur = quickRuleDurationMin
        val result = if (dur > 0) {
            graph.controller.addTemporaryProcessRule(process, target, dur)
        } else {
            graph.controller.addQuickProcessRule(process, target)
        }
        val suffix = if (dur > 0) "（临时 ${if (dur == 60) "1 小时" else "$dur 分钟"}）" else ""
        scope.launch {
            if (result.await()) {
                toast.success("已将 $process 设为$label$suffix")
            } else {
                toast.error("未能保存进程分流规则")
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 24.dp, end = 24.dp, top = 2.dp, bottom = 22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Toolbar: macOS Sliding Tabs + Filter + Search + Clear
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SlidingSegmentedControl(
                items = listOf(
                    0 to "${s.tabLiveConnections} ${runtime.connections.size}",
                    1 to (if (s.isEnglish) "History ${runtime.recentHistory.size}" else "历史 ${runtime.recentHistory.size}"),
                    2 to "${s.tabDnsLogs} ${runtime.dnsLogs.size}",
                    3 to s.tabTrafficRank,
                    4 to (if (s.isEnglish) "Logs" else "日志"),
                ),
                selected = tab,
                onSelect = { tab = it },
            )

            if (tab == 0 || tab == 1) {
                SlidingSegmentedControl(
                    items = listOf(0 to s.tr("全部", "All"), 1 to s.tr("代理", "Proxy"), 2 to s.tr("直连", "Direct"), 3 to s.tr("拦截", "Blocked")),
                    selected = filter,
                    onSelect = { filter = it },
                )

                SlidingSegmentedControl(
                    items = listOf(false to s.tr("明细", "List"), true to s.tr("按应用", "By App")),
                    selected = groupByApp,
                    onSelect = { groupByApp = it },
                )

                DesktopTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = s.tr("筛选进程或域名", "Filter app or host…"),
                    modifier = Modifier.weight(1f),
                    leading = { Icon(Icons.Rounded.Search, contentDescription = null, tint = c.quiet, modifier = Modifier.size(14.dp)) },
                )
                DesktopButton(s.clearStats, onClick = { graph.controller.clearConnections() })
            } else if (tab == 2) {
                DesktopTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = if (s.isEnglish) "Filter domains…" else "筛选域名或结果",
                    modifier = Modifier.weight(1f),
                    leading = { Icon(Icons.Rounded.Search, contentDescription = null, tint = c.quiet, modifier = Modifier.size(14.dp)) },
                )
                DesktopButton(s.clearStats, onClick = { graph.controller.clearActivityStats() })
            } else if (tab == 3) {
                SlidingSegmentedControl(
                    items = listOf(false to s.rankByProcess, true to s.rankByHost),
                    selected = rankByHost,
                    onSelect = { rankByHost = it },
                )
                Spacer(Modifier.weight(1f))
                DesktopButton(s.clearStats, onClick = { graph.controller.clearActivityStats() })
            }
        }

        if (tab == 2) {
            val q = query.trim()
            val dnsFiltered = remember(runtime.dnsLogs, q) {
                if (q.isEmpty()) runtime.dnsLogs
                else runtime.dnsLogs.filter { it.domain.contains(q, ignoreCase = true) || it.answer.contains(q, ignoreCase = true) }
            }
            SoftSurface(modifier = Modifier.weight(1f).fillMaxWidth(), padding = PaddingValues(16.dp)) {
                if (dnsFiltered.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(s.noDnsRecords, style = WispDesktopType.caption, color = c.quiet)
                    }
                } else {
                    val timeFmt = remember { java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US) }
                    LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(dnsFiltered, key = { it.id }) { entry ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(timeFmt.format(java.util.Date(entry.timeMs)), style = WispDesktopType.mono, color = c.quiet, modifier = Modifier.width(68.dp))
                                Text(
                                    text = entry.recordType,
                                    style = WispDesktopType.small,
                                    color = c.accent,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(c.accentSoft)
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                                Text(entry.domain, style = WispDesktopType.monoStrong, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1.2f))
                                Text(entry.answer.ifBlank { "—" }, style = WispDesktopType.mono, color = c.mid, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
                            }
                        }
                    }
                }
            }
            return
        }

        if (tab == 3) {
            val rankItems = if (rankByHost) runtime.hostRanking else runtime.processRanking
            val maxBytes = rankItems.maxOfOrNull { it.bytes }?.coerceAtLeast(1L) ?: 1L
            SoftSurface(modifier = Modifier.weight(1f).fillMaxWidth(), padding = PaddingValues(16.dp)) {
                if (rankItems.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(s.noTrafficRecords, style = WispDesktopType.caption, color = c.quiet)
                    }
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(rankItems, key = { it.name }) { item ->
                            val frac = (item.bytes.toDouble() / maxBytes.toDouble()).toFloat().coerceIn(0.02f, 1f)
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    if (!rankByHost) {
                                        WindowsAppBadge(processName = item.name, processPath = item.processPath, size = 20.dp)
                                    }
                                    Text(item.name, style = WispDesktopType.monoStrong, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    Text("${item.connections} 次", style = WispDesktopType.small, color = c.quiet)
                                    Text(DesktopFormat.bytes(item.bytes), style = WispDesktopType.bodyStrong, color = c.ink, modifier = Modifier.width(82.dp), textAlign = TextAlign.End)
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(c.track),
                                ) {
                                    Box(Modifier.fillMaxHeight().weight(frac).clip(CircleShape).background(c.accent))
                                    val rem = (1f - frac).coerceAtLeast(0.001f)
                                    Box(Modifier.fillMaxHeight().weight(rem))
                                }
                            }
                        }
                    }
                }
            }
            return
        }

        if (tab == 4) {
            SoftSurface(modifier = Modifier.weight(1f).fillMaxWidth(), padding = PaddingValues(18.dp)) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (runtime.logs.isEmpty()) {
                        item {
                            Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                                Text("暂无内核运行日志", style = WispDesktopType.caption, color = c.quiet)
                            }
                        }
                    } else {
                        items(runtime.logs) { line ->
                            Text(line, style = WispDesktopType.mono, color = c.mid)
                        }
                    }
                }
            }
            return
        }

        if ((tab == 0 || tab == 1) && runtime.temporaryRules.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("临时规则", style = WispDesktopType.small, color = c.mid)
                runtime.temporaryRules.forEach { tr ->
                    val label = "${tr.value} → ${TemporaryRules.targetLabel(tr.target)} · ${TemporaryRules.formatRemaining(tr.expiresAtMs, nowMs)}"
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(c.accentSoft)
                            .padding(start = 9.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(label, style = WispDesktopType.small, color = c.accent)
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "撤销临时规则",
                            tint = c.accent,
                            modifier = Modifier
                                .size(14.dp)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable {
                                    scope.launch {
                                        if (graph.controller.revokeTemporaryRule(tr.id).await()) {
                                            toast.info("已撤销临时规则：${tr.value}")
                                        }
                                    }
                                },
                        )
                    }
                }
            }
        }

        // Split: Left Soft Connection Surface + Right Floating Rounded Surge Inspector
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            // The fixed columns, padding and gaps alone require 528 dp. Scroll the
            // header and rows together rather than collapsing the target to zero.
            SoftSurface(
                modifier = Modifier.weight(1f).fillMaxHeight()
                    .horizontalScroll(rememberScrollState()).width(660.dp),
                padding = PaddingValues(14.dp),
            ) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(s.tr("进程", "App"), style = WispDesktopType.small, color = c.quiet, modifier = Modifier.width(126.dp))
                    Text(s.tr("目标主机", "Destination"), style = WispDesktopType.small, color = c.quiet, modifier = Modifier.weight(1.4f))
                    Text(s.tr("命中规则", "Rule"), style = WispDesktopType.small, color = c.quiet, modifier = Modifier.width(86.dp))
                    Text(s.tr("出站", "Outbound"), style = WispDesktopType.small, color = c.quiet, modifier = Modifier.width(96.dp))
                    Text(s.tr("流量", "Traffic"), style = WispDesktopType.small, color = c.quiet, textAlign = TextAlign.End, modifier = Modifier.width(76.dp))
                    Text(s.tr("时长", "Age"), style = WispDesktopType.small, color = c.quiet, textAlign = TextAlign.End, modifier = Modifier.width(54.dp))
                }

                Spacer(Modifier.height(4.dp))

                if (filtered.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = if (runtime.isRunning) "暂无匹配连接" else "启动代理后将实时观测连接活动",
                            style = WispDesktopType.caption,
                            color = c.quiet,
                        )
                    }
                } else if (groupByApp) {
                    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        groupedByProcess.forEach { (proc, list) ->
                            val isExpanded = proc in expandedApps
                            val sample = list.first()
                            val totalBytes = list.sumOf { it.downloadBytes + it.uploadBytes }
                            val primaryOut = list.groupingBy { if (it.isReject) "拦截" else if (it.isDirect) "直连" else it.displayOutbound }
                                .eachCount().maxByOrNull { it.value }?.key ?: "直连"
                            item(key = "grp:$proc") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (isExpanded) c.rowActive else c.surfaceSubtle)
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .clickable {
                                            expandedApps = if (isExpanded) expandedApps - proc else expandedApps + proc
                                            if (selectedConnId !in list.map { it.id }) selectedConnId = sample.id
                                        }
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(
                                        imageVector = if (isExpanded) Icons.Rounded.KeyboardArrowDown else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                        contentDescription = null,
                                        tint = c.quiet,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    WindowsAppBadge(processName = proc, processPath = sample.processPath, size = 20.dp)
                                    Text(proc, style = WispDesktopType.monoStrong, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1.2f))
                                    Text("${list.size} 条连接", style = WispDesktopType.caption, color = c.mid, modifier = Modifier.width(86.dp))
                                    Text(primaryOut, style = WispDesktopType.bodyMedium, color = if (primaryOut == "直连") c.mid else c.accent, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(96.dp))
                                    Text(DesktopFormat.bytes(totalBytes), style = WispDesktopType.bodyStrong, color = c.ink, textAlign = TextAlign.End, modifier = Modifier.width(76.dp))
                                    Spacer(Modifier.width(54.dp))
                                }
                            }
                            if (isExpanded) {
                                items(list, key = { it.id }) { conn ->
                                    val isSel = conn.id == selectedConn?.id
                                    ConnectionRowClean(
                                        conn = conn,
                                        nowMs = nowMs,
                                        selected = isSel,
                                        onClick = { selectedConnId = conn.id },
                                    )
                                }
                            }
                        }
                    }
                } else {
                    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        items(filtered, key = { it.id }) { conn ->
                            val isSel = conn.id == selectedConn?.id
                            ConnectionRowClean(
                                conn = conn,
                                nowMs = nowMs,
                                selected = isSel,
                                onClick = {
                                    selectedConnId = conn.id
                                },
                            )
                        }
                    }
                }
            }

            // Right Floating Rounded Inspector
            SoftSurface(modifier = Modifier.width(316.dp).fillMaxHeight(), padding = PaddingValues(20.dp)) {
                // A live row can disappear between press and release. Do not retarget
                // that gesture to the next connection or carry over its scroll state.
                if (selectedConn != null) key(selectedConn.id) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        Row(
                            Modifier.fillMaxWidth().padding(bottom = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = DesktopFormat.formatRuleLabel(selectedConn.rule, selectedConn.rulePayload),
                                style = WispDesktopType.caption.copy(fontWeight = FontWeight.SemiBold),
                                color = c.accent,
                            )
                            if (tab == 0) {
                                TextActionLink("断开", color = c.red) {
                                    graph.controller.closeConnection(selectedConn.id)
                                }
                            }
                        }
                        Text(
                            text = if (selectedConn.port.isNotBlank()) "${selectedConn.host}:${selectedConn.port}" else selectedConn.host,
                            style = WispDesktopType.heading,
                            color = c.ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(4.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            WindowsAppBadge(
                                processName = selectedConn.process,
                                processPath = selectedConn.processPath,
                                size = 18.dp,
                            )
                            Text(
                                text = "${selectedConn.network}  ${DesktopFormat.shortDuration(nowMs - selectedConn.startEpochMs)}",
                                style = WispDesktopType.mono,
                                color = c.quiet,
                            )
                        }

                        Spacer(Modifier.height(18.dp))

                        val lineCol = c.track
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .drawBehind {
                                    val x = 4.dp.toPx()
                                    drawLine(lineCol, Offset(x, 8.dp.toPx()), Offset(x, size.height - 8.dp.toPx()), strokeWidth = 1.5f)
                                },
                            verticalArrangement = Arrangement.spacedBy(13.dp),
                        ) {
                            ChainStepRow(c.quiet, selectedConn.process, s.tr("进程", "App"), mono = true)
                            ChainStepRow(c.accent, DesktopFormat.formatRuleLabel(selectedConn.rule, selectedConn.rulePayload), s.tr("规则", "Rule"))
                            val chainText = selectedConn.displayChains.reversed().joinToString(" → ").ifBlank { selectedConn.displayOutbound }
                            ChainStepRow(if (selectedConn.isReject) c.red else c.success, chainText, s.tr("出站", "Outbound"), accentText = !selectedConn.isDirect)
                        }

                        Spacer(Modifier.height(20.dp))

                        Row(Modifier.fillMaxWidth()) {
                            Column(Modifier.weight(1f)) {
                                Text("↓ ${s.download}", style = WispDesktopType.small, color = c.quiet)
                                Spacer(Modifier.height(3.dp))
                                Text(DesktopFormat.bytes(selectedConn.downloadBytes), style = WispDesktopType.heading, color = c.accent)
                            }
                            Column(Modifier.weight(1f)) {
                                Text("↑ ${s.upload}", style = WispDesktopType.small, color = c.quiet)
                                Spacer(Modifier.height(3.dp))
                                Text(DesktopFormat.bytes(selectedConn.uploadBytes), style = WispDesktopType.heading, color = c.amber)
                            }
                        }

                        Spacer(Modifier.height(16.dp))

                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (selectedConn.destinationIp.isNotBlank()) {
                                DetailRow(s.tr("目标地址", "Dest IP"), selectedConn.destinationIp, mono = true)
                            }
                            if (selectedConn.rulePayload.isNotBlank()) {
                                DetailRow(s.tr("匹配条件", "Matched"), selectedConn.rulePayload, mono = true)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(s.tr("生效时长", "Duration"), style = WispDesktopType.small, color = c.quiet)
                            SlidingSegmentedControl(
                                items = listOf(0 to s.tr("永久", "Always"), 15 to s.tr("15 分", "15m"), 60 to s.tr("1 时", "1h")),
                                selected = quickRuleDurationMin,
                                onSelect = { quickRuleDurationMin = it },
                            )
                        }
                        val validHost = LocalNetworkOptions.host(selectedConn.host) != null
                        val validProc = windowsProcessName(selectedConn.process) != null
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            DesktopButton(
                                text = s.domainDirect,
                                enabled = validHost,
                                modifier = Modifier.weight(1f),
                                onClick = { addRule(selectedConn.host, Targets.DIRECT, s.tr("直连", "Direct")) },
                            )
                            DesktopButton(
                                text = s.domainProxy,
                                enabled = validHost,
                                primary = true,
                                modifier = Modifier.weight(1f),
                                onClick = { addRule(selectedConn.host, PolicyTargets.PROXY, s.tr("代理", "Proxy")) },
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            DesktopButton(
                                text = s.processDirect,
                                enabled = validProc,
                                modifier = Modifier.weight(1f),
                                onClick = { addProcessRule(selectedConn.process, Targets.DIRECT, s.tr("直连", "Direct")) },
                            )
                            DesktopButton(
                                text = s.processProxy,
                                enabled = validProc,
                                accentSoft = true,
                                modifier = Modifier.weight(1f),
                                onClick = { addProcessRule(selectedConn.process, PolicyTargets.PROXY, s.tr("代理", "Proxy")) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionRowClean(
    conn: LiveConnection,
    nowMs: Long,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalDesktopColors.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg = when {
        selected -> c.rowActive
        hovered -> c.rowHover
        else -> Color.Transparent
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .pointerHoverIcon(PointerIcon.Hand)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.width(126.dp),
        ) {
            WindowsAppBadge(
                processName = conn.process,
                processPath = conn.processPath,
                size = 20.dp,
            )
            Text(
                text = conn.process,
                style = WispDesktopType.monoStrong,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        Column(Modifier.weight(1.4f)) {
            Text(
                text = if (conn.port.isNotBlank()) "${conn.host}:${conn.port}" else conn.host,
                style = WispDesktopType.bodyStrong,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(conn.network, style = WispDesktopType.small, color = c.quiet)
        }
        Text(
            text = DesktopFormat.formatRuleLabel(conn.rule, conn.rulePayload),
            style = WispDesktopType.caption,
            color = c.quiet,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(86.dp),
        )
        val outCol = when {
            conn.isReject -> c.red
            conn.isDirect -> c.mid
            else -> c.accent
        }
        val outText = when {
            conn.isReject -> "拦截"
            conn.isDirect -> "直连"
            else -> conn.displayOutbound
        }
        Text(
            text = outText,
            style = if (conn.isDirect) WispDesktopType.body else WispDesktopType.bodyStrong,
            color = outCol,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(96.dp),
        )
        Text(
            text = DesktopFormat.bytes(conn.downloadBytes + conn.uploadBytes),
            style = WispDesktopType.bodyStrong,
            color = if (conn.isReject) c.quiet else c.ink,
            textAlign = TextAlign.End,
            modifier = Modifier.width(76.dp),
        )
        Text(
            text = DesktopFormat.shortDuration(nowMs - conn.startEpochMs),
            style = WispDesktopType.caption,
            color = c.quiet,
            textAlign = TextAlign.End,
            modifier = Modifier.width(54.dp),
        )
    }
}

@Composable
private fun ChainStepRow(dotColor: Color, text: String, tag: String, mono: Boolean = false, accentText: Boolean = false) {
    val c = LocalDesktopColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(dotColor))
        Text(
            text = text,
            style = when {
                mono -> WispDesktopType.monoStrong
                accentText -> WispDesktopType.bodyStrong
                else -> WispDesktopType.bodyMedium
            },
            color = if (accentText) c.accent else c.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(tag, style = WispDesktopType.small, color = c.quiet)
    }
}

@Composable
private fun DetailRow(label: String, value: String, mono: Boolean = false) {
    val c = LocalDesktopColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = WispDesktopType.caption, color = c.mid)
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            style = if (mono) WispDesktopType.monoStrong else WispDesktopType.bodyStrong,
            color = c.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
