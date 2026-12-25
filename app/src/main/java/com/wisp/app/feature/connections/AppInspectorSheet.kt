package com.wisp.app.feature.connections

import android.os.Build
import androidx.compose.foundation.background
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
    val allActive by graph.connections.allActive.collectAsStateWithLifecycle()
    val recentClosed by graph.connections.recentClosed.collectAsStateWithLifecycle()

    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        SheetHeader(title = "应用专项排查", controller = controller)
        SheetPanel { WispEmptyRow("当前系统版本不支持按应用归属连接") }
        return
    }

    var selectedPkg by remember(initialPackageName) { mutableStateOf(initialPackageName) }

    if (selectedPkg == null) {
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
    val cfg = config?.takeIf { it.id == profileId } ?: config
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
    var sessionNonce by remember(pkg) { mutableStateOf(0) }
    val collector = remember(pkg, sessionNonce) {
        AppInspectionCollector(pkg, System.currentTimeMillis())
    }
    var tick by remember(pkg, sessionNonce) { mutableLongStateOf(0L) }
    var now by remember(pkg, sessionNonce) { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(observing, pkg, sessionNonce) {
        while (observing) {
            now = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    LaunchedEffect(allActive, recentClosed, observing, collector) {
        if (observing) {
            collector.ingest(allActive, recentClosed)
            tick++
        }
    }

    val labels = remember(identity) { mapOf(pkg to identity.label) }
    val report = remember(tick, cfg, state.appliedPolicy, activeMode, labels, customRuleSetNames, collector) {
        collector.buildReport(cfg, state.appliedPolicy, activeMode, labels, customRuleSetNames)
    }

    val (configuredRaw, _) = remember(policyState, profileId, pkg) {
        if (profileId != null) policyState.effectiveAppPolicy(profileId, pkg) else (null to null)
    }
    var policyBusy by remember { mutableStateOf(false) }
    var opError by remember { mutableStateOf<String?>(null) }

    fun applyQuickTarget(rawTarget: String?) {
        val pid = profileId ?: return
        val activeCfg = cfg ?: return
        if (policyBusy) return
        policyBusy = true
        opError = null
        scope.launch {
            val res = graph.controller.policyCoordinator.setAppPolicy(
                profileId = pid,
                packageName = pkg,
                rawTarget = rawTarget,
                scope = PolicyScope.GLOBAL,
                shownConfig = activeCfg,
                requireCurrent = true,
            )
            policyBusy = false
            if (res.ok) {
                val gen = graph.controller.state.value.policyGeneration(pkg) ?: graph.connections.generation
                collector.markPolicyAdjusted(gen)
                observing = true
                tick++
            } else {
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
                    text = if (observing) "观察中" else "已暂停",
                    tone = if (observing) StatusTone.SUCCESS else StatusTone.NEUTRAL,
                )
            }
            Spacer(Modifier.height(2.dp))
            Text(
                "仅内存统计 · ${formatDurationHms((now - collector.startedAtMs).coerceAtLeast(0L))}",
                style = WispType.caption,
                color = c.mid,
            )
        }
        CloseButton(onClick = { controller.close() })
    }

    // Surge-style Route Breakdown & Proportional Distribution Bar
    val displayBreakdown = if (report.hasAdjustment && !report.afterBreakdown.isEmpty) {
        report.afterBreakdown
    } else {
        report.overall
    }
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
                    "${displayBreakdown.totalRequests} 次 · ${formatBytes(displayBreakdown.totalBytes)}",
                    style = WispType.value.copy(fontWeight = FontWeight.SemiBold),
                    color = c.ink,
                )
            }
            Spacer(Modifier.height(10.dp))
            RouteProportionBar(displayBreakdown)
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                BreakdownLegend("代理", displayBreakdown.proxyCount, StatusTone.ACCENT)
                BreakdownLegend("直连", displayBreakdown.directCount, StatusTone.SUCCESS)
                if (displayBreakdown.rejectCount > 0) {
                    BreakdownLegend("拒绝", displayBreakdown.rejectCount, StatusTone.DANGER)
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
                        "对比调整前：代理 ${report.beforeBreakdown.proxyCount} · 直连 ${report.beforeBreakdown.directCount}",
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
    GroupTitle("快速调整分流", horizontal = 4.dp, top = 14.dp, bottom = 6.dp)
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
    if (opError != null) {
        Text(opError!!, style = WispType.caption, color = c.red, modifier = Modifier.padding(start = 4.dp, top = 6.dp))
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (report.activeOldConnectionIds.isNotEmpty()) {
            val oldIds = report.activeOldConnectionIds.toSet()
            RowAction(
                text = if (report.hasAdjustment) "断开旧连接 (${report.activeOldConnectionIds.size})" else "断开活动连接 (${report.activeOldConnectionIds.size})",
                color = c.red,
                onClick = {
                    val targets = allActive.filter { it.id in oldIds }
                    if (targets.isNotEmpty()) {
                        graph.controller.closeConnections(targets, identity.label)
                    }
                },
            )
            Spacer(Modifier.width(12.dp))
        }
        RowAction(if (observing) "暂停观察" else "继续观察", onClick = { observing = !observing })
        Spacer(Modifier.weight(1f))
        RowAction("更多策略", onClick = { onOpenFullAppRouting(pkg) })
    }

    // Destination summary lists (Before / After cleanly separated once adjusted)
    if (report.hasAdjustment) {
        GroupTitle("调整后新连接 · ${report.afterTargets.size}", horizontal = 4.dp, top = 12.dp, bottom = 6.dp)
        SheetPanel {
            if (report.afterTargets.isEmpty()) {
                WispEmptyRow("请切回「${identity.label}」触发新请求，这里会立刻显示调整后的实际出口")
            } else {
                report.afterTargets.take(30).forEachIndexed { idx, item ->
                    if (idx > 0) InsetDivider(16.dp)
                    InspectorTargetRow(item, onClick = { onOpenFlow(item.sampleConnection) })
                }
            }
        }
        if (report.beforeTargets.isNotEmpty()) {
            GroupTitle("调整前目标 · ${report.beforeTargets.size}", horizontal = 4.dp, top = 14.dp, bottom = 6.dp)
            SheetPanel {
                report.beforeTargets.take(20).forEachIndexed { idx, item ->
                    if (idx > 0) InsetDivider(16.dp)
                    InspectorTargetRow(item, muted = true, onClick = { onOpenFlow(item.sampleConnection) })
                }
            }
        }
    } else {
        GroupTitle("访问目标 · ${report.beforeTargets.size}", horizontal = 4.dp, top = 12.dp, bottom = 6.dp)
        SheetPanel {
            if (report.beforeTargets.isEmpty()) {
                WispEmptyRow("正在等待「${identity.label}」产生网络连接，正常使用该应用即可自动汇总")
            } else {
                report.beforeTargets.take(40).forEachIndexed { idx, item ->
                    if (idx > 0) InsetDivider(16.dp)
                    InspectorTargetRow(item, onClick = { onOpenFlow(item.sampleConnection) })
                }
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
                    Box(Modifier.weight(b.directCount.toFloat()).fillMaxHeight().background(c.success))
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
        item.primaryKind == 2 -> StatusTone.SUCCESS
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
                "${item.ruleReason} · ${item.requestCount} 次",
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
            filtered.take(35).forEachIndexed { idx, app ->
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
