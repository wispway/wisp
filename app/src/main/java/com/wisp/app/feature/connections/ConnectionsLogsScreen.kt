package com.wisp.app.feature.connections

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppIdentity
import com.wisp.app.data.LogLine
import com.wisp.app.data.LogStore
import com.wisp.app.feature.proxy.PersonalRuleSheet
import com.wisp.app.feature.proxy.ruleDraftForDestination
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.ConnectionUi
import com.wisp.app.service.RunState
import com.wisp.app.service.formatBytes
import com.wisp.app.ui.Chevron
import com.wisp.app.ui.ChoiceChip
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.GroupedCardRow
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.IssueRow
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.StatusPill
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispAlert
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispLazyPage
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispRowMinHeight
import com.wisp.app.ui.WispSearchField
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.WispType
import com.wisp.app.ui.formatDurationHms
import com.wisp.app.ui.formatTime
import com.wisp.app.ui.kernelTargetName
import com.wisp.app.ui.rowPressFeedback
import com.wisp.app.ui.shareTextFile
import com.wisp.app.ui.writeTextToUri
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.PolicyScope
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.TemporaryRules
import com.wisp.core.policy.parseIpAddress
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Connections & logs page (PRD §3.3 A/B, §3.8 B, §3.9, §3.10):
 * - Connected & Logs use [WispLazyPage] with seamless inset-grouped virtualization so 200+ flows
 *   and 2,000+ log lines scroll at a steady 60fps.
 * - Per-app view shows two-tier effective policies (`通用` / `当前`) and opens [AppRoutingSheet].
 * - Disconnected shows usage summary cleanly with zero empty filter bars.
 */
@Composable
fun ConnectionsLogsScreen(
    graph: AppGraph,
    state: RunState,
    sheets: SheetController,
) {
    var showLogs by rememberSaveable { mutableStateOf(false) }
    if (showLogs) {
        androidx.activity.compose.BackHandler(onBack = { showLogs = false })
        LogsScreen(graph = graph, onBack = { showLogs = false })
        return
    }
    val live = state.phase == ConnPhase.CONNECTED
    if (!live) {
        val index by graph.repository.index.collectAsStateWithLifecycle()
        val currentId = index.currentId
        WispPage(title = "连接", actions = { RowAction("日志", { showLogs = true }) }) {
            AppTrafficAnalysisSection(
                graph = graph,
                sheets = sheets,
                onOpenAppRouting = { pkg ->
                    if (currentId != null) {
                        sheets.open(SheetSpec("app-$pkg") { ctl ->
                            AppRoutingSheet(
                                graph = graph,
                                packageName = pkg,
                                sourceId = currentId,
                                controller = ctl,
                                onOpenFlow = {},
                            )
                        })
                    }
                },
            )
        }
        return
    }
    LiveConnectionsLazyPage(
        graph = graph,
        state = state,
        sheets = sheets,
        onShowLogs = { showLogs = true },
    )
}

@Composable
private fun UsageTab(graph: AppGraph) {
    val c = LocalWispColors.current
    val raw by graph.usageStore.state.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L - System.currentTimeMillis() % 60_000L)
            now = System.currentTimeMillis()
        }
    }
    val data = remember(raw, now) { graph.usageStore.snapshot() }
    var confirmClear by remember { mutableStateOf(false) }
    val empty = data.isEmpty

    Panel(padding = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth()) {
        UsageRow("今日", data.day)
        InsetDivider(16.dp)
        UsageRow("本周", data.week)
        InsetDivider(16.dp)
        UsageRow("本月", data.month)
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowAction("清空统计", { confirmClear = true }, enabled = !empty)
        Spacer(Modifier.weight(1f))
        if (!empty) {
            Text(
                "本月合计 ${formatBytes(data.month.up + data.month.down)}",
                style = WispType.caption,
                color = c.mid,
            )
        }
    }
    if (confirmClear) {
        WispAlert(
            title = "清空流量统计",
            message = "将清除本地保存的今日、本周和本月流量统计，操作不可撤销",
            confirmText = "清空",
            danger = true,
            onConfirm = {
                confirmClear = false
                graph.controller.clearUsage()
            },
            onDismiss = { confirmClear = false },
        )
    }
}

@Composable
private fun UsageRow(label: String, amount: com.wisp.app.data.UsageAmount) {
    val c = LocalWispColors.current
    val total = (amount.up + amount.down).coerceAtLeast(0L)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = WispType.bodyStrong, color = c.ink, modifier = Modifier.weight(1f))
            Text(
                formatBytes(total),
                style = WispType.stat,
                color = if (total > 0L) c.ink else c.mid,
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                "↓ ${formatBytes(amount.down)}",
                style = WispType.caption,
                color = if (amount.down > 0L) c.accent else c.quiet,
                maxLines = 1,
            )
            Text(
                "↑ ${formatBytes(amount.up)}",
                style = WispType.caption,
                color = if (amount.up > 0L) c.uploadLabel else c.quiet,
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(7.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(androidx.compose.foundation.shape.CircleShape)
                .background(c.track),
        ) {
            if (total > 0L) {
                Row(Modifier.fillMaxWidth().height(4.dp)) {
                    if (amount.down > 0L) {
                        Box(Modifier.weight(amount.down.toFloat()).height(4.dp).background(c.lineDown))
                    }
                    if (amount.up > 0L) {
                        Box(Modifier.weight(amount.up.toFloat()).height(4.dp).background(c.lineUp))
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveConnectionsLazyPage(
    graph: AppGraph,
    state: RunState,
    sheets: SheetController,
    onShowLogs: () -> Unit,
) {
    val c = LocalWispColors.current
    val supportsAppView = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
    var viewMode by rememberSaveable { mutableIntStateOf(if (supportsAppView) 0 else 1) } // 0 应用, 1 连接, 2 统计
    if (!supportsAppView && viewMode == 0) viewMode = 1

    val config by graph.repository.currentConfig.collectAsStateWithLifecycle()
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val tempItems by graph.temporaryRuleStore.items.collectAsStateWithLifecycle()
    val cfg = config?.takeIf { it.id == state.runningProfileId }
    val profileId = state.runningProfileId ?: index.currentId
    val activeTempByPkg = remember(tempItems, profileId) {
        val pid = profileId ?: return@remember emptyMap<String, com.wisp.core.policy.TemporaryException>()
        graph.temporaryRuleStore.activeFor(pid).filter { it.isAppRule }.associateBy { it.value }
    }
    val effectiveAppPolicies = remember(policyState, profileId) {
        profileId?.let { policyState.effectiveAppPolicies(it) }.orEmpty()
    }
    val scheme = state.appliedPolicy?.scheme ?: index.profiles.firstOrNull { it.id == profileId }?.scheme

    val liveAllActive by graph.connections.allActive.collectAsStateWithLifecycle()
    val liveRecentClosed by graph.connections.recentClosed.collectAsStateWithLifecycle()
    val rawUsage by graph.usageStore.state.collectAsStateWithLifecycle()
    val usage = remember(rawUsage) { graph.usageStore.snapshot() }

    val window by graph.connections.window.collectAsStateWithLifecycle()
    var snapshot by remember(state.runningProfileId, window) {
        mutableStateOf<Pair<List<ConnectionUi>, List<ConnectionUi>>?>(null)
    }
    var confirmCloseBatch by remember(state.runningProfileId, window) { mutableStateOf<List<ConnectionUi>?>(null) }
    val frozen = snapshot != null
    val allActive = snapshot?.first ?: liveAllActive
    val recentClosed = snapshot?.second ?: liveRecentClosed

    fun toggleFreeze() {
        snapshot = if (frozen) null else liveAllActive to liveRecentClosed
    }

    var query by rememberSaveable(state.runningProfileId) { mutableStateOf("") }
    var kindFilter by rememberSaveable(state.runningProfileId) { mutableIntStateOf(0) }
    var onlyPackage by rememberSaveable(state.runningProfileId) { mutableStateOf<String?>(null) }
    var searchOpen by rememberSaveable(state.runningProfileId) { mutableStateOf(false) }
    var filterOpen by rememberSaveable(state.runningProfileId) { mutableStateOf(false) }
    var usageExpanded by rememberSaveable { mutableStateOf(false) }

    val filterState = remember(query, kindFilter, onlyPackage) { ConnectionFilterState(query, kindFilter, onlyPackage) }

    val packagesKey = remember(allActive, recentClosed, onlyPackage) {
        (allActive.flatMap { it.packageNames } + recentClosed.flatMap { it.packageNames } + listOfNotNull(onlyPackage))
            .filter { it.isNotBlank() }
            .distinct()
            .sorted()
    }
    var identities by remember { mutableStateOf<Map<String, AppIdentity>>(emptyMap()) }
    LaunchedEffect(packagesKey) {
        identities = graph.appLabels.resolveIdentities(packagesKey)
    }
    val labels = remember(identities) { identities.mapValues { it.value.label } }

    fun openFlowSheet(conn: ConnectionUi) {
        sheets.open(SheetSpec("flow-${conn.id}") { ctl ->
            FlowSheet(
                graph = graph,
                config = cfg,
                conn = conn,
                controller = ctl,
                onFilterApp = { pkg ->
                    onlyPackage = pkg
                    viewMode = 1
                    query = ""
                    kindFilter = 0
                    searchOpen = false
                    filterOpen = false
                },
                onOpenApp = { pkg ->
                    ctl.open(SheetSpec("app-$pkg") { appCtl ->
                        AppRoutingSheet(
                            graph = graph,
                            packageName = pkg,
                            sourceId = profileId,
                            controller = appCtl,
                            onOpenFlow = { openFlowSheet(it) },
                        )
                    })
                },
            )
        })
    }

    fun openInspectorSheet(pkg: String? = null) {
        sheets.open(SheetSpec("app-inspector-${pkg ?: "pick"}") { ctl ->
            AppInspectorSheet(
                graph = graph,
                controller = ctl,
                initialPackageName = pkg,
                onOpenFlow = { openFlowSheet(it) },
                onOpenFullAppRouting = { targetPkg ->
                    ctl.replace(SheetSpec("app-$targetPkg") { appCtl ->
                        AppRoutingSheet(
                            graph = graph,
                            packageName = targetPkg,
                            sourceId = profileId,
                            controller = appCtl,
                            onOpenFlow = { openFlowSheet(it) },
                            onOpenInspector = { openInspectorSheet(it) },
                        )
                    })
                },
            )
        })
    }

    fun openAppSheet(pkg: String) {
        sheets.open(SheetSpec("app-$pkg") { ctl ->
            AppRoutingSheet(
                graph = graph,
                packageName = pkg,
                sourceId = profileId,
                controller = ctl,
                onOpenFlow = { openFlowSheet(it) },
                onOpenInspector = { openInspectorSheet(it) },
            )
        })
    }

    fun openBucketSheet(bucket: AppGroupSummary) {
        sheets.open(SheetSpec("bucket-${bucket.key}") { ctl ->
            BucketConnectionsSheet(
                graph = graph,
                bucket = bucket,
                controller = ctl,
                onOpenFlow = { openFlowSheet(it) },
            )
        })
    }

    var seenAppOrder by remember(state.runningProfileId) { mutableStateOf<List<String>>(emptyList()) }
    val rawGroups = remember(allActive, recentClosed, cfg, labels, effectiveAppPolicies, state.appPolicyAppliedGen, state.rulesAppliedGen) {
        aggregateConnectionsByApp(allActive, recentClosed, cfg, labels, effectiveAppPolicies, state.appPolicyAppliedGen, state.rulesAppliedGen)
    }
    val stableResult = remember(rawGroups, seenAppOrder) { stabilizeAppGroups(rawGroups, seenAppOrder) }
    val orderedGroups = stableResult.first
    LaunchedEffect(stableResult.second) {
        if (stableResult.second != seenAppOrder) seenAppOrder = stableResult.second
    }
    val shownGroups = remember(orderedGroups, query, kindFilter, cfg) {
        filterAppGroups(orderedGroups, query, kindFilter, cfg)
    }
    val singleApps = remember(shownGroups) { shownGroups.filter { it.kind == AppBucketKind.SINGLE_APP } }
    val otherBuckets = remember(shownGroups) { shownGroups.filter { it.kind != AppBucketKind.SINGLE_APP } }

    val selection = remember(allActive, filterState, labels, cfg) {
        ActiveSelection(filterConnections(
            allActive, filterState, labels,
            kindOf = { outboundKind(cfg, it) },
            exitLabel = { resolveOutboundName(cfg, it) },
        ))
    }
    val filteredRecent = remember(recentClosed, filterState, labels, cfg) {
        filterConnections(
            recentClosed, filterState, labels,
            kindOf = { outboundKind(cfg, it) },
            exitLabel = { resolveOutboundName(cfg, it) },
        )
    }

    val hasAnyContent = if (viewMode == 0) orderedGroups.isNotEmpty() else (allActive.isNotEmpty() || recentClosed.isNotEmpty())
    val headerLabel = if (viewMode == 0) {
        val appCount = orderedGroups.count { it.kind == AppBucketKind.SINGLE_APP }
        val shownAppCount = singleApps.size
        when {
            orderedGroups.isEmpty() -> "按应用"
            !filterState.isActive -> if (appCount > 0) "应用 · $appCount" else "其他来源"
            else -> "应用 · $shownAppCount/$appCount"
        }
    } else {
        "活动连接" + when {
            allActive.isEmpty() -> ""
            selection.matches.size == allActive.size -> " · ${allActive.size}"
            else -> " · ${selection.matches.size}/${allActive.size}"
        }
    }

    WispLazyPage(
        title = "连接",
        actions = {
            if (supportsAppView) {
                RowAction("专项排查", { openInspectorSheet(null) })
                Spacer(Modifier.width(12.dp))
            }
            RowAction("日志", onShowLogs)
        },
    ) {
        item(key = "controls") {
            WispSegment(
                options = if (supportsAppView) listOf("应用", "连接", "统计") else listOf("连接", "统计"),
                selectedIndex = if (supportsAppView) viewMode else (viewMode - 1).coerceIn(0, 1),
                onSelect = { idx ->
                    viewMode = if (supportsAppView) idx else idx + 1
                    if (viewMode == 0) onlyPackage = null
                },
                modifier = Modifier.padding(bottom = 8.dp),
            )
            if (viewMode != 2) {
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        headerLabel,
                        style = WispType.groupLabel,
                        color = c.mid,
                        modifier = Modifier.weight(1f).padding(start = 4.dp),
                    )
                    if (filterState.isActive) {
                        RowAction("清除", onClick = {
                            query = ""
                            kindFilter = 0
                            onlyPackage = null
                            searchOpen = false
                            filterOpen = false
                        })
                    }
                    if (viewMode == 1 && selection.matches.isNotEmpty()) {
                        RowAction(
                            text = if (filterState.isActive) "断开筛选" else "断开全部",
                            color = c.red,
                            onClick = { confirmCloseBatch = selection.matches },
                        )
                    }
                    if (hasAnyContent || frozen) {
                        IconTool(
                            if (frozen) WispIcons.Play else WispIcons.Pause,
                            if (frozen) "恢复实时刷新" else "暂停列表刷新",
                            onClick = ::toggleFreeze,
                            tint = if (frozen) c.accent else c.mid,
                        )
                    }
                    if (hasAnyContent || query.isNotBlank()) {
                        IconTool(
                            WispIcons.Search,
                            if (searchOpen) "收起搜索" else "搜索连接",
                            onClick = {
                                searchOpen = !searchOpen
                                if (!searchOpen) query = ""
                            },
                            tint = if (searchOpen || query.isNotBlank()) c.accent else c.mid,
                        )
                    }
                    if (hasAnyContent || kindFilter != 0) {
                        IconTool(
                            WispIcons.Filter,
                            "按出口类型筛选",
                            onClick = { filterOpen = !filterOpen },
                            tint = if (filterOpen || kindFilter != 0) c.accent else c.mid,
                        )
                    }
                }
            }
            if (viewMode != 2 && frozen) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusPill(text = "已暂停刷新", tone = StatusTone.WARN)
                    Spacer(Modifier.weight(1f))
                    RowAction("恢复实时", onClick = { snapshot = null })
                }
            }
            if (viewMode == 1 && onlyPackage != null) {
                val pkg = onlyPackage!!
                val label = labels[pkg] ?: pkg
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ChoiceChip(
                        text = "只看：$label ×",
                        selected = true,
                        onClick = { onlyPackage = null },
                    )
                    Spacer(Modifier.weight(1f))
                    if (supportsAppView) {
                        RowAction("应用分流", onClick = { openAppSheet(pkg) })
                    }
                }
            }
            if (viewMode != 2 && searchOpen) {
                WispSearchField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "应用名、包名、目标或出口",
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            if (viewMode != 2 && filterOpen) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(0 to "全部", 1 to "代理", 2 to "直连", 3 to "拒绝").forEach { (value, label) ->
                        ChoiceChip(text = label, selected = kindFilter == value, onClick = { kindFilter = value })
                    }
                }
            }
        }

        if (viewMode == 2) {
            item(key = "traffic-analysis") {
                AppTrafficAnalysisSection(
                    graph = graph,
                    sheets = sheets,
                    onOpenAppRouting = { pkg -> openAppSheet(pkg) },
                )
            }
        } else if (viewMode == 0) {
            if (shownGroups.isEmpty()) {
                item(key = "app-empty") {
                    HintText(
                        when {
                            orderedGroups.isEmpty() && !filterState.isActive -> "暂无网络连接"
                            orderedGroups.isEmpty() -> "当前没有网络连接"
                            else -> "没有匹配的应用"
                        },
                    )
                }
            } else {
                if (singleApps.isNotEmpty()) {
                    itemsIndexed(singleApps, key = { _, g -> g.key }) { idx, group ->
                        val pkg = group.packageName!!
                        val (_, appScope) = remember(policyState, profileId, pkg) {
                            profileId?.let { policyState.effectiveAppPolicy(it, pkg) } ?: (null to null)
                        }
                        val verification = remember(
                            pkg, cfg, group.configuredPolicyRaw, scheme, profileId, state, group.activeConnections, group.recentConnections, labels,
                        ) {
                            verifyAppRouting(
                                packageName = pkg,
                                config = cfg,
                                configuredRaw = group.configuredPolicyRaw,
                                scheme = scheme,
                                targetProfileId = profileId,
                                runningProfileId = state.runningProfileId,
                                phase = state.phase,
                                activeMode = state.activeMode,
                                selectedMode = state.mode,
                                appliedPolicy = state.appliedPolicy,
                                appliedEffective = state.appliedEffective,
                                desiredEffective = state.desiredEffective,
                                policyDirty = state.policyDirty,
                                appRoutingSupported = true,
                                appConnections = group.activeConnections + group.recentConnections,
                                appliedGen = state.policyGeneration(pkg),
                                labels = labels,
                            )
                        }
                        GroupedCardRow(index = idx, count = singleApps.size, dividerStart = 64.dp) {
                            AppSummaryRow(
                                group = group,
                                icon = identities[pkg]?.icon,
                                config = cfg,
                                scheme = scheme,
                                policyScope = appScope,
                                verification = verification,
                                tempRule = activeTempByPkg[pkg],
                                onClick = { openAppSheet(pkg) },
                            )
                        }
                    }
                }
                if (otherBuckets.isNotEmpty()) {
                    if (singleApps.isNotEmpty()) {
                        item(key = "other-title") {
                            GroupTitle("其他来源", horizontal = 4.dp, top = 14.dp, bottom = 6.dp)
                        }
                    }
                    itemsIndexed(otherBuckets, key = { _, b -> b.key }) { idx, bucket ->
                        GroupedCardRow(index = idx, count = otherBuckets.size, dividerStart = 64.dp) {
                            AppSummaryRow(
                                group = bucket,
                                icon = null,
                                config = cfg,
                                scheme = scheme,
                                policyScope = null,
                                verification = null,
                                fallbackIcon = if (bucket.kind == AppBucketKind.SHARED) WispIcons.Layers else WispIcons.Globe,
                                onClick = { openBucketSheet(bucket) },
                            )
                        }
                    }
                }
            }
        } else {
            flatConnectionsItems(
                shown = selection.visible,
                activeTotal = selection.matches.size,
                filteredRecent = filteredRecent,
                recentTotal = recentClosed.size,
                filterState = filterState,
                labels = labels,
                config = cfg,
                onOpenFlow = ::openFlowSheet,
            )
        }
    }

    confirmCloseBatch?.let { targets ->
        val title = if (filterState.isActive) "断开筛选中的连接" else "断开全部活动连接"
        WispAlert(
            title = title,
            message = if (frozen) "仅断开暂停时选中的 ${targets.size} 条连接，不影响新连接。" else "将断开 ${targets.size} 条连接。应用可按最新规则重新连接。",
            confirmText = "立即断开",
            danger = true,
            onConfirm = {
                confirmCloseBatch = null
                snapshot = null
                graph.controller.closeConnections(targets)
            },
            onDismiss = { confirmCloseBatch = null },
        )
    }
}

private fun LazyListScope.flatConnectionsItems(
    shown: List<ConnectionUi>,
    activeTotal: Int,
    filteredRecent: List<ConnectionUi>,
    recentTotal: Int,
    filterState: ConnectionFilterState,
    labels: Map<String, String>,
    config: WispConfig?,
    onOpenFlow: (ConnectionUi) -> Unit,
) {
    if (shown.isEmpty() && filteredRecent.isEmpty()) {
        item(key = "flat-empty") {
            HintText(
                when {
                    recentTotal == 0 && !filterState.isActive -> "暂无活动连接"
                    else -> "没有匹配的活动连接"
                },
            )
        }
        return
    }
    if (shown.isNotEmpty()) {
        if (activeTotal > shown.size) {
            item(key = "flat-cap-hint") {
                val c = LocalWispColors.current
                Text(
                    "仅显示最近 ${shown.size} 条，共 $activeTotal 条",
                    style = WispType.caption,
                    color = c.mid,
                    modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                )
            }
        }
        itemsIndexed(shown, key = { _, conn -> "a-${conn.id}-${conn.createdAtMs}" }) { i, conn ->
            GroupedCardRow(index = i, count = shown.size, dividerStart = 16.dp) {
                FlatConnectionRow(conn, labels, config, muted = false, onClick = { onOpenFlow(conn) })
            }
        }
    } else {
        val recentSlice = filteredRecent.take(40)
        item(key = "flat-recent-title") {
            GroupTitle("最近结束 · ${filteredRecent.size}", horizontal = 4.dp, top = 4.dp, bottom = 6.dp)
        }
        itemsIndexed(recentSlice, key = { _, conn -> "r-${conn.id}-${conn.createdAtMs}" }) { i, conn ->
            GroupedCardRow(index = i, count = recentSlice.size, dividerStart = 16.dp) {
                FlatConnectionRow(conn, labels, config, muted = true, onClick = { onOpenFlow(conn) })
            }
        }
    }
}

@Composable
private fun AppSummaryRow(
    group: AppGroupSummary,
    icon: androidx.compose.ui.graphics.ImageBitmap?,
    config: WispConfig?,
    scheme: String?,
    policyScope: PolicyScope?,
    verification: AppRoutingVerification?,
    tempRule: com.wisp.core.policy.TemporaryException? = null,
    fallbackIcon: androidx.compose.ui.graphics.vector.ImageVector = WispIcons.AppIcon,
    onClick: () -> Unit,
) {
    val c = LocalWispColors.current
    val hasIssue = verification?.hasAnomaly == true
    val countText = when {
        group.activeCount > 0 -> "${group.activeCount} 活动"
        group.recentCount > 0 -> "最近 ${group.recentCount}"
        else -> ""
    }
    val subLine: Pair<String, Color>? = when {
        tempRule != null -> {
            val rem = TemporaryRules.formatRemaining(tempRule.expiresAtMs, System.currentTimeMillis())
            "临时${TemporaryRules.targetLabel(tempRule.target)} · $rem" to if (tempRule.target == Targets.DIRECT) c.success else c.accent
        }
        hasIssue -> verification!!.issue!!.reason to c.warn
        group.configuredPolicyRaw != null -> {
            val label = appPolicyDisplayLabel(config, group.configuredPolicyRaw, scheme, group.packageName)
            val prefix = if (policyScope == PolicyScope.GLOBAL) "通用" else "当前"
            val text = if (group.showPackageDisambiguator && group.packageName != null) {
                "$prefix · $label · ${group.packageName}"
            } else "$prefix · $label"
            text to c.accent
        }
        group.showPackageDisambiguator && group.packageName != null -> group.packageName to c.quiet
        else -> null
    }

    val exitTone = when {
        hasIssue || group.exitSummary.hasUnknown -> StatusTone.WARN
        group.exitSummary.isMixed -> StatusTone.WARN
        group.exitSummary.distinctExits.singleOrNull()?.kind == 3 -> StatusTone.DANGER
        group.exitSummary.distinctExits.singleOrNull()?.kind == 1 -> StatusTone.ACCENT
        else -> StatusTone.NEUTRAL
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .rowPressFeedback(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIconBadge(icon = icon, size = 36.dp, fallback = fallbackIcon)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                group.label,
                style = WispType.bodyStrong.copy(fontWeight = FontWeight.Medium),
                color = if (group.activeCount > 0) c.ink else c.mid,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subLine != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    subLine.first,
                    style = WispType.caption,
                    color = subLine.second,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(horizontalAlignment = Alignment.End) {
            StatusPill(
                text = group.exitSummary.label,
                tone = exitTone,
                modifier = Modifier.widthIn(max = 152.dp),
            )
            if (countText.isNotEmpty()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    countText,
                    style = WispType.caption,
                    color = c.mid,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.width(4.dp))
        Chevron()
    }
}

@Composable
private fun FlatConnectionRow(
    conn: ConnectionUi,
    labels: Map<String, String>,
    config: WispConfig?,
    muted: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalWispColors.current
    val exit = remember(config, conn) { recordedExit(config, conn) }
    val appSrc = remember(conn, labels) { appSourceText(conn, labels) }
    val exitTone = when {
        muted -> StatusTone.NEUTRAL
        exit.kind == 0 -> StatusTone.WARN
        exit.kind == 3 -> StatusTone.DANGER
        exit.kind == 1 -> StatusTone.ACCENT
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
                conn.destination,
                style = WispType.bodyStrong.copy(fontWeight = FontWeight.Medium),
                color = if (muted) c.mid else c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(appSrc, style = WispType.caption, color = if (muted) c.quiet else c.mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(10.dp))
        StatusPill(text = exit.label, tone = exitTone, modifier = Modifier.widthIn(max = 128.dp))
        Spacer(Modifier.width(4.dp))
        Chevron()
    }
}

/**
 * Streamlined connection detail sheet (PRD §3.9, §3.10):
 * Shows 4 core facts up front (source app, actual exit, human rule reason, traffic & duration)
 * and keeps low-level technical metadata collapsed on demand.
 */
@Composable
private fun FlowSheet(
    graph: AppGraph,
    config: WispConfig?,
    conn: ConnectionUi,
    controller: SheetController,
    onFilterApp: (String) -> Unit = {},
    onOpenApp: (String) -> Unit = {},
) {
    val c = LocalWispColors.current
    val activeList by graph.connections.allActive.collectAsStateWithLifecycle()
    val recentList by graph.connections.recentClosed.collectAsStateWithLifecycle()
    val state by graph.controller.state.collectAsStateWithLifecycle()
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val current = activeList.firstOrNull {
        it.id == conn.id && it.createdAtMs == conn.createdAtMs && state.runningProfileId == config?.id
    } ?: recentList.firstOrNull {
        it.id == conn.id && it.createdAtMs == conn.createdAtMs && state.runningProfileId == config?.id
    }
    if (current == null) {
        SheetHeader(title = "连接详情", subtitle = conn.destination, controller = controller)
        SheetHint("连接已移出当前会话")
        return
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(current.isActive) {
        while (current.isActive) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }

    val context = LocalContext.current
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val profileId = index.currentId ?: config?.id
    val scheme = state.appliedPolicy?.scheme ?: index.profiles.firstOrNull { it.id == profileId }?.scheme
    val activeMode = if (state.phase == ConnPhase.CONNECTED) (state.activeMode ?: state.mode) else state.mode
    val exit = remember(config, current) { recordedExit(config, current) }
    val route = exit.label
    val onePkg = singleAppPackage(current)
    val supportsAppRouting = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    var identityMap by remember { mutableStateOf<Map<String, AppIdentity>>(emptyMap()) }
    LaunchedEffect(current.packageNames) {
        identityMap = graph.appLabels.resolveIdentities(current.packageNames)
    }
    val labelMap = remember(identityMap) { identityMap.mapValues { it.value.label } }
    val customRuleSetNames = remember(policyState.customRuleSets) {
        policyState.customRuleSets.associate { it.id to it.name }
    }
    val beforeEdit = current.sessionGeneration < (state.policyGeneration(onePkg) ?: 0)
    val reason = remember(current, config, state.appliedPolicy, activeMode, labelMap, customRuleSetNames, beforeEdit) {
        if (beforeEdit) previousRuleReason(current)
        else translateRuleReason(current, config, state.appliedPolicy, activeMode, labelMap, customRuleSetNames)
    }
    val (configuredAppRaw, configuredAppScope) = remember(policyState, profileId, onePkg) {
        if (onePkg != null && profileId != null) policyState.effectiveAppPolicy(profileId, onePkg)
        else (null to null)
    }
    val draft = remember(current.destination) { ruleDraftForDestination(current.destination) }
    val rawDestHost = remember(current.destinationAddress) { TemporaryRules.extractHost(current.destinationAddress) }
    val isFakeDest = remember(rawDestHost) { rawDestHost != null && TemporaryRules.isFakeIpHost(rawDestHost) }
    val durationMs = if (current.isActive) {
        (now - current.createdAtMs).coerceAtLeast(0L)
    } else {
        (current.closedAtMs - current.createdAtMs).coerceAtLeast(0L)
    }

    var techExpanded by rememberSaveable(current.id) { mutableStateOf(false) }

    SheetHeader(
        title = current.destination,
        subtitle = if (current.isActive) null else "已结束 · ${formatTime(current.closedAtMs)}",
        controller = controller,
    )

    // Core 4 facts only: source app, actual exit, human hit reason, traffic + duration.
    SheetPanel {
        val appClick = if (onePkg != null && supportsAppRouting) ({ onOpenApp(onePkg) }) else null
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = WispRowMinHeight)
                .then(if (appClick != null) Modifier.rowPressFeedback(appClick) else Modifier)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onePkg != null) {
                AppIconBadge(icon = identityMap[onePkg]?.icon, size = 28.dp)
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(appSourceText(current, labelMap), style = WispType.bodyStrong, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (onePkg != null && supportsAppRouting) {
                    Spacer(Modifier.height(2.dp))
                    val prefix = when (configuredAppScope) {
                        PolicyScope.GLOBAL -> "通用分流"
                        PolicyScope.PROFILE -> "当前分流"
                        null -> "应用分流"
                    }
                    Text(
                        "$prefix · ${appPolicyDisplayLabel(config, configuredAppRaw, scheme, onePkg)}",
                        style = WispType.caption,
                        color = if (configuredAppRaw != null) c.accent else c.mid,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (appClick != null) {
                Spacer(Modifier.width(6.dp))
                Text("调整", style = WispType.value, color = c.accent)
                Spacer(Modifier.width(2.dp))
                Chevron()
            }
        }
        InsetDivider(16.dp)
        val exitTone = when (exit.kind) {
            0 -> StatusTone.WARN
            1 -> StatusTone.ACCENT
            3 -> StatusTone.DANGER
            else -> StatusTone.NEUTRAL
        }
        SheetRow(
            title = "实际出口",
            trailing = { StatusPill(route, exitTone) },
        )
        InsetDivider(16.dp)
        SheetRow(title = "命中原因", value = reason.summary)
        InsetDivider(16.dp)
        SheetRow(
            title = "流量与时长",
            value = "↑ ${formatBytes(current.upload)}  ↓ ${formatBytes(current.download)}\n${formatDurationHms(durationMs)}",
        )
    }

    // Target-level exceptions (distinct from whole-app policy above).
    run {
        val runProfileId = state.runningProfileId ?: profileId
        val domainHost = current.domain.trim().takeIf { it.isNotEmpty() && parseIpAddress(it) == null && !TemporaryRules.isFakeIpHost(it) }
        val ipHost = rawDestHost?.takeIf { parseIpAddress(it) != null && !TemporaryRules.isFakeIpHost(it) }
        var hostKind by remember(current.id, domainHost, ipHost) { mutableIntStateOf(if (domainHost != null) 0 else 1) }
        val chosenHost = if (hostKind == 0 && domainHost != null) domainHost else (ipHost ?: domainHost)
        val chosenExact = chosenHost?.let { h ->
            if (parseIpAddress(h) != null) {
                val b = parseIpAddress(h)!!
                val ipStr = runCatching { java.net.InetAddress.getByAddress(b).hostAddress }.getOrNull()
                if (b.size == 4) "$ipStr/32" else "$ipStr/128"
            } else h.lowercase().removeSuffix(".")
        }
        val isLiveRule = state.phase == ConnPhase.CONNECTED && (state.activeMode ?: state.mode) == ProxyMode.RULE
        if (isLiveRule && chosenHost != null) {
            GroupTitle("仅对此目标", horizontal = 4.dp, top = 14.dp, bottom = 6.dp)
            if (domainHost != null && ipHost != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                    ChoiceChip(text = "精确域名", selected = hostKind == 0, onClick = { hostKind = 0 })
                    ChoiceChip(text = "精确 IP", selected = hostKind == 1, onClick = { hostKind = 1 })
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    Targets.DIRECT to "临时直连",
                    PolicyTargets.PROXY to "临时代理",
                    Targets.REJECT to "临时拒绝",
                ).forEach { (tgt, label) ->
                    ChoiceChip(
                        text = label,
                        selected = false,
                        onClick = {
                            if (runProfileId != null) {
                                controller.replace(SheetSpec("temp-new-${current.id}-$tgt") { ctl ->
                                    TemporaryExceptionSheet(
                                        graph = graph,
                                        profileId = runProfileId,
                                        config = config,
                                        hostValue = chosenHost,
                                        initialTarget = tgt,
                                        actualRouteLabel = route,
                                        controller = ctl,
                                    )
                                })
                            }
                        },
                    )
                }
            }
            if (runProfileId != null && chosenExact != null) {
                Spacer(Modifier.height(6.dp))
                TemporaryRuleListPanel(graph, runProfileId, config, onlyValue = chosenExact, showTitle = false)
            }
        }
    }

    // Secondary actions strip
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        var copied by remember { mutableStateOf(false) }
        LaunchedEffect(copied) {
            if (copied) {
                delay(1_500)
                copied = false
            }
        }
        RowAction(if (copied) "已复制" else "复制目标", {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (runCatching { clipboard?.setPrimaryClip(ClipData.newPlainText("target", current.destination)) }.isSuccess) {
                copied = true
            }
        })
        if (onePkg != null) {
            Spacer(Modifier.width(16.dp))
            RowAction("只看此应用", {
                onFilterApp(onePkg)
                controller.closeToPage()
            })
        }
        Spacer(Modifier.weight(1f))
        RowAction(
            "新建规则",
            {
                if (draft != null && profileId != null) {
                    controller.replace(SheetSpec("rule-from-conn-${current.id}") { ctl ->
                        PersonalRuleSheet(
                            graph = graph,
                            profileId = profileId,
                            config = config,
                            controller = ctl,
                            prefill = draft,
                            fromConnection = true,
                        )
                    })
                }
            },
            enabled = draft != null && profileId != null,
        )
    }

    // Expandable technical details (collapsed by default)
    Spacer(Modifier.height(8.dp))
    SheetPanel {
        SheetRow(
            title = "技术详情",
            trailing = {
                Icon(
                    if (techExpanded) WispIcons.ChevronUp else WispIcons.ChevronDown,
                    contentDescription = if (techExpanded) "收起技术详情" else "展开技术详情",
                    tint = c.mid,
                    modifier = Modifier.size(16.dp),
                )
            },
            onClick = { techExpanded = !techExpanded },
        )
        if (techExpanded) {
            val networkLine = listOf(current.network, current.protocol)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
                .ifBlank { "未知" }
            InsetDivider(16.dp)
            SheetRow(title = "网络与协议", value = networkLine)
            if (current.chain.isNotEmpty()) {
                InsetDivider(16.dp)
                SheetRow(
                    title = "出站链",
                    value = current.chain.joinToString(" → ") { tag -> config?.let { kernelTargetName(it, tag) } ?: tag },
                )
            }
            if (current.rule.isNotBlank() && current.rule != "未知") {
                InsetDivider(16.dp)
                SheetRow(title = "原始规则", value = current.rule)
            }
            InsetDivider(16.dp)
            SheetRow(
                title = "目标地址",
                value = current.destinationAddress.ifBlank { current.destination },
                subtitle = when {
                    current.domain.isNotBlank() && isFakeDest -> "Fake-IP 映射，真实域名：${current.domain}"
                    isFakeDest -> "Fake-IP 虚拟地址"
                    else -> null
                },
            )
            InsetDivider(16.dp)
            SheetRow(title = "源地址", value = current.source.ifBlank { "未知" })
            InsetDivider(16.dp)
            SheetRow(title = "开始时间", value = formatTime(current.createdAtMs))
            if (current.packageNames.isNotEmpty()) {
                InsetDivider(16.dp)
                SheetRow(title = "包名", value = current.packageNames.joinToString("、"))
            }
            InsetDivider(16.dp)
            SheetRow(title = "连接 ID", value = current.id, titleColor = c.mid)
        }
    }

    if (current.isActive) {
        Spacer(Modifier.height(10.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(c.redBg)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClick = {
                        graph.controller.closeConnection(current.id)
                        controller.close()
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text("关闭连接", style = WispType.bodyStrong.copy(fontWeight = FontWeight.SemiBold), color = c.red)
        }
    }
}

@Composable
private fun HintText(text: String) {
    val c = LocalWispColors.current
    Text(
        text,
        style = WispType.label,
        color = c.mid,
        lineHeight = 22.sp,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
    )
}

/** Virtualized logs page using [WispLazyPage] so up to 2,000 log lines scroll effortlessly. */
@Composable
private fun LogsScreen(graph: AppGraph, onBack: () -> Unit) {
    val c = LocalWispColors.current
    val logs by graph.logStore.lines.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var levelFilter by remember { mutableStateOf<Int?>(LogStore.LEVEL_INFO) }
    var keyword by remember { mutableStateOf("") }
    var privacyAction by remember { mutableStateOf<String?>(null) }
    var pendingSaveText by remember { mutableStateOf<String?>(null) }
    var logError by remember { mutableStateOf<String?>(null) }

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val text = pendingSaveText
        pendingSaveText = null
        if (uri != null && text != null) {
            scope.launch {
                val ok = writeTextToUri(context, uri, text)
                if (!ok) logError = "写入日志文件失败"
            }
        }
    }

    val filteredReversed = remember(logs, levelFilter, keyword) {
        val kw = keyword.trim()
        logs.filter { line ->
            (levelFilter == null || line.level <= levelFilter!!) &&
                (kw.isEmpty() || line.message.contains(kw, ignoreCase = true))
        }.asReversed()
    }

    WispLazyPage(
        title = "日志",
        onBack = onBack,
    ) {
        item(key = "log-controls") {
            logError?.let { msg ->
                Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                    IssueRow(text = msg, actionLabel = "知道了", onAction = { logError = null })
                }
            }
            WispSearchField(
                value = keyword,
                onValueChange = { keyword = it },
                placeholder = "按关键词筛选日志",
                modifier = Modifier.padding(bottom = 8.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val filters = listOf<Pair<String, Int?>>(
                    "全部" to null,
                    "常规" to LogStore.LEVEL_INFO,
                    "警告" to LogStore.LEVEL_WARN,
                    "错误" to LogStore.LEVEL_ERROR,
                )
                filters.forEach { (label, value) ->
                    ChoiceChip(
                        text = label,
                        selected = levelFilter == value,
                        onClick = { levelFilter = value },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RowAction("清空", { graph.controller.clearLogs() }, enabled = logs.isNotEmpty())
                Spacer(Modifier.weight(1f))
                RowAction("保存文本", { privacyAction = "save" }, enabled = filteredReversed.isNotEmpty())
                Spacer(Modifier.width(16.dp))
                RowAction("分享", { privacyAction = "share" }, enabled = filteredReversed.isNotEmpty())
            }
            Text(
                "${filteredReversed.size} 条 · 最新在前",
                style = WispType.caption,
                color = c.mid,
                modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
            )
        }

        if (filteredReversed.isEmpty()) {
            item(key = "log-empty") {
                HintText(if (logs.isEmpty()) "暂无日志" else "没有匹配的日志")
            }
        } else {
            val totalFiltered = filteredReversed.size
            itemsIndexed(
                filteredReversed,
                key = { idx, line -> "${line.timestampMs}-${totalFiltered - idx}-${line.message.hashCode()}" },
            ) { i, line ->
                GroupedCardRow(index = i, count = totalFiltered, dividerStart = 14.dp) {
                    LogRow(line)
                }
            }
        }
    }

    privacyAction?.let { action ->
        WispAlert(
            title = "隐私提示",
            message = "日志可能包含访问域名与节点地址，请仅分享给可信对象",
            confirmText = if (action == "save") "继续保存" else "继续分享",
            onConfirm = {
                val text = graph.logStore.exportText(levelFilter, keyword)
                privacyAction = null
                if (action == "save") {
                    pendingSaveText = text
                    runCatching { saveLauncher.launch("wisp-log.txt") }
                } else {
                    scope.launch {
                        val ok = shareTextFile(context, graph.repository.exportsDir(), "wisp-log.txt", text, "text/plain")
                        if (!ok) logError = "分享日志失败"
                    }
                }
            },
            onDismiss = { privacyAction = null },
        )
    }
}

@Composable
private fun LogRow(line: LogLine) {
    val c = LocalWispColors.current
    val lvlColor = when (line.level) {
        LogStore.LEVEL_ERROR -> c.red
        LogStore.LEVEL_WARN -> c.warn
        else -> c.mid
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp)) {
        Text(
            "${formatTime(line.timestampMs)} · ${com.wisp.app.corebridge.logLevelName(line.level).uppercase()}",
            style = WispType.caption,
            color = lvlColor,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            line.message,
            style = WispType.mono,
            color = c.ink,
        )
    }
}
