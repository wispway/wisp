package com.wisp.app.feature.proxy

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.service.ConnPhase
import com.wisp.app.data.ServiceProbeRoute
import com.wisp.app.data.resolveServiceProbe
import com.wisp.core.policy.PolicyTargets
import kotlinx.coroutines.CancellationException
import com.wisp.app.ui.ChoiceChip
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LaterButton
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.ToggleRow
import com.wisp.app.ui.WispDraggableReorderPanel
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispSearchField
import com.wisp.app.ui.WispTextField
import com.wisp.app.ui.WispToggle
import com.wisp.app.ui.WispType
import com.wisp.app.ui.Pressable
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.AttachedNodeResolution
import com.wisp.core.policy.BundledServiceCatalog
import com.wisp.core.policy.SERVICE_FOLLOW
import com.wisp.core.policy.ServiceDefinition
import com.wisp.core.policy.ServicePolicy
import com.wisp.core.policy.ServiceProbeStatus
import com.wisp.core.policy.ServiceRuleResolver
import kotlinx.coroutines.launch

/** Temporary routing-direction filter for `分流 → 服务` (v2.2.1). */
enum class ServiceRouteFilter(val key: String, val label: String) {
    ALL("all", "全部方向"),
    PROXY("proxy", "走代理"),
    DIRECT("direct", "走直连"),
    REJECT("reject", "已拒绝"),
    FOLLOW("follow", "跟随规则");

    companion object {
        fun fromKey(key: String?): ServiceRouteFilter =
            entries.firstOrNull { it.key == key } ?: ALL
    }
}

fun matchesServiceRouteFilter(policy: ServicePolicy?, filter: ServiceRouteFilter): Boolean = when (filter) {
    ServiceRouteFilter.ALL -> true
    ServiceRouteFilter.FOLLOW -> policy == null || !policy.isActive
    ServiceRouteFilter.DIRECT -> policy?.isActive == true && policy.target == Targets.DIRECT
    ServiceRouteFilter.REJECT -> policy?.isActive == true && policy.target == Targets.REJECT
    ServiceRouteFilter.PROXY -> policy?.isActive == true &&
        policy.target != Targets.DIRECT &&
        policy.target != Targets.REJECT
}

/**
 * Service-Level Routing Center rendered under `分流 → 服务` (v2.2.1):
 * - Chip row pairs quick scopes (`全部 / 自定义 / 已钉选`) with right-aligned `[Filter]` (temporary)
 *   and `[Edit]` (persistent drag-reorder + visibility).
 */
@Composable
fun ServicesSection(
    graph: AppGraph,
    config: WispConfig,
    profileId: String,
    settings: com.wisp.app.data.AppSettings,
    sheets: SheetController,
) {
    val c = LocalWispColors.current
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val policyDataState by graph.policyDataUpdater.state.collectAsStateWithLifecycle()
    val catalog = remember(policyDataState.version, policyDataState.servicesCount) {
        BundledServiceCatalog.data
    }
    val attachedRefs = policyState.policyFor(profileId).attachedNodes
    val services = remember(policyState.servicePolicies, policyState.profileServices, profileId) {
        policyState.servicePoliciesFor(profileId)
    }
    val customCount = remember(services) { services.values.count { it.isActive } }
    val pinnedCount = remember(services) { services.values.count { it.pinnedOnHome } }
    val defaultCategories = remember(catalog) { catalog.categories() }
    val orderedCategories = remember(defaultCategories, settings.serviceCategoryOrder) {
        com.wisp.app.data.AppSettings.normalizeOrder(settings.serviceCategoryOrder, defaultCategories)
    }

    var query by rememberSaveable(profileId) { mutableStateOf("") }
    var filterMode by rememberSaveable(profileId) { mutableIntStateOf(0) } // 0 全部, 1 自定义, 2 已钉选
    var routeFilterKey by rememberSaveable(profileId) { mutableStateOf(ServiceRouteFilter.ALL.key) }
    var filterCategory by rememberSaveable(profileId) { mutableStateOf<String?>(null) }

    val routeFilter = ServiceRouteFilter.fromKey(routeFilterKey)
    val effectiveFilterCategory = filterCategory?.takeIf { it in orderedCategories }
    val hasTempFilter = routeFilter != ServiceRouteFilter.ALL || effectiveFilterCategory != null
    val hasCustomDisplay = settings.hiddenServiceCategories.isNotEmpty() ||
        settings.hiddenServiceIds.isNotEmpty() ||
        (settings.serviceCategoryOrder.isNotEmpty() && orderedCategories != defaultCategories)

    val s = com.wisp.app.ui.LocalAppStrings.current
    Column(Modifier.fillMaxWidth()) {
        WispSearchField(
            value = query,
            onValueChange = { query = it },
            placeholder = s.tr("搜索服务名称或域名", "Search service or domain"),
            modifier = Modifier.padding(bottom = 8.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = if (hasTempFilter) 8.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ChoiceChip(s.tr("全部", "All"), selected = filterMode == 0, onClick = { filterMode = 0 })
                ChoiceChip(
                    text = if (customCount > 0) s.tr("自定义 $customCount", "Custom $customCount") else s.tr("自定义", "Custom"),
                    selected = filterMode == 1,
                    onClick = { filterMode = 1 },
                )
                if (pinnedCount > 0 || filterMode == 2) {
                    ChoiceChip(
                        text = s.tr("已钉选 $pinnedCount", "Pinned $pinnedCount"),
                        selected = filterMode == 2,
                        onClick = { filterMode = 2 },
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ServiceToolIconButton(
                    icon = WispIcons.Filter,
                    contentDescription = s.tr("筛选服务", "Filter services"),
                    active = hasTempFilter,
                    onClick = {
                        sheets.open(SheetSpec("service-filter") { ctl ->
                            ServiceFilterSheet(
                                categories = orderedCategories,
                                selectedRoute = routeFilter,
                                selectedCategory = effectiveFilterCategory,
                                onApply = { nextRoute, nextCategory ->
                                    routeFilterKey = nextRoute.key
                                    filterCategory = nextCategory
                                    ctl.close()
                                },
                                controller = ctl,
                            )
                        })
                    },
                )
                ServiceToolIconButton(
                    icon = WispIcons.Edit,
                    contentDescription = s.tr("编辑显示服务", "Manage visible services"),
                    active = hasCustomDisplay,
                    onClick = {
                        sheets.open(SheetSpec("service-visibility") { ctl ->
                            ServiceVisibilitySheet(
                                graph = graph,
                                settings = settings,
                                controller = ctl,
                            )
                        })
                    },
                )
            }
        }
        if (hasTempFilter) {
            val parts = buildList {
                if (routeFilter != ServiceRouteFilter.ALL) add(routeFilter.label)
                if (effectiveFilterCategory != null) add(effectiveFilterCategory)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.focus)
                    .padding(start = 12.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = s.tr("筛选：${parts.joinToString(" · ")}", "Filter: ${parts.joinToString(" · ")}"),
                    style = WispType.caption.copy(fontWeight = FontWeight.Medium),
                    color = c.accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                RowAction(
                    text = s.tr("清除", "Clear"),
                    color = c.accent,
                    onClick = {
                        routeFilterKey = ServiceRouteFilter.ALL.key
                        filterCategory = null
                    },
                )
            }
        }
        val q = query.trim().lowercase()
        var shownAny = false
        orderedCategories.forEach { cat ->
            if (effectiveFilterCategory != null && cat != effectiveFilterCategory) return@forEach
            if (q.isEmpty() && filterMode == 0 && !hasTempFilter && cat in settings.hiddenServiceCategories) return@forEach
            val items = catalog.inCategory(cat).filter { def ->
                val sp = services[def.id]
                val passVisibility = q.isNotEmpty() || filterMode != 0 || hasTempFilter || def.id !in settings.hiddenServiceIds
                val passMode = when (filterMode) {
                    1 -> sp?.isActive == true
                    2 -> sp?.pinnedOnHome == true
                    else -> true
                }
                val passRoute = matchesServiceRouteFilter(sp, routeFilter)
                val passQuery = q.isEmpty() ||
                    def.name.lowercase().contains(q) ||
                    def.id.lowercase().contains(q) ||
                    def.domainSuffixes.any { it.contains(q) } ||
                    def.domains.any { it.contains(q) }
                passVisibility && passMode && passRoute && passQuery
            }
            if (items.isEmpty()) return@forEach
            shownAny = true
            GroupTitle(cat, top = 6.dp, bottom = 7.dp)
            Column(
                verticalArrangement = Arrangement.spacedBy(9.dp),
                modifier = Modifier.padding(bottom = 12.dp),
            ) {
                items.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        pair.forEach { def ->
                            val sp = services[def.id]
                            val active = sp?.isActive == true
                            val pinned = sp?.pinnedOnHome == true
                            val targetText = if (active) {
                                policyTargetLabel(config, sp!!.target, attachedRefs, policyState.customGroups, policyState.proxyChains)
                            } else s.tr("跟随规则", "Follow rules")
                            val shape = RoundedCornerShape(15.dp)
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .clip(shape)
                                    .background(if (active) c.tileSelected else c.panel)
                                    .border(
                                        width = if (active) 1.dp else 0.5.dp,
                                        color = if (active) c.accent.copy(alpha = 0.34f) else c.cardBorder,
                                        shape = shape,
                                    )
                                    .rowPressFeedback(onClick = {
                                        sheets.open(SheetSpec("service-detail-${def.id}") { ctl ->
                                            ServiceDetailSheet(
                                                graph = graph,
                                                profileId = profileId,
                                                config = config,
                                                def = def,
                                                controller = ctl,
                                            )
                                        })
                                    })
                                    .padding(horizontal = 13.dp, vertical = 12.dp),
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = def.name,
                                            style = WispType.bodyStrong.copy(fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold),
                                            color = c.ink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (pinned) {
                                            Spacer(Modifier.width(4.dp))
                                            Icon(
                                                WispIcons.Pin,
                                                contentDescription = "已钉选",
                                                tint = c.accent,
                                                modifier = Modifier.size(12.dp),
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = targetText,
                                        style = WispType.caption.copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal),
                                        color = if (active) c.accent else c.mid,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        if (!shownAny) {
            val allHidden = q.isEmpty() && filterMode == 0 && !hasTempFilter &&
                (settings.hiddenServiceCategories.isNotEmpty() || settings.hiddenServiceIds.isNotEmpty())
            Panel(padding = PaddingValues(0.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        when {
                            allHidden -> s.tr("当前已隐藏所有服务分组", "All service categories are hidden")
                            hasTempFilter -> s.tr("当前筛选条件下暂无匹配服务", "No services match the current filter")
                            filterMode == 1 -> s.tr("暂未自定义任何服务分流", "No custom service routes yet")
                            filterMode == 2 -> s.tr("暂未钉选任何服务到首页", "No services pinned to Overview")
                            else -> s.tr("未找到匹配的服务", "No matching services")
                        },
                        style = WispType.label,
                        color = c.mid,
                        modifier = Modifier.weight(1f),
                    )
                    if (allHidden) {
                        RowAction(s.tr("编辑显示", "Customize"), onClick = {
                            sheets.open(SheetSpec("service-visibility") { ctl ->
                                ServiceVisibilitySheet(graph = graph, settings = settings, controller = ctl)
                            })
                        })
                    } else if (hasTempFilter) {
                        RowAction(s.tr("清除筛选", "Clear Filter"), onClick = {
                            routeFilterKey = ServiceRouteFilter.ALL.key
                            filterCategory = null
                        })
                    }
                }
            }
        }
    }
}

@Composable
private fun ServiceToolIconButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalWispColors.current
    val shape = CircleShape
    val bg = if (active) c.focus else c.track
    val fg = if (active) c.accent else c.mid
    Pressable(
        onClick = onClick,
        role = Role.Button,
        stateDescription = contentDescription,
        modifier = Modifier
            .size(34.dp)
            .clip(shape)
            .background(bg)
            .then(if (active) Modifier.border(0.5.dp, c.accent.copy(alpha = 0.28f), shape) else Modifier)
            .semantics { this.contentDescription = contentDescription },
    ) {
        Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
        }
    }
}

/**
 * Temporary Filter Sheet for `分流 → 服务` (v2.2.1):
 * Filters by routing target direction and/or quick-focuses a single service category without
 * altering persistent visibility settings.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ServiceFilterSheet(
    categories: List<String>,
    selectedRoute: ServiceRouteFilter,
    selectedCategory: String?,
    onApply: (ServiceRouteFilter, String?) -> Unit,
    controller: SheetController,
) {
    var route by remember(selectedRoute) { mutableStateOf(selectedRoute) }
    var category by remember(selectedCategory) { mutableStateOf(selectedCategory) }

    SheetHeader(title = "筛选服务", controller = controller)

    GroupTitle("路由方向", top = 0.dp, bottom = 6.dp)
    SheetPanel {
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ServiceRouteFilter.entries.forEach { option ->
                ChoiceChip(
                    text = option.label,
                    selected = route == option,
                    onClick = { route = option },
                )
            }
        }
    }

    GroupTitle("服务分组", top = 14.dp, bottom = 6.dp)
    SheetPanel {
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ChoiceChip(
                text = "全部分组",
                selected = category == null,
                onClick = { category = null },
            )
            categories.forEach { cat ->
                ChoiceChip(
                    text = cat,
                    selected = category == cat,
                    onClick = { category = if (category == cat) null else cat },
                )
            }
        }
    }

    PrimaryButton(
        text = "应用筛选",
        onClick = { onApply(route, category) },
        modifier = Modifier.padding(top = 16.dp),
    )

    if (route != ServiceRouteFilter.ALL || category != null || selectedRoute != ServiceRouteFilter.ALL || selectedCategory != null) {
        LaterButton(
            text = "重置筛选",
            onClick = { onApply(ServiceRouteFilter.ALL, null) },
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/**
 * Persistent Drag-Reorder & Visibility Editor for `分流 → 服务` (v2.2.1):
 * Reorders service categories via 6-dot `⋮⋮` drag handles and toggles category / individual service visibility.
 */
@Composable
fun ServiceVisibilitySheet(
    graph: AppGraph,
    settings: com.wisp.app.data.AppSettings,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val liveSettings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = settings)
    val policyDataState by graph.policyDataUpdater.state.collectAsStateWithLifecycle()
    val catalog = remember(policyDataState.version, policyDataState.servicesCount) {
        BundledServiceCatalog.data
    }
    val defaultCategories = remember(catalog) { catalog.categories() }
    val orderedCategories = remember(defaultCategories, liveSettings.serviceCategoryOrder) {
        com.wisp.app.data.AppSettings.normalizeOrder(liveSettings.serviceCategoryOrder, defaultCategories)
    }
    var expandedCat by remember { mutableStateOf<String?>(null) }

    SheetHeader(title = "编辑服务", controller = controller)

    GroupTitle("拖动排序与显示", top = 0.dp, bottom = 6.dp)
    WispDraggableReorderPanel(
        items = orderedCategories,
        keyOf = { it },
        onDragStart = { expandedCat = null },
        onCommitOrder = { next ->
            scope.launch { graph.settingsStore.setServiceCategoryOrder(next) }
        },
    ) { cat, isDragging, dragHandle ->
        val catItems = remember(catalog, cat) { catalog.inCategory(cat) }
        val catVisible = cat !in liveSettings.hiddenServiceCategories
        val visibleItemCount = catItems.count { it.id !in liveSettings.hiddenServiceIds }
        val isExpanded = expandedCat == cat && !isDragging
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .padding(start = 6.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                dragHandle()
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .rowPressFeedback(onClick = { expandedCat = if (expandedCat == cat) null else cat })
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            cat,
                            style = WispType.bodyStrong,
                            color = if (catVisible) c.ink else c.mid,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            if (catVisible) "已显示 $visibleItemCount/${catItems.size} 项" else "已隐藏",
                            style = WispType.caption,
                            color = c.mid,
                        )
                    }
                    Icon(
                        if (isExpanded) WispIcons.ChevronUp else WispIcons.ChevronDown,
                        contentDescription = if (isExpanded) "收起" else "展开",
                        tint = c.mid,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .rowPressFeedback(
                            onClick = {
                                val next = if (!catVisible) liveSettings.hiddenServiceCategories - cat
                                else liveSettings.hiddenServiceCategories + cat
                                scope.launch { graph.settingsStore.setHiddenServiceCategories(next) }
                            },
                            role = Role.Switch,
                            checked = catVisible,
                            stateDescription = if (catVisible) "已显示" else "已隐藏",
                        )
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                ) {
                    WispToggle(checked = catVisible)
                }
            }
            if (isExpanded && catVisible) {
                catItems.forEach { def ->
                    InsetDivider(48.dp)
                    val itemVisible = def.id !in liveSettings.hiddenServiceIds
                    ToggleRow(
                        title = def.name,
                        checked = itemVisible,
                        onChange = { show ->
                            val next = if (show) liveSettings.hiddenServiceIds - def.id
                            else liveSettings.hiddenServiceIds + def.id
                            scope.launch { graph.settingsStore.setHiddenServiceIds(next) }
                        },
                    )
                }
            }
        }
    }

    val isCustom = liveSettings.hiddenServiceCategories.isNotEmpty() ||
        liveSettings.hiddenServiceIds.isNotEmpty() ||
        (liveSettings.serviceCategoryOrder.isNotEmpty() && orderedCategories != defaultCategories)
    if (isCustom) {
        LaterButton(
            text = "恢复默认显示与顺序",
            onClick = {
                scope.launch {
                    graph.settingsStore.setHiddenServiceCategories(emptySet())
                    graph.settingsStore.setHiddenServiceIds(emptySet())
                    graph.settingsStore.setServiceCategoryOrder(emptyList())
                }
            },
        )
    }
}

@Composable
internal fun ServiceDetailSheet(
    graph: AppGraph,
    profileId: String,
    config: WispConfig,
    def: ServiceDefinition,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val existing = policyState.servicePoliciesFor(profileId)[def.id] ?: ServicePolicy(serviceId = def.id)

    var target by rememberSaveable(def.id) { mutableStateOf(existing.target) }
    var includeApps by rememberSaveable(def.id) { mutableStateOf(existing.includeApps) }
    var pinnedOnHome by rememberSaveable(def.id) { mutableStateOf(existing.pinnedOnHome) }
    var customAddText by rememberSaveable(def.id) { mutableStateOf(existing.customAddDomains.joinToString("\n")) }
    var disabledDefaults by remember(def.id) { mutableStateOf(existing.disabledDefaultDomains) }
    var showTargetPicker by rememberSaveable(def.id) { mutableStateOf(false) }
    var showUnderlying by rememberSaveable(def.id) { mutableStateOf(false) }
    val live by graph.controller.state.collectAsStateWithLifecycle()
    val connected = live.phase == ConnPhase.CONNECTED && live.runningProfileId == profileId
    val picks = remember(live.groups) { live.groups.map { it.tag to it.selected } }
    var probing by remember(profileId, def.id, target, connected, live.startedAtMs, picks, live.appliedPolicy) { mutableStateOf(false) }
    var probeStatusText by remember(profileId, def.id, target, connected, live.startedAtMs, picks, live.appliedPolicy) { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val attachedRefs = policyState.policyFor(profileId).attachedNodes
    val attachedRes = rememberAttachedResolution(graph, profileId, attachedRefs) ?: AttachedNodeResolution()
    val options = remember(com.wisp.app.ui.LocalAppStrings.current.isEnglish, config, attachedRes, policyState.customGroups, policyState.proxyChains) {
        policyTargetOptions(
            config = config,
            includeFollow = true,
            includeReject = true,
            attachedNodes = attachedRes,
            customGroups = policyState.customGroups,
            proxyChains = policyState.proxyChains,
        )
    }
    val orch by graph.orchestration.state.collectAsStateWithLifecycle()
    val effectiveGroupsRes = if (connected) live.activeCustomGroups
    else orch.takeIf { it.profileId == profileId }?.customGroups ?: com.wisp.core.policy.CustomGroupResolution()
    val effectiveChainsRes = if (connected) live.activeProxyChains
    else orch.takeIf { it.profileId == profileId }?.proxyChains ?: com.wisp.core.policy.ProxyChainResolution()
    val serviceTopology = remember(config, target, effectiveGroupsRes, effectiveChainsRes, live.groups, connected, def.name) {
        if (target == SERVICE_FOLLOW || (!PolicyTargets.isCustomGroup(target) && !PolicyTargets.isChain(target))) null
        else {
            val pt = if (PolicyTargets.isChain(target)) com.wisp.core.policy.PolicyTarget.chain(target.removePrefix("CHAIN:"))
            else com.wisp.core.policy.PolicyTarget.group(target.removePrefix("GROUP:"))
            com.wisp.core.policy.RouteTopologyResolver.resolve(
                config = config,
                target = pt,
                customGroups = effectiveGroupsRes,
                proxyChains = effectiveChainsRes,
                kernelSelected = if (connected) live.groups.associate { it.tag to it.selected } else emptyMap(),
                requireLive = connected,
                originLabel = def.name,
            )
        }
    }

    val effectivePreview = remember(def, target, includeApps, customAddText, disabledDefaults) {
        val extras = customAddText.split('\n', ',', '，').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        ServiceRuleResolver.resolve(
            def,
            ServicePolicy(
                serviceId = def.id,
                target = target,
                customAddDomains = extras,
                disabledDefaultDomains = disabledDefaults,
                includeApps = includeApps,
                pinnedOnHome = pinnedOnHome,
            ),
        )
    }

    SheetHeader(
        title = def.name,
        subtitle = "${def.category}  ${effectivePreview.domainSuffixes.size + effectivePreview.domains.size} 条域名",
        controller = controller,
    )

    if (showTargetPicker) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RowAction("返回", onClick = { showTargetPicker = false })
            Spacer(Modifier.weight(1f))
            Text("选择出口", style = WispType.caption, color = c.mid)
        }
        SheetPanel {
            options.forEachIndexed { idx, opt ->
                if (idx > 0) InsetDivider(16.dp)
                SheetRow(
                    title = opt.label,
                    subtitle = opt.sub,
                    checked = target == opt.raw,
                    onClick = {
                        target = opt.raw
                        showTargetPicker = false
                    },
                )
            }
        }
        return
    }

    SheetPanel {
        SheetRow(
            title = "使用线路",
            subtitle = if (target == SERVICE_FOLLOW || PolicyTargets.isGlobalAllowed(target)) "通用设置" else "仅当前配置",
            value = policyTargetLabel(config, target, attachedRefs, policyState.customGroups, policyState.proxyChains),
            trailing = { com.wisp.app.ui.Chevron() },
            onClick = { showTargetPicker = true },
        )
        serviceTopology?.takeIf { it.hops.size > 1 }?.let { topo ->
            InsetDivider(16.dp)
            androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                TopologyTrail(topology = topo, showHeader = true)
            }
        }
        if (def.androidPackages.isNotEmpty()) {
            InsetDivider(16.dp)
            ToggleRow(
                title = "同时匹配对应应用",
                subtitle = "${def.androidPackages.size} 个应用",
                checked = includeApps,
                onChange = { includeApps = it },
            )
        }
        InsetDivider(16.dp)
        ToggleRow(
            title = "钉选到首页",
            checked = pinnedOnHome,
            onChange = { pinnedOnHome = it },
        )
    }

    if (def.probeUrl.isNotBlank()) {
        Spacer(Modifier.height(10.dp))
        SheetPanel {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(if (target == existing.target) "当前出口可达性" else "所选线路可达性", style = WispType.bodyStrong, color = c.ink)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        probeStatusText ?: when {
                            !connected -> "连接代理后可实测连通性"
                            target == existing.target -> "按网站实际规则检测"
                            target == SERVICE_FOLLOW -> "保存后可按实际规则检测"
                            else -> "检测所选线路，不保存更改"
                        },
                        style = WispType.caption,
                        color = c.mid,
                    )
                }
                if (probing) {
                    SmallSpinner(color = c.accent, size = 18.dp)
                } else {
                    RowAction(
                        text = "实测",
                        enabled = connected && (target == existing.target || target != SERVICE_FOLLOW),
                        onClick = {
                            val ctx = graph.controller.activeRoutingContext()?.takeIf { it.profileId == profileId }
                            if (ctx == null) {
                                probeStatusText = "连接已变化，请重试"
                                return@RowAction
                            }
                            probing = true
                            scope.launch {
                                try {
                                    val route = resolveServiceProbe(ctx, policyState, def, target)
                                    fun current(): Boolean {
                                        val now = graph.controller.activeRoutingContext() ?: return false
                                        return now.epoch == ctx.epoch && now.profileId == profileId &&
                                            now.config === ctx.config && now.appliedPolicy === ctx.appliedPolicy &&
                                            now.kernelGroups.map { it.tag to it.selected } == picks
                                    }
                                    val engine = graph.nodeDiagnosticsEngine
                                    val (label, status) = when (route) {
                                        is ServiceProbeRoute.Skip -> {
                                            probeStatusText = route.reason
                                            return@launch
                                        }
                                        ServiceProbeRoute.Direct -> "直连" to engine.probeDirectService(def.probeUrl)
                                        is ServiceProbeRoute.Node -> route.label to engine.probeServiceForNode(
                                            route.profileId, route.nodeId, route.tag, def.id, def.probeUrl, ::current,
                                        )
                                    }
                                    probeStatusText = if (!current()) "线路已变化，请重新检测" else when (status) {
                                        ServiceProbeStatus.REACHABLE -> "$label 访问正常"
                                        ServiceProbeStatus.RESTRICTED -> "$label 访问受限或触发验证"
                                        ServiceProbeStatus.UNREACHABLE -> "$label 无响应"
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    probeStatusText = "检测失败，请重试"
                                } finally {
                                    probing = false
                                }
                            }
                        },
                    )
                }
            }
        }
    }

    Spacer(Modifier.height(10.dp))
    SheetPanel {
        SheetRow(
            title = "底层规则与覆写",
            value = if (showUnderlying) "收起" else "展开",
            trailing = {
                Icon(
                    if (showUnderlying) WispIcons.ChevronUp else WispIcons.ChevronDown,
                    contentDescription = null,
                    tint = c.quiet,
                    modifier = Modifier.size(16.dp),
                )
            },
            onClick = { showUnderlying = !showUnderlying },
        )
        if (showUnderlying) {
            InsetDivider(16.dp)
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                val builtInDomains = (def.domainSuffixes + def.domains).distinct()
                Text("内置域名（点击可停用或恢复）", style = WispType.caption, color = c.mid)
                Spacer(Modifier.height(6.dp))
                builtInDomains.forEach { dom ->
                    val disabled = dom in disabledDefaults
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            dom,
                            style = WispType.caption,
                            color = if (disabled) c.quiet else c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        RowAction(
                            text = if (disabled) "恢复" else "停用",
                            color = if (disabled) c.accent else c.mid,
                            onClick = {
                                disabledDefaults = if (disabled) disabledDefaults - dom else disabledDefaults + dom
                            },
                        )
                    }
                }
                if (def.ipCidrs.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text("内置 IP 段  ${def.ipCidrs.size} 条", style = WispType.caption, color = c.mid)
                }
                Spacer(Modifier.height(10.dp))
                WispTextField(
                    value = customAddText,
                    onValueChange = { customAddText = it },
                    label = "追加域名",
                    placeholder = "每行一个域名后缀，前缀 = 表示精确匹配",
                    singleLine = false,
                    minLines = 2,
                    maxLines = 4,
                )
            }
        }
    }

    error?.let { Text(it, style = WispType.caption, color = c.warn) }
    PrimaryButton(
        text = if (busy) "正在应用…" else "保存设置",
        enabled = !busy,
        onClick = {
            busy = true
            error = null
            scope.launch {
                val extras = customAddText.split('\n', ',', '，').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                val next = ServicePolicy(
                    serviceId = def.id,
                    target = target,
                    customAddDomains = extras,
                    disabledDefaultDomains = disabledDefaults,
                    includeApps = includeApps,
                    pinnedOnHome = pinnedOnHome,
                )
                val ok = graph.controller.customRouting.saveServicePolicy(profileId, next)
                busy = false
                if (ok) controller.close() else error = "保存失败，请重试"
            }
        },
        modifier = Modifier.padding(top = 16.dp),
    )

    if (existing != ServicePolicy(def.id)) {
        LaterButton(
            text = if (def.id in policyState.profileServices[profileId].orEmpty()) "恢复通用设置" else "恢复跟随默认规则",
            onClick = {
                if (busy) return@LaterButton
                busy = true
                error = null
                scope.launch {
                    val ok = graph.controller.customRouting.resetServicePolicy(profileId, def.id)
                    busy = false
                    if (ok) controller.close() else error = "恢复失败，请重试"
                }
            },
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}
