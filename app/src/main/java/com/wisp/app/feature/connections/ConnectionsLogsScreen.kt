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
import androidx.compose.foundation.lazy.rememberLazyListState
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
import com.wisp.app.ui.AppRoute
import com.wisp.app.ui.Chevron
import com.wisp.app.ui.ChoiceChip
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.GroupedCardRow
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.IssueRow
import com.wisp.app.ui.LocalRouteNavigator
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.StatusDot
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
 * Unified Activity Workspace (`活动`, Tab 3 in Wisp 2.0):
 * - Three top-level segments in both connected and disconnected states: `连接` | `统计` | `日志`.
 * - Inline virtualized logs eliminate hidden log subpages and bottom-bar overlap.
 * - Live connections support `按应用 / 按流` view switch, outbound kind & Policy Group / Chain filter chips.
 */
@Composable
fun ConnectionsLogsScreen(
    graph: AppGraph,
    state: RunState,
    sheets: SheetController,
    topSection: Int, // 0 连接, 1 统计, 2 日志
    onSelectTopSection: (Int) -> Unit,
) {
    ActivityLazyPage(
        graph = graph,
        state = state,
        sheets = sheets,
        topSection = topSection,
        onSelectTopSection = onSelectTopSection,
    )
}

@Composable
private fun ActivityLazyPage(
    graph: AppGraph,
    state: RunState,
    sheets: SheetController,
    topSection: Int,
    onSelectTopSection: (Int) -> Unit,
) {
    val c = LocalWispColors.current
    val nav = LocalRouteNavigator.current
    val live = state.phase == ConnPhase.CONNECTED
    val supportsAppView = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
    var connSubMode by rememberSaveable { mutableIntStateOf(if (supportsAppView) 0 else 1) } // 0 按应用, 1 按流
    if (!supportsAppView && connSubMode == 0) connSubMode = 1

    val connListState = rememberLazyListState()
    val dnsListState = rememberLazyListState()
    val statsListState = rememberLazyListState()
    val logListState = rememberLazyListState()
    val logsState = if (topSection == 3) rememberLogsHostState(graph) else null
    val dnsLogLines by if (topSection == 1) {
        graph.logStore.lines.collectAsStateWithLifecycle()
    } else {
        remember { mutableStateOf(emptyList()) }
    }
    val dnsScope = rememberCoroutineScope()
    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = com.wisp.app.data.AppSettings())
    var dnsQuery by rememberSaveable { mutableStateOf("") }
    var dnsKindFilterName by rememberSaveable { mutableStateOf<String?>(null) }
    val dnsKindFilter = remember(dnsKindFilterName) {
        dnsKindFilterName?.let { name -> DnsRouteKind.entries.firstOrNull { it.name == name } }
    }
    val config by graph.repository.currentConfig.collectAsStateWithLifecycle()
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val tempItems by graph.temporaryRuleStore.items.collectAsStateWithLifecycle()
    val rawCfg = config?.takeIf { it.id == state.runningProfileId }
    val cfg = remember(rawCfg, state.activeAttachedNodes, state.activeCustomGroups, state.activeProxyChains) {
        rawCfg?.let {
            com.wisp.core.policy.ProxyChainResolver.injectOutbounds(
                com.wisp.core.policy.CustomGroupResolver.injectOutbounds(
                    com.wisp.core.policy.AttachedNodeResolver.injectOutbounds(it, state.activeAttachedNodes),
                    state.activeCustomGroups,
                ),
                state.activeProxyChains,
            )
        }
    }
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
    var policyTagFilter by rememberSaveable(state.runningProfileId) { mutableStateOf<String?>(null) }
    var onlyPackage by rememberSaveable(state.runningProfileId) { mutableStateOf<String?>(null) }
    var onlyAfterEdit by rememberSaveable(state.runningProfileId) { mutableStateOf(false) }
    var searchOpen by rememberSaveable(state.runningProfileId) { mutableStateOf(false) }
    var filterOpen by rememberSaveable(state.runningProfileId) { mutableStateOf(false) }
    var recentExpanded by rememberSaveable(state.runningProfileId) { mutableStateOf(false) }

    val hasSessionPolicyEdit = state.rulesAppliedGen != null || state.appPolicyAppliedGen.isNotEmpty()
    val effectiveOnlyAfterEdit = connSubMode == 1 && onlyAfterEdit && hasSessionPolicyEdit
    val filterState = remember(query, kindFilter, onlyPackage, effectiveOnlyAfterEdit, policyTagFilter) {
        ConnectionFilterState(
            query = query,
            kind = kindFilter,
            onlyPackage = onlyPackage,
            onlyAfterEdit = effectiveOnlyAfterEdit,
            policyTag = if (connSubMode == 1) policyTagFilter else null,
        )
    }
    val editGenFor: (ConnectionUi) -> Int? = remember(state.rulesAppliedGen, state.appPolicyAppliedGen) {
        { conn -> state.policyGeneration(singleAppPackage(conn)) }
    }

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
                    onlyAfterEdit = false
                    connSubMode = 1
                    onSelectTopSection(0)
                    query = ""
                    kindFilter = 0
                    policyTagFilter = null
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
        if (nav != null) {
            nav.push(AppRoute.AppInspector(pkg))
        } else {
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

    // Active policy groups / proxy chains present in live flows for 1-tap Surge-style filtering
    val activePolicyTags = remember(allActive, recentClosed, policyState.customGroups, policyState.proxyChains) {
        val known = LinkedHashMap<String, String>()
        policyState.customGroups.filter { it.enabled }.forEach { known[it.id] = it.name }
        policyState.proxyChains.filter { it.enabled }.forEach { known[it.id] = it.name }
        if (known.isEmpty()) emptyList()
        else {
            val seen = LinkedHashSet<String>()
            (allActive + recentClosed).forEach { conn ->
                if (conn.outbound in known) seen.add(conn.outbound)
                conn.chain.forEach { tag -> if (tag in known) seen.add(tag) }
            }
            seen.map { it to (known[it] ?: it) }
        }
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

    val selection = remember(allActive, filterState, labels, cfg, editGenFor) {
        ActiveSelection(filterConnections(
            allActive, filterState, labels,
            kindOf = { outboundKind(cfg, it) },
            exitLabel = { resolveOutboundName(cfg, it) },
            editGenerationFor = editGenFor,
        ))
    }
    val filteredRecent = remember(recentClosed, filterState, labels, cfg, editGenFor) {
        filterConnections(
            recentClosed, filterState, labels,
            kindOf = { outboundKind(cfg, it) },
            exitLabel = { resolveOutboundName(cfg, it) },
            editGenerationFor = editGenFor,
        )
    }

    val s = com.wisp.app.ui.LocalAppStrings.current
    val hasAnyContent = if (connSubMode == 0) orderedGroups.isNotEmpty() else (allActive.isNotEmpty() || recentClosed.isNotEmpty())
    val headerLabel = if (connSubMode == 0) {
        val appCount = orderedGroups.count { it.kind == AppBucketKind.SINGLE_APP }
        val shownAppCount = singleApps.size
        when {
            orderedGroups.isEmpty() -> s.tr("按应用", "By App")
            !filterState.isActive -> if (appCount > 0) s.tr("应用 $appCount", "Apps ($appCount)") else s.tr("其他来源", "Other")
            else -> s.tr("应用 $shownAppCount/$appCount", "Apps ($shownAppCount/$appCount)")
        }
    } else {
        s.tr("活动流", "Active Flows") + when {
            allActive.isEmpty() -> ""
            selection.matches.size == allActive.size -> " ${allActive.size}"
            else -> " ${selection.matches.size}/${allActive.size}"
        }
    }

    val verificationWatch by graph.controller.verificationTracker.watch.collectAsStateWithLifecycle()
    val verificationSummary = remember(verificationWatch, allActive, recentClosed, cfg, profileId) {
        val watch = verificationWatch?.takeIf { it.profileId == profileId } ?: return@remember null
        com.wisp.app.service.health.RoutingVerificationEvaluator.evaluate(watch, allActive, recentClosed, cfg)
    }

    val dnsRecords = remember(topSection, dnsLogLines, allActive, recentClosed, cfg) {
        if (topSection == 1) DnsInsightEngine.buildRecords(dnsLogLines, allActive + recentClosed, cfg)
        else emptyList()
    }

    val debugDns = settings.logLevel.equals("debug", true) || settings.logLevel.equals("trace", true)
    var confirmClearUsage by remember { mutableStateOf(false) }

    WispLazyPage(
        title = s.navActivity,
        listState = when (topSection) {
            1 -> dnsListState
            2 -> statsListState
            3 -> logListState
            else -> connListState
        },
        actions = {
            when (topSection) {
                0 -> if (live && supportsAppView) {
                    RowAction(s.tr("专项排查", "Inspect"), { openInspectorSheet(null) })
                }
                1 -> if (live) {
                    RowAction(
                        text = if (debugDns) s.tr("精简 DNS", "Brief DNS") else s.tr("完整 DNS", "Full DNS"),
                        color = if (debugDns) c.accent else c.mid,
                        onClick = {
                            val nextLvl = if (debugDns) "info" else "debug"
                            dnsScope.launch {
                                graph.settingsStore.setLogLevel(nextLvl)
                                graph.controller.reapplySettings()
                            }
                        },
                    )
                }
                2 -> RowAction(
                    text = s.tr("清空统计", "Clear Stats"),
                    color = c.mid,
                    onClick = { confirmClearUsage = true },
                )
            }
        },
    ) {
        item(key = "activity-top-segment") {
            WispSegment(
                options = listOf(s.tr("连接", "Live"), "DNS", s.tr("统计", "Stats"), s.tr("日志", "Logs")),
                selectedIndex = topSection.coerceIn(0, 3),
                onSelect = onSelectTopSection,
                modifier = Modifier.padding(bottom = 10.dp),
            )
        }

        if (topSection == 3) {
            logsState?.let { inlineLogsItems(it) }
            return@WispLazyPage
        }

        if (topSection == 2) {
            item(key = "traffic-analysis") {
                Column(Modifier.fillMaxWidth()) {
                    AppTrafficAnalysisSection(
                        graph = graph,
                        sheets = sheets,
                        onOpenAppRouting = { pkg -> if (profileId != null) openAppSheet(pkg) },
                    )
                }
            }
            return@WispLazyPage
        }

        if (topSection == 1) {
            inlineDnsInsightItems(
                records = dnsRecords,
                query = dnsQuery,
                onQueryChange = { dnsQuery = it },
                kindFilter = dnsKindFilter,
                onSelectKind = { dnsKindFilterName = it?.name },
                live = live,
                onInspectDomain = { domain ->
                    val pid = profileId ?: return@inlineDnsInsightItems
                    if (nav != null) {
                        nav.push(AppRoute.SiteDiagnosis(profileId = pid, initialHost = domain))
                    } else {
                        sheets.open(SheetSpec("dns-diag-$domain") { ctl ->
                            com.wisp.app.feature.settings.SiteDiagnosisSheet(
                                graph = graph,
                                profileId = pid,
                                initialHost = domain,
                                appPackage = null,
                                controller = ctl,
                            )
                        })
                    }
                },
            )
            return@WispLazyPage
        }

        if (!live) {
            item(key = "disconnected-connections") {
                Panel(padding = PaddingValues(0.dp)) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp)) {
                        Text(s.tr("连接后可实时查看应用流向", "Connect to inspect live app traffic"), style = WispType.bodyStrong, color = c.ink)
                        Spacer(Modifier.height(4.dp))
                        Text(s.tr("历史流量与内核日志可在上方切换查看", "Switch tabs above to view usage stats and core logs"), style = WispType.caption, color = c.mid)
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ChoiceChip(s.tr("查看统计", "View Stats"), selected = false, onClick = { onSelectTopSection(2) })
                            ChoiceChip(s.tr("查看日志", "View Logs"), selected = false, onClick = { onSelectTopSection(3) })
                        }
                    }
                }
            }
            return@WispLazyPage
        }

        item(key = "controls") {
            Column(Modifier.fillMaxWidth()) {
            if (supportsAppView) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ChoiceChip(s.tr("按应用", "By App"), selected = connSubMode == 0, onClick = { connSubMode = 0; onlyPackage = null; policyTagFilter = null })
                    ChoiceChip(s.tr("按流", "Streams"), selected = connSubMode == 1, onClick = { connSubMode = 1 })
                }
            }
            if (verificationSummary != null) {
                val summary = verificationSummary
                val tone = when (summary.status) {
                    com.wisp.app.service.health.VerificationStatus.VERIFIED,
                    com.wisp.app.service.health.VerificationStatus.WAITING -> StatusTone.ACCENT
                    com.wisp.app.service.health.VerificationStatus.STALE_REMAINING,
                    com.wisp.app.service.health.VerificationStatus.MISMATCHED -> StatusTone.WARN
                }
                val hasActionChip = summary.stalePreEdit.isNotEmpty() ||
                    summary.status == com.wisp.app.service.health.VerificationStatus.MISMATCHED ||
                    (summary.watch.kind == com.wisp.app.service.health.VerificationScopeKind.DOMAIN &&
                        summary.status == com.wisp.app.service.health.VerificationStatus.WAITING &&
                        profileId != null)
                Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            StatusDot(tone = tone, size = 7.dp)
                            Spacer(Modifier.width(9.dp))
                            Text(
                                text = summary.headline,
                                style = WispType.bodyStrong,
                                color = c.ink,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = if (summary.status == com.wisp.app.service.health.VerificationStatus.VERIFIED) s.tr("完成", "Done") else s.tr("关闭", "Dismiss"),
                                style = WispType.caption,
                                color = c.accent,
                                modifier = Modifier
                                    .clickable { graph.controller.verificationTracker.clear() }
                                    .padding(horizontal = 4.dp, vertical = 4.dp),
                            )
                        }
                        summary.detail?.let { det ->
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = det,
                                style = WispType.caption,
                                color = c.mid,
                                modifier = Modifier.padding(start = 16.dp),
                            )
                        }
                        if (hasActionChip) {
                            Spacer(Modifier.height(9.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (summary.stalePreEdit.isNotEmpty()) {
                                    ChoiceChip(
                                        text = s.tr("断开旧连接 ${summary.stalePreEdit.size}", "Close Old (${summary.stalePreEdit.size})"),
                                        selected = true,
                                        onClick = {
                                            graph.controller.closeConnections(summary.stalePreEdit, summary.watch.displayName)
                                        },
                                    )
                                }
                                if (summary.status == com.wisp.app.service.health.VerificationStatus.MISMATCHED) {
                                    ChoiceChip(
                                        text = s.tr("查看原因", "Why"),
                                        selected = false,
                                        onClick = {
                                            if (summary.watch.kind == com.wisp.app.service.health.VerificationScopeKind.APP) {
                                                openAppSheet(summary.watch.targetKey)
                                            } else if (profileId != null) {
                                                if (nav != null) {
                                                    nav.push(AppRoute.SiteDiagnosis(profileId, summary.watch.targetKey))
                                                } else {
                                                    sheets.open(SheetSpec("verify-diag-${summary.watch.targetKey}") { ctl ->
                                                        com.wisp.app.feature.settings.SiteDiagnosisSheet(
                                                            graph = graph,
                                                            profileId = profileId,
                                                            initialHost = summary.watch.targetKey,
                                                            appPackage = null,
                                                            controller = ctl,
                                                        )
                                                    })
                                                }
                                            }
                                        },
                                    )
                                } else if (summary.watch.kind == com.wisp.app.service.health.VerificationScopeKind.DOMAIN &&
                                    summary.status == com.wisp.app.service.health.VerificationStatus.WAITING &&
                                    profileId != null
                                ) {
                                    ChoiceChip(
                                        text = s.tr("立即实测", "Test Now"),
                                        selected = true,
                                        onClick = {
                                            if (nav != null) {
                                                nav.push(AppRoute.SiteDiagnosis(profileId, summary.watch.targetKey))
                                            } else {
                                                sheets.open(SheetSpec("verify-diag-${summary.watch.targetKey}") { ctl ->
                                                    com.wisp.app.feature.settings.SiteDiagnosisSheet(
                                                        graph = graph,
                                                        profileId = profileId,
                                                        initialHost = summary.watch.targetKey,
                                                        appPackage = null,
                                                        controller = ctl,
                                                    )
                                                })
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    headerLabel,
                    style = WispType.groupLabel,
                    color = c.mid,
                    modifier = Modifier.weight(1f).padding(start = 4.dp),
                )
                if (filterState.isActive) {
                    RowAction(s.tr("清除", "Clear"), onClick = {
                        query = ""
                        kindFilter = 0
                        policyTagFilter = null
                        onlyPackage = null
                        onlyAfterEdit = false
                        searchOpen = false
                        filterOpen = false
                    })
                }
                if (connSubMode == 1 && selection.matches.isNotEmpty()) {
                    RowAction(
                        text = if (filterState.isActive) s.tr("断开筛选", "Close Filtered") else s.tr("断开全部", "Close All"),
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
                if (hasAnyContent || kindFilter != 0 || policyTagFilter != null) {
                    IconTool(
                        WispIcons.Filter,
                        "按出口类型筛选",
                        onClick = { filterOpen = !filterOpen },
                        tint = if (filterOpen || kindFilter != 0 || policyTagFilter != null) c.accent else c.mid,
                    )
                }
            }
            if (frozen) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusPill(text = s.tr("已暂停刷新", "Paused"), tone = StatusTone.WARN)
                    Spacer(Modifier.weight(1f))
                    RowAction(s.tr("恢复实时", "Resume"), onClick = { snapshot = null })
                }
            }
            if (connSubMode == 1) {
                onlyPackage?.let { pkg ->
                    val label = labels[pkg] ?: pkg
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ChoiceChip(
                            text = s.tr("只看：$label ×", "Only: $label ×"),
                            selected = true,
                            onClick = { onlyPackage = null },
                        )
                        Spacer(Modifier.weight(1f))
                        if (supportsAppView) {
                            RowAction(s.tr("应用分流", "App Rule"), onClick = { openAppSheet(pkg) })
                        }
                    }
                }
            }
            if (searchOpen) {
                WispSearchField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = s.tr("应用名、包名、目标或出口", "App, package, host, or outbound"),
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            if (connSubMode == 1 && hasSessionPolicyEdit) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ChoiceChip(
                        text = if (effectiveOnlyAfterEdit) s.tr("仅看改后新连接 ✓", "After Edit Only ✓") else s.tr("仅看改后新连接", "After Edit Only"),
                        selected = effectiveOnlyAfterEdit,
                        onClick = { onlyAfterEdit = !onlyAfterEdit },
                    )
                }
            }
            if (filterOpen) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(0 to s.tr("全部", "All"), 1 to s.tr("代理", "Proxy"), 2 to s.tr("直连", "Direct"), 3 to s.tr("拒绝", "Reject")).forEach { (value, label) ->
                        ChoiceChip(
                            text = label,
                            selected = kindFilter == value && policyTagFilter == null,
                            onClick = { kindFilter = value; policyTagFilter = null },
                        )
                    }
                    if (connSubMode == 1) {
                        activePolicyTags.forEach { (tag, label) ->
                            ChoiceChip(
                                text = label,
                                selected = policyTagFilter == tag,
                                onClick = {
                                    policyTagFilter = if (policyTagFilter == tag) null else tag
                                    if (policyTagFilter != null) kindFilter = 0
                                },
                            )
                        }
                    }
                }
            }
            }
        }

        if (connSubMode == 0) {
            if (shownGroups.isEmpty()) {
                item(key = "app-empty") {
                    HintText(
                        when {
                            orderedGroups.isEmpty() && !filterState.isActive -> s.tr("暂无网络连接", "No network connections yet")
                            orderedGroups.isEmpty() -> s.tr("当前没有网络连接", "No active connections")
                            else -> s.tr("没有匹配的应用", "No matching apps")
                        },
                    )
                }
            } else {
                if (singleApps.isNotEmpty()) {
                    itemsIndexed(singleApps, key = { _, g -> g.key }) { idx, group ->
                        val pkg = group.packageName ?: return@itemsIndexed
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
                            GroupTitle(s.tr("其他来源", "Other Sources"), horizontal = 4.dp, top = 14.dp, bottom = 6.dp)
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
                recentExpanded = recentExpanded,
                onToggleRecent = { recentExpanded = !recentExpanded },
                editGenFor = editGenFor,
                onOpenFlow = ::openFlowSheet,
            )
        }
    }

    confirmCloseBatch?.let { targets ->
        val title = if (filterState.isActive) s.tr("断开筛选中的连接", "Close Filtered Connections") else s.tr("断开全部活动连接", "Close All Active Connections")
        WispAlert(
            title = title,
            message = if (frozen) s.tr("仅断开暂停时选中的 ${targets.size} 条连接，不影响新连接。", "Closes only the ${targets.size} paused connections without affecting new ones.") else s.tr("将断开 ${targets.size} 条连接。应用可按最新规则重新连接。", "Closes ${targets.size} connections. Apps will reconnect using current rules."),
            confirmText = s.tr("立即断开", "Close"),
            danger = true,
            onConfirm = {
                confirmCloseBatch = null
                snapshot = null
                graph.controller.closeConnections(targets)
            },
            onDismiss = { confirmCloseBatch = null },
        )
    }

    if (confirmClearUsage) {
        WispAlert(
            title = s.tr("清空流量统计", "Clear Usage Statistics"),
            message = s.tr("将清除本地保存的今日、本周和本月设备及应用流量汇总，操作不可撤销", "Clears local daily, weekly, and monthly device and app usage summaries. This cannot be undone."),
            confirmText = s.tr("清空", "Clear"),
            danger = true,
            onConfirm = {
                confirmClearUsage = false
                graph.controller.clearUsage()
            },
            onDismiss = { confirmClearUsage = false },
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
    recentExpanded: Boolean,
    onToggleRecent: () -> Unit,
    editGenFor: (ConnectionUi) -> Int?,
    onOpenFlow: (ConnectionUi) -> Unit,
) {
    if (shown.isEmpty() && filteredRecent.isEmpty()) {
        item(key = "flat-empty") {
            val s = com.wisp.app.ui.LocalAppStrings.current
            HintText(
                when {
                    filterState.onlyAfterEdit -> s.tr("等待规则调整后的新连接", "Waiting for new connections after rule edit")
                    recentTotal == 0 && !filterState.isActive -> s.tr("暂无活动连接", "No active connections")
                    else -> s.tr("没有匹配的活动连接", "No matching connections")
                },
            )
        }
        return
    }
    if (shown.isNotEmpty()) {
        if (activeTotal > shown.size) {
            item(key = "flat-cap-hint") {
                val c = LocalWispColors.current
                val s = com.wisp.app.ui.LocalAppStrings.current
                Text(
                    s.tr("仅显示最近 ${shown.size} 条，共 $activeTotal 条", "Showing latest ${shown.size} of $activeTotal"),
                    style = WispType.caption,
                    color = c.mid,
                    modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                )
            }
        }
        itemsIndexed(shown, key = { i, conn -> "a-${conn.id}-${conn.createdAtMs}-$i" }) { i, conn ->
            GroupedCardRow(index = i, count = shown.size, dividerStart = 16.dp) {
                FlatConnectionRow(conn, labels, config, muted = false, editGen = editGenFor(conn), onClick = { onOpenFlow(conn) })
            }
        }
    }
    if (filteredRecent.isNotEmpty()) {
        val showRecentList = shown.isEmpty() || recentExpanded || filterState.isActive
        item(key = "flat-recent-header") {
            val s = com.wisp.app.ui.LocalAppStrings.current
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = if (shown.isNotEmpty()) 12.dp else 4.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GroupTitle(s.tr("最近结束 ${filteredRecent.size}", "Recently Closed (${filteredRecent.size})"), horizontal = 4.dp, top = 0.dp, bottom = 0.dp, modifier = Modifier.weight(1f))
                if (shown.isNotEmpty() && !filterState.isActive) {
                    RowAction(if (recentExpanded) s.tr("收起", "Collapse") else s.tr("展开", "Expand"), onClick = onToggleRecent)
                }
            }
        }
        if (showRecentList) {
            itemsIndexed(filteredRecent, key = { i, conn -> "r-${conn.id}-${conn.createdAtMs}-$i" }) { i, conn ->
                GroupedCardRow(index = i, count = filteredRecent.size, dividerStart = 16.dp) {
                    FlatConnectionRow(conn, labels, config, muted = true, editGen = editGenFor(conn), onClick = { onOpenFlow(conn) })
                }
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
    val s = com.wisp.app.ui.LocalAppStrings.current
    val hasIssue = verification?.hasAnomaly == true
    val countText = when {
        group.activeCount > 0 -> s.tr("${group.activeCount} 活动", "${group.activeCount} active")
        group.recentCount > 0 -> s.tr("最近 ${group.recentCount}", "${group.recentCount} recent")
        else -> ""
    }
    val subLine: Pair<String, Color>? = when {
        tempRule != null -> {
            val rem = TemporaryRules.formatRemaining(tempRule.expiresAtMs, System.currentTimeMillis())
            s.tr("临时${TemporaryRules.targetLabel(tempRule.target)} · $rem", "Temp ${TemporaryRules.targetLabel(tempRule.target)} · $rem") to if (tempRule.target == Targets.DIRECT) c.success else c.accent
        }
        hasIssue -> (verification?.issue?.reason ?: s.tr("规则异常", "Rule anomaly")) to c.warn
        group.configuredPolicyRaw != null -> {
            val label = appPolicyDisplayLabel(config, group.configuredPolicyRaw, scheme, group.packageName)
            val prefix = if (policyScope == PolicyScope.GLOBAL) s.tr("通用", "Global") else s.tr("当前", "Profile")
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
    editGen: Int? = null,
    onClick: () -> Unit,
) {
    val c = LocalWispColors.current
    val exit = remember(config, conn) { recordedExit(config, conn) }
    val appSrc = remember(conn, labels) { appSourceText(conn, labels) }
    val genSuffix = when {
        editGen == null -> ""
        conn.sessionGeneration >= editGen -> " · 改后"
        else -> " · 改前"
    }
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
            Text(
                "$appSrc$genSuffix",
                style = WispType.caption,
                color = if (editGen != null && conn.sessionGeneration >= editGen && !muted) c.accent else if (muted) c.quiet else c.mid,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(10.dp))
        StatusPill(text = exit.label, tone = exitTone, modifier = Modifier.widthIn(max = 128.dp))
        Spacer(Modifier.width(4.dp))
        Chevron()
    }
}

@Composable
internal fun HintText(text: String) {
    val c = LocalWispColors.current
    Text(
        text,
        style = WispType.label,
        color = c.mid,
        lineHeight = 22.sp,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
    )
}
