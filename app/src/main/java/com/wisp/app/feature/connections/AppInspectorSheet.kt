package com.wisp.app.feature.connections

import android.os.Build
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppEntry
import com.wisp.app.data.AppIdentity
import com.wisp.app.data.loadInstalledApps
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.ConnectionUi
import com.wisp.app.service.formatBytes
import com.wisp.app.ui.Chevron
import com.wisp.app.ui.ChoiceChip
import com.wisp.app.ui.CloseButton
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.StatusDot
import com.wisp.app.ui.StatusPill
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispEmptyRow
import com.wisp.app.ui.WispLoadingRow
import com.wisp.app.ui.WispRowMinHeight
import com.wisp.app.ui.WispSearchField
import com.wisp.app.ui.WispType
import com.wisp.app.ui.formatDurationHms
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Targets
import com.wisp.core.policy.APP_FOLLOW
import com.wisp.core.policy.PolicyScope
import com.wisp.core.policy.PolicyTargets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * In-memory short-window App Inspector (v1.2.0):
 * - Pick an app (or open directly from an app's routing sheet), observe its traffic live in memory
 *   without saving long-term history, see Surge-style route breakdown & rule reasons,
 *   adjust routing in place, cut stale sockets, and compare before vs after immediately.
 */
@Composable
fun AppInspectorSheet(
    graph: AppGraph,
    controller: SheetController,
    initialPackageName: String? = null,
    onOpenFlow: (ConnectionUi) -> Unit,
    onOpenFullAppRouting: (String) -> Unit,
) {
    val c = LocalWispColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by graph.controller.state.collectAsStateWithLifecycle()
    val config by graph.repository.currentConfig.collectAsStateWithLifecycle()
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val tempItems by graph.temporaryRuleStore.items.collectAsStateWithLifecycle()

    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        SheetHeader(title = "应用专项排查", controller = controller)
        SheetPanel { WispEmptyRow("当前系统版本不支持按应用归属连接") }
        return
    }

    var selectedPkg by remember(initialPackageName) { mutableStateOf(initialPackageName) }

    if (selectedPkg == null) {
        val allActive by graph.connections.allActive.collectAsStateWithLifecycle()
        val recentClosed by graph.connections.recentClosed.collectAsStateWithLifecycle()
        AppInspectorPicker(
            graph = graph,
            allActive = allActive,
            recentClosed = recentClosed,
            controller = controller,
            onPick = { selectedPkg = it },
        )
        return
    }

    val pkg = selectedPkg!!
    val profileId = state.runningProfileId ?: index.currentId
    val cfg = config?.takeIf { it.id == profileId }
    val activeMode = if (state.phase == ConnPhase.CONNECTED) (state.activeMode ?: state.mode) else state.mode
    val customRuleSetNames = remember(policyState.customRuleSets) {
        policyState.customRuleSets.associate { it.id to it.name }
    }

    var identity by remember(pkg) {
        mutableStateOf(graph.appLabels.cachedIdentities(listOf(pkg))[pkg] ?: AppIdentity(pkg, pkg, null))
    }
    LaunchedEffect(pkg) {
        identity = graph.appLabels.resolveIdentities(listOf(pkg))[pkg] ?: AppIdentity(pkg, pkg, null)
    }

    var observing by remember(pkg) { mutableStateOf(true) }
    var sessionNonce by remember(pkg) { mutableIntStateOf(0) }
    val window by graph.connections.window.collectAsStateWithLifecycle()
    val connected = state.phase == ConnPhase.CONNECTED
    val collector = remember(pkg, sessionNonce, profileId, window) {
        AppInspectionCollector(pkg, System.currentTimeMillis())
    }
    var tick by remember(collector) { mutableLongStateOf(0L) }
    val observationMs = 5 * 60_000L
    var remaining by remember(collector) { mutableLongStateOf(observationMs) }

    LaunchedEffect(observing, connected, collector) {
        if (!observing || !connected) return@LaunchedEffect
        val since = if (tick == 0L) collector.startedAtMs else System.currentTimeMillis()
        val deadline = SystemClock.elapsedRealtime() + observationMs
        val finished = withTimeoutOrNull(observationMs) {
            val clock = launch {
                while (true) {
                    remaining = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                    delay(1_000L)
                }
            }
            graph.controller.observeForInspection(window) { active, closed ->
                collector.ingest(active, closed, since)
                tick++
            }
            clock.cancel()
        }
        if (finished == null) observing = false
    }

    val labels = remember(identity) { mapOf(pkg to identity.label) }
    val displayConfig = remember(cfg, state.activeAttachedNodes, state.activeCustomGroups, state.activeProxyChains) {
        cfg?.let {
            com.wisp.core.policy.ProxyChainResolver.injectOutbounds(
                com.wisp.core.policy.CustomGroupResolver.injectOutbounds(
                    com.wisp.core.policy.AttachedNodeResolver.injectOutbounds(it, state.activeAttachedNodes),
                    state.activeCustomGroups,
                ),
                state.activeProxyChains,
            )
        }
    }
    val report = remember(tick, displayConfig, state.appliedPolicy, activeMode, labels, customRuleSetNames, collector) {
        collector.buildReport(displayConfig, state.appliedPolicy, activeMode, labels, customRuleSetNames)
    }

    val (configuredRaw, configuredScope) = remember(policyState, profileId, pkg) {
        if (profileId != null) policyState.effectiveAppPolicy(profileId, pkg) else (null to null)
    }
    var policyBusy by remember { mutableStateOf(false) }
    var opError by remember { mutableStateOf<String?>(null) }
    val nowMs = remember(remaining, tick) { System.currentTimeMillis() }
    val activeTempRule = remember(tempItems, profileId, pkg, nowMs) {
        profileId?.let { pid ->
            graph.temporaryRuleStore.activeFor(pid, nowMs).firstOrNull { it.isAppRule && it.value == pkg }
        }
    }

    fun applyTempTarget(target: String, durationMs: Long?) {
        val pid = profileId ?: return
        if (policyBusy) return
        policyBusy = true
        opError = null
        scope.launch {
            val res = graph.controller.temporaryCoordinator?.createForApp(pid, pkg, target, durationMs, identity.label)
            policyBusy = false
            if (res?.ok == true) {
                val gen = graph.controller.state.value.policyGeneration(pkg) ?: graph.connections.generation
                collector.markPolicyAdjusted(gen)
                observing = true
                tick++
            } else {
                opError = res?.message ?: "临时策略未生效"
            }
        }
    }

    fun applyQuickTarget(rawTarget: String?) {
        val pid = profileId ?: return
        val activeCfg = cfg ?: return
        if (policyBusy || (configuredRaw ?: APP_FOLLOW) == (rawTarget ?: APP_FOLLOW)) return
        policyBusy = true
        opError = null
        scope.launch {
            val res = graph.controller.policyCoordinator.setAppPolicy(
                profileId = pid,
                packageName = pkg,
                rawTarget = rawTarget,
                scope = configuredScope ?: PolicyScope.GLOBAL,
                shownConfig = activeCfg,
                requireCurrent = true,
            )
            policyBusy = false
            if (res.ok && res.appliedLive && res.appliedGeneration != null) {
                collector.markPolicyAdjusted(res.appliedGeneration)
                observing = true
                tick++
            } else if (!res.ok) {
                opError = res.message ?: "修改失败"
            }
        }
    }

    // Header: App badge + title + live emerald observing dot + close
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 2.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIconBadge(icon = identity.icon, size = 40.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    identity.label,
                    style = WispType.sheetTitle,
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(8.dp))
                StatusPill(
                    text = if (!connected) "未连接" else if (observing) "观察中" else "已暂停",
                    tone = if (connected && observing) StatusTone.ACCENT else StatusTone.NEUTRAL,
                )
            }
            Spacer(Modifier.height(2.dp))
            Text(
                if (connected && observing) "剩余 ${formatDurationHms(remaining).removePrefix("00:")}" else identity.packageName,
                style = WispType.caption,
                color = c.mid,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        CloseButton(onClick = { controller.close() })
    }

    // Surge-style Route Breakdown & Proportional Distribution Bar
    val displayBreakdown = report.displayBreakdown
    SheetPanel {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (report.hasAdjustment) "调整后分流概览" else "分流概览",
                    style = WispType.groupLabel,
                    color = c.mid,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "${displayBreakdown.totalRequests} 次  ${formatBytes(displayBreakdown.totalBytes)}",
                    style = WispType.value.copy(fontWeight = FontWeight.SemiBold),
                    color = c.ink,
                )
            }
            Spacer(Modifier.height(10.dp))
            RouteProportionBar(displayBreakdown)
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                BreakdownLegend("代理", displayBreakdown.proxyCount, StatusTone.ACCENT)
                BreakdownLegend("直连", displayBreakdown.directCount, StatusTone.NEUTRAL)
                if (displayBreakdown.rejectCount > 0) {
                    BreakdownLegend("拒绝", displayBreakdown.rejectCount, StatusTone.DANGER)
                }
                if (displayBreakdown.unknownCount > 0) {
                    BreakdownLegend("未知", displayBreakdown.unknownCount, StatusTone.NEUTRAL)
                }
            }
            if (report.hasAdjustment) {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(c.fieldBg)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "调整前  代理 ${report.beforeBreakdown.proxyCount}  直连 ${report.beforeBreakdown.directCount}",
                        style = WispType.caption,
                        color = c.mid,
                        modifier = Modifier.weight(1f),
                    )
                    if (report.afterBreakdown.isEmpty) {
                        Text("等待新连接", style = WispType.caption, color = c.accent)
                    }
                }
            }
        }
    }

    // In-place Quick Routing Override + Cut Stale Connections
    val scopeLabel = if (configuredScope == PolicyScope.PROFILE) "当前配置" else "通用"
    GroupTitle("快速调整分流  $scopeLabel", horizontal = 4.dp, top = 14.dp, bottom = 6.dp)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val currentRaw = configuredRaw ?: APP_FOLLOW
        ChoiceChip(
            text = "跟随规则",
            selected = currentRaw == APP_FOLLOW,
            enabled = !policyBusy,
            onClick = { applyQuickTarget(null) },
        )
        ChoiceChip(
            text = "直连",
            selected = currentRaw == Targets.DIRECT,
            enabled = !policyBusy,
            onClick = { applyQuickTarget(Targets.DIRECT) },
        )
        ChoiceChip(
            text = "默认代理",
            selected = currentRaw == PolicyTargets.PROXY,
            enabled = !policyBusy,
            onClick = { applyQuickTarget(PolicyTargets.PROXY) },
        )
        if (policyBusy) SmallSpinner(size = 16.dp)
    }
    if (activeMode == ProxyMode.RULE && state.phase == ConnPhase.CONNECTED) {
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (activeTempRule != null) {
                val rem = com.wisp.core.policy.TemporaryRules.formatRemaining(activeTempRule.expiresAtMs, nowMs)
                val lbl = com.wisp.core.policy.TemporaryRules.targetLabel(activeTempRule.target)
                StatusPill("临时$lbl  $rem", if (activeTempRule.target == Targets.DIRECT) StatusTone.NEUTRAL else StatusTone.ACCENT)
                RowAction("结束", color = c.red, onClick = {
                    if (!policyBusy) {
                        policyBusy = true
                        scope.launch {
                            val result = graph.controller.temporaryCoordinator?.revoke(activeTempRule.id)
                            opError = if (result?.ok == true) null else result?.message ?: "结束临时策略失败"
                            policyBusy = false
                        }
                    }
                })
            } else {
                ChoiceChip("临时直连 1 小时", selected = false, enabled = !policyBusy, onClick = { applyTempTarget(Targets.DIRECT, 60 * 60_000L) })
                ChoiceChip("临时代理 1 小时", selected = false, enabled = !policyBusy, onClick = { applyTempTarget(PolicyTargets.PROXY, 60 * 60_000L) })
            }
        }
    }
    if (opError != null) {
        Text(opError!!, style = WispType.caption, color = c.red, modifier = Modifier.padding(start = 4.dp, top = 6.dp))
    } else if (activeMode != ProxyMode.RULE) {
        Text("规则模式下生效", style = WispType.caption, color = c.mid, modifier = Modifier.padding(start = 4.dp, top = 6.dp))
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (report.activeOldConnections.isNotEmpty()) {
            val count = report.activeOldConnections.size
            RowAction(
                text = if (report.hasAdjustment) "断开旧连接 $count" else "断开活动连接 $count",
                color = c.red,
                onClick = { graph.controller.closeConnections(report.activeOldConnections, identity.label) },
            )
            Spacer(Modifier.width(12.dp))
        }
        RowAction(if (observing) "暂停观察" else "继续观察", onClick = { observing = !observing })
        Spacer(Modifier.weight(1f))
        RowAction("更多策略", onClick = { onOpenFullAppRouting(pkg) })
    }

    // Destination summary lists (Before / After cleanly separated once adjusted)
    if (report.hasAdjustment) {
        GroupTitle("调整后新连接 ${report.afterTargets.size}", horizontal = 4.dp, top = 12.dp, bottom = 6.dp)
        SheetPanel {
            if (report.afterTargets.isEmpty()) {
                WispEmptyRow(if (observing) "等待 ${identity.label} 的新连接" else "已暂停观察")
            } else {
                TargetRows(report.afterTargets, onOpenFlow)
            }
        }
        if (report.beforeTargets.isNotEmpty()) {
            GroupTitle("调整前目标 ${report.beforeTargets.size}", horizontal = 4.dp, top = 14.dp, bottom = 6.dp)
            SheetPanel {
                TargetRows(report.beforeTargets, onOpenFlow, muted = true)
            }
        }
    } else {
        GroupTitle("访问目标 ${report.beforeTargets.size}", horizontal = 4.dp, top = 12.dp, bottom = 6.dp)
        SheetPanel {
            if (report.beforeTargets.isEmpty()) {
                WispEmptyRow(if (!connected) "连接后开始观察" else if (observing) "等待 ${identity.label} 的连接" else "已暂停观察")
            } else {
                TargetRows(report.beforeTargets, onOpenFlow)
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (initialPackageName == null) {
            RowAction("切换应用", onClick = { selectedPkg = null })
            Spacer(Modifier.width(16.dp))
        }
        RowAction("重置观察", color = c.mid, onClick = { sessionNonce++; observing = true })
        Spacer(Modifier.weight(1f))
        Text("关闭即清空记录", style = WispType.caption, color = c.quiet)
    }
}

@Composable
private fun TargetRows(targets: List<ObservedTargetSummary>, onOpen: (ConnectionUi) -> Unit, muted: Boolean = false) {
    var limit by remember { mutableIntStateOf(30) }
    targets.take(limit).forEachIndexed { idx, item ->
        if (idx > 0) InsetDivider(16.dp)
        InspectorTargetRow(item, muted = muted, onClick = { onOpen(item.sampleConnection) })
    }
    if (targets.size > limit) SheetRow(title = "显示更多", onClick = { limit += 30 })
}

@Composable
private fun RouteProportionBar(b: RouteBreakdown) {
    val c = LocalWispColors.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(CircleShape)
            .background(c.track),
    ) {
        if (!b.isEmpty) {
            Row(Modifier.fillMaxWidth().fillMaxHeight()) {
                if (b.proxyCount > 0) {
                    Box(Modifier.weight(b.proxyCount.toFloat()).fillMaxHeight().background(c.accent))
                }
                if (b.directCount > 0) {
                    Box(Modifier.weight(b.directCount.toFloat()).fillMaxHeight().background(c.mid.copy(alpha = 0.55f)))
                }
                if (b.rejectCount > 0) {
                    Box(Modifier.weight(b.rejectCount.toFloat()).fillMaxHeight().background(c.red))
                }
                if (b.unknownCount > 0) {
                    Box(Modifier.weight(b.unknownCount.toFloat()).fillMaxHeight().background(c.quiet))
                }
            }
        }
    }
}

@Composable
private fun BreakdownLegend(label: String, count: Int, tone: StatusTone) {
    val c = LocalWispColors.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        StatusDot(tone = tone, size = 7.dp)
        Text("$label $count", style = WispType.caption.copy(fontWeight = FontWeight.Medium), color = c.ink)
    }
}

@Composable
private fun InspectorTargetRow(
    item: ObservedTargetSummary,
    muted: Boolean = false,
    onClick: () -> Unit,
) {
    val c = LocalWispColors.current
    val tone = when {
        muted -> StatusTone.NEUTRAL
        item.exitSummary.isMixed -> StatusTone.WARN
        item.primaryKind == 1 -> StatusTone.ACCENT
        item.primaryKind == 2 -> StatusTone.NEUTRAL
        item.primaryKind == 3 -> StatusTone.DANGER
        else -> StatusTone.NEUTRAL
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = WispRowMinHeight)
            .rowPressFeedback(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                item.host,
                style = WispType.bodyStrong.copy(fontWeight = FontWeight.Medium),
                color = if (muted) c.mid else c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                "${item.ruleReason}  ${item.requestCount} 次",
                style = WispType.caption,
                color = if (muted) c.quiet else c.mid,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(horizontalAlignment = Alignment.End) {
            StatusPill(text = item.exitSummary.label, tone = tone, modifier = Modifier.widthIn(max = 128.dp))
            if (item.totalBytes > 0L) {
                Spacer(Modifier.height(3.dp))
                Text(formatBytes(item.totalBytes), style = WispType.caption, color = c.quiet)
            }
        }
        Spacer(Modifier.width(4.dp))
        Chevron()
    }
}

@Composable
private fun AppInspectorPicker(
    graph: AppGraph,
    allActive: List<ConnectionUi>,
    recentClosed: List<ConnectionUi>,
    controller: SheetController,
    onPick: (String) -> Unit,
) {
    val context = LocalContext.current
    val c = LocalWispColors.current
    var query by remember { mutableStateOf("") }
    var showSystem by remember { mutableStateOf(false) }
    var installed by remember { mutableStateOf<List<AppEntry>?>(null) }

    val activeCounts = remember(allActive, recentClosed) {
        val map = LinkedHashMap<String, Int>()
        for (conn in allActive + recentClosed) {
            val pkg = singleAppPackage(conn) ?: continue
            map[pkg] = (map[pkg] ?: 0) + 1
        }
        map
    }

    LaunchedEffect(Unit) {
        installed = withContext(Dispatchers.IO) {
            loadInstalledApps(context)
        }
    }

    SheetHeader(
        title = "应用专项排查",
        subtitle = "仅内存观察，关闭后不保存记录",
        controller = controller,
    )
    WispSearchField(
        value = query,
        onValueChange = { query = it },
        placeholder = "搜索应用名称或包名",
        modifier = Modifier.padding(bottom = 10.dp),
    )

    val list = installed
    if (list == null) {
        SheetPanel { WispLoadingRow("正在读取应用列表…") }
        return
    }
    val q = query.trim()
    var limit by remember(q, showSystem) { mutableIntStateOf(35) }
    val filtered = remember(list, activeCounts, q, showSystem) {
        list.filter { entry ->
            val active = (activeCounts[entry.packageName] ?: 0) > 0
            val visible = q.isNotEmpty() || showSystem || active || entry.launchable
            visible && (q.isEmpty() || entry.label.contains(q, ignoreCase = true) || entry.packageName.contains(q, ignoreCase = true))
        }.sortedWith(
            compareByDescending<AppEntry> { (activeCounts[it.packageName] ?: 0) > 0 }
                .thenByDescending { activeCounts[it.packageName] ?: 0 }
                .thenByDescending { it.launchable }
                .thenBy { it.label.lowercase() },
        )
    }
    SheetPanel {
        if (filtered.isEmpty()) {
            WispEmptyRow("没有匹配的应用")
        } else {
            filtered.take(limit).forEachIndexed { idx, app ->
                if (idx > 0) InsetDivider(16.dp)
                val cnt = activeCounts[app.packageName] ?: 0
                SheetRow(
                    title = app.label,
                    subtitle = if (cnt > 0) "最近 $cnt 条连接" else app.packageName,
                    leading = { AppIconBadge(icon = app.icon, size = 32.dp) },
                    value = if (cnt > 0) "活跃" else null,
                    valueColor = c.accent,
                    onClick = { onPick(app.packageName) },
                )
            }
            if (filtered.size > limit) SheetRow(title = "显示更多", onClick = { limit += 35 })
        }
    }
    if (q.isEmpty()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            RowAction(
                text = if (showSystem) "仅看常用应用" else "显示系统组件",
                color = c.mid,
                onClick = { showSystem = !showSystem },
            )
        }
    }
}
